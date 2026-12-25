using Foresta.Application;
using Foresta.Domain;

namespace Foresta.Api;

/// <summary>Il nome di ogni percorso è l'`operationId` del contratto.</summary>
internal static class PercorsiContenuti
{
    public static void MapContenuti(this IEndpointRouteBuilder percorsi)
    {
        percorsi.MapGet("/archivio/conteggi", (HttpContext http, ServizioContenuti servizio, CancellationToken annulla) =>
            servizio.Conta(http.Chiamante(), annulla)).RichiediChiamante().WithName("leggiConteggi");

        percorsi.MapDelete("/cestino", async (HttpContext http, ServizioCestino servizio, CancellationToken annulla) =>
        {
            await servizio.Svuota(http.Chiamante(), annulla);
            return Results.StatusCode(StatusCodes.Status202Accepted);
        }).RichiediChiamante().WithName("svuotaCestino");

        var contenuti = percorsi.MapGroup("/contenuti").RichiediChiamante();

        contenuti.MapGet("", async ([AsParameters] FiltriElenco filtri, HttpContext http, ServizioContenuti servizio, ServizioNotifiche notifiche, CancellationToken annulla) =>
        {
            var chi = http.Chiamante();
            var filtro = filtri.Convalida(chi);
            filtro = filtri.NotificaId is { } notificaId ? filtro with { Ids = await notifiche.Contenuti(chi, notificaId, annulla) } : filtro;
            var pagina = await servizio.Elenca(chi, filtro, filtri.Cursore, annulla);
            var riferimenti = await servizio.Riferimenti(chi, pagina.Voci, annulla);
            return new VistaPagina(pagina.Voci.Select(v => VistaSintesi.Di(v, riferimenti)), pagina.CursoreSuccessivo);
        }).WithName("elencaContenuti");

        contenuti.MapPost("", async (NuovoContenuto corpo, HttpContext http, ServizioContenuti servizio, ServizioAgenda agenda, CancellationToken annulla) =>
        {
            var creato = await servizio.Crea(http.Chiamante(), http.ChiaveRichiesta(corpo), corpo, annulla);
            return Results.Json(
                new VistaCreato(await Vista(servizio, agenda, http, creato.Contenuto, annulla), creato.Caricamento is { } c ? VistaCaricamento.Di(c) : null), statusCode: StatusCodes.Status201Created);
        }).WithName("creaContenuto");

        contenuti.MapGet("/{contenutoId}", async (string contenutoId, HttpContext http, ServizioContenuti servizio, ServizioAgenda agenda, CancellationToken annulla) =>
            await Vista(servizio, agenda, http, await servizio.Leggi(http.Chiamante(), contenutoId, annulla), annulla)).WithName("leggiContenuto");

        contenuti.MapPatch("/{contenutoId}", async (string contenutoId, ModificaContenuto corpo, HttpContext http, ServizioContenuti servizio, ServizioAgenda agenda, CancellationToken annulla) =>
            await Vista(servizio, agenda, http, await servizio.Modifica(http.Chiamante(), contenutoId, http.SeCorrisponde(), corpo, annulla), annulla)).WithName("modificaContenuto");

        contenuti.MapDelete("/{contenutoId}", async (string contenutoId, HttpContext http, bool? eliminaCollegati, ServizioCestino servizio, CancellationToken annulla) =>
        {
            await servizio.Elimina(http.Chiamante(), contenutoId, eliminaCollegati ?? false, annulla);
            return Results.NoContent();
        }).WithName("eliminaContenuto");

        contenuti.MapPost("/{contenutoId}/caricamento", async (string contenutoId, HttpContext http, ServizioContenuti servizio, CancellationToken annulla) =>
            VistaCaricamento.Di(await servizio.RinnovaCaricamento(http.Chiamante(), contenutoId, annulla))).WithName("rinnovaCaricamento");

        contenuti.MapPost("/{contenutoId}/completa", async (string contenutoId, HttpContext http, ServizioContenuti servizio, ServizioAgenda agenda, CancellationToken annulla) =>
            Accettato(await Vista(servizio, agenda, http, await servizio.Completa(http.Chiamante(), contenutoId, annulla), annulla))).WithName("completaCaricamento");

        contenuti.MapGet("/{contenutoId}/file", (string contenutoId, string? variante, HttpContext http, ServizioContenuti servizio, CancellationToken annulla) =>
            servizio.UrlFile(http.Chiamante(), contenutoId, variante switch
            {
                null or "originale" => false,
                "anteprima" => true,
                _ => throw new DatiNonValidi("variante", "originale o anteprima"),
            }, annulla)).WithName("leggiUrlFile");

        contenuti.MapPost("/{contenutoId}/riprova", async (string contenutoId, HttpContext http, ServizioContenuti servizio, ServizioAgenda agenda, CancellationToken annulla) =>
            Accettato(await Vista(servizio, agenda, http, await servizio.Riprova(http.Chiamante(), contenutoId, annulla), annulla))).WithName("riprovaElaborazione");

        contenuti.MapGet("/{contenutoId}/trascrizione", async (string contenutoId, HttpContext http, ServizioContenuti servizio, CancellationToken annulla) =>
            VistaTrascrizione.Di(await servizio.Trascrizione(http.Chiamante(), contenutoId, annulla))).WithName("leggiTrascrizione");

        contenuti.MapPost("/{contenutoId}/ripristina", async (string contenutoId, HttpContext http, ServizioCestino cestino, ServizioContenuti servizio, ServizioAgenda agenda, CancellationToken annulla) =>
            await Vista(servizio, agenda, http, await cestino.Ripristina(http.Chiamante(), contenutoId, annulla), annulla)).WithName("ripristinaContenuto");
    }

