using System.ClientModel;
using System.Text.Json;
using Foresta.Application;
using Microsoft.Extensions.AI;

namespace Foresta.Infrastructure.Ai;

/// <summary>Prezzo di un modello, in milionesimi di euro per milione di token: 0,25 euro sono 250000.</summary>
public sealed record PrezzoModello(long Ingresso, long Uscita)
{
    /// <summary>Arrotondato per eccesso.</summary>
    public long Costo(long tokenIngresso, long tokenUscita) => ((tokenIngresso * Ingresso) + (tokenUscita * Uscita) + 999_999) / 1_000_000;
}

/// <summary>
/// Un ruolo di SPEC 8.4 su un qualsiasi <see cref="IChatClient"/>: calcola i costi e traduce gli errori,
/// così nessun tipo di un fornitore esce da qui.
/// </summary>
/// <param name="TokenUscita">Compresi quelli di ragionamento, che si pagano come gli altri.</param>
/// <param name="Ragionamento">Nullo per i modelli che non ragionano.</param>
public sealed record RuoloModello(IChatClient Client, string Modello, PrezzoModello Prezzo, int TokenUscita = 8000, ReasoningEffort? Ragionamento = null)
{
    /// <summary>Più di quanti ne legga un modello qualsiasi.</summary>
    private const long MassimoTokenIngresso = 10_000_000;

    public long Stima(long tokenIngresso) => Prezzo.Costo(tokenIngresso, TokenUscita);

    /// <param name="tokenIngresso">Stima per eccesso, usata se la risposta non dice quanti sono.</param>
    /// <returns>Se c'è un `formato` è un JSON intero, ancora da confrontare con lo schema.</returns>
    /// <exception cref="ServizioNonDisponibile" />
    /// <exception cref="RichiestaRifiutata" />
    public async Task<(string Testo, long Costo)> Chiedi(string istruzioni, AIContent dati, long tokenIngresso, ChatResponseFormat? formato, CancellationToken annulla)
    {
        ChatResponse risposta;
        try
        {
            // Nessuno strumento: il modello può solo rispondere (SPEC 8.6).
            risposta = await Client.GetResponseAsync(
                [new ChatMessage(ChatRole.System, istruzioni), new ChatMessage(ChatRole.User, [dati])],
                new ChatOptions
                {
                    ModelId = Modello,
                    MaxOutputTokens = TokenUscita,
                    ResponseFormat = formato,

                    // Senza, lo schema per il servizio è solo un suggerimento.
                    AdditionalProperties = formato is ChatResponseFormatJson ? new() { ["strict"] = true } : null,
                    Reasoning = Ragionamento is null ? null : new ReasoningOptions { Effort = Ragionamento },
                },
                annulla);
        }
        catch (ClientResultException e) when (e.Status == 400 && DiFiltro(e))
        {
            // La domanda filtrata si paga lo stesso, ma la risposta di errore non dice quanto.
            throw new RichiestaRifiutata(Prezzo.Costo(tokenIngresso, 0)) { Motivo = "filtro", Stimato = true };
        }
        catch (ClientResultException e) when (e.Status is >= 300)
        {
            throw ErroriServizio.DaStato(e.Status, ErroriServizio.Attesa(nome =>
                e.GetRawResponse()?.Headers.TryGetValue(nome, out var valore) == true ? valore : null));
        }
        catch (Exception e) when (!annulla.IsCancellationRequested && ErroriServizio.DiRete(e) is { } tradotto)
        {
            throw tradotto;
        }
        catch (Exception e) when (!annulla.IsCancellationRequested && e is not (ServizioNonDisponibile or RichiestaRifiutata))
        {
            // La risposta è arrivata, ma la libreria non la capisce: per esempio non è JSON o è senza `choices`.
            throw new RichiestaRifiutata(Stima(tokenIngresso)) { Motivo = "risposta_anomala", Stimato = true };
        }

        // Un consumo assente o impossibile non deve allargare il tetto di spesa: vale la stima.
        var filtrata = risposta.FinishReason == ChatFinishReason.ContentFilter;
        long? ingresso = risposta.Usage?.InputTokenCount is > 0 and <= MassimoTokenIngresso and var letti ? letti : null;
        long? uscita = risposta.Usage?.OutputTokenCount is { } scritti && scritti >= (filtrata ? 0 : 1) && scritti <= TokenUscita ? scritti : null;
        var costo = Prezzo.Costo(ingresso ?? tokenIngresso, uscita ?? TokenUscita);
        var motivo = filtrata || risposta.Messages.Any(m => m.Contents.Any(c => c is ErrorContent)) ? "filtro"
            : formato is not ChatResponseFormatJson ? null
            : risposta.FinishReason == ChatFinishReason.Length ? "risposta_tronca"
            : !Json(risposta.Text) ? "risposta_anomala"
            : null;
        return motivo is null
            ? (risposta.Text, costo)
            : throw new RichiestaRifiutata(costo) { Motivo = motivo, Stimato = ingresso is null || uscita is null };
    }

    private static bool Json(string testo)
    {
        try
        {
            using var letto = JsonDocument.Parse(testo);
            return true;
        }
        catch (JsonException)
        {
            return false;
        }
    }

    private static bool DiFiltro(ClientResultException errore)
    {
        try
        {
            return errore.GetRawResponse()?.Content is { } corpo
                && corpo.ToObjectFromJson<CorpoErrore>(JsonSerializerOptions.Web)?.Error?.Codici().Contains("content_filter") == true;
        }
        catch (JsonException)
        {
            return false;
        }
    }
}
