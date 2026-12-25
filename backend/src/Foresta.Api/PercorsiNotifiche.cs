using Foresta.Application;
using Foresta.Domain;

namespace Foresta.Api;

/// <summary>Il nome di ogni percorso è l'`operationId` del contratto.</summary>
internal static class PercorsiNotifiche
{
    public static void MapNotifiche(this IEndpointRouteBuilder percorsi)
    {
        // Anche per chi non ha ancora un nucleo: il telefono è dell'utente.
        var dispositivi = percorsi.MapGroup("/dispositivi/{dispositivoId}").RichiediChiamante();

        dispositivi.MapPut("", async (string dispositivoId, DatiDispositivo corpo, HttpContext http, ServizioDispositivi servizio, CancellationToken annulla) =>
        {
            await servizio.Registra(http.Chiamante(), http.Sessione().SessioneId, dispositivoId, corpo.Fid, annulla);
            return Results.NoContent();
        }).WithName("registraDispositivo");

        dispositivi.MapDelete("", async (string dispositivoId, HttpContext http, ServizioDispositivi servizio, CancellationToken annulla) =>
        {
            await servizio.Elimina(http.Chiamante(), dispositivoId, annulla);
            return Results.NoContent();
        }).WithName("eliminaDispositivo");

        percorsi.MapGet("/notifiche/{notificaId}", async (string notificaId, HttpContext http, ServizioNotifiche servizio, CancellationToken annulla) =>
            VistaNotifica.Di(await servizio.Leggi(http.Chiamante(), notificaId, annulla))).RichiediChiamante().WithName("leggiNotifica");
    }
}

/// <summary>`Dispositivo` nel contratto.</summary>
internal sealed record DatiDispositivo(string Fid);

internal sealed record VistaNotifica(string Id, TipoNotifica Tipo, VistaAutore? Autore, int Quanti, string? ContenutoId, VoceCalendario? Voce)
{
    public static VistaNotifica Di(DettagliNotifica d) => new(
        d.Notifica.Id, d.Notifica.Genere, d.Notifica.AutoreId is { } autore ? new VistaAutore(autore, d.Autore ?? "") : null, d.Quanti, d.ContenutoId, d.Voce);
}
