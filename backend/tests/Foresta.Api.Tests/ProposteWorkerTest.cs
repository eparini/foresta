using System.Text.Json.Nodes;
using Foresta.Application;
using Foresta.Domain;
using Microsoft.Extensions.DependencyInjection;

namespace Foresta.Api.Tests;

/// <summary>
/// Dal documento alle proposte (F-CAL-03, F-PAG-01, F-PAG-02; SPEC 8.1, passo 7): API e worker veri, modello simulato.
/// Il job vede tutti i nuclei e l'orologio va avanti: un ambiente a parte per ogni prova.
/// </summary>
public class ProposteWorkerTest
{
    private const string Database = "foresta-prove-proposte-worker";
    private const string Contenuti = "/v1/contenuti";
    private const string DueTotali = "Fattura idraulico inventato\nTotale lavori 120,00 euro\nTotale con sconto 100,00 euro";

    private static CancellationToken Annulla => TestContext.Current.CancellationToken;

    /// <summary>Un contenuto con quel testo, in coda per il worker. Le note non fanno domande, gli altri sì.</summary>
    private static async Task<string> Nuovo(Scena scena, string testo, Categoria categoria = Categoria.Nota)
    {
        var id = (string)(await scena.Anna.Crea(Contenuti, new { origine = "scritta", nota = new { testo } }))["contenuto"]!["id"]!;
        if (categoria != Categoria.Nota)
        {
            await scena.Ambiente.Cambia(scena.FamigliaId, id, c => c with { Categoria = categoria });
        }

        return id;
    }

    private static Task<EsitoLavoro> Elabora(Scena scena, string id) =>
        scena.Ambiente.Services.GetRequiredService<Elaboratore>().Elabora(new LavoroContenuto(scena.FamigliaId, id), Annulla);

    private static async Task<string> Elaborato(Scena scena, string testo, Categoria categoria = Categoria.Nota)
    {
        var id = await Nuovo(scena, testo, categoria);
        Assert.Equal((TipoEsito.Concluso, null), await Elabora(scena, id) is var e ? (e.Tipo, e.SenzaProposte) : default);
        return id;
    }

    /// <summary>Ciò che l'app mostra sotto il contenuto.</summary>
    private static async Task<string[]> Collegati(Scena scena, string id)
    {
        var collegati = (await scena.Anna.Ok(HttpMethod.Get, $"{Contenuti}/{id}"))["collegati"]!;
        return
        [
            .. collegati["eventi"]!.AsArray().Select(e => $"{e!["stato"]} {e["tipo"]} {e["giorno"]} {e["ora"] ?? "-"}{((bool)e["provenienza"]!["dataCerta"]! ? "" : "!")}"),
            .. collegati["pagamenti"]!.AsArray().Select(p => $"{p!["stato"]} {p["importoCentesimi"]} {p["scadenza"] ?? "-"}{((bool)p["provenienza"]!["dataCerta"]! ? "" : "!")}"),
        ];
    }

    private static async Task<EstrazioneContenuto?> Estrazione(Scena scena, string id) =>
        (await scena.Ambiente.Deposito.Leggi<EstrazioneContenuto>(scena.FamigliaId, EstrazioneContenuto.IdDi(id), Annulla))?.Valore;

