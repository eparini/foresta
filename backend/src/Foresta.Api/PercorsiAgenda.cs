using Foresta.Application;
using Foresta.Domain;

namespace Foresta.Api;

/// <summary>Il nome di ogni percorso è l'`operationId` del contratto.</summary>
internal static class PercorsiAgenda
{
    public static void MapEventi(this IEndpointRouteBuilder percorsi)
    {
        percorsi.MapGet("/calendario", async ([AsParameters] FiltriCalendario filtri, HttpContext http, ServizioAgenda servizio, CancellationToken annulla) =>
            new VistaCalendario(await servizio.Calendario(http.Chiamante(), filtri.Convalida(), annulla))).RichiediChiamante().WithName("leggiCalendario");

        var eventi = percorsi.MapGroup("/eventi").RichiediChiamante();

        eventi.MapPost("", async (NuovoEvento corpo, HttpContext http, ServizioEventi servizio, ServizioAgenda agenda, CancellationToken annulla) =>
            Results.Json(await Vista(agenda, http, await servizio.Crea(http.Chiamante(), http.ChiaveRichiesta(corpo), corpo, annulla), annulla), statusCode: StatusCodes.Status201Created))
            .WithName("creaEvento");

        eventi.MapGet("/{eventoId}", async (string eventoId, HttpContext http, ServizioEventi servizio, ServizioAgenda agenda, CancellationToken annulla) =>
            await Vista(agenda, http, await servizio.Leggi(http.Chiamante(), eventoId, annulla), annulla)).WithName("leggiEvento");

        eventi.MapPatch("/{eventoId}", async (string eventoId, ModificaEvento corpo, HttpContext http, ServizioEventi servizio, ServizioAgenda agenda, CancellationToken annulla) =>
            await Vista(agenda, http, await servizio.Modifica(http.Chiamante(), eventoId, http.SeCorrisponde(), corpo, annulla), annulla)).WithName("modificaEvento");

        eventi.MapDelete("/{eventoId}", async (string eventoId, HttpContext http, ServizioEventi servizio, CancellationToken annulla) =>
        {
            await servizio.Elimina(http.Chiamante(), eventoId, annulla);
            return Results.NoContent();
        }).WithName("eliminaEvento");

        eventi.MapPost("/{eventoId}/ripristina", async (string eventoId, HttpContext http, ServizioEventi servizio, ServizioAgenda agenda, CancellationToken annulla) =>
            await Vista(agenda, http, await servizio.Ripristina(http.Chiamante(), eventoId, annulla), annulla)).WithName("ripristinaEvento");

        eventi.MapPost("/{eventoId}/conferma", async (string eventoId, HttpContext http, ServizioEventi servizio, ServizioAgenda agenda, CancellationToken annulla) =>
            await Vista(agenda, http, await servizio.Decidi(http.Chiamante(), eventoId, true, http.SeCorrispondeOppureNulla(), annulla), annulla)).WithName("confermaEvento");

        eventi.MapPost("/{eventoId}/scarta", async (string eventoId, HttpContext http, ServizioEventi servizio, ServizioAgenda agenda, CancellationToken annulla) =>
            await Vista(agenda, http, await servizio.Decidi(http.Chiamante(), eventoId, false, http.SeCorrispondeOppureNulla(), annulla), annulla)).WithName("scartaEvento");

        eventi.MapPost("/{eventoId}/riproponi", async (string eventoId, HttpContext http, ServizioEventi servizio, ServizioAgenda agenda, CancellationToken annulla) =>
            await Vista(agenda, http, await servizio.Riproponi(http.Chiamante(), eventoId, http.SeCorrisponde(), annulla), annulla)).WithName("riproponiEvento");
    }

