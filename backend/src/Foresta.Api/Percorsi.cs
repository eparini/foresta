using Foresta.Application;

namespace Foresta.Api;

/// <summary>Il nome di ogni percorso è l'`operationId` del contratto.</summary>
internal static class Percorsi
{
    public static void MapAccesso(this IEndpointRouteBuilder percorsi)
    {
        percorsi.MapPost("/auth/google", async (AccessoGoogle corpo, ServizioAccesso accesso, TokenAccesso token, CancellationToken annulla) =>
            Apri(await accesso.Accedi(corpo.IdToken, annulla), token)).WithName("accediConGoogle");

        percorsi.MapPost("/auth/rinnova", async (CorpoRefresh corpo, ServizioAccesso accesso, TokenAccesso token, CancellationToken annulla) =>
            Apri(await accesso.Rinnova(corpo.RefreshToken, annulla), token)).WithName("rinnovaSessione");

        // Basta un token di accesso firmato: uscire due volte riesce sempre.
        percorsi.MapPost("/auth/esci", async (CorpoRefresh _, HttpContext http, ServizioAccesso accesso, CancellationToken annulla) =>
        {
            var (utenteId, sessioneId) = http.Sessione();
            await accesso.Esci(utenteId, sessioneId, annulla);
            return Results.NoContent();
        }).RequireAuthorization().WithName("esci");

        percorsi.MapGet("/io", async (HttpContext http, ServizioFamiglia famiglia, ServizioInviti inviti, CancellationToken annulla) =>
        {
            var chi = http.Chiamante();
            return new VistaIo(
                chi.Utente.Id,
                chi.Utente.Email,
                chi.Membro?.Id,
                chi.Membro?.Ruolo,
                (await inviti.Ricevuti(chi, annulla)).Select(VistaInvitoRicevuto.Di),
                famiglia.PuoCreare(chi));
        }).RichiediChiamante().WithName("leggiIo");
    }

    public static void MapFamiglia(this IEndpointRouteBuilder percorsi)
    {
        var famiglia = percorsi.MapGroup("/famiglia").RichiediChiamante();

        famiglia.MapGet("", async (HttpContext http, ServizioFamiglia servizio, CancellationToken annulla) =>
            VistaFamiglia.Di(await servizio.Leggi(http.Chiamante().FamigliaId, annulla), http.Chiamante().Amministratore)).WithName("leggiFamiglia");

        famiglia.MapPost("", async (NuovaFamiglia corpo, HttpContext http, ServizioFamiglia servizio, CancellationToken annulla) =>
        {
            var nucleo = await servizio.Crea(
                http.Chiamante(), http.ChiaveRichiesta(corpo), corpo.Nome, corpo.NomeMembro, corpo.Colore, corpo.AreeIniziali, annulla);
            return Creato(VistaFamiglia.Di(nucleo, amministratore: true));
        }).WithName("creaFamiglia");

        famiglia.MapPost("/elimina", async (EliminazioneFamiglia corpo, HttpContext http, ServizioEliminazione servizio, ILogger<ServizioEliminazione> log, CancellationToken annulla) =>
        {
            foreach (var errore in await servizio.Elimina(http.Chiamante(), corpo.NomeConferma, annulla))
            {
                log.LogWarning("Nucleo {FamigliaId} eliminato, ma il resto lo farà il job: {Errore}", http.Chiamante().FamigliaId, errore);
            }

            return Results.StatusCode(StatusCodes.Status202Accepted);
        }).WithName("eliminaFamiglia");

        famiglia.MapPost("/membri", async (NuovoMembro corpo, HttpContext http, ServizioFamiglia servizio, CancellationToken annulla) =>
            Creato(VistaMembro.Di(await servizio.CreaMembro(
                http.Chiamante(), http.ChiaveRichiesta(corpo), corpo.Nome, corpo.Soprannomi, corpo.Colore, annulla)))).WithName("creaMembro");

        famiglia.MapPatch("/membri/{membroId}", async (string membroId, ModificaMembro corpo, HttpContext http, ServizioFamiglia servizio, CancellationToken annulla) =>
            VistaMembro.Di(await servizio.ModificaMembro(
                http.Chiamante(), membroId, http.SeCorrisponde(), corpo.Nome, corpo.Soprannomi, corpo.Colore, corpo.Ruolo, annulla))).WithName("modificaMembro");

        famiglia.MapDelete("/membri/{membroId}", async (string membroId, HttpContext http, ServizioFamiglia servizio, CancellationToken annulla) =>
        {
            await servizio.RimuoviMembro(http.Chiamante(), membroId, annulla);
            return Results.NoContent();
        }).WithName("rimuoviMembro");

        famiglia.MapGet("/membri/{membroId}/foto", async (string membroId, HttpContext http, ServizioFamiglia servizio, CancellationToken annulla) =>
            Results.Stream(await servizio.LeggiFoto(http.Chiamante(), membroId, annulla), "image/jpeg")).WithName("leggiFotoMembro");

        famiglia.MapPut("/membri/{membroId}/foto", async (string membroId, HttpContext http, ServizioFamiglia servizio, CancellationToken annulla) =>
            VistaMembro.Di(await servizio.CambiaFoto(http.Chiamante(), membroId, await LeggiFoto(http, annulla), annulla))).WithName("impostaFotoMembro");

        famiglia.MapDelete("/membri/{membroId}/foto", async (string membroId, HttpContext http, ServizioFamiglia servizio, CancellationToken annulla) =>
        {
            await servizio.CambiaFoto(http.Chiamante(), membroId, null, annulla);
            return Results.NoContent();
        }).WithName("eliminaFotoMembro");
    }

