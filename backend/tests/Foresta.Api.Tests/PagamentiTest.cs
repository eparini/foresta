using System.Net;
using System.Text.Json.Nodes;
using Foresta.Application;
using Foresta.Domain;
using static Foresta.Api.Tests.AgendaTest;

namespace Foresta.Api.Tests;

/// <summary>F-PAG-02…05, F-PAG-07…10.</summary>
public class PagamentiTest(Ambiente ambiente)
{
    private static CancellationToken Annulla => TestContext.Current.CancellationToken;

    private DateOnly Oggi => Roma.Giorno(ambiente.Orologio.GetUtcNow());

    private static string Id(JsonNode? nodo) => (string)nodo!["id"]!;

    private static string Etag(JsonNode? nodo) => (string)nodo!["etag"]!;

    private static string Proposta(string contenutoId, int n = 0) => $"{Pagamenti}/{ServizioProposte.IdDi<Pagamento>(contenutoId, n)}";

    private static Task<JsonObject> Leggi(Persona chi, string percorso) => chi.Ok(HttpMethod.Get, percorso);

    [Fact] // F-PAG-03, F-PAG-04
    public async Task Un_pagamento_si_crea_si_corregge_e_si_segna_pagato()
    {
        var (anna, famiglia) = await ambiente.EntraConFamiglia();
        var (_, bruno) = await ambiente.Aggiungi(anna);
        var io = Id(famiglia["membri"]![0]);
        var chiave = Persona.NuovaChiave();
        var corpo = new { fornitore = "Fornitore  Énergia", importoCentesimi = 8430, areaId = "area-bollette", scadenza = $"{Oggi.AddDays(-1):yyyy-MM-dd}", periodoDa = "2026-11-01", periodoA = "2026-11-30" };
        var creato = await anna.Ok(HttpMethod.Post, Pagamenti, corpo, chiave);
        Assert.Equal(Id(creato), Id(await anna.Ok(HttpMethod.Post, Pagamenti, corpo, chiave)));
        await anna.Rifiutata(HttpStatusCode.Conflict, "chiave_riutilizzata", HttpMethod.Post, Pagamenti, corpo with { importoCentesimi = 1 }, chiave);
        Assert.Equal(("da_pagare", "EUR", true), ((string)creato["stato"]!, (string)creato["valuta"]!, (bool)creato["inRitardo"]!));
        Assert.False(creato.ContainsKey("propostoPagato"));
        var percorso = $"{Pagamenti}/{Id(creato)}";

        await anna.Rifiutata(HttpStatusCode.Conflict, "stato_non_compatibile", HttpMethod.Patch, percorso, new { pagatoIl = "2026-01-01" }, etag: Etag(creato));
        await anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Put, $"{percorso}/pagato", new { pagatoIl = $"{Oggi.AddDays(1):yyyy-MM-dd}" }, etag: Etag(creato));
        await anna.Rifiutata(HttpStatusCode.PreconditionRequired, "versione_mancante", HttpMethod.Put, $"{percorso}/pagato", new { });
        var pagato = await anna.Ok(HttpMethod.Put, $"{percorso}/pagato", new { }, etag: Etag(creato));
        Assert.Equal(("pagato", io, $"{Oggi:yyyy-MM-dd}", false), ((string)pagato["stato"]!, (string)pagato["pagatoDa"]!["membroId"]!, (string)pagato["pagatoIl"]!, (bool)pagato["inRitardo"]!));