    [Fact] // SPEC 8.1, passi 7 e 8
    public async Task Le_proposte_ci_sono_prima_che_il_contenuto_sia_pronto()
    {
        await using var scena = await Scena.Prepara(Database);
        var id = await Nuovo(scena, "Bolletta energia inventata\nFornitore: Luce Inventata\nTotale 84,30 euro\nScadenza 15 gennaio 2027\nAssemblea il 20/01/2027 alle 18.30");
        StatoContenuto? quandoNasce = null;
        scena.Ambiente.Deposito.DopoScrittura = (typeof(Pagamento), async () => quandoNasce = (await scena.Leggi(id)).Stato);
        Assert.Equal(TipoEsito.Concluso, (await Elabora(scena, id)).Tipo);
        Assert.Equal((StatoContenuto.InElaborazione, StatoContenuto.Pronto), (quandoNasce, (await scena.Leggi(id)).Stato));
        Assert.Equal(["proposto evento 2027-01-20 18:30", "proposto 8430 2027-01-15"], await Collegati(scena, id));
        Assert.Null((await Estrazione(scena, id))!.DaAllineareDal);

        var pagamento = await scena.Anna.Ok(HttpMethod.Get, $"/v1/pagamenti/{ServizioProposte.IdDi<Pagamento>(id, 0)}");
        Assert.Equal(("Luce Inventata", "area-bollette", id), ((string)pagamento["fornitore"]!, (string)pagamento["areaId"]!, (string)pagamento["provenienza"]!["fonte"]!["contenutoId"]!));

        // Rielaborato, non cambia nulla.
        await scena.Ambiente.Cambia(scena.FamigliaId, id, c => c with { Stato = StatoContenuto.InElaborazione });
        await Elabora(scena, id);
        Assert.Equal((string)pagamento["etag"]!, (string)(await scena.Anna.Ok(HttpMethod.Get, $"/v1/pagamenti/{ServizioProposte.IdDi<Pagamento>(id, 0)}"))["etag"]!);
    }

    [Fact] // F-PAG-02, SPEC 7.6
    public async Task Con_l_importo_in_dubbio_il_pagamento_nasce_con_la_risposta()
    {
        await using var scena = await Scena.Prepara(Database);
        var id = await Elaborato(scena, DueTotali, Categoria.Documento);
        var vista = await scena.Anna.Ok(HttpMethod.Get, $"{Contenuti}/{id}");
        Assert.Equal("da_verificare", (string)vista["stato"]!);
        Assert.Empty(await Collegati(scena, id));

        var domanda = vista["domandaVerifica"]!;
        var opzione = domanda["opzioni"]!.AsArray().Single(o => ((string)o!["etichetta"]!).StartsWith("100"))!;
        await scena.Anna.Ok(
            HttpMethod.Patch, $"{Contenuti}/{id}", new { rispostaVerifica = new { domandaId = (string)domanda["id"]!, opzioneId = (string)opzione["id"]! } }, etag: (string)vista["etag"]!);
        Assert.Equal(["proposto 10000 -"], await Collegati(scena, id));

        // Correggere il contenuto cambia la proposta, finché nessuno la tocca.
        await scena.Correggi(id, new { scadenza = "2027-02-01", importoCentesimi = 9000 });
        Assert.Equal(["proposto 9000 2027-02-01"], await Collegati(scena, id));
        await scena.Correggi(id, new { campiDaAzzerare = new[] { "importoCentesimi" } });
        Assert.Empty(await Collegati(scena, id));
        await scena.Correggi(id, new { importoCentesimi = 9000 });

        var percorso = $"/v1/pagamenti/{ServizioProposte.IdDi<Pagamento>(id, 0)}";
        await scena.Anna.Ok(HttpMethod.Post, $"{percorso}/conferma", new { esito = "da_pagare" }, etag: (string)(await scena.Anna.Ok(HttpMethod.Get, percorso))["etag"]!);
        await scena.Correggi(id, new { importoCentesimi = 7000 });
        Assert.Equal(["da_pagare 9000 2027-02-01"], await Collegati(scena, id));
        Assert.Equal(1, scena.Ambiente.Modello.Chiamate);
    }

    [Fact] // SPEC 8.3
    public async Task Una_nota_propone_da_controllare_e_il_testo_nuovo_propone_altro()
    {
        await using var scena = await Scena.Prepara(Database);
        var oggi = Roma.Giorno(scena.Ambiente.Orologio.GetUtcNow());
        var id = await Elaborato(scena, "Pagare la mensa, 30 oppure 35 euro, importo da pagare entro domani");
        Assert.Equal([$"proposto scadenza {oggi.AddDays(1):yyyy-MM-dd} -!"], await Collegati(scena, id));
        var evento = $"/v1/eventi/{ServizioProposte.IdDi<Evento>(id, 0)}";
        await scena.Anna.Ok(HttpMethod.Post, $"{evento}/scarta", etag: (string)(await scena.Anna.Ok(HttpMethod.Get, evento))["etag"]!);

        await scena.Correggi(id, new { testo = "Riunione dopodomani alle 18" });
        Assert.Equal(TipoEsito.Concluso, (await Elabora(scena, id)).Tipo);
        Assert.Equal([$"proposto evento {oggi.AddDays(2):yyyy-MM-dd} 18:00!"], await Collegati(scena, id));

        // Un testo senza più nulla da catalogare.
        await scena.Correggi(id, new { testo = "…" });
        Assert.Equal(TipoEsito.Concluso, (await Elabora(scena, id)).Tipo);
        Assert.Empty(await Collegati(scena, id));
    }

