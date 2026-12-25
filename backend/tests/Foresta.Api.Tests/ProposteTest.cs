using System.Net;
using System.Text.Json.Nodes;
using Foresta.Application;
using Foresta.Domain;
using Microsoft.Extensions.DependencyInjection;
using static Foresta.Api.Tests.AgendaTest;

namespace Foresta.Api.Tests;

/// <summary>
/// Le proposte del worker e la sorte di ciò che nasce da un contenuto (F-CAL-03, F-PAG-02, F-ELI-02). Il job vede tutti
/// i nuclei e l'orologio va avanti: un ambiente a parte per ogni prova.
/// </summary>
public class ProposteTest
{
    private const string Database = "foresta-prove-proposte";

    private static CancellationToken Annulla => TestContext.Current.CancellationToken;

    private static string Etag(JsonNode? nodo) => (string)nodo!["etag"]!;

    private static string Id<T>(string contenutoId, int n = 0) where T : VoceAgenda => ServizioProposte.IdDi<T>(contenutoId, n);

    private static async Task<T?> Letta<T>(Scena scena, string id) where T : VoceAgenda => (await scena.Ambiente.Deposito.Leggi<T>(scena.FamigliaId, id, Annulla))?.Valore;

    private static Task<EsitoProposte> Allinea(Scena scena, string contenutoId, PropostaEvento[] eventi, params PropostaPagamento[] pagamenti) =>
        scena.Ambiente.Services.GetRequiredService<ServizioProposte>().Allinea(scena.FamigliaId, contenutoId, eventi, pagamenti, Annulla);

    /// <summary>`stato titolo` delle voci non eliminate, in ordine di titolo.</summary>
    private static async Task<string[]> Eventi(Scena scena, string contenutoId) =>
        [.. (await scena.Ambiente.Services.GetRequiredService<IRicercaAgenda>().Di<Evento>(scena.FamigliaId, contenutoId, Annulla))
            .Where(e => e.Valore.EliminatoIl is null).Select(e => $"{e.Valore.Stato} {e.Valore.Titolo}").Order()];

    private static async Task Decidi(Scena scena, string contenutoId, int n, string azione)
    {
        var percorso = $"{AgendaTest.Eventi}/{Id<Evento>(contenutoId, n)}";
        await scena.Anna.Ok(HttpMethod.Post, $"{percorso}/{azione}", etag: Etag(await scena.Anna.Ok(HttpMethod.Get, percorso)));
    }