        var corretto = await anna.Ok(HttpMethod.Patch, percorso, new { pagatoDa = bruno, pagatoIl = "2025-12-31", causale = "Luce", campiDaAzzerare = new[] { "fornitore" } }, etag: Etag(pagato));
        Assert.Equal((bruno, "2025-12-31", "Luce"), ((string)corretto["pagatoDa"]!["membroId"]!, (string)corretto["pagatoIl"]!, (string)corretto["causale"]!));
        Assert.Null(corretto["fornitore"]);
        await anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Patch, percorso, new { campiDaAzzerare = new[] { "causale" } }, etag: Etag(corretto));
        Assert.Equal(8430, (int)(await Leggi(anna, $"{Pagamenti}/riepilogo?anno=2025"))["periodo"]!["totaleCentesimi"]!);

        var daPagare = await anna.Ok(HttpMethod.Delete, $"{percorso}/pagato", etag: Etag(corretto));
        Assert.True((string)daPagare["stato"]! == "da_pagare" && daPagare["pagatoDa"] is null && daPagare["pagatoIl"] is null);
        await anna.Ok(HttpMethod.Delete, percorso);
        await anna.Rifiutata(HttpStatusCode.Conflict, "stato_non_compatibile", HttpMethod.Put, $"{percorso}/pagato", new { }, etag: Etag(await Leggi(anna, percorso)));
        Assert.Null((await anna.Ok(HttpMethod.Post, $"{percorso}/ripristina"))["eliminatoIl"]);
    }

    [Theory]
    [InlineData("""{"importoCentesimi":100,"areaId":"area-casa"}""")]
    [InlineData("""{"fornitore":"x","areaId":"area-casa"}""")]
    [InlineData("""{"fornitore":"x","importoCentesimi":0,"areaId":"area-casa"}""")]
    [InlineData("""{"fornitore":"x","importoCentesimi":100000000001,"areaId":"area-casa"}""")]
    [InlineData("""{"fornitore":"x","importoCentesimi":1.5,"areaId":"area-casa"}""")]
    [InlineData("""{"fornitore":"x","importoCentesimi":100}""")]
    [InlineData("""{"fornitore":"x","importoCentesimi":100,"areaId":"area-inesistente"}""")]
    [InlineData("""{"fornitore":"x","importoCentesimi":100,"areaId":"area-casa","periodoDa":"2026-02-01","periodoA":"2026-01-31"}""")]
    [InlineData("""{"fornitore":"x","importoCentesimi":100,"areaId":"area-casa","scadenza":"0001-01-01"}""")]
    [InlineData("""{"fornitore":"x","importoCentesimi":100,"areaId":"area-casa","pagato":{"pagatoIl":"2199-01-01"}}""")]
    [InlineData("""{"fornitore":"x","importoCentesimi":100,"areaId":"area-casa","pagato":{"pagatoIl":"1899-01-01"}}""")]
    [InlineData("""{"fornitore":"x","importoCentesimi":100,"areaId":"area-casa","personeIds":["01JFRG00000000000000000000"]}""")]
    public async Task Un_pagamento_impossibile_si_rifiuta(string corpo)
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        await anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Post, Pagamenti, JsonNode.Parse(corpo), Persona.NuovaChiave());
    }

    [Fact] // F-PAG-10
    public async Task Gli_elenchi_hanno_ordine_pagine_e_totali()
    {
        var scena = await Scena.NuovoNucleo(ambiente);
        var anna = scena.Anna;
        foreach (var (nome, scadenza, importo) in new[] { ("C", "2027-03-01", 1), ("Senza 1", null, 10), ("A", "2027-01-01", 100), ("B1", "2027-02-01", 1000), ("Senza 2", null, 10000), ("B2", "2027-02-01", 100000) })
        {
            await anna.Crea(Pagamenti, new { fornitore = nome, importoCentesimi = importo, areaId = nome == "A" ? "area-auto" : "area-casa", scadenza });
        }

        var daPagare = await Pagine("stato=da_pagare&limite=2");
        Assert.Equal(["A", "B1", "B2", "C", "Senza 1", "Senza 2"], daPagare.Order(StringComparer.Ordinal));
        Assert.Equal(["A", "C"], daPagare.Where(n => n is "A" or "C"));
        Assert.Equal((0, 3), (daPagare.IndexOf("A"), daPagare.IndexOf("C")));
        Assert.Equal(daPagare, await Pagine("stato=da_pagare&limite=100"));
        Assert.Equal(daPagare, await Pagine("stato=da_pagare&limite=1"));
        Assert.Equal(["C"], await Pagine("stato=da_pagare&dal=2027-02-02&al=2027-03-01"));
        Assert.Equal(["A"], await Pagine("stato=da_pagare&areaId=area-auto"));
        Assert.Equal(["A"], await Pagine("stato=da_pagare&fornitore=%20a%20"));

        var pagina = await Leggi(anna, $"{Pagamenti}?stato=da_pagare&limite=1");
        Assert.Equal((111111, 6, 0), ((int)pagina["totaleCentesimi"]!, (int)pagina["numero"]!, (int)pagina["altreValute"]!));

        foreach (var giorno in new[] { "2026-01-02", "2026-01-03", "2025-12-31" })
        {
            await anna.Crea(Pagamenti, new { fornitore = giorno, importoCentesimi = 7, areaId = "area-casa", pagato = new { pagatoIl = giorno } });
        }

        Assert.Equal(["2026-01-03", "2026-01-02", "2025-12-31"], await Pagine("stato=pagato&limite=1"));
        Assert.Equal(["2026-01-02"], await Pagine("stato=pagato&dal=2026-01-01&al=2026-01-02"));

        // Una proposta in altra valuta si conta, ma fuori dal totale.
        await Proponi(scena, [], [Bolletta(500, "Prima"), Bolletta(300, "Franchi") with { Valuta = "CHF" }]);
        ambiente.Orologio.Avanza(TimeSpan.FromSeconds(1));
        await Proponi(scena, [], [Bolletta(200, "Dopo")]);
        Assert.Equal("Dopo", (await Pagine("stato=proposto&limite=1"))[0]);
        var proposte = await Leggi(anna, $"{Pagamenti}?stato=proposto");
        Assert.Equal((700, 3, 1), ((int)proposte["totaleCentesimi"]!, (int)proposte["numero"]!, (int)proposte["altreValute"]!));

        var cursore = (string)pagina["cursoreSuccessivo"]!;
        await anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Get, $"{Pagamenti}?stato=pagato&cursore={cursore}");
        foreach (var filtri in new[] { "", "stato=boh", "stato=pagato&limite=0", "stato=pagato&limite=101", "stato=pagato&dal=ieri", "stato=da_pagare&cursore=xx", "stato=pagato&fornitore=" })
        {
            await anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Get, $"{Pagamenti}?{filtri}");
        }

        async Task<List<string>> Pagine(string filtri)
        {
            var nomi = new List<string>();
            string? cursore = null;
            do
            {
                var pagina = await Leggi(anna, $"{Pagamenti}?{filtri}{(cursore is null ? "" : $"&cursore={cursore}")}");
                nomi.AddRange(pagina["voci"]!.AsArray().Select(v => (string)v!["fornitore"]!));
                cursore = (string?)pagina["cursoreSuccessivo"];
            }
            while (cursore is not null);
            return nomi;
        }
    }

    [Fact] // F-PAG-07, F-PAG-08
    public async Task Il_riepilogo_torna_sempre_con_il_totale()
    {
        var scena = await Scena.NuovoNucleo(ambiente);
        var anna = scena.Anna;
        var luca = Id(await anna.Crea("/v1/famiglia/membri", new { nome = "Luca", colore = "sole" }));
        var anno = Oggi.Year - 1; // Finito.
        await Paga("Energia", 1000, "area-bollette", $"{anno}-01-10");
        await Paga("ENERGIA ", 2000, "area-bollette", $"{anno}-12-31");
        await Paga(null, 500, "area-casa", $"{anno}-01-31", luca);
        await Paga("Farmacia", 50, "area-salute", $"{anno}-06-01", luca);
        await Paga("Energia", 700, "area-bollette", $"{anno - 1}-07-01");
        await Paga("Palestra", 9000, "area-redditi", $"{anno - 1}-07-01");
        await anna.Crea(Pagamenti, new { fornitore = "Energia", importoCentesimi = 99999, areaId = "area-bollette", scadenza = $"{anno}-05-01" });
        var eliminato = await Paga("Energia", 77777, "area-bollette", $"{anno}-05-01");
        await anna.Ok(HttpMethod.Delete, $"{Pagamenti}/{Id(eliminato)}");

        // Cambierebbe il totale solo ciò che risulta già pagato nel periodo.
        await Proponi(scena, [], [Bolletta(11, pagato: true, data: $"{anno}-03-03"), Bolletta(13, pagato: true, data: $"{anno - 1}-03-03"), Bolletta(17), Bolletta(19, pagato: true)]);

        var r = await Leggi(anna, $"{Pagamenti}/riepilogo?anno={anno}");
        Assert.Equal(($"{anno}-01-01", $"{anno}-12-31", 3550, 4), Periodo(r["periodo"]!));
        Assert.Equal(($"{anno - 1}-01-01", $"{anno - 1}-12-31", 9700, 2), Periodo(r["precedente"]!));
        Assert.Equal(["area-bollette 3000 700", "area-casa 500 0", "area-salute 50 0", "area-redditi 0 9000"], Voci("perArea", "areaId"));
        Assert.Equal(["energia 3000 700", " 500 0", "farmacia 50 0", "palestra 0 9000"], Voci("perFornitore", "fornitore").Select(v => v.ToLowerInvariant().Replace("  ", " ")));
        Assert.Equal(["1 1500", "6 50", "12 2000"], r["perMese"]!.AsArray().Select(m => $"{m!["mese"]} {m["totaleCentesimi"]}"));
        Assert.Equal((1, 11), ((int)r["proposte"]!["numero"]!, (int)r["proposte"]!["totaleCentesimi"]!));

        r = await Leggi(anna, $"{Pagamenti}/riepilogo?anno={anno}&mese=1");
        Assert.Equal(($"{anno}-01-01", $"{anno}-01-31", 1500, 2), Periodo(r["periodo"]!));
        Assert.Equal(($"{anno - 1}-12-01", $"{anno - 1}-12-31", 0, 0), Periodo(r["precedente"]!));
        Assert.Equal(1, (int)r["perMese"]!.AsArray().Single()!["mese"]!);
        Assert.Equal(550, (int)(await Leggi(anna, $"{Pagamenti}/riepilogo?anno={anno}&membroId={luca}"))["periodo"]!["totaleCentesimi"]!);
        Assert.Equal(50, (int)(await Leggi(anna, $"{Pagamenti}/riepilogo?anno={anno}&areaId=area-salute"))["periodo"]!["totaleCentesimi"]!);
        Assert.Equal(3000, (int)(await Leggi(anna, $"{Pagamenti}/riepilogo?anno={anno}&fornitore=energia"))["periodo"]!["totaleCentesimi"]!);

        // In corso: fino a oggi, e la proposta senza data varrebbe oggi.
        r = await Leggi(anna, $"{Pagamenti}/riepilogo?anno={Oggi.Year}");
        Assert.Equal(Domain.Periodo.Precedente(Oggi.Year, null, Oggi).Al.ToString("yyyy-MM-dd"), (string)r["precedente"]!["al"]!);
        Assert.Equal((1, 19), ((int)r["proposte"]!["numero"]!, (int)r["proposte"]!["totaleCentesimi"]!));

        foreach (var filtri in new[] { "", "anno=1999", "anno=2201", "anno=2026&mese=13", "anno=2026&mese=0", "anno=abc", "anno=2026&membroId=x", "anno=2026&areaId=X Y" })
        {
            await anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Get, $"{Pagamenti}/riepilogo?{filtri}");
        }

        await Leggi(anna, $"{Pagamenti}/riepilogo?anno=2000");
        await Leggi(anna, $"{Pagamenti}/riepilogo?anno=2200&mese=12");

        IEnumerable<string> Voci(string gruppo, string nome) =>
            r[gruppo]!.AsArray().Select(v => $"{v![nome]?.ToString().Trim()} {v["totaleCentesimi"]} {v["precedenteCentesimi"]}");

        Task<JsonObject> Paga(string? fornitore, int importo, string area, string giorno, params string[] personeIds) => anna.Crea(
            Pagamenti, new { fornitore, causale = "Spesa", importoCentesimi = importo, areaId = area, personeIds, pagato = new { pagatoIl = giorno } });

        static (string, string, int, int) Periodo(JsonNode p) => ((string)p["dal"]!, (string)p["al"]!, (int)p["totaleCentesimi"]!, (int)p["numero"]!);
    }

    [Fact] // F-PAG-07
    public async Task Le_altre_valute_restano_fuori_e_i_fornitori_sono_al_massimo_cinquanta()
    {
        var scena = await Scena.NuovoNucleo(ambiente);
        foreach (var gruppo in Enumerable.Range(1, 60).Chunk(20))
        {
            await Task.WhenAll(gruppo.Select(n => scena.Anna.Crea(
                Pagamenti, new { fornitore = $"Fornitore {n}", importoCentesimi = n, areaId = "area-casa", pagato = new { pagatoIl = "2025-05-05" } })));
        }

        var contenutoId = await Proponi(scena, [], [Bolletta(300) with { Valuta = "CHF" }]);
        await scena.Anna.Ok(HttpMethod.Post, $"{Proposta(contenutoId)}/conferma", new { esito = "pagato", pagato = new { pagatoIl = "2025-05-05" } }, etag: Etag(await Leggi(scena.Anna, Proposta(contenutoId))));

        var r = await Leggi(scena.Anna, $"{Pagamenti}/riepilogo?anno=2025");
        Assert.Equal((1830, 60, 1), ((int)r["periodo"]!["totaleCentesimi"]!, (int)r["periodo"]!["numero"]!, (int)r["altreValute"]!));
        var fornitori = r["perFornitore"]!.AsArray();
        Assert.Equal((50, "Fornitore 60", "Fornitore 11"), (fornitori.Count, (string)fornitori[0]!["fornitore"]!, (string)fornitori[^1]!["fornitore"]!));
        Assert.Equal(1830, (int)r["perArea"]!.AsArray().Single()!["totaleCentesimi"]!);
    }

    [Fact] // F-PAG-07
    public async Task Fornitori_senza_lettere_restano_distinti()
    {
        var scena = await Scena.NuovoNucleo(ambiente);
        string[] nomi = ["½", "²", "🍕", "🍔", "\u0301", "Bar 1½", "Bar 1²", "#", "\u0300"];
        foreach (var (n, nome) in nomi.Index())
        {
            await scena.Anna.Crea(Pagamenti, new { fornitore = nome, importoCentesimi = n + 1, areaId = "area-casa", pagato = new { } });
        }

        await scena.Anna.Crea(Pagamenti, new { fornitore = "BAR  1½", importoCentesimi = 100, areaId = "area-casa", pagato = new { } });
        var riepilogo = await Leggi(scena.Anna, $"{Pagamenti}/riepilogo?anno={Oggi.Year}");
        Assert.Equal(["1", "2", "3", "4", "5", "7", "8", "9", "106"], riepilogo["perFornitore"]!.AsArray().Select(f => (int)f!["totaleCentesimi"]!).Order().Select(c => $"{c}"));
        foreach (var (n, nome) in nomi.Index().Where(x => x.Item != "Bar 1½"))
        {
            var trovati = (await Leggi(scena.Anna, $"{Pagamenti}?stato=pagato&fornitore={Uri.EscapeDataString(nome)}"))["voci"]!.AsArray();
            Assert.Equal(n + 1, (int)trovati.Single()!["importoCentesimi"]!);
        }
    }

    [Fact] // F-PAG-02, F-PAG-10
    public async Task Una_proposta_si_conferma_da_pagare_o_gia_pagata()
    {
        var scena = await Scena.NuovoNucleo(ambiente);
        var contenutoId = await Proponi(scena, [], [Bolletta(), Bolletta(100, pagato: true, data: "2026-02-03"), Bolletta(200, data: "2026-02-03")]);
        var proposta = await Leggi(scena.Anna, Proposta(contenutoId));
        Assert.Equal(("proposto", false), ((string)proposta["stato"]!, (bool)proposta["propostoPagato"]!));
        foreach (var corpo in new object[] { new { }, new { esito = "scarta" }, new { esito = "da_pagare", pagato = new { } }, new { esito = "abbina" }, new { esito = "abbina", abbinaA = "x" }, new { esito = "pagato", abbinaA = Identificativo.DaChiave("x") } })
        {
            await scena.Anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Post, $"{Proposta(contenutoId)}/conferma", corpo, etag: Etag(proposta));
        }

        await scena.Anna.Rifiutata(HttpStatusCode.Conflict, "stato_non_compatibile", HttpMethod.Put, $"{Proposta(contenutoId)}/pagato", new { }, etag: Etag(proposta));
        await scena.Anna.Rifiutata(HttpStatusCode.Conflict, "stato_non_compatibile", HttpMethod.Post, $"{Proposta(contenutoId)}/conferma", new { esito = "abbina", abbinaA = Identificativo.DaChiave("x") }, etag: Etag(proposta));
        var confermata = await scena.Anna.Ok(HttpMethod.Post, $"{Proposta(contenutoId)}/conferma", new { esito = "da_pagare" }, etag: Etag(proposta));
        Assert.Single((await Leggi(scena.Anna, "/v1/calendario?dal=2027-01-15&al=2027-01-15"))["voci"]!.AsArray());

        // Pagata nel frattempo: chi ripete la conferma trova la situazione di adesso.
        await scena.Anna.Ok(HttpMethod.Put, $"{Proposta(contenutoId)}/pagato", new { }, etag: Etag(confermata));
        Assert.Equal("pagato", (string)(await scena.Anna.Ok(HttpMethod.Post, $"{Proposta(contenutoId)}/conferma", new { esito = "da_pagare" }))["stato"]!);
        await scena.Anna.Rifiutata(HttpStatusCode.Conflict, "gia_deciso", HttpMethod.Post, $"{Proposta(contenutoId)}/conferma", new { esito = "pagato" });

        foreach (var (n, giorno) in new[] { (1, "2026-02-03"), (2, $"{Oggi:yyyy-MM-dd}") })
        {
            var pagata = await scena.Anna.Ok(HttpMethod.Post, $"{Proposta(contenutoId, n)}/conferma", new { esito = "pagato" }, etag: Etag(await Leggi(scena.Anna, Proposta(contenutoId, n))));
            Assert.Equal((giorno, scena.Chi.Membro!.Id), ((string)pagata["pagatoIl"]!, (string)pagata["pagatoDa"]!["membroId"]!));
            var riproposta = await scena.Anna.Ok(HttpMethod.Post, $"{Proposta(contenutoId, n)}/riproponi", etag: Etag(pagata));
            Assert.True((string)riproposta["stato"]! == "proposto" && riproposta["pagatoIl"] is null && riproposta["decisione"] is null);
        }
    }

    [Fact] // F-PAG-05
    public async Task Una_ricevuta_si_abbina_e_riproporla_annulla_tutto()
    {
        var scena = await Scena.NuovoNucleo(ambiente);
        var anna = scena.Anna;
        var dopo = await anna.Crea(Pagamenti, new { fornitore = "FORNITORE energia", importoCentesimi = 8430, areaId = "area-casa", scadenza = "2027-02-01" });
        var prima = await anna.Crea(Pagamenti, new { fornitore = "Fornitore Energia", importoCentesimi = 8430, areaId = "area-casa", scadenza = "2027-01-01" });
        await anna.Crea(Pagamenti, new { fornitore = "Fornitore Energia", importoCentesimi = 8431, areaId = "area-casa", scadenza = "2026-01-01" });
        var ricevutaId = await Proponi(scena, [], [Bolletta(pagato: true, data: "2026-12-01")]);
        var proposta = await Leggi(anna, Proposta(ricevutaId));
        Assert.Equal((Id(prima), true), ((string)proposta["abbinabileA"]!, (bool)proposta["propostoPagato"]!));

        // Quello mostrato alla persona è cambiato: non se ne abbina un altro al suo posto.
        var mostrato = await anna.Ok(HttpMethod.Patch, $"{Pagamenti}/{Id(prima)}", new { importoCentesimi = 8431 }, etag: Etag(prima));
        await anna.Rifiutata(HttpStatusCode.Conflict, "stato_non_compatibile", HttpMethod.Post, $"{Proposta(ricevutaId)}/conferma", new { esito = "abbina", abbinaA = Id(prima) }, etag: Etag(proposta));
        Assert.Equal(("proposto", Id(dopo)), ((string)(await Leggi(anna, Proposta(ricevutaId)))["stato"]!, (string)(await Leggi(anna, Proposta(ricevutaId)))["abbinabileA"]!));
        await anna.Ok(HttpMethod.Patch, $"{Pagamenti}/{Id(prima)}", new { importoCentesimi = 8430 }, etag: Etag(mostrato));

        // Uno di un altro nucleo è come se non ci fosse.
        var altrove = await Scena.NuovoNucleo(ambiente);
        var loro = await altrove.Anna.Crea(Pagamenti, new { fornitore = "Fornitore Energia", importoCentesimi = 8430, areaId = "area-casa" });
        await anna.Rifiutata(HttpStatusCode.Conflict, "stato_non_compatibile", HttpMethod.Post, $"{Proposta(ricevutaId)}/conferma", new { esito = "abbina", abbinaA = Id(loro) }, etag: Etag(proposta));
        Assert.Equal(await Rifiuto(Identificativo.DaChiave("inesistente")), await Rifiuto(Id(loro)));

        // Tutta la risposta, tranne ciò che identifica la singola richiesta.
        async Task<string> Rifiuto(string abbinaA)
        {
            var risposta = await anna.Invia(HttpMethod.Post, $"{Proposta(ricevutaId)}/conferma", new { esito = "abbina", abbinaA }, etag: Etag(proposta));
            var corpo = JsonNode.Parse(await risposta.Content.ReadAsStringAsync(Annulla))!.AsObject();
            corpo.Remove("traccia");
            return $"{(int)risposta.StatusCode} {string.Join(',', risposta.Headers.Concat(risposta.Content.Headers).Select(h => h.Key))} {corpo.ToJsonString()}";
        }

        var pagato = await anna.Ok(HttpMethod.Post, $"{Proposta(ricevutaId)}/conferma", new { esito = "abbina", abbinaA = Id(prima) }, etag: Etag(proposta));
        Assert.Equal((Id(prima), "pagato", ricevutaId, "2026-12-01"), (Id(pagato), (string)pagato["stato"]!, (string)pagato["ricevuta"]!["contenutoId"]!, (string)pagato["pagatoIl"]!));
        var scartata = await Leggi(anna, Proposta(ricevutaId));
        Assert.Equal("scartato", (string)scartata["stato"]!);
        Assert.Equal((null, Id(prima)), (scartata["abbinabileA"], (string)scartata["abbinatoA"]!));
        Assert.Equal(Id(prima), (string)(await Leggi(anna, $"{Pagamenti}?stato=scartato"))["voci"]!.AsArray().Single()!["abbinatoA"]!);
        Assert.True(pagato.ContainsKey("abbinatoA") && pagato["abbinatoA"] is null && proposta.ContainsKey("abbinatoA") && proposta["abbinatoA"] is null);
        Assert.Equal(Id(prima), Id((await Leggi(anna, $"/v1/contenuti/{ricevutaId}"))["collegati"]!["pagamenti"]!.AsArray().Single()));

        // La stessa decisione dà la stessa risposta, un'altra no.
        Assert.Equal(Id(prima), Id(await anna.Ok(HttpMethod.Post, $"{Proposta(ricevutaId)}/conferma", new { esito = "abbina", abbinaA = Id(prima) }, etag: "vecchio")));
        await anna.Rifiutata(HttpStatusCode.Conflict, "gia_deciso", HttpMethod.Post, $"{Proposta(ricevutaId)}/conferma", new { esito = "abbina", abbinaA = Id(dopo) });
        await anna.Rifiutata(HttpStatusCode.Conflict, "gia_deciso", HttpMethod.Post, $"{Proposta(ricevutaId)}/scarta");

        var riproposta = await anna.Ok(HttpMethod.Post, $"{Proposta(ricevutaId)}/riproponi", etag: Etag(scartata));
        Assert.Equal(("proposto", Id(prima), null), ((string)riproposta["stato"]!, (string)riproposta["abbinabileA"]!, riproposta["abbinatoA"]));
        var tornato = await Leggi(anna, $"{Pagamenti}/{Id(prima)}");
        Assert.True((string)tornato["stato"]! == "da_pagare" && tornato["ricevuta"] is null && tornato["pagatoIl"] is null && tornato["pagatoDa"] is null);

        // Il primo ha ricevuto una ricevuta a mano: resta l'altro.
        var altra = await scena.Pronto("Altra", ["x"]);
        var conRicevuta = await anna.Ok(HttpMethod.Put, $"{Pagamenti}/{Id(prima)}/ricevuta", new { contenutoId = altra }, etag: Etag(tornato));
        Assert.Equal(("da_pagare", "Altra"), ((string)conRicevuta["stato"]!, (string)conRicevuta["ricevuta"]!["titolo"]!));
        Assert.Equal(Id(dopo), (string)(await Leggi(anna, Proposta(ricevutaId)))["abbinabileA"]!);
        Assert.Null((await anna.Ok(HttpMethod.Delete, $"{Pagamenti}/{Id(prima)}/ricevuta", etag: Etag(conRicevuta)))["ricevuta"]);
        await anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Put, $"{Pagamenti}/{Id(dopo)}/ricevuta", new { contenutoId = Identificativo.DaChiave("x") }, etag: Etag(dopo));
        await anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Put, $"{Pagamenti}/{Id(dopo)}/ricevuta", new { contenutoId = "" }, etag: Etag(dopo));
    }

    [Fact] // F-PAG-05, SPEC 7.6
    public async Task La_ricevuta_va_prima_al_pagamento_gia_segnato_a_mano_e_non_ne_cambia_chi_e_quando()
    {
        var scena = await Scena.NuovoNucleo(ambiente);
        var anna = scena.Anna;
        var (_, brunoId) = await ambiente.Aggiungi(anna);
        await anna.Crea(Pagamenti, Dati(null, $"{Oggi:yyyy-MM-dd}"));
        await anna.Crea(Pagamenti, Dati(Oggi.AddDays(-62)));
        await anna.Crea(Pagamenti, Dati(Oggi.AddDays(-40)));
        var vicino = await anna.Crea(Pagamenti, Dati(Oggi.AddDays(-10)));
        var ricevutaId = await Proponi(scena, [], [Bolletta(pagato: true, data: $"{Oggi.AddDays(-12):yyyy-MM-dd}")]);
        var proposta = await Leggi(anna, Proposta(ricevutaId));
        Assert.Equal(Id(vicino), (string)proposta["abbinabileA"]!);

        var abbinato = await anna.Ok(HttpMethod.Post, $"{Proposta(ricevutaId)}/conferma",
            new { esito = "abbina", abbinaA = Id(vicino), pagato = new { pagatoDa = scena.Chi.Membro!.Id, pagatoIl = $"{Oggi:yyyy-MM-dd}" } }, etag: Etag(proposta));
        Assert.Equal((Id(vicino), ricevutaId), (Id(abbinato), (string)abbinato["ricevuta"]!["contenutoId"]!));
        Rimasto(abbinato);
        var pagati = await Leggi(anna, $"{Pagamenti}?stato=pagato");
        Assert.Equal((3, 3 * 8430), ((int)pagati["numero"]!, (int)pagati["totaleCentesimi"]!));

        var riproposta = await anna.Ok(HttpMethod.Post, $"{Proposta(ricevutaId)}/riproponi", etag: Etag(await Leggi(anna, Proposta(ricevutaId))));
        Assert.Equal(("proposto", Id(vicino)), ((string)riproposta["stato"]!, (string)riproposta["abbinabileA"]!));
        var tornato = await Leggi(anna, $"{Pagamenti}/{Id(vicino)}");
        Assert.Null(tornato["ricevuta"]);
        Rimasto(tornato);

        void Rimasto(JsonNode p) =>
            Assert.Equal(("pagato", brunoId, $"{Oggi.AddDays(-10):yyyy-MM-dd}"), ((string)p["stato"]!, (string)p["pagatoDa"]!["membroId"]!, (string)p["pagatoIl"]!));

        object Dati(DateOnly? pagato, string? scadenza = null) => new
        {
            fornitore = "Fornitore Energia",
            importoCentesimi = 8430,
            areaId = "area-casa",
            scadenza,
            pagato = pagato is { } giorno ? new { pagatoDa = brunoId, pagatoIl = $"{giorno:yyyy-MM-dd}" } : null,
        };
    }

    [Fact] // F-PAG-05, SPEC 7.6: un canone mensile, sempre uguale
    public async Task Tra_i_pagamenti_possibili_la_ricevuta_va_al_piu_vicino_alla_sua_data()
    {
        var scena = await Scena.NuovoNucleo(ambiente);

        // In ordine: ognuno è più vicino di quelli prima. Gli importi separano i casi.
        await Prova(100, 1, Da(31), Scade(0));
        await Prova(200, 1, Scade(-40), Da(10));
        await Prova(300, 0, Da(5), Scade(5));
        await Prova(400, 0, Da(5), Scade(-5));
        await Prova(500, 0, Scade(40), Scade(null));
        await Prova(600, 0, Da(59), Scade(null));
        await Prova(700, 1, Scade(20), Scade(-3), Scade(9));

        async Task Prova(int importo, int atteso, params (DateOnly? Pagato, DateOnly? Scadenza)[] possibili)
        {
            var ids = new List<string>();
            foreach (var (pagato, scadenza) in possibili)
            {
                ids.Add(Id(await scena.Anna.Crea(Pagamenti, new
                {
                    fornitore = "Fornitore Energia",
                    importoCentesimi = importo,
                    areaId = "area-casa",
                    scadenza = scadenza is { } s ? $"{s:yyyy-MM-dd}" : null,
                    pagato = pagato is { } p ? new { pagatoDa = scena.Chi.Membro!.Id, pagatoIl = $"{p:yyyy-MM-dd}" } : null,
                })));
            }

            var ricevuta = await Proponi(scena, [], [Bolletta(importo, pagato: true, data: $"{Oggi:yyyy-MM-dd}")]);
            Assert.Equal((importo, atteso), (importo, ids.IndexOf((string)(await Leggi(scena.Anna, Proposta(ricevuta)))["abbinabileA"]!)));
        }

        (DateOnly?, DateOnly?) Da(int giorni) => (Oggi.AddDays(-giorni), null);
        (DateOnly?, DateOnly?) Scade(int? fra) => (null, fra is { } g ? Oggi.AddDays(g) : null);
    }

    [Fact] // F-PAG-05
    public async Task Riproporre_il_pagamento_abbinato_riapre_anche_la_ricevuta()
    {
        var scena = await Scena.NuovoNucleo(ambiente);
        var bollettaId = await Proponi(scena, [], [Bolletta()]);
        await scena.Anna.Ok(HttpMethod.Post, $"{Proposta(bollettaId)}/conferma", new { esito = "da_pagare" }, etag: Etag(await Leggi(scena.Anna, Proposta(bollettaId))));
        var ricevutaId = await Proponi(scena, [], [Bolletta(pagato: true)]);
        var pagato = await scena.Anna.Ok(HttpMethod.Post, $"{Proposta(ricevutaId)}/conferma", new { esito = "abbina", abbinaA = ServizioProposte.IdDi<Pagamento>(bollettaId, 0) }, etag: Etag(await Leggi(scena.Anna, Proposta(ricevutaId))));
        var riproposto = await scena.Anna.Ok(HttpMethod.Post, $"{Proposta(bollettaId)}/riproponi", etag: Etag(pagato));
        Assert.True((string)riproposto["stato"]! == "proposto" && riproposto["ricevuta"] is null);
        Assert.Equal("proposto", (string)(await Leggi(scena.Anna, Proposta(ricevutaId)))["stato"]!);
    }

    [Theory] // F-PAG-05: ciò che una persona ha corretto resta, l'abbinamento si annulla sempre per intero.
    [InlineData("nulla", "da_pagare")]
    [InlineData("tolto", "da_pagare")]
    [InlineData("corretto", "pagato 2026-11-11")]
    public async Task Riproporre_annulla_l_abbinamento_da_tutti_e_due_i_lati(string correzione, string allaFine)
    {
        var scena = await Scena.NuovoNucleo(ambiente);
        foreach (var dallaRicevuta in new[] { true, false })
        {
            var importo = dallaRicevuta ? 500 : 600;
            var bolletta = Proposta(await Proponi(scena, [], [Bolletta(importo)]));
            await scena.Anna.Ok(HttpMethod.Post, $"{bolletta}/conferma", new { esito = "da_pagare" }, etag: Etag(await Leggi(scena.Anna, bolletta)));
            var ricevuta = Proposta(await Proponi(scena, [], [Bolletta(importo, pagato: true, data: "2026-12-01")]));
            var pagato = await scena.Anna.Ok(HttpMethod.Post, $"{ricevuta}/conferma", new { esito = "abbina", abbinaA = bolletta.Split('/')[^1] }, etag: Etag(await Leggi(scena.Anna, ricevuta)));
            if (correzione != "nulla")
            {
                await scena.Anna.Ok(correzione == "tolto" ? HttpMethod.Delete : HttpMethod.Put, $"{bolletta}/pagato", correzione == "tolto" ? null : new { pagatoIl = "2026-11-11" }, etag: Etag(pagato));
            }

            var riproposto = dallaRicevuta ? ricevuta : bolletta;
            await scena.Anna.Ok(HttpMethod.Post, $"{riproposto}/riproponi", etag: Etag(await Leggi(scena.Anna, riproposto)));
            var (b, r) = (await Leggi(scena.Anna, bolletta), await Leggi(scena.Anna, ricevuta));
            Assert.Equal(("proposto", null), ((string)r["stato"]!, b["ricevuta"]));
            Assert.Equal(dallaRicevuta ? allaFine : "proposto", $"{b["stato"]} {b["pagatoIl"]}".Trim());
            if (dallaRicevuta && allaFine == "da_pagare")
            {
                Assert.Equal(bolletta.Split('/')[^1], (string)r["abbinabileA"]!);
            }
        }
    }

    [Fact] // F-PAG-05
    public async Task Riproporre_la_bolletta_stacca_anche_una_ricevuta_eliminata()
    {
        var scena = await Scena.NuovoNucleo(ambiente);
        var bolletta = Proposta(await Proponi(scena, [], [Bolletta()]));
        await scena.Anna.Ok(HttpMethod.Post, $"{bolletta}/conferma", new { esito = "da_pagare" }, etag: Etag(await Leggi(scena.Anna, bolletta)));
        var ricevuta = Proposta(await Proponi(scena, [], [Bolletta(pagato: true)]));
        await scena.Anna.Ok(HttpMethod.Post, $"{ricevuta}/conferma", new { esito = "abbina", abbinaA = bolletta.Split('/')[^1] }, etag: Etag(await Leggi(scena.Anna, ricevuta)));
        await scena.Anna.Ok(HttpMethod.Delete, ricevuta);
        var riproposta = await scena.Anna.Ok(HttpMethod.Post, $"{bolletta}/riproponi", etag: Etag(await Leggi(scena.Anna, bolletta)));
        Assert.Equal(("proposto", null), ((string)riproposta["stato"]!, riproposta["ricevuta"]));
        Assert.NotNull((await Leggi(scena.Anna, ricevuta))["eliminatoIl"]);
    }

    [Fact] // F-PAG-05: mai a metà.
    public async Task Un_abbinamento_interrotto_o_conteso_non_resta_a_meta()
    {
        await using var scena = await Scena.Prepara("foresta-prove-agenda");
        var (bruno, _) = await scena.Ambiente.Aggiungi(scena.Anna);
        var pagamento = await scena.Anna.Crea(Pagamenti, new { fornitore = "Fornitore Energia", importoCentesimi = 8430, areaId = "area-casa" });
        var (una, due) = (await Proponi(scena, [], [Bolletta(pagato: true)]), await Proponi(scena, [], [Bolletta(pagato: true)]));
        var etag = Etag(await Leggi(scena.Anna, Proposta(una)));

        scena.Ambiente.Deposito.Guasto = (typeof(Pagamento), 1);
        Assert.Equal(HttpStatusCode.InternalServerError, (await scena.Anna.Invia(HttpMethod.Post, $"{Proposta(una)}/conferma", new { esito = "abbina", abbinaA = Id(pagamento) }, etag: etag)).StatusCode);
        Assert.Equal("proposto", (string)(await Leggi(scena.Anna, Proposta(una)))["stato"]!);
        Assert.Equal("da_pagare", (string)(await Leggi(scena.Anna, $"{Pagamenti}/{Id(pagamento)}"))["stato"]!);

        // Il processo muore dopo la prima scrittura: o c'è tutto o non c'è nulla, all'andata e al ritorno.
        var terza = await Proponi(scena, [], [Bolletta(777, pagato: true)]);
        var suo = $"{Pagamenti}/{Id(await scena.Anna.Crea(Pagamenti, new { fornitore = "Fornitore Energia", importoCentesimi = 777, areaId = "area-casa" }))}";
        foreach (var (azione, corpo, attesi) in new (string, object?, string)[] { ("conferma", new { esito = "abbina", abbinaA = suo.Split('/')[^1] }, "scartato pagato"), ("riproponi", null, "proposto da_pagare") })
        {
            var prima = await Leggi(scena.Anna, Proposta(terza));
            scena.Ambiente.Deposito.ScrittureRimaste = 1;
            await scena.Anna.Invia(HttpMethod.Post, $"{Proposta(terza)}/{azione}", corpo, etag: Etag(prima));
            scena.Ambiente.Deposito.ScrittureRimaste = int.MaxValue;
            Assert.Equal(attesi, $"{(await Leggi(scena.Anna, Proposta(terza)))["stato"]} {(await Leggi(scena.Anna, suo))["stato"]}");
        }

        // Due ricevute per lo stesso pagamento, da due persone insieme.
        var risposte = await Task.WhenAll(
            scena.Anna.Invia(HttpMethod.Post, $"{Proposta(una)}/conferma", new { esito = "abbina", abbinaA = Id(pagamento) }, etag: etag),
            bruno.Invia(HttpMethod.Post, $"{Proposta(due)}/conferma", new { esito = "abbina", abbinaA = Id(pagamento) }, etag: Etag(await Leggi(bruno, Proposta(due)))));
        Assert.Equal([HttpStatusCode.OK, HttpStatusCode.Conflict], risposte.Select(r => r.StatusCode).Order());
        var stati = new[] { (string)(await Leggi(bruno, Proposta(una)))["stato"]!, (string)(await Leggi(bruno, Proposta(due)))["stato"]! };
        Assert.Equal(["proposto", "scartato"], stati.Order());
        var vincente = stati[0] == "scartato" ? una : due;
        Assert.Equal(vincente, (string)(await Leggi(bruno, $"{Pagamenti}/{Id(pagamento)}"))["ricevuta"]!["contenutoId"]!);
    }

    [Fact] // F-ELI-02, F-PAG-05
    public async Task Con_il_contenuto_nel_cestino_non_si_ripropone_e_non_si_collega()
    {
        var scena = await Scena.NuovoNucleo(ambiente);
        var id = await Proponi(scena, [], [Bolletta()]);
        Assert.Null((await scena.Anna.Ok(HttpMethod.Post, $"{Proposta(id)}/scarta", etag: Etag(await Leggi(scena.Anna, Proposta(id)))))["abbinatoA"]);
        await scena.Anna.Ok(HttpMethod.Delete, $"/v1/contenuti/{id}");
        var scartata = await Leggi(scena.Anna, Proposta(id));
        await scena.Anna.Rifiutata(HttpStatusCode.Conflict, "stato_non_compatibile", HttpMethod.Post, $"{Proposta(id)}/riproponi", etag: Etag(scartata));
        Assert.Equal(Etag(scartata), Etag(await Leggi(scena.Anna, Proposta(id))));

        var aMano = await scena.Anna.Crea(Pagamenti, new { causale = "Mio", importoCentesimi = 5, areaId = "area-casa" });
        await scena.Anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Put, $"{Pagamenti}/{Id(aMano)}/ricevuta", new { contenutoId = id }, etag: Etag(aMano));
        await scena.Anna.Ok(HttpMethod.Post, $"/v1/contenuti/{id}/ripristina");
        Assert.NotNull((await scena.Anna.Ok(HttpMethod.Put, $"{Pagamenti}/{Id(aMano)}/ricevuta", new { contenutoId = id }, etag: Etag(aMano)))["ricevuta"]);
        Assert.Equal("proposto", (string)(await scena.Anna.Ok(HttpMethod.Post, $"{Proposta(id)}/riproponi", etag: Etag(scartata)))["stato"]!);
    }

    [Fact] // SPEC 14: nei log mai titoli, importi o fornitori.
    public async Task Nei_log_non_c_e_nulla_dei_pagamenti()
    {
        await using var scena = await Scena.Prepara("foresta-prove-agenda");
        await scena.Anna.Crea(Pagamenti, new { fornitore = "Segretissimo", causale = "Riservata", importoCentesimi = 987654, areaId = "area-casa", pagato = new { } });
        await Leggi(scena.Anna, $"{Pagamenti}?stato=pagato&fornitore=Segretissimo");
        scena.Ambiente.Deposito.Guasto = (typeof(Pagamento), 1);
        await scena.Anna.Invia(HttpMethod.Post, Pagamenti, new { fornitore = "Segretissimo", importoCentesimi = 987654, areaId = "area-casa" }, Persona.NuovaChiave());
        Assert.DoesNotContain(scena.Ambiente.Log.Righe, r => r.Contains("egretissimo") || r.Contains("Riservata") || r.Contains("987654"));
    }
}
