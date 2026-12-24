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
/// Ruolo `Estrazione` su un qualsiasi <see cref="IChatClient"/>. Il client traduce i propri errori
/// temporanei in <see cref="ServizioNonDisponibile"/>, così nessun tipo di un fornitore esce da qui.
/// </summary>
public sealed class CatalogatoreChat(IChatClient client, string modello, PrezzoModello prezzo) : ICatalogatore
{
    private const int TokenUscita = 4000;

    /// <summary>Per eccesso: in italiano un token è in media più lungo.</summary>
    private const int CaratteriPerToken = 3;

    public long Stima(RichiestaCatalogo richiesta) => prezzo.Costo(TokenDi(PromptEstrazione.Dati(richiesta)), TokenUscita);

    public async Task<RispostaModello> Cataloga(RichiestaCatalogo richiesta, CancellationToken annulla)
    {
        var dati = PromptEstrazione.Dati(richiesta);

        // Nessuno strumento: il modello può solo rispondere (SPEC 8.6).
        var risposta = await client.GetResponseAsync(
            [new ChatMessage(ChatRole.System, PromptEstrazione.Istruzioni), new ChatMessage(ChatRole.User, dati)],
            new ChatOptions
            {
                ModelId = modello,
                MaxOutputTokens = TokenUscita,
                ResponseFormat = ChatResponseFormat.ForJsonSchema(PromptEstrazione.Schema, "catalogazione"),
            },
            annulla);
        var uso = risposta.Usage;
        return new RispostaModello(
            risposta.Text,
            modello,
            PromptEstrazione.Versione,
            prezzo.Costo(uso?.InputTokenCount ?? TokenDi(dati), uso?.OutputTokenCount ?? TokenUscita));
    }

    private static long TokenDi(string dati) => (PromptEstrazione.Istruzioni.Length + PromptEstrazione.Schema.GetRawText().Length + dati.Length) / CaratteriPerToken;
}
