using System.Net;
using System.Text.Json.Nodes;
using Foresta.Application;
using Foresta.Domain;
using Microsoft.Extensions.DependencyInjection;

namespace Foresta.Api.Tests;

/// <summary>Eventi, calendario e decisioni sulle proposte (F-CAL, F-HOM-05, F-ELI).</summary>
public class AgendaTest(Ambiente ambiente)
{
    internal const string Eventi = "/v1/eventi";
    internal const string Pagamenti = "/v1/pagamenti";

    private static CancellationToken Annulla => TestContext.Current.CancellationToken;

    private static string Id(JsonNode? nodo) => (string)nodo!["id"]!;

    private static string Etag(JsonNode? nodo) => (string)nodo!["etag"]!;

    private static async Task<string[]> Calendario(Persona chi, string filtri) =>
        [.. (await chi.Ok(HttpMethod.Get, $"/v1/calendario?{filtri}"))["voci"]!.AsArray().Select(v => $"{v!["giorno"]} {v["ora"] ?? "-"} {v["titolo"]}")];

    internal static PropostaEvento Festa(string titolo = "Festa della scuola", string giorno = "2027-01-20") =>
        new(new NuovoEvento(titolo, DateOnly.ParseExact(giorno, "yyyy-MM-dd"), Ora: new TimeOnly(16, 30)), "festa alle 16.30", false);

    internal static PropostaPagamento Bolletta(long importo = 8430, string fornitore = "Fornitore Energia", string scadenza = "2027-01-15", bool pagato = false, string? data = null) =>
        new(new NuovoPagamento(importo, "area-bollette", fornitore, "Luce", DateOnly.ParseExact(scadenza, "yyyy-MM-dd")), "totale 84,30", true, GiaPagato: pagato,
            DataDocumento: data is null ? null : DateOnly.ParseExact(data, "yyyy-MM-dd"));

    /// <summary>Un contenuto pronto con le sue proposte, come le crea il worker.</summary>
    internal static async Task<string> Proponi(Scena scena, PropostaEvento[] eventi, PropostaPagamento[] pagamenti, string? contenutoId = null)
    {
        contenutoId ??= await scena.Pronto("Avviso", ["testo"]);

        // Altrimenti per il job sarebbe un contenuto di prima delle proposte, da cui ricavarle.
        await scena.Ambiente.Deposito.Scrivi(scena.FamigliaId, [new Scrittura.Crea(new EstrazioneContenuto { Id = EstrazioneContenuto.IdDi(contenutoId), FamigliaId = scena.FamigliaId, ContenutoId = contenutoId })], Annulla);
        await scena.Ambiente.Services.GetRequiredService<ServizioProposte>().Allinea(scena.FamigliaId, contenutoId, eventi, pagamenti, Annulla);
        return contenutoId;
    }