    [Theory] // F-PAG-02, F-CAT-05: l'evento che ripete la scadenza non torna quando qualcuno la corregge
    [InlineData("Scadenza 15/01/2027")]
    [InlineData("Da pagare entro il 15 gennaio")] // Senza anno: in dubbio, si chiede.
    public async Task Corretta_la_scadenza_quella_sbagliata_non_ricompare_tra_gli_eventi(string scritta)
    {
        await using var scena = await Scena.Prepara(Database);
        scena.Ambiente.Modello.Cambia = risposta =>
        {
            var json = JsonNode.Parse(risposta)!;
            json["pagamento"]!["scadenza"] = "2027-01-15";
            json["pagamento"]!["citazione"] = $"Totale 84,30 euro\n{scritta}";
            json["eventi"] = new JsonArray(new JsonObject { ["titolo"] = "Scadenza bolletta", ["inizio"] = "2027-01-15", ["interaGiornata"] = true, ["citazione"] = scritta });
            return json.ToJsonString();
        };
        foreach (var (correzione, attesa) in new (object, string)[] { (new { scadenza = "2027-01-20" }, "2027-01-20"), (new { campiDaAzzerare = new[] { "scadenza" } }, "-") })
        {
            var id = await Elaborato(scena, $"Bolletta inventata\nTotale 84,30 euro\n{scritta}", Categoria.Documento);
            Assert.Single(await Collegati(scena, id));
            await scena.Correggi(id, correzione);
            Assert.Equal([$"proposto 8430 {attesa}"], await Collegati(scena, id));
        }
    }

    [Fact] // F-CAT-05
    public async Task Una_correzione_mentre_il_worker_conclude_vale_anche_per_le_proposte()
    {
        await using var scena = await Scena.Prepara(Database);
        var id = await Nuovo(scena, "Bolletta inventata\nTotale 84,30 euro");
        scena.Ambiente.Deposito.DopoScrittura = (typeof(Pagamento), () => scena.Correggi(id, new { importoCentesimi = 5000 }));
        Assert.Equal(TipoEsito.Concluso, (await Elabora(scena, id)).Tipo);
        Assert.Equal(["proposto 5000 -"], await Collegati(scena, id));

        // La seconda correzione finisce tutto mentre la prima sta per scrivere le sue proposte, ormai vecchie.
        scena.Ambiente.Deposito.PrimaDiScrivere = (typeof(Pagamento), () => scena.Correggi(id, new { importoCentesimi = 9000 }));
        await scena.Correggi(id, new { importoCentesimi = 8000 });
        Assert.Equal(["proposto 9000 -"], await Collegati(scena, id));

        // Oppure le ha appena scritte.
        scena.Ambiente.Deposito.DopoScrittura = (typeof(Pagamento), () => scena.Correggi(id, new { importoCentesimi = 7000 }));
        await scena.Correggi(id, new { importoCentesimi = 6000 });
        Assert.Equal(["proposto 7000 -"], await Collegati(scena, id));
        Assert.Null((await Estrazione(scena, id))!.DaAllineareDal);
    }

    public static TheoryData<Type, bool, bool> Superato
    {
        get
        {
            var casi = new TheoryData<Type, bool, bool>();
            foreach (var tipo in new[] { typeof(EstrazioneContenuto), typeof(Evento), typeof(Pagamento) })
            {
                casi.Add(tipo, true, false);
                casi.Add(tipo, false, false);
                casi.Add(tipo, true, true);
            }

            return casi;
        }
    }