    /// <summary>Porta l'orologio avanti di quei giorni, alla prossima ora in cui il job pulisce.</summary>
    private static async Task<EsitoPulizia> JobDopo(Scena scena, int giorni)
    {
        var adesso = Roma.Locale(scena.Ambiente.Orologio.GetUtcNow());
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromDays(giorni) + TimeSpan.FromHours((12 - adesso.Hour + 24) % 24));
        var esito = await scena.Job();
        Assert.Empty(esito.Falliti);
        await scena.Anna.Accedi();
        return esito;
    }

    [Fact]
    public async Task Rielaborare_non_crea_doppioni_e_non_cambia_cio_che_e_uguale()
    {
        await using var scena = await Scena.Prepara(Database);
        var id = await scena.Pronto("Avviso", ["x"]);
        Assert.Equal(new EsitoProposte(3, 0, 0, 0), await Allinea(scena, id, [Festa("Uno"), Festa("Due")], Bolletta()));
        var prima = await scena.Ambiente.Deposito.Leggi<Evento>(scena.FamigliaId, Id<Evento>(id), Annulla);
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromHours(1));
        Assert.Equal(new EsitoProposte(0, 0, 0, 0), await Allinea(scena, id, [Festa("Uno"), Festa("Due")], Bolletta()));
        Assert.Equal(prima!.Etag, (await scena.Ambiente.Deposito.Leggi<Evento>(scena.FamigliaId, Id<Evento>(id), Annulla))!.Etag);

        // Non toccate da nessuno: valgono le ultime. Quella che non c'è più si ritira, e se ricompare torna.
        Assert.Equal(new EsitoProposte(0, 2, 1, 0), await Allinea(scena, id, [Festa("Uno", "2027-01-25")], Bolletta(9000)));
        Assert.Equal(["Proposto Uno"], await Eventi(scena, id));
        Assert.Equal(new DateOnly(2027, 1, 25), (await Letta<Evento>(scena, Id<Evento>(id)))!.Giorno);
        Assert.Equal(9000, (await Letta<Pagamento>(scena, Id<Pagamento>(id)))!.ImportoCentesimi);
        await Allinea(scena, id, [Festa("Uno", "2027-01-25"), Festa("Due")], Bolletta(9000));
        Assert.Equal(["Proposto Due", "Proposto Uno"], await Eventi(scena, id));

        // Due esecuzioni insieme.
        var altro = await scena.Pronto("Altro", ["x"]);
        await Task.WhenAll(Allinea(scena, altro, [Festa("Uno"), Festa("Due")], Bolletta()), Allinea(scena, altro, [Festa("Uno"), Festa("Due")], Bolletta()));
        Assert.Equal(["Proposto Due", "Proposto Uno"], await Eventi(scena, altro));
    }

    [Fact] // F-CAT-05, F-HOM-05
    public async Task Rielaborare_rispetta_cio_che_hanno_scelto_le_persone()
    {
        await using var scena = await Scena.Prepara(Database);
        PropostaEvento[] proposte = [Festa("Confermata"), Festa("Scartata"), Festa("Eliminata"), Festa("Modificata"), Festa("Riproposta"), Festa("Libera")];
        var id = await Proponi(scena, proposte, []);
        await Decidi(scena, id, 0, "conferma");
        await Decidi(scena, id, 1, "scarta");
        await scena.Anna.Ok(HttpMethod.Delete, $"{AgendaTest.Eventi}/{Id<Evento>(id, 2)}");
        var modificata = $"{AgendaTest.Eventi}/{Id<Evento>(id, 3)}";
        await scena.Anna.Ok(HttpMethod.Patch, modificata, new { titolo = "Mia", giorno = "2027-02-02" }, etag: Etag(await scena.Anna.Ok(HttpMethod.Get, modificata)));
        await Decidi(scena, id, 4, "scarta");
        await Decidi(scena, id, 4, "riproponi");
        string[] attesi = ["Confermato Confermata", "Proposto Libera", "Proposto Mia", "Proposto Riproposta", "Scartato Scartata"];

        await Allinea(scena, id, proposte);
        Assert.Equal(attesi, await Eventi(scena, id));

        // Lo stesso evento detto con altre parole, allo stesso posto.
        await Allinea(scena, id, [.. proposte.Select(p => p with { Dati = p.Dati with { Titolo = $"{p.Dati.Titolo} bis" } })]);
        Assert.Equal(attesi.Select(a => a.Replace("Libera", "Libera bis")), await Eventi(scena, id));

        // In un altro giorno: quella che nessuno ha toccato si sposta, accanto alle altre ne nasce una nuova.
        await Allinea(scena, id, [.. proposte.Select(p => p with { Dati = p.Dati with { Giorno = new DateOnly(2027, 3, 3) } })]);
        Assert.Equal(
            attesi.Concat(["Proposto Confermata", "Proposto Eliminata", "Proposto Modificata", "Proposto Riproposta", "Proposto Scartata"]).Order(), await Eventi(scena, id));

        // Scivolati di un posto perché ce n'è uno nuovo in cima: quelli di prima restano loro.
        PropostaEvento[] conNuovo = [Festa("Nuova"), .. proposte];
        await Allinea(scena, id, conNuovo);
        Assert.Equal(attesi.Append("Proposto Nuova").Order(), await Eventi(scena, id));
        Assert.Equal(new EsitoProposte(0, 0, 0, 0), await Allinea(scena, id, conNuovo));

        // Senza più nulla nel testo si ritirano solo quelle che nessuno ha toccato.
        await Allinea(scena, id, []);
        Assert.Equal(["Confermato Confermata", "Proposto Mia", "Proposto Riproposta", "Scartato Scartata"], await Eventi(scena, id));
    }

    [Theory] // F-CAL-03: una riunione scartata non nasconde la successiva, ma la stessa non torna
    [InlineData("scarta")]
    [InlineData("conferma")]
    [InlineData("elimina")]
    [InlineData("cancella")]
    public async Task Un_evento_gia_deciso_nasconde_solo_se_stesso(string azione)
    {
        await using var scena = await Scena.Prepara(Database);
        var id = await Proponi(scena, [Festa("Riunione di classe", "2027-05-10"), Festa("Riunione di classe", "2027-05-17")], []);
        foreach (var i in new[] { 0, 1 })
        {
            if (azione is "elimina" or "cancella")
            {
                await scena.Anna.Ok(HttpMethod.Delete, $"{AgendaTest.Eventi}/{Id<Evento>(id, i)}");
            }
            else
            {
                await Decidi(scena, id, i, azione);
            }
        }

        if (azione == "cancella")
        {
            await JobDopo(scena, 31);
            Assert.Equal("", (await Letta<Evento>(scena, Id<Evento>(id)))!.Titolo);
        }

        async Task Nuovi(int quanti, params PropostaEvento[] eventi)
        {
            await Allinea(scena, id, eventi);
            Assert.Equal(quanti, (await Eventi(scena, id)).Count(e => e.StartsWith("Proposto", StringComparison.Ordinal)));
        }

        // Stesso giorno e stesso titolo, anche con un'altra ora, scambiati di posto o detti con altre parole.
        await Nuovi(0, Festa("Riunione di classe", "2027-05-17") is var spostata ? spostata with { Dati = spostata.Dati with { Ora = new TimeOnly(9, 15) } } : spostata);
        await Nuovi(0, Festa("Riunioni con le maestre", "2027-05-10"), Festa("Classe: riunione", "2027-05-17"));

        // Un altro giorno, o un'altra cosa nello stesso giorno.
        await Nuovi(1, Festa("Riunione di classe", "2027-05-17"), Festa("Riunione di classe", "2027-05-24"));
        await Nuovi(1, Festa("Saggio di danza", "2027-05-10"), Festa("Riunione di classe", "2027-05-17"));
        await Nuovi(1, Festa("Saggio di 10 bambini", "2027-05-10"));
    }

    [Fact] // F-CAL-03: due cose diverse possono avere lo stesso giorno, fuori posto non basta
    public async Task Lo_stesso_giorno_si_cerca_solo_al_proprio_posto()
    {
        await using var scena = await Scena.Prepara(Database);
        var id = await Proponi(scena, [Festa("Gita", "2027-05-10"), Festa("Saggio", "2027-05-11")], []);
        Assert.Equal(new EsitoProposte(1, 0, 2, 0), await Allinea(scena, id, [Festa("Recita", "2027-05-11")]));
        Assert.Equal(["Proposto Recita"], await Eventi(scena, id));
    }

    [Fact] // F-CAL-03, F-PAG-02: ciò che era deciso non fa sparire una voce diversa che ne ha preso il posto.
    public async Task Una_voce_diversa_non_sparisce_al_posto_di_una_gia_decisa()
    {
        await using var scena = await Scena.Prepara(Database);
        var id = await Proponi(scena, [Festa("Scartata"), Festa("Eliminata"), Festa("Libera")], [Bolletta()]);
        await Decidi(scena, id, 0, "scarta");
        await scena.Anna.Ok(HttpMethod.Delete, $"{AgendaTest.Eventi}/{Id<Evento>(id, 1)}");
        var pagamento = $"{Pagamenti}/{Id<Pagamento>(id)}";
        await scena.Anna.Ok(HttpMethod.Post, $"{pagamento}/scarta", etag: Etag(await scena.Anna.Ok(HttpMethod.Get, pagamento)));

        PropostaEvento[] diversi = [Festa("Gita", "2027-05-01"), Festa("Saggio", "2027-05-02"), Festa("Recita", "2027-05-03")];
        Assert.Equal(new EsitoProposte(4, 0, 1, 0), await Allinea(scena, id, diversi, Bolletta(5000, "Acqua Inventata")));
        string[] attesi = ["Proposto Gita", "Proposto Recita", "Proposto Saggio", "Scartato Scartata"];
        Assert.Equal(attesi, await Eventi(scena, id));
        Assert.Equal(new EsitoProposte(0, 0, 0, 0), await Allinea(scena, id, diversi, Bolletta(5000, "Acqua Inventata")));

        // Solo l'importo o solo il fornitore: è lo stesso pagamento, già scartato.
        foreach (var simile in new[] { Bolletta(9000), Bolletta(fornitore: "Energia Fornitore") })
        {
            await Allinea(scena, id, diversi, simile);
            Assert.DoesNotContain(await scena.Ambiente.Services.GetRequiredService<IRicercaAgenda>().Di<Pagamento>(scena.FamigliaId, id, Annulla), p => p.Valore is { DaDecidere: true, EliminatoIl: null });
        }

        // Stesso giorno di quella scartata, con un altro titolo; e lo stesso titolo in un altro giorno.
        var altro = await Proponi(scena, [Festa("Festa", "2027-01-10")], []);
        await Decidi(scena, altro, 0, "scarta");
        await Allinea(scena, altro, [Festa("Riunione", "2027-01-10"), Festa("Festa", "2027-01-11")]);
        Assert.Equal(["Proposto Festa", "Proposto Riunione", "Scartato Festa"], await Eventi(scena, altro));

        // Anche al posto di una cancellata in modo definitivo, di cui resta solo il segno.
        await JobDopo(scena, 31);
        Assert.Equal("", (await Letta<Evento>(scena, Id<Evento>(id, 1)))!.Titolo);
        await Allinea(scena, id, [Festa("Zero", "2027-06-01"), Festa("Uno", "2027-06-02"), Festa("Eliminata")]);
        Assert.Equal(["Proposto Uno", "Proposto Zero", "Scartato Scartata"], await Eventi(scena, id));

        // Il massimo, tutte diverse da quelle di prima: una sola transazione.
        PropostaEvento[] Tante(string nome, int mese) => [.. Enumerable.Range(0, ServizioProposte.Massimo).Select(i => Festa($"{nome} {i}", $"2027-{mese:00}-{(i % 28) + 1:00}"))];
        var pieno = await Proponi(scena, Tante("Prima", 7), []);
        Assert.Equal(new EsitoProposte(50, 0, 50, 0), await Allinea(scena, pieno, Tante("Dopo", 8)));
    }

    [Fact] // SPEC 8.6
    public async Task Valori_impossibili_e_riferimenti_sconosciuti_non_entrano()
    {
        await using var scena = await Scena.Prepara(Database);
        var id = await scena.Pronto("Avviso", ["x"]);
        var esito = await Allinea(
            scena, id,
            [
                Festa(" "), Festa("Fuori", "1800-01-01"),
                Festa("Buona\u202E\nqui") is var buona ? buona with { Dati = buona.Dati with { PersoneIds = ["ignoto", scena.Chi.Membro!.Id], AreeIds = ["area-inesistente", "area-scuola"] }, Citazione = new string('x', 900) } : buona,
            ],
            Bolletta(0), Bolletta() with { Valuta = "euro" },
            Bolletta() is var b ? b with { Dati = b.Dati with { AreaId = "area-inesistente", Pagato = new DatiPagato() }, DataDocumento = new DateOnly(2199, 1, 1) } : b);
        Assert.Equal(new EsitoProposte(2, 0, 0, 4), esito);
        var evento = (await Letta<Evento>(scena, Id<Evento>(id, 2)))!;
        Assert.Equal(("Buona qui", 500), (evento.Titolo, evento.Citazione!.Length));
        Assert.Equal([scena.Chi.Membro!.Id], evento.PersoneIds);
        Assert.Equal(["area-scuola"], evento.AreeIds);
        var pagamento = (await Letta<Pagamento>(scena, Id<Pagamento>(id, 2)))!;
        Assert.Equal((StatoPagamento.Proposto, "area-altro", null), (pagamento.Stato, pagamento.AreaId, pagamento.DataDocumento));
    }

    [Fact] // F-ELI-02
    public async Task Un_contenuto_eliminato_mentre_si_propone_non_lascia_proposte_visibili()
    {
        await using var scena = await Scena.Prepara(Database);
        var nelCestino = await scena.Pronto("Avviso", ["x"]);
        scena.Ambiente.Deposito.DopoScrittura = (typeof(Evento), () => scena.Ambiente.Cambia(scena.FamigliaId, nelCestino, c => c.Elimina("M", scena.Ambiente.Orologio.GetUtcNow())));
        await Allinea(scena, nelCestino, [Festa()], Bolletta());
        Assert.Empty(await Eventi(scena, nelCestino));
        Assert.Null(await Letta<Pagamento>(scena, Id<Pagamento>(nelCestino)));
        await scena.Anna.Ok(HttpMethod.Post, $"/v1/contenuti/{nelCestino}/ripristina");
        Assert.Equal(["Proposto Festa della scuola"], await Eventi(scena, nelCestino));

        await scena.Anna.Ok(HttpMethod.Delete, $"/v1/contenuti/{nelCestino}");
        Assert.Equal(new EsitoProposte(0, 0, 0, 0), await Allinea(scena, nelCestino, [Festa("Altra")]));
        await scena.Anna.Ok(HttpMethod.Delete, "/v1/cestino");
        await Allinea(scena, nelCestino, [Festa()]);
        Assert.Null(await Letta<Evento>(scena, Id<Evento>(nelCestino)));
    }

    [Fact] // F-ELI-02
    public async Task Ripetere_dopo_l_eliminazione_nasconde_cio_che_era_rimasto()
    {
        await using var scena = await Scena.Prepara(Database);
        var id = await scena.Pronto("Avviso", ["x"]);
        scena.Ambiente.Deposito.PrimaDiScrivere = (typeof(Evento), async () =>
        {
            await scena.Anna.Ok(HttpMethod.Delete, $"/v1/contenuti/{id}");
            scena.Ambiente.Deposito.ScrittureRimaste = 0;
        }
        );
        await Assert.ThrowsAnyAsync<Exception>(() => Allinea(scena, id, [Festa()]));
        scena.Ambiente.Deposito.ScrittureRimaste = int.MaxValue;
        Assert.Equal(["Proposto Festa della scuola"], await Eventi(scena, id));
        await Allinea(scena, id, [Festa()]);
        Assert.Empty(await Eventi(scena, id));
    }

    [Fact] // F-IMP-05
    public async Task Chi_viene_rimosso_mentre_si_propone_non_resta_tra_le_persone()
    {
        await using var scena = await Scena.Prepara(Database);
        var luca = (string)(await scena.Anna.Crea("/v1/famiglia/membri", new { nome = "Luca", colore = "sole" }))["id"]!;
        var id = await scena.Pronto("Avviso", ["x"]);
        scena.Ambiente.Deposito.PrimaDiScrivere = (typeof(Evento), () => scena.Anna.Ok(HttpMethod.Delete, $"/v1/famiglia/membri/{luca}"));
        await Allinea(scena, id, [Festa() with { Dati = Festa().Dati with { PersoneIds = [scena.Chi.Membro!.Id, luca] } }]);
        Assert.Equal([scena.Chi.Membro!.Id], (await Letta<Evento>(scena, Id<Evento>(id)))!.PersoneIds);
    }

    [Fact] // F-ELI-01, F-ELI-02
    public async Task Una_proposta_ripristinata_mentre_si_elimina_il_contenuto_segue_il_contenuto()
    {
        await using var scena = await Scena.Prepara(Database);
        var id = await Proponi(scena, [Festa()], []);
        var percorso = $"{AgendaTest.Eventi}/{Id<Evento>(id)}";
        await scena.Anna.Ok(HttpMethod.Delete, percorso);
        scena.Ambiente.Deposito.PrimaDiScrivere = (typeof(Evento), () => scena.Anna.Ok(HttpMethod.Delete, $"/v1/contenuti/{id}"));
        Assert.NotNull((await scena.Anna.Ok(HttpMethod.Post, $"{percorso}/ripristina"))["eliminatoIl"]);
        Assert.Empty(await Eventi(scena, id));
        await scena.Anna.Ok(HttpMethod.Post, $"/v1/contenuti/{id}/ripristina");
        Assert.Equal(["Proposto Festa della scuola"], await Eventi(scena, id));
    }

    [Fact] // F-ELI-02, F-ELI-05
    public async Task Svuotare_il_cestino_toglie_le_proposte_e_lascia_i_confermati_senza_riferimento()
    {
        await using var scena = await Scena.Prepara(Database);
        var anna = scena.Anna;
        var id = await Proponi(scena, [Festa("Confermata"), Festa("Proposta"), Festa("Scartata")], [Bolletta()]);
        await Decidi(scena, id, 0, "conferma");
        await Decidi(scena, id, 2, "scarta");
        Assert.True((await Letta<Evento>(scena, Id<Evento>(id))) is { Impronta.Count: 3, Parole.Count: 1 });
        var aMano = await anna.Crea(Pagamenti, new { causale = "Mia", importoCentesimi = 5, areaId = "area-casa", pagato = new { } });
        aMano = await anna.Ok(HttpMethod.Put, $"{Pagamenti}/{aMano["id"]}/ricevuta", new { contenutoId = id }, etag: Etag(aMano));

        var conCollegati = await Proponi(scena, [Festa("Insieme")], []);
        await Decidi(scena, conCollegati, 0, "conferma");
        await anna.Ok(HttpMethod.Delete, $"/v1/contenuti/{id}");
        await anna.Ok(HttpMethod.Delete, $"/v1/contenuti/{conCollegati}?eliminaCollegati=true");
        await anna.Ok(HttpMethod.Delete, "/v1/cestino");

        var confermata = await anna.Ok(HttpMethod.Get, $"{AgendaTest.Eventi}/{Id<Evento>(id)}");
        Assert.Equal(("confermato", "Confermata", "2027-01-20"), ((string)confermata["stato"]!, (string)confermata["titolo"]!, (string)confermata["giorno"]!));
        Assert.True(confermata["provenienza"] is null && confermata["eliminatoIl"] is null && confermata["decisione"] is not null);

        // Finché il contenuto c'era, le impronte servivano a non riproporre: adesso non resta nulla di ciò che diceva.
        var sciolto = (await Letta<Evento>(scena, Id<Evento>(id)))!;
        Assert.True(sciolto is { Citazione: null, ContenutoId: null, Impronta.Count: 0, Parole.Count: 0 });
        foreach (var sparito in new[] { Id<Evento>(id, 1), Id<Evento>(id, 2), Id<Evento>(conCollegati) })
        {
            Assert.Null(await Letta<Evento>(scena, sparito));
        }

        Assert.Null(await Letta<Pagamento>(scena, Id<Pagamento>(id)));
        var dopo = await anna.Ok(HttpMethod.Get, $"{Pagamenti}/{aMano["id"]}");
        Assert.True(dopo["ricevuta"] is null && (string)dopo["stato"]! == "pagato");
    }

    [Theory] // F-ELI-02, F-ELI-04: la richiesta muore dopo ogni possibile scrittura.
    [InlineData(false)]
    [InlineData(true)]
    public async Task Un_eliminazione_interrotta_si_completa_ripetendola_o_con_il_job(bool conIlJob)
    {
        await using var scena = await Scena.Prepara(Database);
        for (var scritture = 0; scritture < 6; scritture++)
        {
            await scena.Anna.Accedi();
            var id = await Proponi(scena, [Festa("Proposta"), Festa("Confermata")], [Bolletta()]);
            await Decidi(scena, id, 1, "conferma");
            var percorso = $"/v1/contenuti/{id}";
            await Interrotta(HttpMethod.Delete, $"{percorso}?eliminaCollegati=true", scritture);
            if (scritture == 0)
            {
                Assert.Equal(["Confermato Confermata", "Proposto Proposta"], await Eventi(scena, id));
                continue;
            }

            Assert.NotNull((await scena.Leggi(id)).EliminatoIl);
            await Riprendi(HttpMethod.Delete, percorso);
            Assert.Empty(await Eventi(scena, id));
            Assert.NotNull((await Letta<Pagamento>(scena, Id<Pagamento>(id)))!.EliminatoIl);

            await Interrotta(HttpMethod.Post, $"{percorso}/ripristina", scritture);
            await Riprendi(HttpMethod.Post, $"{percorso}/ripristina");
            Assert.Equal(["Confermato Confermata", "Proposto Proposta"], await Eventi(scena, id));
            Assert.Null((await Letta<Pagamento>(scena, Id<Pagamento>(id)))!.EliminatoIl);

            await scena.Anna.Ok(HttpMethod.Delete, percorso);
            await Interrotta(HttpMethod.Delete, "/v1/cestino", scritture);
            scena.Ambiente.Orologio.Avanza(TimeSpan.FromMinutes(11));
            Assert.Empty((await scena.Job()).Falliti);
            Assert.Null(await Letta<Evento>(scena, Id<Evento>(id)));
            Assert.Null((await Letta<Evento>(scena, Id<Evento>(id, 1)))!.ContenutoId);
            Assert.Null(await Letta<Pagamento>(scena, Id<Pagamento>(id)));
        }

        async Task Interrotta(HttpMethod metodo, string percorso, int scritture)
        {
            scena.Ambiente.Deposito.ScrittureRimaste = scritture;
            await scena.Anna.Invia(metodo, percorso);
            scena.Ambiente.Deposito.ScrittureRimaste = int.MaxValue;
        }

        async Task Riprendi(HttpMethod metodo, string percorso)
        {
            if (conIlJob)
            {
                scena.Ambiente.Orologio.Avanza(TimeSpan.FromMinutes(11));
                Assert.Empty((await scena.Job()).Falliti);
            }
            else
            {
                await scena.Anna.Ok(metodo, percorso);
            }
        }
    }

    [Fact] // F-ELI-04, F-ELI-05
    public async Task Svuotare_il_cestino_rispetta_la_scelta_di_un_eliminazione_rimasta_a_meta()
    {
        await using var scena = await Scena.Prepara(Database);
        var id = await Proponi(scena, [Festa()], []);
        await Decidi(scena, id, 0, "conferma");
        foreach (var ripristina in new[] { true, false })
        {
            scena.Ambiente.Deposito.ScrittureRimaste = 1;
            await scena.Anna.Invia(HttpMethod.Delete, $"/v1/contenuti/{id}?eliminaCollegati=true");
            if (ripristina)
            {
                // Tornato dal cestino, vale solo la scelta dell'eliminazione successiva.
                scena.Ambiente.Deposito.ScrittureRimaste = 1;
                await scena.Anna.Invia(HttpMethod.Post, $"/v1/contenuti/{id}/ripristina");
                scena.Ambiente.Deposito.ScrittureRimaste = int.MaxValue;
                await scena.Anna.Ok(HttpMethod.Delete, $"/v1/contenuti/{id}");
                Assert.Equal(["Confermato Festa della scuola"], await Eventi(scena, id));
                await scena.Anna.Ok(HttpMethod.Post, $"/v1/contenuti/{id}/ripristina");
            }
        }

        scena.Ambiente.Deposito.ScrittureRimaste = int.MaxValue;
        await scena.Anna.Ok(HttpMethod.Delete, "/v1/cestino");
        Assert.Null(await Letta<Evento>(scena, Id<Evento>(id)));
    }

    [Fact] // F-ELI-02: vince l'ultimo che ha cambiato il contenuto.
    public async Task Un_ripristino_durante_l_eliminazione_non_lascia_proposte_nascoste()
    {
        await using var scena = await Scena.Prepara(Database);
        var id = await Proponi(scena, [Festa()], [Bolletta()]);
        scena.Ambiente.Deposito.DopoScrittura = (typeof(Evento), () => scena.Anna.Ok(HttpMethod.Post, $"/v1/contenuti/{id}/ripristina"));
        await scena.Anna.Ok(HttpMethod.Delete, $"/v1/contenuti/{id}");
        Assert.Null((await scena.Leggi(id)).EliminatoIl);
        Assert.Equal(["Proposto Festa della scuola"], await Eventi(scena, id));
        Assert.Null((await Letta<Pagamento>(scena, Id<Pagamento>(id)))!.EliminatoIl);
    }

    [Fact] // F-ELI-02: anche se non c'era più nulla da concludere.
    public async Task Un_ripristino_durante_un_ricontrollo_non_lascia_proposte_nascoste()
    {
        await using var scena = await Scena.Prepara(Database);
        var id = await Proponi(scena, [Festa("A"), Festa("B")], []);
        var visibili = await scena.Ambiente.Services.GetRequiredService<IRicercaAgenda>().Di<Evento>(scena.FamigliaId, id, Annulla);
        await scena.Anna.Ok(HttpMethod.Delete, $"/v1/contenuti/{id}");

        // Come se il worker le avesse salvate dopo che l'eliminazione aveva finito.
        foreach (var visibile in visibili)
        {
            var nascosta = (await scena.Ambiente.Deposito.Leggi<Evento>(scena.FamigliaId, visibile.Valore.Id, Annulla))!;
            await scena.Ambiente.Deposito.Scrivi(scena.FamigliaId, [new Scrittura.Sostituisci(visibile.Valore, nascosta.Etag)], Annulla);
        }

        scena.Ambiente.Deposito.DopoScrittura = (typeof(Evento), () => scena.Anna.Ok(HttpMethod.Post, $"/v1/contenuti/{id}/ripristina"));
        await scena.Ambiente.Services.GetRequiredService<Collegati>().Allinea(scena.FamigliaId, id, Annulla);
        Assert.Equal(["Proposto A", "Proposto B"], await Eventi(scena, id));
    }

    [Theory] // F-PAG-05, F-ELI-01
    [InlineData(false)]
    [InlineData(true)]
    public async Task Ripetere_l_abbinamento_a_un_pagamento_cancellato_risponde_come_la_lettura(bool nataDaProposta)
    {
        await using var scena = await Scena.Prepara(Database);
        var anna = scena.Anna;
        string pagamento;
        if (nataDaProposta)
        {
            // Di questo resta il segno vuoto, dell'altro nulla.
            pagamento = Id<Pagamento>(await Proponi(scena, [], [Bolletta()]));
            await anna.Ok(HttpMethod.Post, $"{Pagamenti}/{pagamento}/conferma", new { esito = "da_pagare" }, etag: Etag(await anna.Ok(HttpMethod.Get, $"{Pagamenti}/{pagamento}")));
        }
        else
        {
            pagamento = (string)(await anna.Crea(Pagamenti, new { fornitore = "Fornitore Energia", importoCentesimi = 8430, areaId = "area-casa" }))["id"]!;
        }

        var ricevuta = $"{Pagamenti}/{Id<Pagamento>(await Proponi(scena, [], [Bolletta(pagato: true)]))}";
        var abbina = new { esito = "abbina", abbinaA = pagamento };
        await anna.Ok(HttpMethod.Post, $"{ricevuta}/conferma", abbina, etag: Etag(await anna.Ok(HttpMethod.Get, ricevuta)));
        await anna.Ok(HttpMethod.Delete, $"{Pagamenti}/{pagamento}");
        Assert.NotNull((await anna.Ok(HttpMethod.Post, $"{ricevuta}/conferma", abbina))["eliminatoIl"]);
        Assert.Equal(pagamento, (string)(await anna.Ok(HttpMethod.Get, ricevuta))["abbinatoA"]!);
        await JobDopo(scena, 31);
        var orfana = await anna.Ok(HttpMethod.Get, ricevuta);
        Assert.Equal(("scartato", null), ((string)orfana["stato"]!, orfana["abbinatoA"]));
        await anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Get, $"{Pagamenti}/{pagamento}");
        await anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Post, $"{ricevuta}/conferma", abbina);
    }

    [Fact] // F-ELI-01
    public async Task Dopo_trenta_giorni_gli_eliminati_spariscono_e_non_tornano()
    {
        await using var scena = await Scena.Prepara(Database);
        var anna = scena.Anna;
        var id = await Proponi(scena, [Festa("Eliminata"), Festa("Resta")], [Bolletta()]);
        var aMano = (string)(await anna.Crea(AgendaTest.Eventi, new { titolo = "A mano", giorno = "2027-01-10" }))["id"]!;
        await anna.Ok(HttpMethod.Delete, $"{AgendaTest.Eventi}/{aMano}");
        await anna.Ok(HttpMethod.Delete, $"{AgendaTest.Eventi}/{Id<Evento>(id)}");
        await anna.Ok(HttpMethod.Delete, $"{Pagamenti}/{Id<Pagamento>(id)}");

        await JobDopo(scena, 28);
        await anna.Ok(HttpMethod.Post, $"{AgendaTest.Eventi}/{aMano}/ripristina");
        await anna.Ok(HttpMethod.Delete, $"{AgendaTest.Eventi}/{aMano}");
        Assert.InRange((await JobDopo(scena, 2)).Voci, 2, int.MaxValue); // Sugli emulatori restano voci di altre volte.
        Assert.NotNull(await Letta<Evento>(scena, aMano));
        await anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Get, $"{AgendaTest.Eventi}/{Id<Evento>(id)}");
        await anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Post, $"{Pagamenti}/{Id<Pagamento>(id)}/ripristina");
        var resti = (await Letta<Evento>(scena, Id<Evento>(id)))!;
        Assert.Equal(("", null, default), (resti.Titolo, resti.Citazione, resti.Giorno));
        Assert.DoesNotContain(resti.Impronta, p => p.Contains("liminata"));

        // Il contenuto c'è ancora: rielaborarlo non la fa tornare.
        await Allinea(scena, id, [Festa("Eliminata"), Festa("Resta")], Bolletta());
        Assert.Equal(["Proposto Resta"], await Eventi(scena, id));

        // Scaduto ma non ancora cancellato dal job: è tardi lo stesso.
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromDays(31));
        await anna.Accedi();
        await anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Post, $"{AgendaTest.Eventi}/{aMano}/ripristina");
        await JobDopo(scena, 0);
        Assert.Null(await Letta<Evento>(scena, aMano));

        // Con il contenuto se ne va anche il segno rimasto.
        await anna.Ok(HttpMethod.Delete, $"/v1/contenuti/{id}");
        await JobDopo(scena, 30);
        Assert.Null(await Letta<Evento>(scena, Id<Evento>(id)));
        Assert.Null(await Letta<Pagamento>(scena, Id<Pagamento>(id)));
    }
}