    [Fact]
    public async Task Un_evento_si_crea_legge_modifica_elimina_e_ripristina()
    {
        var (anna, famiglia) = await ambiente.EntraConFamiglia();
        var membro = Id(famiglia["membri"]![0]);
        var chiave = Persona.NuovaChiave();
        var corpo = new
        {
            titolo = "  Visita  ",
            giorno = "2027-01-31",
            ora = "09:05",
            oraFine = "10:00",
            tipo = "scadenza",
            ripetizione = new { ogni = "mese", finoAl = "2027-12-31" },
            personeIds = new[] { membro },
            areeIds = new[] { "area-salute" },
        };
        var creato = await anna.Ok(HttpMethod.Post, Eventi, corpo, chiave);
        Assert.Equal(Id(creato), Id(await anna.Ok(HttpMethod.Post, Eventi, corpo, chiave)));
        Assert.Equal(
            ("confermato", "scadenza", "Visita", "2027-01-31", "09:05", "10:00", "Europe/Rome"),
            ((string)creato["stato"]!, (string)creato["tipo"]!, (string)creato["titolo"]!, (string)creato["giorno"]!, (string)creato["ora"]!, (string)creato["oraFine"]!, (string)creato["fusoOrario"]!));
        Assert.Equal(("mese", "2027-12-31"), ((string)creato["ripetizione"]!["ogni"]!, (string)creato["ripetizione"]!["finoAl"]!));
        Assert.Equal(membro, (string)creato["creatoDa"]!["membroId"]!);
        Assert.True(creato.ContainsKey("provenienza") && creato["provenienza"] is null && creato["decisione"] is null && creato["giornoFine"] is null);
        Assert.Equal(
            ["2027-02-28 09:05 Visita", "2027-03-31 09:05 Visita"], await Calendario(anna, "dal=2027-02-01&al=2027-03-31"));

        var percorso = $"{Eventi}/{Id(creato)}";
        await anna.Rifiutata(HttpStatusCode.PreconditionRequired, "versione_mancante", HttpMethod.Patch, percorso, new { titolo = "X" });
        var modificato = await anna.Ok(HttpMethod.Patch, percorso, new { titolo = "Controllo", campiDaAzzerare = new[] { "ora", "oraFine", "ripetizione" } }, etag: Etag(creato));
        Assert.True(modificato["ora"] is null && modificato["ripetizione"] is null);
        await anna.Rifiutata(HttpStatusCode.PreconditionFailed, "versione_superata", HttpMethod.Patch, percorso, new { titolo = "X" }, etag: Etag(creato));
        Assert.Empty(await Calendario(anna, "dal=2027-02-01&al=2027-03-31"));

        await anna.Ok(HttpMethod.Delete, percorso);
        await anna.Ok(HttpMethod.Delete, percorso);
        Assert.Empty(await Calendario(anna, "dal=2027-01-01&al=2027-01-31"));
        var eliminato = await anna.Ok(HttpMethod.Get, percorso);
        Assert.NotNull(eliminato["eliminatoIl"]);
        await anna.Rifiutata(HttpStatusCode.Conflict, "stato_non_compatibile", HttpMethod.Patch, percorso, new { titolo = "X" }, etag: Etag(eliminato));
        Assert.Null((await anna.Ok(HttpMethod.Post, $"{percorso}/ripristina"))["eliminatoIl"]);
        await anna.Ok(HttpMethod.Post, $"{percorso}/ripristina");
        Assert.Equal(["2027-01-31 - Controllo"], await Calendario(anna, "dal=2027-01-01&al=2027-01-31"));

        // Scritto a mano: non c'è nulla da decidere.
        var attuale = await anna.Ok(HttpMethod.Get, percorso);
        foreach (var azione in new[] { "conferma", "scarta", "riproponi" })
        {
            await anna.Rifiutata(HttpStatusCode.Conflict, "stato_non_compatibile", HttpMethod.Post, $"{percorso}/{azione}", etag: Etag(attuale));
        }
    }

