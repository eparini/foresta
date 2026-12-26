using System.Net;
using System.Text.Json.Nodes;
using Foresta.Application;
using Foresta.Domain;
using Foresta.Infrastructure.Cosmos;
using Microsoft.Extensions.DependencyInjection;
using static Foresta.Api.Tests.AgendaTest;

namespace Foresta.Api.Tests;

/// <summary>F-HOM-01…06.</summary>
public class BriefingTest(Ambiente ambiente)
{
    private const string Briefing = "/v1/briefing";

    private static CancellationToken Annulla => TestContext.Current.CancellationToken;

    private static string Id(JsonNode? nodo) => (string)nodo!["id"]!;

    private static string Etag(JsonNode? nodo) => (string)nodo!["etag"]!;

    private static Task<JsonObject> Leggi(Persona persona) => persona.Ok(HttpMethod.Get, Briefing);

    private static string[] Ids(JsonObject briefing, string sezione) => [.. briefing[sezione]!.AsArray().Select(Id)];

    /// <summary>L'unico campo di ogni decisione e il suo identificativo.</summary>
    private static string[] Decisioni(JsonObject briefing) =>
        [.. briefing["decisioni"]!.AsArray().Select(d => d!.AsObject().Single()).Select(d => $"{d.Key} {Id(d.Value)}")];

    private DateOnly Oggi => Roma.Giorno(ambiente.Orologio.GetUtcNow());

    private string Fra(int giorni) => Oggi.AddDays(giorni).ToString("yyyy-MM-dd");

    [Fact] // F-HOM-06
    public async Task Senza_nulla_da_segnalare_e_vuoto()
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        var briefing = await Leggi(anna);
        Assert.Equal(Fra(0), (string)briefing["giorno"]!);
        Assert.True(briefing.ContainsKey("introduzione") && briefing["introduzione"] is null);
        Assert.Equal(0, (int)briefing["altreDecisioni"]!);
        Assert.All(["decisioni", "agenda", "pagamenti", "novita"], s => Assert.Empty(briefing[s]!.AsArray()));

