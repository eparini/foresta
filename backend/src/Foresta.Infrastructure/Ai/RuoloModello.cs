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
        // Nessuno strumento: il modello può solo rispondere (SPEC 8.6).
        var (risposta, _, costo, stimato) = await Esegui(() => Client.GetResponseAsync(
            [new ChatMessage(ChatRole.System, istruzioni), new ChatMessage(ChatRole.User, [dati])], Opzioni(formato), annulla), tokenIngresso, annulla);
        var motivo = formato is not ChatResponseFormatJson ? null
            : risposta.FinishReason == ChatFinishReason.Length ? "risposta_tronca"
            : !Json(risposta.Text) ? "risposta_anomala"
            : null;
        return motivo is null ? (risposta.Text, costo) : throw new RichiestaRifiutata(costo) { Motivo = motivo, Stimato = stimato };
    }

    /// <summary>Come <see cref="Chiedi"/>, ma la risposta arriva a pezzi e il modello può chiedere uno strumento.</summary>
    /// <param name="conclusiva">Il modello deve rispondere, senza altri strumenti.</param>
    /// <returns>Il testo, se non ci sono chiamate, è ancora da controllare.</returns>
    /// <exception cref="ServizioNonDisponibile" />
    /// <exception cref="RichiestaRifiutata" />
    public async Task<(string Testo, IReadOnlyList<FunctionCallContent> Chiamate, long Token, long Costo)> Conversa(
        IReadOnlyList<ChatMessage> messaggi, IList<AITool> strumenti, bool conclusiva, long tokenIngresso, ChatResponseFormat formato, Action<string> pezzo, CancellationToken annulla)
    {
        var opzioni = Opzioni(formato);
        opzioni.Tools = strumenti;
        opzioni.ToolMode = conclusiva ? ChatToolMode.None : ChatToolMode.Auto;

        // Con più chiamate insieme il servizio non garantisce gli schemi.
        opzioni.AllowMultipleToolCalls = false;
        var (risposta, token, costo, stimato) = await Esegui(async () =>
        {
            var arrivati = new List<ChatResponseUpdate>();
            await foreach (var arrivato in Client.GetStreamingResponseAsync(messaggi, opzioni, annulla))
            {
                arrivati.Add(arrivato);
                if (arrivato.Text.Length > 0)
                {
                    pezzo(arrivato.Text);
                }
            }

            return arrivati.ToChatResponse();
        }, tokenIngresso, annulla);

        // Senza un motivo di fine la connessione si è chiusa a metà. In streaming un rifiuto del modello non ha testo.
        List<FunctionCallContent> chiamate = [.. risposta.Messages.SelectMany(m => m.Contents).OfType<FunctionCallContent>()];
        var motivo = risposta.FinishReason is not { } fine || fine == ChatFinishReason.Length ? "risposta_tronca"
            : chiamate.Count == 0 && risposta.Text.Length == 0 ? "risposta_vuota"
            : null;
        return motivo is null ? (risposta.Text, chiamate, token, costo) : throw new RichiestaRifiutata(costo) { Motivo = motivo, Stimato = stimato };
    }

    private ChatOptions Opzioni(ChatResponseFormat? formato) => new()
    {
        ModelId = Modello,
        MaxOutputTokens = TokenUscita,
        ResponseFormat = formato,

        // Senza, gli schemi di risposta e strumenti per il servizio sono solo un suggerimento.
        AdditionalProperties = formato is ChatResponseFormatJson ? new() { ["strict"] = true } : null,
        Reasoning = Ragionamento is null ? null : new ReasoningOptions { Effort = Ragionamento },
    };

    private async Task<(ChatResponse Risposta, long Token, long Costo, bool Stimato)> Esegui(
        Func<Task<ChatResponse>> chiamata, long tokenIngresso, CancellationToken annulla)
    {
        ChatResponse risposta;
        try
        {
            risposta = await chiamata();
        }
        catch (ClientResultException e) when (ErroriServizio.DelClient(e, Prezzo.Costo(tokenIngresso, 0)) is { } tradotto)
        {
            throw tradotto;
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
        var (inviati, ricevuti, stimato) = (ingresso ?? tokenIngresso, uscita ?? TokenUscita, ingresso is null || uscita is null);
        var costo = Prezzo.Costo(inviati, ricevuti);
        return filtrata || risposta.Messages.Any(m => m.Contents.Any(c => c is ErrorContent))
            ? throw new RichiestaRifiutata(costo) { Motivo = "filtro", Stimato = stimato }
            : (risposta, inviati + ricevuti, costo, stimato);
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
}