    [Theory]
    [InlineData("""{"titolo":" ","giorno":"2027-01-01"}""")]
    [InlineData("""{"titolo":"x"}""")]
    [InlineData("""{"titolo":"x","giorno":"2027-02-30"}""")]
    [InlineData("""{"titolo":"x","giorno":"1899-12-31"}""")]
    [InlineData("""{"titolo":"x","giorno":"2201-01-01"}""")]
    [InlineData("""{"titolo":"x","giorno":"2027-01-02","giornoFine":"2027-01-01"}""")]
    [InlineData("""{"titolo":"x","giorno":"2027-01-02","oraFine":"10:00"}""")]
    [InlineData("""{"titolo":"x","giorno":"2027-01-02","ora":"10:00","oraFine":"09:59"}""")]
    [InlineData("""{"titolo":"x","giorno":"2027-01-02","ora":"24:00"}""")]
    [InlineData("""{"titolo":"x","giorno":"2027-01-02","ora":"9:00"}""")]
    [InlineData("""{"titolo":"x","giorno":"2027-01-02","ripetizione":{"ogni":"giorno"}}""")]
    [InlineData("""{"titolo":"x","giorno":"2027-01-02","ripetizione":{}}""")]
    [InlineData("""{"titolo":"x","giorno":"2027-01-02","ripetizione":{"ogni":"mese","finoAl":"2027-01-01"}}""")]
    [InlineData("""{"titolo":"x","giorno":"2027-01-02","giornoFine":"2027-01-09","ripetizione":{"ogni":"settimana"}}""")]
    [InlineData("""{"titolo":"x","giorno":"2027-01-02","tipo":"pagamento"}""")]
    [InlineData("""{"titolo":"x","giorno":"2027-01-02","personeIds":["01JFRG00000000000000000000"]}""")]
    [InlineData("""{"titolo":"x","giorno":"2027-01-02","areeIds":["area-inesistente"]}""")]
    [InlineData("""{"titolo":"x","giorno":"2027-01-02","areeIds":["area-casa","area-casa"]}""")]
    public async Task Un_evento_impossibile_si_rifiuta(string corpo)
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        await anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Post, Eventi, JsonNode.Parse(corpo), Persona.NuovaChiave());
    }

    [Fact] // F-CAL-01, F-CAL-09
    public async Task Il_calendario_unisce_eventi_e_scadenze_in_ordine()
    {
        var scena = await Scena.NuovoNucleo(ambiente);
        var (anna, membro) = (scena.Anna, scena.Chi.Membro!.Id);
        await anna.Crea(Eventi, new { titolo = "Tardi", giorno = "2027-01-10", ora = "18:00" });
        await anna.Crea(Eventi, new { titolo = "Presto", giorno = "2027-01-10", ora = "08:00", personeIds = new[] { membro } });
        await anna.Crea(Eventi, new { titolo = "Gita", giorno = "2027-01-08", giornoFine = "2027-01-11", areeIds = new[] { "area-scuola" } });
        var bolletta = await anna.Crea(Pagamenti, new { fornitore = "Acqua", importoCentesimi = 4200, areaId = "area-casa", scadenza = "2027-01-10", personeIds = new[] { membro } });
        await anna.Crea(Pagamenti, new { fornitore = "Senza data", importoCentesimi = 1, areaId = "area-casa" });

        Assert.Equal(["2027-01-08 - Gita", "2027-01-10 - Acqua", "2027-01-10 08:00 Presto", "2027-01-10 18:00 Tardi"], await Calendario(anna, "dal=2027-01-10&al=2027-01-10"));
        Assert.Equal(["2027-01-10 - Acqua"], await Calendario(anna, "dal=2027-01-10&al=2027-01-10&tipo=pagamento"));
        Assert.Equal(["2027-01-10 08:00 Presto"], await Calendario(anna, $"dal=2027-01-10&al=2027-01-10&tipo=evento&membroId={membro}"));
        Assert.Equal(["2027-01-10 - Acqua", "2027-01-10 08:00 Presto"], await Calendario(anna, $"dal=2027-01-10&al=2027-01-10&membroId={membro}"));
        Assert.Equal(["2027-01-08 - Gita"], await Calendario(anna, "dal=2027-01-10&al=2027-01-10&areaId=area-scuola"));
        Assert.Equal(["2027-01-10 - Acqua"], await Calendario(anna, "dal=2027-01-10&al=2027-01-10&areaId=area-casa"));

        // La valuta c'è solo con l'importo, ma il campo sempre.
        var estera = await Proponi(scena, [], [Bolletta(500, scadenza: "2027-01-10") with { Valuta = "CHF" }]);
        await anna.Ok(HttpMethod.Post, $"{Pagamenti}/{ServizioProposte.IdDi<Pagamento>(estera, 0)}/conferma", new { esito = "da_pagare" },
            etag: Etag(await anna.Ok(HttpMethod.Get, $"{Pagamenti}/{ServizioProposte.IdDi<Pagamento>(estera, 0)}")));
        var voci = (await anna.Ok(HttpMethod.Get, "/v1/calendario?dal=2027-01-10&al=2027-01-10"))["voci"]!.AsArray();
        Assert.All(voci, v => Assert.True(v!.AsObject().ContainsKey("valuta") && v["importoCentesimi"] is null == v["valuta"] is null));
        Assert.Equal(["4200 EUR", "500 CHF"], voci.Where(v => v!["valuta"] is not null).Select(v => $"{v!["importoCentesimi"]} {v["valuta"]}").Order());
        await anna.Ok(HttpMethod.Delete, $"{Pagamenti}/{ServizioProposte.IdDi<Pagamento>(estera, 0)}");

        // La voce segue il pagamento: spostato, pagato, eliminato.
        var spostato = await anna.Ok(HttpMethod.Patch, $"{Pagamenti}/{Id(bolletta)}", new { scadenza = "2027-01-12", causale = "Acqua di casa" }, etag: Etag(bolletta));
        await anna.Ok(HttpMethod.Put, $"{Pagamenti}/{Id(bolletta)}/pagato", new { }, etag: Etag(spostato));
        var voce = (await anna.Ok(HttpMethod.Get, "/v1/calendario?dal=2027-01-12&al=2027-01-12"))["voci"]!.AsArray().Single()!;
        Assert.Equal(("pagamento", "Acqua di casa", "pagato", 4200), ((string)voce["tipo"]!, (string)voce["titolo"]!, (string)voce["statoPagamento"]!, (int)voce["importoCentesimi"]!));
        await anna.Ok(HttpMethod.Delete, $"{Pagamenti}/{Id(bolletta)}");
        Assert.Empty(await Calendario(anna, "dal=2027-01-12&al=2027-01-12"));
    }

    [Fact] // F-CAL-01, F-CAL-04
    public async Task L_ultima_ricorrenza_puo_finire_dopo_la_fine_della_serie()
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        await anna.Crea(Eventi, new { titolo = "Corso", giorno = "2027-01-04", giornoFine = "2027-01-08", ripetizione = new { ogni = "settimana", finoAl = "2027-01-13" } });
        await anna.Crea(Eventi, new { titolo = "Una volta", giorno = "2027-01-04", ripetizione = new { ogni = "anno", finoAl = "2027-01-04" } });
        Assert.Equal(["2027-01-11 - Corso"], await Calendario(anna, "dal=2027-01-14&al=2027-03-01"));
        var voce = (await anna.Ok(HttpMethod.Get, "/v1/calendario?dal=2027-01-14&al=2027-01-14"))["voci"]!.AsArray().Single()!;
        Assert.Equal(("2027-01-15", true), ((string)voce["giornoFine"]!, (bool)voce["siRipete"]!));
        Assert.Empty(await Calendario(anna, "dal=2027-01-16&al=2027-03-01"));
    }

    [Theory]
    [InlineData("dal=2027-01-01&al=2028-02-04", true)] // 400 giorni, estremi compresi
    [InlineData("dal=2027-01-01&al=2028-02-05", false)]
    [InlineData("dal=2027-01-02&al=2027-01-01", false)]
    [InlineData("dal=2027-01-01", false)]
    [InlineData("dal=2027-01-01&al=domani", false)]
    [InlineData("dal=1800-01-01&al=1800-01-02", false)]
    [InlineData("dal=2027-01-01&al=2027-01-02&tipo=scadenza", false)]
    [InlineData("dal=2027-01-01&al=2027-01-02&membroId=x", false)]
    [InlineData("dal=1900-01-01&al=1900-02-01", true)]
    [InlineData("dal=2200-12-01&al=2200-12-31", true)]
    public async Task Intervallo_del_calendario(string filtri, bool valido)
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        if (valido)
        {
            await anna.Ok(HttpMethod.Get, $"/v1/calendario?{filtri}");
        }
        else
        {
            await anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Get, $"/v1/calendario?{filtri}");
        }
    }

    [Fact] // Un altro nucleo: 404 ovunque, e nulla negli elenchi.
    public async Task Eventi_e_pagamenti_di_un_altro_nucleo_non_esistono()
    {
        var scena = await Scena.NuovoNucleo(ambiente);
        var contenutoId = await Proponi(scena, [Festa()], [Bolletta()]);
        var evento = await scena.Anna.Crea(Eventi, new { titolo = "Mio", giorno = "2027-01-10" });
        var pagamento = await scena.Anna.Crea(Pagamenti, new { fornitore = "Mio", importoCentesimi = 5, areaId = "area-casa", scadenza = "2027-01-10", pagato = new { } });
        var (estranea, famiglia) = await ambiente.EntraConFamiglia();

        foreach (var id in new[] { Id(evento), ServizioProposte.IdDi<Evento>(contenutoId, 0) })
        {
            foreach (var (metodo, coda, corpo) in new (HttpMethod, string, object?)[]
            {
                (HttpMethod.Get, "", null), (HttpMethod.Patch, "", new { titolo = "X" }), (HttpMethod.Delete, "", null), (HttpMethod.Post, "/ripristina", null),
                (HttpMethod.Post, "/conferma", null), (HttpMethod.Post, "/scarta", null), (HttpMethod.Post, "/riproponi", null),
            })
            {
                await estranea.Rifiutata(HttpStatusCode.NotFound, "non_trovato", metodo, $"{Eventi}/{id}{coda}", corpo, etag: "x");
            }
        }

        foreach (var id in new[] { Id(pagamento), ServizioProposte.IdDi<Pagamento>(contenutoId, 0) })
        {
            foreach (var (metodo, coda, corpo) in new (HttpMethod, string, object?)[]
            {
                (HttpMethod.Get, "", null), (HttpMethod.Patch, "", new { causale = "X" }), (HttpMethod.Delete, "", null), (HttpMethod.Post, "/ripristina", null),
                (HttpMethod.Post, "/conferma", new { esito = "da_pagare" }), (HttpMethod.Post, "/scarta", null), (HttpMethod.Post, "/riproponi", null),
                (HttpMethod.Put, "/pagato", new { }), (HttpMethod.Delete, "/pagato", null),
                (HttpMethod.Put, "/ricevuta", new { contenutoId }), (HttpMethod.Delete, "/ricevuta", null),
            })
            {
                await estranea.Rifiutata(HttpStatusCode.NotFound, "non_trovato", metodo, $"{Pagamenti}/{id}{coda}", corpo, etag: "x");
            }
        }

        // Nemmeno come riferimento: contenuto, persone.
        var suo = await estranea.Crea(Pagamenti, new { fornitore = "Suo", importoCentesimi = 5, areaId = "area-casa" });
        await estranea.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Put, $"{Pagamenti}/{Id(suo)}/ricevuta", new { contenutoId }, etag: Etag(suo));
        await estranea.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Put, $"{Pagamenti}/{Id(suo)}/pagato", new { pagatoDa = scena.Chi.Membro!.Id }, etag: Etag(suo));
        await estranea.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Post, Eventi, new { titolo = "x", giorno = "2027-01-01", personeIds = new[] { scena.Chi.Membro!.Id } }, Persona.NuovaChiave());
        await estranea.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Post, Pagamenti, new { causale = "x", importoCentesimi = 1, areaId = "area-casa", pagato = new { pagatoDa = scena.Chi.Membro!.Id } }, Persona.NuovaChiave());

        Assert.Empty(await Calendario(estranea, "dal=2027-01-01&al=2027-12-31"));
        foreach (var stato in new[] { "proposto", "pagato", "scartato" })
        {
            Assert.Empty((await estranea.Ok(HttpMethod.Get, $"{Pagamenti}?stato={stato}"))["voci"]!.AsArray());
        }

        var riepilogo = await estranea.Ok(HttpMethod.Get, $"{Pagamenti}/riepilogo?anno={Roma.Giorno(ambiente.Orologio.GetUtcNow()).Year}");
        Assert.Equal(0, (int)riepilogo["periodo"]!["totaleCentesimi"]!);
        Assert.Equal((string)evento["titolo"]!, (string)(await scena.Anna.Ok(HttpMethod.Get, $"{Eventi}/{Id(evento)}"))["titolo"]!);
        Assert.NotEqual((string)famiglia["id"]!, scena.FamigliaId);
    }

    [Fact] // F-HOM-05
    public async Task La_decisione_di_uno_vale_per_tutti()
    {
        var scena = await Scena.NuovoNucleo(ambiente);
        var (bruno, brunoId) = await ambiente.Aggiungi(scena.Anna);
        var percorso = $"{Eventi}/{ServizioProposte.IdDi<Evento>(await Proponi(scena, [Festa()], []), 0)}";
        var proposta = await scena.Anna.Ok(HttpMethod.Get, percorso);
        Assert.Equal(("proposto", "Avviso", "festa alle 16.30", false),
            ((string)proposta["stato"]!, (string)proposta["provenienza"]!["fonte"]!["titolo"]!, (string)proposta["provenienza"]!["citazione"]!, (bool)proposta["provenienza"]!["dataCerta"]!));
        Assert.Null(proposta["creatoDa"]);
        Assert.Empty(await Calendario(bruno, "dal=2027-01-01&al=2027-01-31"));

        // Modificarla non la conferma.
        var modificata = await bruno.Ok(HttpMethod.Patch, percorso, new { titolo = "Festa" }, etag: Etag(proposta));
        Assert.Equal("proposto", (string)modificata["stato"]!);

        await scena.Anna.Rifiutata(HttpStatusCode.PreconditionRequired, "versione_mancante", HttpMethod.Post, $"{percorso}/conferma");
        await scena.Anna.Rifiutata(HttpStatusCode.PreconditionFailed, "versione_superata", HttpMethod.Post, $"{percorso}/conferma", etag: Etag(proposta));
        var confermata = await bruno.Ok(HttpMethod.Post, $"{percorso}/conferma", etag: Etag(modificata));
        Assert.Equal((brunoId, "Bruno"), ((string)confermata["decisione"]!["membro"]!["membroId"]!, (string)confermata["decisione"]!["membro"]!["nome"]!));

        // Prima di If-Match, che può essere vecchio o mancare.
        Assert.Equal(Etag(confermata), Etag(await scena.Anna.Ok(HttpMethod.Post, $"{percorso}/conferma", etag: Etag(proposta))));
        await scena.Anna.Ok(HttpMethod.Post, $"{percorso}/conferma");
        await scena.Anna.Rifiutata(HttpStatusCode.Conflict, "gia_deciso", HttpMethod.Post, $"{percorso}/scarta");
        Assert.Equal(["2027-01-20 16:30 Festa"], await Calendario(scena.Anna, "dal=2027-01-01&al=2027-01-31"));

        await scena.Anna.Rifiutata(HttpStatusCode.PreconditionFailed, "versione_superata", HttpMethod.Post, $"{percorso}/riproponi", etag: Etag(proposta));
        var riproposta = await scena.Anna.Ok(HttpMethod.Post, $"{percorso}/riproponi", etag: Etag(confermata));
        Assert.Equal("proposto", (string)riproposta["stato"]!);
        Assert.Null(riproposta["decisione"]);
        var scartata = await scena.Anna.Ok(HttpMethod.Post, $"{percorso}/scarta", etag: Etag(riproposta));
        await scena.Anna.Rifiutata(HttpStatusCode.Conflict, "gia_deciso", HttpMethod.Post, $"{percorso}/conferma", etag: Etag(scartata));
        await scena.Anna.Rifiutata(HttpStatusCode.Conflict, "stato_non_compatibile", HttpMethod.Patch, percorso, new { titolo = "X" }, etag: Etag(scartata));
    }

    [Fact] // F-HOM-05
    public async Task Due_persone_insieme_e_una_sola_decisione()
    {
        var scena = await Scena.NuovoNucleo(ambiente);
        var (bruno, _) = await ambiente.Aggiungi(scena.Anna);
        for (var i = 0; i < 5; i++)
        {
            var contenutoId = await Proponi(scena, [Festa()], [Bolletta()]);
            var evento = $"{Eventi}/{ServizioProposte.IdDi<Evento>(contenutoId, 0)}";
            var pagamento = $"{Pagamenti}/{ServizioProposte.IdDi<Pagamento>(contenutoId, 0)}";
            var (etagEvento, etagPagamento) = (Etag(await bruno.Ok(HttpMethod.Get, evento)), Etag(await bruno.Ok(HttpMethod.Get, pagamento)));
            var risposte = await Task.WhenAll(
                scena.Anna.Invia(HttpMethod.Post, $"{evento}/conferma", etag: etagEvento), bruno.Invia(HttpMethod.Post, $"{evento}/scarta", etag: etagEvento),
                scena.Anna.Invia(HttpMethod.Post, $"{pagamento}/conferma", new { esito = "pagato" }, etag: etagPagamento),
                bruno.Invia(HttpMethod.Post, $"{pagamento}/conferma", new { esito = "da_pagare" }, etag: etagPagamento));
            foreach (var coppia in risposte.Chunk(2))
            {
                Assert.Equal([HttpStatusCode.OK, HttpStatusCode.Conflict], coppia.Select(r => r.StatusCode).Order());
                var perdente = JsonNode.Parse(await coppia.Single(r => !r.IsSuccessStatusCode).Content.ReadAsStringAsync(Annulla))!;
                Assert.Equal("gia_deciso", (string)perdente["codice"]!);
            }
        }
    }

    [Fact] // F-SEZ-04, F-ELI-02, F-ELI-04
    public async Task Le_proposte_seguono_il_contenuto_e_i_confermati_solo_se_lo_si_chiede()
    {
        var scena = await Scena.NuovoNucleo(ambiente);
        var anna = scena.Anna;
        var contenutoId = await Proponi(scena, [Festa(), Festa("Riunione", "2027-01-21"), Festa("Scartata", "2027-01-22"), Festa("Eliminata", "2027-01-23")], [Bolletta()]);
        string Evento(int n) => $"{Eventi}/{ServizioProposte.IdDi<Evento>(contenutoId, n)}";
        var pagamento = $"{Pagamenti}/{ServizioProposte.IdDi<Pagamento>(contenutoId, 0)}";
        await anna.Ok(HttpMethod.Post, $"{Evento(1)}/conferma", etag: Etag(await anna.Ok(HttpMethod.Get, Evento(1))));
        await anna.Ok(HttpMethod.Post, $"{Evento(2)}/scarta", etag: Etag(await anna.Ok(HttpMethod.Get, Evento(2))));
        await anna.Ok(HttpMethod.Delete, Evento(3));
        await anna.Ok(HttpMethod.Post, $"{pagamento}/conferma", new { esito = "da_pagare" }, etag: Etag(await anna.Ok(HttpMethod.Get, pagamento)));
        Assert.Equal("Festa della scuola, Riunione + 1", await Collegati());

        await anna.Ok(HttpMethod.Delete, $"/v1/contenuti/{contenutoId}");
        Assert.Equal("Riunione + 1", await Collegati());
        var nascosta = await anna.Ok(HttpMethod.Get, Evento(0));
        Assert.NotNull(nascosta["eliminatoIl"]);
        Assert.False((bool)nascosta["provenienza"]!["fonte"]!["disponibile"]!);
        Assert.Null(nascosta["provenienza"]!["citazione"]);
        await anna.Rifiutata(HttpStatusCode.Conflict, "stato_non_compatibile", HttpMethod.Post, $"{Evento(0)}/conferma", etag: Etag(nascosta));
        await anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Post, $"{Evento(0)}/ripristina");
        var confermato = await anna.Ok(HttpMethod.Get, Evento(1));
        await anna.Rifiutata(HttpStatusCode.Conflict, "stato_non_compatibile", HttpMethod.Post, $"{Evento(1)}/riproponi", etag: Etag(confermato));

        // Ripeterla non cambia nulla, nemmeno chiedendo di più.
        await anna.Ok(HttpMethod.Delete, $"/v1/contenuti/{contenutoId}?eliminaCollegati=true");
        Assert.Equal("Riunione + 1", await Collegati());

        await anna.Ok(HttpMethod.Post, $"/v1/contenuti/{contenutoId}/ripristina");
        Assert.Equal("Festa della scuola, Riunione + 1", await Collegati());
        Assert.NotNull((await anna.Ok(HttpMethod.Get, Evento(3)))["eliminatoIl"]);

        await anna.Ok(HttpMethod.Delete, $"/v1/contenuti/{contenutoId}?eliminaCollegati=true");
        Assert.Equal("+ 0", await Collegati());
        Assert.Empty(await Calendario(anna, "dal=2027-01-01&al=2027-01-31"));
        await anna.Ok(HttpMethod.Post, $"/v1/contenuti/{contenutoId}/ripristina");
        Assert.Equal("Festa della scuola, Riunione + 1", await Collegati());

        async Task<string> Collegati()
        {
            var c = (await anna.Ok(HttpMethod.Get, $"/v1/contenuti/{contenutoId}"))["collegati"]!;
            return $"{string.Join(", ", c["eventi"]!.AsArray().Select(e => (string)e!["titolo"]!))} + {c["pagamenti"]!.AsArray().Count}".Trim();
        }
    }

    [Fact] // F-ELI-01: il ripristino del contenuto non riporta ciò che una persona ha ripristinato o eliminato per conto suo.
    public async Task Un_confermato_eliminato_col_contenuto_si_puo_ripristinare_da_solo()
    {
        var scena = await Scena.NuovoNucleo(ambiente);
        var contenutoId = await Proponi(scena, [Festa()], []);
        var percorso = $"{Eventi}/{ServizioProposte.IdDi<Evento>(contenutoId, 0)}";
        await scena.Anna.Ok(HttpMethod.Post, $"{percorso}/conferma", etag: Etag(await scena.Anna.Ok(HttpMethod.Get, percorso)));
        await scena.Anna.Ok(HttpMethod.Delete, $"/v1/contenuti/{contenutoId}?eliminaCollegati=true");
        Assert.Null((await scena.Anna.Ok(HttpMethod.Post, $"{percorso}/ripristina"))["eliminatoIl"]);
        await scena.Anna.Ok(HttpMethod.Delete, $"/v1/contenuti/{contenutoId}?eliminaCollegati=true");
        Assert.Null((await scena.Anna.Ok(HttpMethod.Get, percorso))["eliminatoIl"]);
        await scena.Anna.Ok(HttpMethod.Delete, percorso);
        await scena.Anna.Ok(HttpMethod.Post, $"/v1/contenuti/{contenutoId}/ripristina");
        Assert.NotNull((await scena.Anna.Ok(HttpMethod.Get, percorso))["eliminatoIl"]);
    }

    [Fact] // SPEC 14: nei log mai titoli né citazioni.
    public async Task Nei_log_non_c_e_nulla_degli_eventi()
    {
        await using var scena = await Scena.Prepara("foresta-prove-agenda");
        var evento = await scena.Anna.Crea(Eventi, new { titolo = "Segretissimo", giorno = "2027-01-10" });
        var id = await Proponi(scena, [Festa("Riservata")], []);
        await Calendario(scena.Anna, "dal=2027-01-01&al=2027-01-31");
        await scena.Anna.Ok(HttpMethod.Patch, $"{Eventi}/{Id(evento)}", new { titolo = "Segretissimo due" }, etag: Etag(evento));
        scena.Ambiente.Deposito.Guasto = (typeof(Evento), 2);
        await scena.Anna.Invia(HttpMethod.Post, Eventi, new { titolo = "Segretissimo", giorno = "2027-01-10" }, Persona.NuovaChiave());
        await Assert.ThrowsAsync<IOException>(() => scena.Ambiente.Services.GetRequiredService<ServizioProposte>().Allinea(scena.FamigliaId, id, [Festa("Riservata due")], [], Annulla));
        await scena.Job();
        Assert.Contains(scena.Ambiente.Log.Righe, r => r.Contains("IOException"));
        Assert.DoesNotContain(scena.Ambiente.Log.Righe, r => r.Contains("egretissimo") || r.Contains("Riservata") || r.Contains("festa alle"));
    }

    [Fact] // F-IMP-05
    public async Task Rimuovere_un_membro_senza_account_toglie_la_sua_etichetta()
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        var luca = Id(await anna.Crea("/v1/famiglia/membri", new { nome = "Luca", colore = "sole" }));
        var evento = await anna.Crea(Eventi, new { titolo = "Sport", giorno = "2027-01-10", personeIds = new[] { luca } });
        var pagamento = await anna.Crea(Pagamenti, new { causale = "Sport", importoCentesimi = 100, areaId = "area-altro", personeIds = new[] { luca }, pagato = new { pagatoDa = luca } });
        await anna.Ok(HttpMethod.Delete, $"/v1/famiglia/membri/{luca}");
        Assert.Empty((await anna.Ok(HttpMethod.Get, $"{Eventi}/{Id(evento)}"))["personeIds"]!.AsArray());
        var dopo = await anna.Ok(HttpMethod.Get, $"{Pagamenti}/{Id(pagamento)}");
        Assert.Empty(dopo["personeIds"]!.AsArray());
        Assert.Equal("Luca", (string)dopo["pagatoDa"]!["nome"]!);
    }
}