    public static void MapInviti(this IEndpointRouteBuilder percorsi)
    {
        var gestione = percorsi.MapGroup("/famiglia/inviti").RichiediChiamante();

        gestione.MapPost("", async (NuovoInvito corpo, HttpContext http, ServizioInviti servizio, CancellationToken annulla) =>
            Creato(VistaInvito.Di(await servizio.Crea(
                http.Chiamante(), http.ChiaveRichiesta(corpo), corpo.Email, corpo.MembroId, corpo.Nome, corpo.Colore, annulla), amministratore: true))).WithName("creaInvito");

        gestione.MapDelete("/{invitoId}", async (string invitoId, HttpContext http, ServizioInviti servizio, CancellationToken annulla) =>
        {
            await servizio.Revoca(http.Chiamante(), invitoId, annulla);
            return Results.NoContent();
        }).WithName("revocaInvito");

        var risposta = percorsi.MapGroup("/inviti/{invitoId}").RichiediChiamante();

        risposta.MapPost("/accetta", async (string invitoId, HttpContext http, ServizioInviti servizio, CancellationToken annulla) =>
        {
            var utenteId = http.Chiamante().Utente.Id;
            var nucleo = await servizio.Accetta(http.Chiamante(), invitoId, annulla);
            return VistaFamiglia.Di(nucleo, nucleo.Membri.Any(m => m.Valore is { UtenteId: var id, Ruolo: Domain.Ruolo.Amministratore } && id == utenteId));
        }).WithName("accettaInvito");

        risposta.MapPost("/rifiuta", async (string invitoId, HttpContext http, ServizioInviti servizio, CancellationToken annulla) =>
        {
            await servizio.Rifiuta(http.Chiamante(), invitoId, annulla);
            return Results.NoContent();
        }).WithName("rifiutaInvito");
    }

    public static void MapAree(this IEndpointRouteBuilder percorsi)
    {
        var famiglia = percorsi.MapGroup("/famiglia").RichiediChiamante();

        famiglia.MapPost("/aree", async (NuovaArea corpo, HttpContext http, ServizioAree servizio, CancellationToken annulla) =>
            Creato(VistaArea.Di(await servizio.Crea(http.Chiamante(), http.ChiaveRichiesta(corpo), corpo.Nome, annulla)))).WithName("creaArea");

        famiglia.MapPatch("/aree/{areaId}", async (string areaId, ModificaArea corpo, HttpContext http, ServizioAree servizio, CancellationToken annulla) =>
            VistaArea.Di(await servizio.Modifica(http.Chiamante(), areaId, http.SeCorrisponde(), corpo.Nome, corpo.Archiviata, annulla))).WithName("modificaArea");

        famiglia.MapPut("/ordine-aree", async (OrdineAree corpo, HttpContext http, ServizioAree servizio, CancellationToken annulla) =>
            (await servizio.Ordina(http.Chiamante(), corpo.AreeIds, annulla)).Select(VistaArea.Di)).WithName("ordinaAree");
    }

    private static VistaSessione Apri(SessioneAperta aperta, TokenAccesso token)
    {
        var (accesso, scadeIl) = token.Crea(aperta.UtenteId, aperta.SessioneId);
        return new VistaSessione(accesso, scadeIl, aperta.RefreshToken, aperta.RefreshScadeIl);
    }

    private static IResult Creato<T>(T corpo) => Results.Json(corpo, statusCode: StatusCodes.Status201Created);

    private static async Task<byte[]> LeggiFoto(HttpContext http, CancellationToken annulla)
    {
        if (http.Request.ContentType is not "image/jpeg")
        {
            throw new DatiNonValidi("Content-Type", "Serve image/jpeg");
        }

        var dati = new MemoryStream();
        var blocco = new byte[81920];
        int letti;
        while ((letti = await http.Request.Body.ReadAsync(blocco, annulla)) > 0)
        {
            dati.Write(blocco, 0, letti);
            if (dati.Length > ServizioFamiglia.MassimoByteFoto)
            {
                throw new Domain.RegolaViolata("file_troppo_grande");
            }
        }

        return dati.ToArray();
    }
}