    public static void MapPagamenti(this IEndpointRouteBuilder percorsi)
    {
        var pagamenti = percorsi.MapGroup("/pagamenti").RichiediChiamante();

        pagamenti.MapGet("", async ([AsParameters] FiltriPagamenti filtri, HttpContext http, ServizioPagamenti servizio, ServizioAgenda agenda, CancellationToken annulla) =>
        {
            var chi = http.Chiamante();
            var pagina = await servizio.Elenca(chi, filtri.Convalida(), filtri.Cursore, filtri.Limite ?? 30, annulla);
            return VistaPaginaPagamenti.Di(pagina, await agenda.Riferimenti(chi, [.. pagina.Voci.Select(v => v.Valore)], annulla));
        }).WithName("elencaPagamenti");

        pagamenti.MapPost("", async (NuovoPagamento corpo, HttpContext http, ServizioPagamenti servizio, ServizioAgenda agenda, CancellationToken annulla) =>
            Results.Json(await Vista(agenda, http, await servizio.Crea(http.Chiamante(), http.ChiaveRichiesta(corpo), corpo, annulla), annulla), statusCode: StatusCodes.Status201Created))
            .WithName("creaPagamento");

        pagamenti.MapGet("/riepilogo", ([AsParameters] FiltriRiepilogo filtri, HttpContext http, ServizioPagamenti servizio, CancellationToken annulla) =>
        {
            var fornitore = filtri.Convalida();
            return servizio.Riepiloga(http.Chiamante(), filtri.Anno!.Value, filtri.Mese, filtri.MembroId, filtri.AreaId, fornitore, annulla);
        }).WithName("riepilogaPagamenti");

        pagamenti.MapGet("/{pagamentoId}", async (string pagamentoId, HttpContext http, ServizioPagamenti servizio, ServizioAgenda agenda, CancellationToken annulla) =>
            await Vista(agenda, http, await servizio.Leggi(http.Chiamante(), pagamentoId, annulla), annulla)).WithName("leggiPagamento");

        pagamenti.MapPatch("/{pagamentoId}", async (string pagamentoId, ModificaPagamento corpo, HttpContext http, ServizioPagamenti servizio, ServizioAgenda agenda, CancellationToken annulla) =>
            await Vista(agenda, http, await servizio.Modifica(http.Chiamante(), pagamentoId, http.SeCorrisponde(), corpo, annulla), annulla)).WithName("modificaPagamento");

        pagamenti.MapDelete("/{pagamentoId}", async (string pagamentoId, HttpContext http, ServizioPagamenti servizio, CancellationToken annulla) =>
        {
            await servizio.Elimina(http.Chiamante(), pagamentoId, annulla);
            return Results.NoContent();
        }).WithName("eliminaPagamento");

        pagamenti.MapPost("/{pagamentoId}/ripristina", async (string pagamentoId, HttpContext http, ServizioPagamenti servizio, ServizioAgenda agenda, CancellationToken annulla) =>
            await Vista(agenda, http, await servizio.Ripristina(http.Chiamante(), pagamentoId, annulla), annulla)).WithName("ripristinaPagamento");

        pagamenti.MapPost("/{pagamentoId}/conferma", async (string pagamentoId, ConfermaPagamento corpo, HttpContext http, ServizioPagamenti servizio, ServizioAgenda agenda, CancellationToken annulla) =>
            await Vista(agenda, http, await servizio.Conferma(http.Chiamante(), pagamentoId, http.SeCorrispondeOppureNulla(), corpo, annulla), annulla)).WithName("confermaPagamento");

        pagamenti.MapPost("/{pagamentoId}/scarta", async (string pagamentoId, HttpContext http, ServizioPagamenti servizio, ServizioAgenda agenda, CancellationToken annulla) =>
            await Vista(agenda, http, await servizio.Scarta(http.Chiamante(), pagamentoId, http.SeCorrispondeOppureNulla(), annulla), annulla)).WithName("scartaPagamento");

        pagamenti.MapPost("/{pagamentoId}/riproponi", async (string pagamentoId, HttpContext http, ServizioPagamenti servizio, ServizioAgenda agenda, CancellationToken annulla) =>
            await Vista(agenda, http, await servizio.Riproponi(http.Chiamante(), pagamentoId, http.SeCorrisponde(), annulla), annulla)).WithName("riproponiPagamento");

        pagamenti.MapPut("/{pagamentoId}/pagato", async (string pagamentoId, DatiPagato corpo, HttpContext http, ServizioPagamenti servizio, ServizioAgenda agenda, CancellationToken annulla) =>
            await Vista(agenda, http, await servizio.SegnaPagato(http.Chiamante(), pagamentoId, http.SeCorrisponde(), corpo, annulla), annulla)).WithName("segnaPagato");

        pagamenti.MapDelete("/{pagamentoId}/pagato", async (string pagamentoId, HttpContext http, ServizioPagamenti servizio, ServizioAgenda agenda, CancellationToken annulla) =>
            await Vista(agenda, http, await servizio.SegnaDaPagare(http.Chiamante(), pagamentoId, http.SeCorrisponde(), annulla), annulla)).WithName("segnaDaPagare");

        pagamenti.MapPut("/{pagamentoId}/ricevuta", async (string pagamentoId, CollegaRicevuta corpo, HttpContext http, ServizioPagamenti servizio, ServizioAgenda agenda, CancellationToken annulla) =>
            await Vista(agenda, http, await servizio.CambiaRicevuta(http.Chiamante(), pagamentoId, http.SeCorrisponde(), corpo.ContenutoId, annulla), annulla)).WithName("collegaRicevuta");

        pagamenti.MapDelete("/{pagamentoId}/ricevuta", async (string pagamentoId, HttpContext http, ServizioPagamenti servizio, ServizioAgenda agenda, CancellationToken annulla) =>
            await Vista(agenda, http, await servizio.CambiaRicevuta(http.Chiamante(), pagamentoId, http.SeCorrisponde(), null, annulla), annulla)).WithName("scollegaRicevuta");
    }