    [Theory] // SPEC 8.1: un worker rimasto fermo mentre un altro prende il suo posto e finisce, con un altro testo
    [MemberData(nameof(Superato))]
    public async Task Un_worker_superato_non_lascia_le_sue_proposte(Type tipo, bool prima, bool ancoraInCorso)
    {
        await using var scena = await Scena.Prepara(Database);
        var id = await Nuovo(scena, "Bolletta inventata\nTotale 84,30 euro\nScadenza 15/01/2027\nAssemblea il 20/01/2027 alle 18.30");
        string[] attesi = ["proposto evento 2027-01-21 09:00", "proposto 9100 -"];
        var (altro, finito) = (Task.CompletedTask, new TaskCompletionSource());
        async Task Superalo()
        {
            await scena.Correggi(id, new { testo = "Bolletta inventata\nTotale 91,00 euro\nRiunione il 21/01/2027 alle 9.00" });
            if (ancoraInCorso)
            {
                // L'altro ha già scritto le sue proposte e si ferma prima di concludere.
                var fermo = new TaskCompletionSource();
                var riprendi = new TaskCompletionSource();
                scena.Ambiente.Deposito.DopoScrittura = (typeof(Pagamento), () =>
                {
                    fermo.SetResult();
                    return riprendi.Task;
                }
                );
                var secondo = Elabora(scena, id);
                await fermo.Task.WaitAsync(TimeSpan.FromSeconds(20), Annulla);
                altro = Concludi();
                async Task Concludi()
                {
                    await finito.Task;
                    riprendi.SetResult();
                    Assert.Equal(TipoEsito.Concluso, (await secondo).Tipo);
                }
            }
            else
            {
                Assert.Equal(TipoEsito.Concluso, (await Elabora(scena, id)).Tipo);
            }
        }

        if (prima)
        {
            scena.Ambiente.Deposito.PrimaDiScrivere = (tipo, Superalo);
        }
        else
        {
            scena.Ambiente.Deposito.DopoScrittura = (tipo, Superalo);
        }

        Assert.Equal(TipoEsito.Superato, (await Elabora(scena, id)).Tipo);
        finito.SetResult();
        await altro;
        Assert.Equal(attesi, await Collegati(scena, id));
        Assert.Equal("Riunione", (await Estrazione(scena, id))!.Eventi!.Single().Titolo[..8]);
        Assert.Null((await Estrazione(scena, id))!.DaAllineareDal);

        // Nemmeno il job ha qualcosa da rimettere.
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromMinutes(21));
        await scena.Job();
        Assert.Equal(attesi, await Collegati(scena, id));
    }

    [Fact] // SPEC 8.1: il testo è cambiato e nessuno l'ha ancora rielaborato: chi leggeva quello vecchio non lascia nulla
    public async Task Un_worker_superato_non_salva_cio_che_ha_letto_nel_testo_di_prima()
    {
        await using var scena = await Scena.Prepara(Database);
        var id = await Nuovo(scena, "Bolletta inventata\nTotale 84,30 euro\nAssemblea il 20/01/2027 alle 18.30");
        scena.Ambiente.Deposito.PrimaDiScrivere = (typeof(EstrazioneContenuto), () => scena.Correggi(id, new { testo = "Un altro testo" }));
        Assert.Equal(TipoEsito.Superato, (await Elabora(scena, id)).Tipo);
        Assert.Null((await Estrazione(scena, id))?.Eventi);
        Assert.Empty(await Collegati(scena, id));

        // Stesso testo, ma chi ha preso il suo posto è finito in errore senza salvare nulla: lo decide solo il contenuto.
        id = await Nuovo(scena, "Bolletta inventata\nTotale 84,30 euro\nAssemblea il 20/01/2027 alle 18.30");
        scena.Ambiente.Deposito.PrimaDiScrivere = (typeof(EstrazioneContenuto), async () =>
        {
            scena.Ambiente.Orologio.Avanza(TimeSpan.FromMinutes(25));
            scena.Ambiente.Modello.Cambia = _ => "{}";
            Assert.Equal(TipoEsito.Fallito, (await Elabora(scena, id)).Tipo);
        }
        );
        Assert.Equal(TipoEsito.Superato, (await Elabora(scena, id)).Tipo);
        Assert.Null(await Estrazione(scena, id));
    }

    [Fact] // SPEC 8.1: ha appena scritto le proposte vecchie e non riesce a rimettere quelle giuste
    public async Task Un_worker_superato_che_si_interrompe_lascia_il_segno_al_job()
    {
        await using var scena = await Scena.Prepara(Database);
        var id = await Nuovo(scena, "Bolletta inventata\nTotale 84,30 euro");
        scena.Ambiente.Deposito.PrimaDiScrivere = (typeof(Pagamento), async () =>
        {
            await scena.Correggi(id, new { testo = "Bolletta inventata\nTotale 91,00 euro" });
            Assert.Equal(TipoEsito.Concluso, (await Elabora(scena, id)).Tipo);
            await scena.Ambiente.Deposito.Elimina<Pagamento>(scena.FamigliaId, ServizioProposte.IdDi<Pagamento>(id, 0), Annulla);
            scena.Ambiente.Deposito.DopoScrittura = (typeof(Pagamento), () =>
            {
                scena.Ambiente.Deposito.Guasto = (typeof(Pagamento), 1);
                return Task.CompletedTask;
            }
            );
        }
        );
        Assert.Equal(TipoEsito.Superato, (await Elabora(scena, id)).Tipo);
        Assert.Equal(["proposto 8430 -"], await Collegati(scena, id));
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromMinutes(21));
        await scena.Job();
        Assert.Equal(["proposto 9100 -"], await Collegati(scena, id));
    }

    [Fact] // SPEC 8.1: l'estrazione si salva comunque insieme allo stato finale
    public async Task Se_non_si_riesce_ad_anticipare_le_proposte_arrivano_con_la_conclusione()
    {
        await using var scena = await Scena.Prepara(Database);
        var id = await Nuovo(scena, "Bolletta inventata\nTotale 84,30 euro\nAssemblea il 20/01/2027 alle 18.30");
        scena.Ambiente.Deposito.Guasto = (typeof(EstrazioneContenuto), 1);
        Assert.Equal((TipoEsito.Concluso, null), await Elabora(scena, id) is var e ? (e.Tipo, e.SenzaProposte) : default);
        Assert.Equal(0, scena.Ambiente.Deposito.Guasto!.Value.Volte);
        Assert.Equal(["proposto evento 2027-01-20 18:30", "proposto 8430 -"], await Collegati(scena, id));
        Assert.Null((await Estrazione(scena, id))!.DaAllineareDal);
    }

    [Fact] // SPEC 8.1: un guasto non fa ripagare il modello
    public async Task Le_proposte_non_riuscite_le_completa_il_job()
    {
        await using var scena = await Scena.Prepara(Database);
        var id = await Nuovo(scena, "Bolletta inventata\nTotale 84,30 euro");
        scena.Ambiente.Deposito.Guasto = (typeof(Pagamento), 2);
        Assert.Equal((TipoEsito.Concluso, "IOException"), await Elabora(scena, id) is var e ? (e.Tipo, e.SenzaProposte) : default);
        Assert.Empty(await Collegati(scena, id));
        Assert.NotNull((await Estrazione(scena, id))!.DaAllineareDal);

        // La correzione è salvata anche se le proposte no.
        scena.Ambiente.Deposito.Guasto = (typeof(Pagamento), 1);
        await scena.Correggi(id, new { importoCentesimi = 5000 });
        await scena.Job();
        Assert.Empty(await Collegati(scena, id));
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromMinutes(11));
        Assert.Empty((await scena.Job()).Falliti);
        Assert.Equal(["proposto 5000 -"], await Collegati(scena, id));
        Assert.Equal(1, scena.Ambiente.Modello.Chiamate);
    }

    [Fact] // F-ELI-02
    public async Task Elaborato_mentre_era_nel_cestino_propone_quando_torna()
    {
        await using var scena = await Scena.Prepara(Database);
        var id = await Nuovo(scena, "Bolletta inventata\nTotale 84,30 euro");
        scena.Ambiente.Modello.Durante = () => scena.Anna.Ok(HttpMethod.Delete, $"{Contenuti}/{id}");
        Assert.Equal(TipoEsito.Concluso, (await Elabora(scena, id)).Tipo);
        scena.Ambiente.Modello.Durante = null;
        Assert.Null(await scena.Ambiente.Deposito.Leggi<Pagamento>(scena.FamigliaId, ServizioProposte.IdDi<Pagamento>(id, 0), Annulla));
        await scena.Anna.Ok(HttpMethod.Post, $"{Contenuti}/{id}/ripristina");
        Assert.Equal(["proposto 8430 -"], await Collegati(scena, id));

        // Cancellato, non resta nemmeno ciò che il modello aveva letto.
        await scena.Anna.Ok(HttpMethod.Delete, $"{Contenuti}/{id}");
        await scena.Anna.Ok(HttpMethod.Delete, "/v1/cestino");
        Assert.Null(await Estrazione(scena, id));
        Assert.Null(await scena.Ambiente.Deposito.Leggi<Pagamento>(scena.FamigliaId, ServizioProposte.IdDi<Pagamento>(id, 0), Annulla));
    }

    [Fact] // F-ELI-02: il worker legge il contenuto attivo, qualcuno lo elimina, il worker salva le proposte e muore.
    public async Task Le_proposte_salvate_da_un_worker_morto_dopo_l_eliminazione_le_nasconde_il_job()
    {
        await using var scena = await Scena.Prepara(Database);
        var id = await Nuovo(scena, "Bolletta inventata\nTotale 84,30 euro\nAssemblea il 20/01/2027");
        scena.Ambiente.Deposito.PrimaDiScrivere = (typeof(Pagamento), async () =>
        {
            await scena.Anna.Ok(HttpMethod.Delete, $"{Contenuti}/{id}");
            scena.Ambiente.Deposito.ScrittureRimaste = 0;
        }
        );
        await Assert.ThrowsAnyAsync<Exception>(() => Elabora(scena, id));
        scena.Ambiente.Deposito.ScrittureRimaste = int.MaxValue;
        var pagamento = ServizioProposte.IdDi<Pagamento>(id, 0);
        Assert.Null((await scena.Ambiente.Deposito.Leggi<Pagamento>(scena.FamigliaId, pagamento, Annulla))!.Valore.EliminatoIl);

        // Il messaggio ripetuto si scarta senza guardare le proposte.
        Assert.Equal(TipoEsito.Superato, (await Elabora(scena, id)).Tipo);
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromMinutes(20));
        Assert.Empty((await scena.Job()).Falliti);
        Assert.NotNull((await scena.Ambiente.Deposito.Leggi<Pagamento>(scena.FamigliaId, pagamento, Annulla))!.Valore.EliminatoIl);
        Assert.Empty((await scena.Anna.Ok(HttpMethod.Get, "/v1/pagamenti?stato=proposto"))["voci"]!.AsArray());

        // Ripristinato, l'elaborazione riparte e le proposte tornano.
        await scena.Anna.Ok(HttpMethod.Post, $"{Contenuti}/{id}/ripristina");
        Assert.Equal(TipoEsito.Concluso, (await Elabora(scena, id)).Tipo);
        Assert.Equal(["proposto evento 2027-01-20 -", "proposto 8430 -"], await Collegati(scena, id));
        Assert.Null((await Estrazione(scena, id))!.DaAllineareDal);
    }

    [Fact] // SPEC 8.1: il contenuto non ha ancora l'importo trovato, e il job non deve ritirare il pagamento.
    public async Task Il_job_non_tocca_le_proposte_di_un_elaborazione_da_riprendere()
    {
        await using var scena = await Scena.Prepara(Database);
        var id = await Nuovo(scena, "Bolletta inventata\nTotale 84,30 euro");
        scena.Ambiente.Deposito.DopoScrittura = (typeof(Pagamento), () =>
        {
            scena.Ambiente.Deposito.ScrittureRimaste = 0;
            return Task.CompletedTask;
        }
        );
        await Assert.ThrowsAnyAsync<Exception>(() => Elabora(scena, id));
        scena.Ambiente.Deposito.ScrittureRimaste = int.MaxValue;
        Assert.Equal(StatoContenuto.InElaborazione, (await scena.Leggi(id)).Stato);
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromMinutes(20));
        Assert.Empty((await scena.Job()).Falliti);
        Assert.Equal(["proposto 8430 -"], await Collegati(scena, id));
        Assert.Equal(TipoEsito.Concluso, (await Elabora(scena, id)).Tipo);
        Assert.Equal(["proposto 8430 -"], await Collegati(scena, id));
        Assert.Null((await Estrazione(scena, id))!.DaAllineareDal);
    }

    [Fact] // F-PAG-02: contenuti catalogati prima della fase 3
    public async Task Il_job_crea_i_pagamenti_dei_contenuti_di_prima_senza_il_modello()
    {
        await using var scena = await Scena.Prepara(Database);
        static Func<Contenuto, Contenuto> Con(long? importo, StatoContenuto stato = StatoContenuto.Pronto) => c => c with
        {
            Stato = stato,
            TipoDocumento = TipoDocumento.Ricevuta,
            AreeIds = ["area-casa"],
            DataDocumento = new DateOnly(2026, 11, 3),
            DatiEstratti = new() { ImportoCentesimi = importo, Valuta = importo is null ? null : "EUR", Fornitore = "Idraulico Inventato", Scadenza = new DateOnly(2027, 1, 15) },
        };
        var vecchia = await scena.Pronto("Lavori in bagno", ["x"], Con(9000));
        var inDubbio = await scena.Pronto("Lavori in cucina", ["x"], Con(null, StatoContenuto.DaVerificare));
        var nelCestino = await scena.Pronto("Lavori vecchi", ["x"], c => Con(8000)(c).Elimina("M", scena.Ambiente.Orologio.GetUtcNow()));
        Assert.InRange((await scena.Job()).Recuperati, 2, int.MaxValue); // Sugli emulatori restano contenuti di altre volte.
        Assert.Equal(["proposto 9000 2027-01-15"], await Collegati(scena, vecchia));
        var pagamento = (await scena.Ambiente.Deposito.Leggi<Pagamento>(scena.FamigliaId, ServizioProposte.IdDi<Pagamento>(vecchia, 0), Annulla))!.Valore;
        Assert.Equal(("Lavori in bagno", "Idraulico Inventato", "area-casa", true, new DateOnly(2026, 11, 3), null),
            (pagamento.Causale, pagamento.Fornitore, pagamento.AreaId, pagamento.PropostoPagato, pagamento.DataDocumento, pagamento.Citazione));

        // Gli eventi non erano stati conservati: resta scritto che non si sanno.
        Assert.Null((await Estrazione(scena, vecchia))!.Eventi);
        Assert.Empty(await Collegati(scena, inDubbio));
        await scena.Correggi(inDubbio, new { importoCentesimi = 7000 });
        Assert.Equal(["proposto 7000 2027-01-15"], await Collegati(scena, inDubbio));
        Assert.Null(await Estrazione(scena, nelCestino));

        // Una volta sola: scartata, non torna.
        var percorso = $"/v1/pagamenti/{pagamento.Id}";
        await scena.Anna.Ok(HttpMethod.Post, $"{percorso}/scarta", etag: (string)(await scena.Anna.Ok(HttpMethod.Get, percorso))["etag"]!);
        Assert.Equal(0, (await scena.Job()).Recuperati);
        Assert.Empty(await Collegati(scena, vecchia));
        await scena.Anna.Ok(HttpMethod.Post, $"{Contenuti}/{nelCestino}/ripristina");
        Assert.Equal(1, (await scena.Job()).Recuperati);
        Assert.Equal(["proposto 8000 2027-01-15"], await Collegati(scena, nelCestino));
        Assert.Equal(0, scena.Ambiente.Modello.Chiamate);
    }
}