        await (await ambiente.Entra("solo")).Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Get, Briefing);
    }

    [Fact] // F-CAL-04, F-HOM-05: conta la prossima data, non quella da cui si è cominciato a contare
    public async Task Una_proposta_che_si_ripete_sta_al_posto_della_sua_prossima_data()
    {
        var scena = await Scena.NuovoNucleo(ambiente);
        var contenutoId = await Proponi(scena, [Festa("Annuale", Fra(-3)), Festa("Vicina", Fra(3))], []);
        string[] ids = [.. new[] { 1, 0 }.Select(n => ServizioProposte.IdDi<Evento>(contenutoId, n))];
        var annuale = await scena.Anna.Ok(HttpMethod.Get, $"/v1/eventi/{ids[1]}");
        await scena.Anna.Ok(HttpMethod.Patch, $"/v1/eventi/{ids[1]}", new { ripetizione = new { ogni = "anno" } }, etag: Etag(annuale));
        Assert.Equal(ids.Select(id => $"evento {id}"), Decisioni(await Leggi(scena.Anna)));
        Assert.Equal(ids, (await scena.Anna.Ok(HttpMethod.Get, $"/v1/contenuti/{contenutoId}"))["collegati"]!["eventi"]!.AsArray().Select(Id));
    }

    [Fact] // F-HOM-02, F-HOM-03, F-HOM-05
    public async Task Le_decisioni_restano_finche_qualcuno_decide_e_le_proprie_vengono_prima()
    {
        var scena = await Scena.NuovoNucleo(ambiente);
        var (anna, mia) = (scena.Anna, scena.Chi.Membro!.Id);
        var (bruno, brunoId) = await ambiente.Aggiungi(anna);

        var contenutoId = await Proponi(scena,
            [Festa("Lontana", Fra(40)), Festa("Vicina", Fra(3)), Festa("Passata", Fra(-3)), Festa("Mia", Fra(60)) is var m ? m with { Dati = m.Dati with { PersoneIds = [mia] } } : null!],
            [Bolletta(scadenza: Fra(10))]);
        string Evento(int n) => ServizioProposte.IdDi<Evento>(contenutoId, n);
        var pagamento = ServizioProposte.IdDi<Pagamento>(contenutoId, 0);
        var daVerificare = await scena.Pronto("Scansione", ["x"], c => c with { Stato = StatoContenuto.DaVerificare });

        var primo = await Leggi(anna);
        Assert.Equal([$"evento {Evento(3)}", $"evento {Evento(1)}", $"pagamento {pagamento}", $"evento {Evento(0)}", $"contenuto {daVerificare}", $"evento {Evento(2)}"], Decisioni(primo));
        Assert.Equal([$"evento {Evento(1)}", $"pagamento {pagamento}"], Decisioni(await Leggi(bruno)).Take(2));

        // La decisione di uno vale per tutti.
        var vicina = primo["decisioni"]![1]!["evento"]!;
        await bruno.Ok(HttpMethod.Post, $"/v1/eventi/{Id(vicina)}/conferma", etag: Etag(vicina));
        await bruno.Ok(HttpMethod.Post, $"/v1/pagamenti/{pagamento}/scarta", etag: Etag(primo["decisioni"]![2]!["pagamento"]));
        Assert.Equal([$"evento {Evento(3)}", $"evento {Evento(0)}", $"contenuto {daVerificare}", $"evento {Evento(2)}"], Decisioni(await Leggi(anna)));

        // Nel cestino porta con sé le sue proposte.
        await anna.Ok(HttpMethod.Delete, $"/v1/contenuti/{contenutoId}?eliminaCollegati=true");
        Assert.Equal([$"contenuto {daVerificare}"], Decisioni(await Leggi(anna)));
        Assert.NotEqual(mia, brunoId);
    }

    [Fact]
    public async Task Oltre_venti_decisioni_si_dice_quante_ne_restano()
    {
        var scena = await Scena.NuovoNucleo(ambiente);
        for (var i = 0; i < 23; i++)
        {
            await scena.Pronto($"Scansione {i}", ["x"], c => c with { Stato = StatoContenuto.DaVerificare });
        }

        var briefing = await Leggi(scena.Anna);
        Assert.Equal((20, 3), (briefing["decisioni"]!.AsArray().Count, (int)briefing["altreDecisioni"]!));
    }

    [Fact] // F-HOM-02
    public async Task Agenda_e_pagamenti_guardano_i_giorni_giusti()
    {
        var scena = await Scena.NuovoNucleo(ambiente);
        var (anna, mia) = (scena.Anna, scena.Chi.Membro!.Id);
        Task<JsonObject> Evento(int giorno, object? altro = null, string? fine = null) => anna.Crea(
            "/v1/eventi", new { titolo = "x", giorno = Fra(giorno), giornoFine = fine, ora = "10:00", oraFine = fine is null ? null : "11:00", personeIds = altro ?? Array.Empty<string>() });
        Task<JsonObject> Pagamento(int giorno, string[]? persone = null) => anna.Crea(
            "/v1/pagamenti", new { fornitore = "x", importoCentesimi = 100, areaId = "area-casa", scadenza = Fra(giorno), personeIds = persone ?? [] });

        await Evento(-1);
        await Evento(2);
        var (domani, oggi, incorso, mio) = (await Evento(1), await Evento(0), await Evento(-2, fine: Fra(0)), await Evento(1, new[] { mia }));
        var (settimo, ritardo, suo, pagato) = (await Pagamento(7), await Pagamento(-20), await Pagamento(5, [mia]), await Pagamento(1));
        await Pagamento(8);
        await anna.Crea("/v1/pagamenti", new { fornitore = "x", importoCentesimi = 100, areaId = "area-casa" });
        await anna.Ok(HttpMethod.Put, $"/v1/pagamenti/{Id(pagato)}/pagato", new { membroId = mia, giorno = Fra(0) }, etag: Etag(pagato));

        var briefing = await Leggi(anna);
        Assert.Equal([Id(mio), Id(incorso), Id(oggi), Id(domani)], Ids(briefing, "agenda"));
        Assert.Equal([Id(suo), Id(ritardo), Id(settimo)], Ids(briefing, "pagamenti"));
        Assert.Equal([false, true, false], briefing["pagamenti"]!.AsArray().Select(p => (bool)p!["inRitardo"]!));
        Assert.Empty(briefing["decisioni"]!.AsArray());
    }

    [Fact] // F-HOM-02: il numero è quello che si trova aprendo l'elenco
    public async Task Le_novita_corrispondono_all_elenco_di_chi_legge()
    {
        var scena = await Scena.NuovoNucleo(ambiente);
        var anna = scena.Anna;
        var (bruno, brunoId) = await ambiente.Aggiungi(anna);
        var (carla, carlaId) = await ambiente.Aggiungi(anna, "Carla");
        var ieri = Roma.InizioDi(Oggi.AddDays(-1));
        Contenuto Da(Contenuto c, string autore, DateTimeOffset quando, StatoContenuto stato = StatoContenuto.Pronto, bool cestino = false, params string[] aree) =>
            c with { CreatoDa = autore, CreatoIl = quando, Stato = stato, EliminatoIl = cestino ? quando : null, AreeIds = aree };

        await scena.Pronto("a", ["x"], c => Da(c, brunoId, ieri, aree: ["area-casa"]));
        await scena.Pronto("b", ["x"], c => Da(c, brunoId, ieri.AddHours(5), StatoContenuto.InElaborazione));
        await scena.Pronto("c", ["x"], c => Da(c, brunoId, ieri.AddHours(6), StatoContenuto.Errore, aree: ["area-auto", "area-casa"]));
        await scena.Pronto("d", ["x"], c => Da(c, brunoId, ieri.AddMilliseconds(-1)));
        await scena.Pronto("e", ["x"], c => Da(c, brunoId, ieri.AddHours(7), StatoContenuto.InCaricamento));
        await scena.Pronto("f", ["x"], c => Da(c, brunoId, ieri.AddHours(7), cestino: true));
        await scena.Pronto("g", ["x"]);
        var sola = await scena.Pronto("h", ["x"], c => Da(c, carlaId, ieri.AddHours(8)) with { DataDocumento = new DateOnly(2020, 1, 1) });

        var attese = new (Persona Chi, string Autori)[] { (anna, $"{carlaId} {brunoId}"), (bruno, $"{scena.Chi.Membro!.Id} {carlaId}"), (carla, $"{scena.Chi.Membro!.Id} {brunoId}") };
        foreach (var (chi, autori) in attese)
        {
            var novita = (await Leggi(chi))["novita"]!.AsArray();
            Assert.Equal(autori, string.Join(' ', novita.Select(n => (string)n!["autore"]!["membroId"]!)));
            foreach (var n in novita)
            {
                var elenco = (await chi.Ok(HttpMethod.Get, $"/v1/contenuti?autoreId={(string)n!["autore"]!["membroId"]!}&aggiuntiDal={(string)n["dal"]!}"))["voci"]!.AsArray();
                Assert.Equal((int)n["quanti"]!, elenco.Count);
                Assert.Equal(elenco.Count == 1 ? Id(elenco[0]) : null, (string?)n["contenutoId"]);
            }
        }

        var diAnna = (await Leggi(anna))["novita"]!.AsArray();
        Assert.Equal((sola, 1, "Carla"), ((string)diAnna[0]!["contenutoId"]!, (int)diAnna[0]!["quanti"]!, (string)diAnna[0]!["autore"]!["nome"]!));
        Assert.Equal((3, Fra(-1), "area-casa,area-auto"), ((int)diAnna[1]!["quanti"]!, (string)diAnna[1]!["dal"]!, string.Join(',', diAnna[1]!["areeIds"]!.AsArray().Select(a => (string)a!))));

        // Il proprio caricamento lo vede solo chi lo sta facendo.
        Assert.Equal(4, (await bruno.Ok(HttpMethod.Get, $"/v1/contenuti?autoreId={brunoId}&aggiuntiDal={Fra(-1)}"))["voci"]!.AsArray().Count);
    }

    [Fact]
    public async Task Per_autore_e_giorno_si_filtra_solo_nel_proprio_nucleo()
    {
        var (scena, altrove) = (await Scena.NuovoNucleo(ambiente), await Scena.NuovoNucleo(ambiente));
        await altrove.Pronto("Loro", ["x"]);
        await Proponi(altrove, [Festa(giorno: Fra(1))], [Bolletta(scadenza: Fra(1))]);
        await altrove.Anna.Crea("/v1/eventi", new { titolo = "Loro", giorno = Fra(0) });
        await altrove.Anna.Crea("/v1/pagamenti", new { fornitore = "x", importoCentesimi = 100, areaId = "area-casa", scadenza = Fra(0) });

        Assert.Empty(await scena.Elenco($"autoreId={altrove.Chi.Membro!.Id}"));
        var briefing = await Leggi(scena.Anna);
        Assert.All(["decisioni", "agenda", "pagamenti", "novita"], s => Assert.Empty(briefing[s]!.AsArray()));
        foreach (var filtro in new[] { "autoreId=x", "aggiuntiDal=ieri", "aggiuntiDal=0001-01-01" })
        {
            await scena.Anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Get, $"/v1/contenuti?{filtro}");
        }
    }

    [Fact] // SPEC 10
    public async Task Si_prepara_alle_sei_e_cambia_solo_se_cambiano_i_dati()
    {
        await using var scena = await Scena.Prepara("foresta-prove-briefing");
        var (orologio, anna) = (scena.Ambiente.Orologio, scena.Anna);
        var (_, brunoId) = await scena.Ambiente.Aggiungi(anna);
        await anna.Crea("/v1/famiglia/membri", new { nome = "Giulia", colore = "sole" });
        var servizio = scena.Ambiente.Services.GetRequiredService<ServizioBriefing>();
        async Task<BriefingPreparato?> Salvato(string membroId) =>
            (await scena.Ambiente.Deposito.Leggi<BriefingPreparato>(membroId, BriefingPreparato.IdDi(Roma.Giorno(orologio.GetUtcNow())), Annulla))?.Valore;

        async Task Alle(int ora)
        {
            var domani = Roma.Giorno(orologio.GetUtcNow()).AddDays(1);
            orologio.Avanza(Roma.InizioDi(domani) + TimeSpan.FromHours(ora) - orologio.GetUtcNow());
            await anna.Accedi();
        }

        await Alle(5);
        Assert.Equal(0, (await servizio.PreparaTutti(Annulla)).Preparati);
        Assert.Null(await Salvato(brunoId));

        // Il job delle sei non è partito: lo recupera quello delle nove.
        await Alle(9);
        var esito = await servizio.PreparaTutti(Annulla);
        Assert.Empty(esito.Falliti);
        Assert.InRange(esito.Preparati, 2, int.MaxValue);
        Assert.NotNull(await Salvato(brunoId));
        Assert.Equal(0, (await servizio.PreparaTutti(Annulla)).Preparati);

        var preparato = (string)(await Leggi(anna))["preparatoIl"]!;
        orologio.Avanza(TimeSpan.FromMinutes(5));
        Assert.Equal(preparato, (string)(await Leggi(anna))["preparatoIl"]!);
        await anna.Crea("/v1/eventi", new { titolo = "Nuovo", giorno = Roma.Giorno(orologio.GetUtcNow()).ToString("yyyy-MM-dd") });
        var dopo = await Leggi(anna);
        Assert.NotEqual(preparato, (string)dopo["preparatoIl"]!);
        Assert.Single(dopo["agenda"]!.AsArray());
        Assert.Equal((string)dopo["preparatoIl"]!, (string)(await Leggi(anna))["preparatoIl"]!);

        // Nel database non resta nulla di ciò che dicono le voci.
        Assert.DoesNotContain("Nuovo", System.Text.Json.JsonSerializer.Serialize(await Salvato(scena.Chi.Membro!.Id)));
    }

    [Fact]
    public async Task Due_letture_insieme_non_si_disturbano()
    {
        var scena = await Scena.NuovoNucleo(ambiente);
        await scena.Anna.Crea("/v1/eventi", new { titolo = "x", giorno = Fra(0) });
        var letti = await Task.WhenAll(Enumerable.Range(0, 6).Select(_ => Leggi(scena.Anna)));
        Assert.All(letti, b => Assert.Single(b["agenda"]!.AsArray()));
    }
}
