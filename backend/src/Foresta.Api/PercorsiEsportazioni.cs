using System.Text.Json.Serialization;
using Foresta.Application;
using Foresta.Domain;

namespace Foresta.Api;

/// <summary>Il nome di ogni percorso è l'`operationId` del contratto.</summary>
internal static class PercorsiEsportazioni
{
    public static void MapEsportazioni(this IEndpointRouteBuilder percorsi)
    {
        var esportazioni = percorsi.MapGroup("/esportazioni").RichiediChiamante();

        esportazioni.MapPost("", async (HttpContext http, ServizioEsportazioni servizio, CancellationToken annulla) =>
            Results.Json(VistaEsportazione.Di(await servizio.Crea(http.Chiamante(), http.ChiaveRichiesta(""), annulla)), statusCode: StatusCodes.Status202Accepted)).WithName("creaEsportazione");

        esportazioni.MapGet("/{esportazioneId}", async (string esportazioneId, HttpContext http, ServizioEsportazioni servizio, CancellationToken annulla) =>
            VistaEsportazione.Di(await servizio.Leggi(http.Chiamante(), esportazioneId, annulla))).WithName("leggiEsportazione");
    }
}

/// <summary>`EliminazioneFamiglia` nel contratto.</summary>
internal sealed record EliminazioneFamiglia(string NomeConferma);

/// <summary>`Esportazione` nel contratto: ciò che non c'è ancora non si scrive.</summary>
internal sealed record VistaEsportazione(
    string Id,
    StatoEsportazione Stato,
    DateTimeOffset CreataIl,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] DateTimeOffset? ScadeIl,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] long? DimensioneByte,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] int? FileMancanti,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] UrlLettura? Download)
{
    public static VistaEsportazione Di(EsportazioneLetta letta) => new(
        letta.Esportazione.Id, letta.Stato, letta.Esportazione.CreataIl, letta.Esportazione.ScadeIl, letta.Esportazione.DimensioneByte, letta.Esportazione.FileMancanti, letta.Download);
}