    private static async Task<VistaContenuto> Vista(
        ServizioContenuti servizio, ServizioAgenda agenda, HttpContext http, Documento<Contenuto> contenuto, CancellationToken annulla)
    {
        var chi = http.Chiamante();
        var collegati = await agenda.Collegati(chi, contenuto.Valore.Id, annulla);
        var riferimenti = await agenda.Riferimenti(chi, [.. collegati.Eventi.Select(e => e.Valore), .. collegati.Pagamenti.Select(p => p.Valore)], annulla);
        return VistaContenuto.Di(contenuto, await servizio.Riferimenti(chi, [contenuto], annulla), VistaCollegati.Di(collegati, riferimenti));
    }

    private static IResult Accettato(VistaContenuto contenuto) => Results.Json(contenuto, statusCode: StatusCodes.Status202Accepted);
}

/// <summary>Parametri di `elencaContenuti`, ancora come testo: un valore sconosciuto risponde `400`.</summary>
internal sealed record FiltriElenco(
    string? Testo,
    string? Categoria,
    string? TipoDocumento,
    string? MembroId,
    string? AreaId,
    string[]? Stato,
    string? Dal,
    string? Al,
    string? LottoId,
    string? AutoreId,
    string? AggiuntiDal,
    string? NotificaId,
    bool? Cestino,
    string? Cursore,
    int? Limite)
{
    /// <summary>Ogni parola è una condizione in più nella query.</summary>
    private const int MassimoParole = 10;

    public FiltroContenuti Convalida(Chiamante chi)
    {
        var convalida = new Convalida();
        var testo = Testo is null ? null : convalida.Testo("testo", Testo, 200, minimo: 2);
        var parole = (testo is null ? null : Frammentazione.Cercabile(testo))?.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries).Distinct(StringComparer.OrdinalIgnoreCase).ToArray() ?? [];
        convalida.Richiedi("testo", parole.Length <= MassimoParole, $"Al massimo {MassimoParole} parole");
        convalida.Etichette(MembroId, AreaId);
        convalida.Richiedi("lottoId", LottoId is null || Identificativo.Valido(LottoId), "ULID non valido");
        convalida.Richiedi("autoreId", AutoreId is null || Identificativo.Valido(AutoreId), "ULID non valido");
        convalida.Richiedi("notificaId", NotificaId is null || Identificativo.Valido(NotificaId), "ULID non valido");
        convalida.Richiedi("limite", Limite is null or (>= 1 and <= 100), "Da 1 a 100");
        var filtro = new FiltroContenuti
        {
            Lettore = chi.Membro?.Id ?? throw new RegolaViolata("non_trovato"),
            Parole = parole,
            Categoria = convalida.Valore<Categoria>("categoria", Categoria),
            TipoDocumento = convalida.Valore<TipoDocumento>("tipoDocumento", TipoDocumento),
            MembroId = MembroId,
            AreaId = AreaId,
            Stati = [.. (Stato ?? []).Select(s => convalida.Valore<StatoContenuto>("stato", s)).OfType<StatoContenuto>().Distinct()],
            Dal = convalida.Data("dal", Dal),
            Al = convalida.Data("al", Al),
            LottoId = LottoId,
            AutoreId = AutoreId,
            AggiuntiDal = convalida.Data("aggiuntiDal", AggiuntiDal),
            Cestino = Cestino ?? false,
            Massimo = Limite ?? 30,
        };
        convalida.Concludi();
        return filtro;
    }
}
