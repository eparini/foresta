using Foresta.Application;
using Microsoft.Extensions.AI;

namespace Foresta.Infrastructure.Ai;

/// <summary>Ruolo `Estrazione`.</summary>
public sealed class CatalogatoreChat(RuoloModello ruolo) : ICatalogatore
{
    /// <summary>Per eccesso: in italiano un token è in media più lungo.</summary>
    private const int CaratteriPerToken = 3;

    public long Stima(RichiestaCatalogo richiesta) => ruolo.Stima(TokenDi(PromptEstrazione.Dati(richiesta)));

    public async Task<RispostaModello> Cataloga(RichiestaCatalogo richiesta, CancellationToken annulla)
    {
        var dati = PromptEstrazione.Dati(richiesta);
        var formato = ChatResponseFormat.ForJsonSchema(PromptEstrazione.Schema, "catalogazione");
        var (testo, costo) = await ruolo.Chiedi(PromptEstrazione.Istruzioni, new TextContent(dati), TokenDi(dati), formato, annulla);
        return new RispostaModello(testo, ruolo.Modello, PromptEstrazione.Versione, costo);
    }

    private static long TokenDi(string dati) => (PromptEstrazione.Istruzioni.Length + PromptEstrazione.Schema.GetRawText().Length + dati.Length) / CaratteriPerToken;
}
