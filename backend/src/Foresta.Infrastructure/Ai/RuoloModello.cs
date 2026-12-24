using System.ClientModel;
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
    public long Stima(long tokenIngresso) => Prezzo.Costo(tokenIngresso, TokenUscita);

    /// <param name="tokenIngresso">Stima per eccesso, usata se la risposta non dice quanti sono.</param>
    /// <returns>Una risposta troncata torna com'è: non è un JSON valido e la scarta chi la legge.</returns>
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
            throw new RichiestaRifiutata(Prezzo.Costo(tokenIngresso, 0));
        }
        catch (ClientResultException e) when (e.Status != 0)
        {
            throw ErroriServizio.DaStato(e.Status, ErroriServizio.Attesa(nome =>
                e.GetRawResponse()?.Headers.TryGetValue(nome, out var valore) == true ? valore : null));
        }
        catch (Exception e) when (!annulla.IsCancellationRequested && ErroriServizio.DiRete(e) is { } tradotto)
        {
            throw tradotto;
        }

        var costo = Prezzo.Costo(risposta.Usage?.InputTokenCount ?? tokenIngresso, risposta.Usage?.OutputTokenCount ?? TokenUscita);
        return risposta.FinishReason == ChatFinishReason.ContentFilter || risposta.Messages.Any(m => m.Contents.Any(c => c is ErrorContent))
            ? throw new RichiestaRifiutata(costo)
            : (risposta.Text, costo);
    }

    private static bool DiFiltro(ClientResultException errore)
    {
        try
        {
            return errore.GetRawResponse()?.Content is { } corpo
                && corpo.ToObjectFromJson<CorpoErrore>(System.Text.Json.JsonSerializerOptions.Web)?.Error?.Codici().Contains("content_filter") == true;
        }
        catch (System.Text.Json.JsonException)
        {
            return false;
        }
    }
}