    private static async Task<VistaEventoAgenda> Vista(ServizioAgenda agenda, HttpContext http, Documento<Evento> evento, CancellationToken annulla) =>
        VistaEventoAgenda.Di(evento, await agenda.Riferimenti(http.Chiamante(), [evento.Valore], annulla));

    private static async Task<VistaPagamento> Vista(ServizioAgenda agenda, HttpContext http, Documento<Pagamento> pagamento, CancellationToken annulla) =>
        VistaPagamento.Di(pagamento, await agenda.Riferimenti(http.Chiamante(), [pagamento.Valore], annulla));
}

/// <summary>Parametri di `leggiCalendario`, ancora come testo: un valore sconosciuto risponde `400`.</summary>
internal sealed record FiltriCalendario(string? Dal, string? Al, string? Tipo, string? MembroId, string? AreaId)
{
    public FiltroCalendario Convalida()
    {
        var convalida = new Convalida();
        var (dal, al) = (convalida.Data("dal", Dal), convalida.Data("al", Al));
        convalida.Richiedi("dal", Dal is not null && dal is not null, "Serve una data AAAA-MM-GG");
        convalida.Richiedi("al", Al is not null && al is not null, "Serve una data AAAA-MM-GG");
        if (dal is { } primo && al is { } ultimo)
        {
            convalida.Richiedi(
                "al", ultimo >= primo && ultimo.DayNumber - primo.DayNumber < FiltroCalendario.MassimoGiorni, $"Da 1 a {FiltroCalendario.MassimoGiorni} giorni");
        }

        convalida.Etichette(MembroId, AreaId);
        var tipo = convalida.Valore<TipoVoce>("tipo", Tipo);
        convalida.Concludi();
        return new FiltroCalendario(dal!.Value, al!.Value, tipo, MembroId, AreaId);
    }
}

internal sealed record FiltriPagamenti(string? Stato, string? Dal, string? Al, string? MembroId, string? AreaId, string? Fornitore, string? Cursore, int? Limite)
{
    public FiltroPagamenti Convalida()
    {
        var convalida = new Convalida();
        var stato = convalida.Valore<StatoPagamento>("stato", Stato);
        convalida.Richiedi("stato", stato is not null, "Serve uno stato");
        convalida.Richiedi("limite", Limite is null or (>= 1 and <= 100), "Da 1 a 100");
        convalida.Etichette(MembroId, AreaId);
        var filtro = new FiltroPagamenti
        {
            Stato = stato ?? default,
            Dal = convalida.Data("dal", Dal),
            Al = convalida.Data("al", Al),
            MembroId = MembroId,
            AreaId = AreaId,
            Fornitore = convalida.Fornitore(Fornitore),
        };
        convalida.Concludi();
        return filtro;
    }
}

internal sealed record FiltriRiepilogo(int? Anno, int? Mese, string? MembroId, string? AreaId, string? Fornitore)
{
    /// <returns>Il fornitore, com'è confrontato nel database.</returns>
    public string? Convalida()
    {
        var convalida = new Convalida();
        convalida.Richiedi("anno", Anno is >= 2000 and <= DateAmmesse.UltimoAnno, $"Dal 2000 al {DateAmmesse.UltimoAnno}");
        convalida.Richiedi("mese", Mese is null or (>= 1 and <= 12), "Da 1 a 12");
        convalida.Etichette(MembroId, AreaId);
        var fornitore = convalida.Fornitore(Fornitore);
        convalida.Concludi();
        return fornitore;
    }
}
