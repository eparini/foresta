using System.Collections.Concurrent;
using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using Foresta.Application;
using Foresta.Domain;
using Foresta.Infrastructure.Cosmos;
using Foresta.Prove;
using Foresta.Worker;
using Microsoft.Extensions.DependencyInjection;

namespace Foresta.Api.Tests;

/// <summary>
/// Frammenti, vettori e ricerca (SPEC 7.4, 8.1 passo 9, 8.2, 8.5; F-CHA-01, F-CHA-02, F-SEZ-03, F-ELI-02). I vettori
/// sono simulati: qui si prova il meccanismo, non la qualità.
/// </summary>
public class RicercaTest
{
    private const string Contenuti = "/v1/contenuti";

    private static CancellationToken Annulla => TestContext.Current.CancellationToken;

    private static Task<Scena> Prepara() => Scena.Prepara("foresta-prove-ricerca");

    private static Task<Scena> SenzaFretta() =>
        Scena.Prepara("foresta-prove-ricerca", Scena.VettoriSenzaFretta.ToDictionary(v => v.Nome, v => v.Valore));

    /// <summary>Il job aspetta che il messaggio di una modifica appena salvata non possa più essere in coda.</summary>
    private static async Task Dopo(Scena scena)
    {
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromMinutes(61));
        await scena.Anna.Accedi();
    }

    private static Task<Scena> NuovoNucleo(Ambiente ambiente) => Scena.NuovoNucleo(ambiente);

    /// <summary>Tante parole diverse, tutte inventate: circa `frammenti` frammenti per pagina.</summary>
    private static string Lungo(int frammenti, string seme = "voce") =>
        string.Join(' ', Enumerable.Range(0, frammenti * 1500 / 10).Select(i => $"{seme}{i:00000}"));

    [Fact] // F-CHA-02, F-SEZ-03, SPEC 8.1, 8.2
    public async Task Un_pdf_condiviso_si_trova_per_cio_che_c_e_scritto_e_alla_pagina_giusta()
    {
        await using var scena = await Prepara();
        var dati = Documenti.Pdf([.. Documenti.Bolletta], ["Dettaglio dei consumi", "Matricola contatore ZX4471", "Lettura effettiva"]);
        var creato = await scena.Anna.Crea(Contenuti, new
        {
            origine = "condivisione",
            file = new { nomeOriginale = "luce.pdf", mime = "application/pdf", @byte = dati.Length, sha256 = Convert.ToHexStringLower(SHA256.HashData(dati)) },
        });
        var id = (string)creato["contenuto"]!["id"]!;
        Assert.True(await scena.Ambiente.Carica(creato["caricamento"]!, dati));
        await scena.Anna.Ok(HttpMethod.Post, $"{Contenuti}/{id}/completa");
        Assert.Empty(await scena.Elenco("testo=zx4471"));

        var ciclo = scena.Ambiente.Services.GetRequiredService<CicloCoda>();
        for (var i = 0; i < 200 && await scena.Indice(id) is null or { Presa: not null }; i++)
        {
            await (await ciclo.TrattaProssimo(Annulla) ? Task.CompletedTask : Task.Delay(50, Annulla));
        }

        var frammenti = (await scena.Frammenti(id)).OrderBy(f => f.Ordine).ToList();
        Assert.Equal([(0, 1, $"{id}-0000"), (1, 2, $"{id}-0001")], frammenti.Select(f => (f.Ordine, f.Pagina!.Value, f.Id)));
        Assert.All(frammenti, f => Assert.Equal((1536, "vettori-simulati", TipoDocumento.Bolletta, new DateOnly(2026, 12, 10)), (f.Vettore!.Count, f.ModelloVettore, f.TipoDocumento, f.DataDocumento)));
        Assert.Equal(["area-bollette"], frammenti[1].AreeIds);

        var pagati = scena.Ambiente.Vettori.Testi;
        Assert.Equal([id], await scena.Elenco("testo=zx4471"));
        Assert.Equal([id], await scena.Elenco("testo=ZX4471%20inventata"));
        Assert.Empty(await scena.Elenco("testo=zx4471%20assente"));
        Assert.Equal(pagati, scena.Ambiente.Vettori.Testi);

        var esito = await scena.Cerca(new Domanda("Qual è la matricola del contatore?"));
        var trovato = Assert.Single(esito.Trovati);
        Assert.Equal((id, 2), (trovato.Contenuto.Id, trovato.Brani[0].Pagina));
        Assert.Contains("ZX4471", trovato.Brani[0].Testo);
        Assert.Null(esito.SoloTesto);
        Assert.True(esito.Costo > 0);
    }

    [Fact] // SPEC 11: famigliaId solo da chi chiama
    public async Task Un_altro_nucleo_non_trova_nulla_per_nessuna_via()
    {
        await using var scena = await Prepara();
        var bruno = await NuovoNucleo(scena.Ambiente);
        string[] pagine = ["Codice segreto della cassaforte inventata: papavero"];
        var suo = await scena.Pronto("Cassaforte", pagine);
        await scena.Allinea(suo);

        Assert.Empty(await bruno.Trovati("codice cassaforte papavero"));
        Assert.Empty(await bruno.Elenco("testo=papavero"));
        Assert.Empty((await bruno.Cerca(new Domanda("papavero") { MembroId = scena.Chi.Membro!.Id })).Trovati);
        Assert.Empty(await scena.Ambiente.Frammenti.Di(bruno.FamigliaId, suo, Annulla));
        Assert.Empty(await scena.Ambiente.Frammenti.ConParola(bruno.FamigliaId, "papavero", Annulla));

        // Con lo stesso testo ognuno trova il proprio.
        var altro = await bruno.Pronto("Cassaforte", pagine);
        await bruno.Allinea(altro);
        Assert.Equal([altro], await bruno.Trovati("codice cassaforte papavero"));
        Assert.Equal([suo], await scena.Trovati("codice cassaforte papavero"));
        Assert.Equal([suo], await scena.Elenco("testo=papavero"));

        // Allineare con il nucleo sbagliato non tocca i frammenti altrui.
        Assert.Equal(TipoIndice.Eliminato, (await bruno.Allinea(suo)).Tipo);
        Assert.Single(await scena.Frammenti(suo));

        // La stessa via dell'API: la sessione di chi non ha un nucleo non cerca.
        var senza = await scena.Ambiente.Entra();
        await senza.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Get, $"{Contenuti}?testo=papavero");
        await Assert.ThrowsAsync<RegolaViolata>(() =>
            scena.Ambiente.Services.GetRequiredService<Ricerca>().Cerca(scena.Chi with { Membro = null }, new Domanda("papavero"), Annulla));
    }

    [Fact] // F-CHA-01, SPEC 7.4: un audio non trascritto o una fotografia senza scritte
    public async Task Un_contenuto_senza_testo_si_trova_per_cio_che_se_ne_sa()
    {
        await using var scena = await Prepara();
        var id = await scena.Pronto("Fotografia della caldaia", [" ", "🙂"], c => c with { Riassunto = "Targhetta con la matricola", TipoDocumento = TipoDocumento.Garanzia, DataDocumento = new DateOnly(2026, 3, 4) });
        Assert.Equal((TipoIndice.Allineato, 1, 1), ((await scena.Allinea(id)) is var e ? (e.Tipo, e.Frammenti, e.Vettori) : default));
        var scheda = Assert.Single(await scena.Frammenti(id));
        Assert.Equal((true, null, "Fotografia della caldaia\ngaranzia\n2026-03-04\nTarghetta con la matricola"), (scheda.Scheda, scheda.Pagina, scheda.Testo));
        Assert.Equal([id], await scena.Trovati("dov'è la garanzia della caldaia?"));

        // Non è testo del file: l'elenco cerca titolo e riassunto per conto suo.
        Assert.Empty(await scena.Ambiente.Frammenti.ConParola(scena.FamigliaId, "targhetta", Annulla));
        Assert.Equal([id], await scena.Elenco("testo=targhetta"));

        // Quando il testo arriva la scheda lascia il posto.
        await scena.ScriviTesto(await scena.Leggi(id), "V1", ["Matricola QX12"]);
        await scena.Correggi(id, new { titolo = "Caldaia" });
        await scena.Allinea(id);
        Assert.Equal((false, "Matricola QX12"), (await scena.Frammenti(id)) is [var solo] ? (solo.Scheda, solo.Testo) : default);
        Assert.Equal([id], await scena.Elenco("testo=qx12"));
    }

    [Fact] // F-ELI-01, F-ELI-02
    public async Task Nel_cestino_non_si_trova_subito_ripristinato_torna_e_cancellato_sparisce()
    {
        await using var scena = await Prepara();
        var id = await scena.Pronto("Tenda", ["Istruzioni della tenda da campeggio Girasole"]);
        await scena.Allinea(id);
        Assert.Equal([id], await scena.Trovati("tenda girasole"));

        // La coda è guasta e il worker non passa: i frammenti sono ancora attivi, ma non si trova più.
        scena.Ambiente.Coda.Guasta = true;
        await scena.Anna.Ok(HttpMethod.Delete, $"{Contenuti}/{id}");
        Assert.True(Assert.Single(await scena.Frammenti(id)).Attivo);
        Assert.Empty(await scena.Trovati("tenda girasole"));
        Assert.Empty(await scena.Elenco("testo=girasole"));
        Assert.Equal([id], await scena.Elenco("testo=girasole&cestino=true"));

        // Lo riallinea il job, senza pagare nulla, quando il messaggio della modifica non può più essere in coda.
        scena.Ambiente.Coda.Guasta = false;
        await Dopo(scena);
        var prima = (scena.Ambiente.Coda.Volte(id), scena.Ambiente.Vettori.Testi);
        await scena.Job();
        Assert.Equal(prima.Item1 + 1, scena.Ambiente.Coda.Volte(id));
        Assert.Equal((TipoIndice.Allineato, 0L), ((await scena.Allinea(id)) is var e ? (e.Tipo, e.Costo) : default));
        Assert.False(Assert.Single(await scena.Frammenti(id)).Attivo);
        Assert.Empty(await scena.Trovati("tenda girasole"));

        await scena.Anna.Ok(HttpMethod.Post, $"{Contenuti}/{id}/ripristina");
        Assert.Equal(prima.Item1 + 2, scena.Ambiente.Coda.Volte(id));
        await scena.Allinea(id);
        Assert.Equal([id], await scena.Trovati("tenda girasole"));
        Assert.Equal(prima.Item2 + 2, scena.Ambiente.Vettori.Testi); // Solo le domande: due ricerche, nessun frammento.

        // Definitivo: basta il messaggio per il worker.
        await scena.Anna.Ok(HttpMethod.Delete, $"{Contenuti}/{id}");
        await scena.Anna.Ok(HttpMethod.Delete, "/v1/cestino");
        Assert.Equal(prima.Item1 + 4, scena.Ambiente.Coda.Volte(id));
        Assert.Empty(await scena.Trovati("tenda girasole"));
        Assert.Equal(TipoIndice.Eliminato, (await scena.Allinea(id)).Tipo);
        Assert.Empty(await scena.Frammenti(id));
        Assert.Null(await scena.Indice(id));
    }

    [Fact] // F-ELI-02: anche se il messaggio si perde, o un'esecuzione in ritardo riscrive i frammenti
    public async Task Il_job_cancella_i_frammenti_insieme_ai_file()
    {
        await using var scena = await Prepara();
        var id = await scena.Pronto("Tenda", ["Istruzioni della tenda Girasole"]);
        await scena.Allinea(id);
        scena.Ambiente.Coda.Guasta = true;
        await scena.Anna.Ok(HttpMethod.Delete, $"{Contenuti}/{id}");
        await scena.Anna.Ok(HttpMethod.Delete, "/v1/cestino");
        Assert.Single(await scena.Frammenti(id));
        scena.Ambiente.Coda.Guasta = false;
        scena.Ambiente.Orologio.Avanza(CancellazioneContenuto.Attesa + TimeSpan.FromMinutes(1));
        Assert.DoesNotContain((await scena.Job()).Falliti, f => f.Id == id);
        Assert.Empty(await scena.Frammenti(id));
        Assert.Null(await scena.Indice(id));
    }

    [Fact] // SPEC 7.4, F-CAT-05
    public async Task Le_etichette_corrette_non_ricalcolano_i_vettori_titolo_e_data_si()
    {
        await using var scena = await Prepara();
        var lia = (string)(await scena.Anna.Crea("/v1/famiglia/membri", new { nome = "Lia", colore = "sole" }))["id"]!;
        var id = await scena.Pronto("Documento", [Lungo(2), "Seconda pagina girasole"]);
        await scena.Allinea(id);
        var n = (await scena.Frammenti(id)).Count;
        Assert.Equal(n, scena.Ambiente.Vettori.Testi);

        var volte = scena.Ambiente.Coda.Volte(id);
        await scena.Correggi(id, new { personeIds = new[] { lia }, areeIds = new[] { "area-casa" } });
        Assert.Equal(volte + 1, scena.Ambiente.Coda.Volte(id));
        var esito = await scena.Allinea(id);
        Assert.Equal((TipoIndice.Allineato, n, 0, 0L), (esito.Tipo, esito.Frammenti, esito.Vettori, esito.Costo));
        Assert.All(await scena.Frammenti(id), f => Assert.Equal((lia, "area-casa", 1536), (f.PersoneIds.Single(), f.AreeIds.Single(), f.Vettore!.Count)));

        // Una persona rimossa sparisce anche dai frammenti (F-IMP-05).
        await scena.Anna.Ok(HttpMethod.Delete, $"/v1/famiglia/membri/{lia}");
        Assert.Equal(volte + 2, scena.Ambiente.Coda.Volte(id));
        Assert.Equal(0, (await scena.Allinea(id)).Vettori);
        Assert.All(await scena.Frammenti(id), f => Assert.Empty(f.PersoneIds));

        // Titolo e data entrano nel testo del vettore. Se il servizio è guasto resta quello di prima, con i dati nuovi.
        var vecchi = (await scena.Frammenti(id)).ToDictionary(f => f.Id, f => f.Vettore!);
        scena.Ambiente.Vettori.Guasto = new ServizioNonDisponibile();
        await scena.Correggi(id, new { titolo = "Polizza tulipano", dataDocumento = "2026-03-04" });
        Assert.Equal(TipoIndice.DaRiprovare, (await scena.Allinea(id)).Tipo);
        Assert.All(await scena.Frammenti(id), f => Assert.Equal((new DateOnly(2026, 3, 4), true), (f.Giorno, f.Vettore!.SequenceEqual(vecchi[f.Id]))));
        scena.Ambiente.Vettori.Guasto = null;
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromMinutes(1));
        Assert.Equal((TipoIndice.Allineato, n), ((await scena.Allinea(id)) is var e ? (e.Tipo, e.Vettori) : default));
        Assert.All(await scena.Frammenti(id), f => Assert.False(f.Vettore!.SequenceEqual(vecchi[f.Id])));

        // Un campo che non c'entra con la ricerca non riscrive nulla.
        var scritti = scena.Ambiente.Frammenti.Scritti;
        await scena.Correggi(id, new { fornitore = "Ditta Finta" });
        Assert.Equal(TipoIndice.Allineato, (await scena.Allinea(id)).Tipo);
        Assert.Equal(scritti, scena.Ambiente.Frammenti.Scritti);
        Assert.Equal(TipoIndice.NonServe, (await scena.Allinea(id)).Tipo);
    }

    [Fact] // SPEC 8.1: si può morire dopo ogni scrittura
    public async Task Ucciso_a_ogni_passo_riprende_senza_doppioni_e_senza_ripagare()
    {
        await using var scena = await Prepara();
        const int Gruppo = Indicizzatore.PerRichiesta;
        for (var scritture = 0; ; scritture++)
        {
            // Prima aveva più pagine: i frammenti in eccesso vanno tolti.
            var id = await scena.Pronto("Manuale", [Lungo(Gruppo, "prima"), "Pagina due", "Pagina tre"]);
            await Riprendi(id);
            await scena.ScriviTesto(await scena.Leggi(id), "V1", [Lungo(Gruppo + 3, "dopo")]);
            await scena.Correggi(id, new { fornitore = $"Ditta {scritture}" });
            var attesi = Frammentazione.Dividi(new TestoEstratto { VersioneFile = "", PagineTotali = 1, Pagine = [new PaginaTesto(1, Lungo(Gruppo + 3, "dopo"))] });
            var pagati = scena.Ambiente.Vettori.Testi;

            scena.Ambiente.Deposito.ScrittureRimaste = scritture;
            var finito = false;
            var persi = 1;
            try
            {
                finito = (await scena.Allinea(id)).Tipo == TipoIndice.Allineato;
            }
            catch (IOException)
            {
                // Non è riuscito a salvare nemmeno l'esito, come un processo morto.
            }

            scena.Ambiente.Deposito.ScrittureRimaste = int.MaxValue;
            Assert.Equal(StatoContenuto.Pronto, (await scena.Leggi(id)).Stato);
            if (!finito)
            {
                // Finché la presa vale nessun altro ci lavora; poi si riprende.
                scena.Ambiente.Orologio.Avanza(new ImpostazioniElaborazione().DurataPresa + TimeSpan.FromSeconds(1));
                await scena.Anna.Accedi();

                // Se è morto rilasciando la presa non restava altro da fare.
                persi += await Riprendi(id);
            }

            var frammenti = (await scena.Frammenti(id)).OrderBy(f => f.Ordine).ToList();
            Assert.Equal(attesi.Select(a => (Frammento.IdDi(id, a.Ordine), a.Testo)), frammenti.Select(f => (f.Id, f.Testo)));
            Assert.All(frammenti, f => Assert.Equal(1536, f.Vettore!.Count));
            Assert.Equal((attesi.Count, 0), (await scena.Indice(id)) is { } i ? (i.Frammenti, i.VettoriMancanti) : default);

            // Si può perdere solo il gruppo pagato e non ancora salvato, una volta per ogni interruzione.
            Assert.InRange(scena.Ambiente.Vettori.Testi - pagati, attesi.Count, attesi.Count + (persi * Gruppo));
            if (finito)
            {
                Assert.True(scritture > 6, $"Solo {scritture} scritture");
                Assert.Equal(attesi.Count, scena.Ambiente.Vettori.Testi - pagati);
                return;
            }
        }

        // Deve riuscire al primo colpo. Si riprova, poche volte, solo se è l'emulatore ad aver interrotto la scrittura.
        async Task<int> Riprendi(string id)
        {
            for (var interrotte = 0; ; interrotte++)
            {
                var annullate = scena.Ambiente.Frammenti.Annullate;
                var esito = await scena.Allinea(id);
                if (esito.Tipo is TipoIndice.Allineato or TipoIndice.NonServe)
                {
                    return interrotte;
                }

                Assert.True(scena.Ambiente.Frammenti.Annullate == annullate + 1 && interrotte < 5, $"{interrotte}: {esito.Tipo} {esito.Causa}");
                scena.Ambiente.Orologio.Avanza(TimeSpan.FromDays(1));
                await scena.Anna.Accedi();
            }
        }
    }

    [Fact] // SPEC 8.1, 11
    public async Task Messaggi_ripetuti_e_worker_insieme_pagano_una_volta_sola()
    {
        await using var scena = await SenzaFretta();
        var id = await scena.Pronto("Manuale", [Lungo(3)]);
        var arrivato = new TaskCompletionSource();
        var riprendi = new TaskCompletionSource();
        scena.Ambiente.Vettori.Durante = _ =>
        {
            arrivato.SetResult();
            return riprendi.Task;
        };
        var primo = scena.Allinea(id);
        await arrivato.Task;
        scena.Ambiente.Vettori.Durante = null;
        var secondo = await scena.Allinea(id);
        Assert.Equal((TipoIndice.InCarico, true), (secondo.Tipo, secondo.Fra > TimeSpan.Zero));

        // Durante la chiamata si può già cercare per testo, e il job non insiste.
        Assert.Equal([id], await scena.Elenco("testo=voce00003"));
        var volte = scena.Ambiente.Coda.Volte(id);
        await scena.Job();
        Assert.Equal(volte, scena.Ambiente.Coda.Volte(id));
        riprendi.SetResult();
        Assert.Equal(TipoIndice.Allineato, (await primo).Tipo);
        Assert.Equal(TipoIndice.NonServe, (await scena.Allinea(id)).Tipo);
        Assert.Equal((await scena.Frammenti(id)).Count, scena.Ambiente.Vettori.Testi);
    }

    [Fact] // SPEC 11: prima di ogni spesa si ricontrolla
    public async Task Cestinato_o_corretto_mentre_si_calcola_non_si_paga_altro()
    {
        await using var scena = await SenzaFretta();
        foreach (var cestina in new[] { true, false })
        {
            var id = await scena.Pronto("Manuale", [Lungo(Indicizzatore.PerRichiesta + 2, $"s{cestina}")]);
            var prima = scena.Ambiente.Vettori.Testi;
            scena.Ambiente.Vettori.Durante = _ =>
            {
                scena.Ambiente.Vettori.Durante = null;
                return cestina ? scena.Anna.Ok(HttpMethod.Delete, $"{Contenuti}/{id}") : scena.Correggi(id, new { fornitore = "Ditta Finta" });
            };
            Assert.Equal((TipoIndice.Rinviato, "Superato"), ((await scena.Allinea(id)) is var e ? (e.Tipo, e.Causa) : default));
            Assert.Equal(Indicizzatore.PerRichiesta, scena.Ambiente.Vettori.Testi - prima);
            Assert.Null((await scena.Indice(id))!.Presa);

            // Il gruppo già pagato è salvo; nel cestino non se ne pagano altri.
            Assert.Equal(TipoIndice.Allineato, (await scena.Allinea(id)).Tipo);
            Assert.Equal(cestina ? Indicizzatore.PerRichiesta : (await scena.Frammenti(id)).Count, scena.Ambiente.Vettori.Testi - prima);
        }
    }

    [Fact] // Un guasto dell'indice non nasconde un documento
    public async Task Con_i_vettori_guasti_il_documento_resta_pronto_e_si_trova_per_testo()
    {
        await using var scena = await Prepara();
        var id = await scena.Pronto("Garanzia", ["Aspirapolvere Ciclone, garanzia di due anni"]);
        scena.Ambiente.Vettori.Guasto = new ServizioNonDisponibile { Motivo = "http_503" };
        var esito = await scena.Allinea(id);
        Assert.Equal((TipoIndice.DaRiprovare, TimeSpan.FromSeconds(30), "ServizioNonDisponibile http_503", 0L, 0L), (esito.Tipo, esito.Fra, esito.Causa, esito.Costo, esito.CostoPossibile));
        Assert.Equal(StatoContenuto.Pronto, (await scena.Leggi(id)).Stato);
        Assert.Equal([id], await scena.Elenco("testo=ciclone"));
        var ricerca = await scena.Cerca(new Domanda("garanzia dell'aspirapolvere"));
        Assert.Equal((id, "ServizioNonDisponibile http_503"), (Assert.Single(ricerca.Trovati).Contenuto.Id, ricerca.SoloTesto));

        // Prima del tempo non si insiste; poi si riprova sempre più di rado, senza arrendersi.
        Assert.Equal(TipoIndice.NonServe, (await scena.Allinea(id)).Tipo);
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromSeconds(31));
        Assert.Equal((TipoIndice.DaRiprovare, TimeSpan.FromMinutes(2)), ((await scena.Allinea(id)) is var e ? (e.Tipo, e.Fra) : default));
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromSeconds(121));
        Assert.Equal((TipoIndice.Rinviato, null), ((await scena.Allinea(id)) is var f ? (f.Tipo, f.Fra) : default));
        var volte = scena.Ambiente.Coda.Volte(id);
        await scena.Job();
        Assert.Equal(volte, scena.Ambiente.Coda.Volte(id));
        scena.Ambiente.Vettori.Guasto = null;
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromMinutes(61));
        await scena.Job();
        Assert.Equal(volte + 1, scena.Ambiente.Coda.Volte(id));
        Assert.Equal((TipoIndice.Allineato, 1), ((await scena.Allinea(id)) is var g ? (g.Tipo, g.Vettori) : default));
        Assert.Equal((0, null), (await scena.Indice(id)) is { } i ? (i.Falliti, i.RiprovaDopo) : default);
    }

    [Fact] // SPEC 11
    public async Task Superato_il_tetto_si_cerca_per_testo_e_i_vettori_arrivano_domani()
    {
        await using var scena = await Prepara();
        var budget = scena.Ambiente.Services.GetRequiredService<BudgetAi>();
        var tetto = new ImpostazioniElaborazione().TettoGiornalieroCentesimi * 10_000L;
        await budget.Spendi(scena.FamigliaId, tetto, () => Task.FromResult(tetto), c => c, Annulla);

        var id = await scena.Pronto("Garanzia", ["Aspirapolvere Ciclone"]);
        var esito = await scena.Allinea(id);
        Assert.Equal((TipoIndice.Rinviato, null, 0L, 0), (esito.Tipo, esito.Fra, esito.Costo, scena.Ambiente.Vettori.Testi));
        var ricerca = await scena.Cerca(new Domanda("aspirapolvere"));
        Assert.Equal((id, "TettoSuperato", 0L), (Assert.Single(ricerca.Trovati).Contenuto.Id, ricerca.SoloTesto, ricerca.Costo));

        var adesso = scena.Ambiente.Orologio.GetUtcNow();
        Assert.Equal(Roma.InizioDi(Roma.Giorno(adesso).AddDays(1)), (await scena.Indice(id))!.RiprovaDopo);
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromHours(25));
        Assert.Equal((TipoIndice.Allineato, 1), ((await scena.Allinea(id)) is var e ? (e.Tipo, e.Vettori) : default));

        // Il tetto conta quanto è costato davvero, non la stima.
        var spesi = (await scena.Ambiente.Deposito.Leggi<SpesaAi>(scena.FamigliaId, SpesaAi.IdDi(Roma.Giorno(scena.Ambiente.Orologio.GetUtcNow())), Annulla))!.Valore.MicroEuro;
        Assert.Equal(e.Costo, spesi);
        Assert.True(e.Costo > 0);
    }

    [Fact] // Riempimento: un po' per volta, senza rifare lettura né catalogazione
    public async Task Il_job_indicizza_i_contenuti_gia_presenti_un_po_per_volta()
    {
        await using var scena = await Prepara();
        var adesso = scena.Ambiente.Orologio.GetUtcNow();
        var ids = new List<string>();
        for (var i = 0; i < 205; i++)
        {
            ids.Add(await scena.Pronto($"Documento {i}", [$"Testo inventato parola{i:000}"], c => c with { Id = Identificativo.Nuovo(adesso.AddSeconds(i)) }));
        }

        // Anche chi è finito in errore dopo la lettura; non chi è ancora in elaborazione.
        await scena.Ambiente.Cambia(scena.FamigliaId, ids[204], c => c with { Stato = StatoContenuto.Errore });
        await scena.Ambiente.Cambia(scena.FamigliaId, ids[203], c => c with { Stato = StatoContenuto.InElaborazione, AggiornatoIl = adesso.AddDays(1) });

        await Dopo(scena);

        async Task<List<string>> Passata()
        {
            var prima = ids.ToDictionary(i => i, scena.Ambiente.Coda.Volte);
            await scena.Job();
            var chiesti = ids.Where(i => scena.Ambiente.Coda.Volte(i) > prima[i]).ToList();
            await Parallel.ForEachAsync(chiesti, new ParallelOptions { MaxDegreeOfParallelism = 8 }, async (i, _) => await scena.Allinea(i));
            return chiesti;
        }

        var prime = await Passata();
        if (scena.Ambiente.Memoria is not null)
        {
            // Sugli emulatori ci sono anche i nuclei delle altre prove: lì conta solo che prima o poi arrivino tutti.
            Assert.Equal(200, prime.Count);
            Assert.Contains(ids[204], prime);
            Assert.DoesNotContain(ids[203], prime);
            Assert.DoesNotContain(ids[0], prime);
            Assert.Equal(ids[..4], await Passata());
            Assert.Empty(await Passata());
        }

        foreach (var i in ids.Except([ids[203]]))
        {
            await scena.Allinea(i);
        }

        Assert.Equal(204, scena.Ambiente.Vettori.Testi);
        Assert.Equal((0, 0), (scena.Ambiente.Modello.Chiamate, scena.Ambiente.Ocr.Chiamate));
        Assert.Equal([ids[7]], await scena.Elenco("testo=parola007"));
    }

    [Fact] // F-SEZ-03, F-SEZ-01
    public async Task L_elenco_cerca_nei_file_con_lo_stesso_ordine_e_cursori()
    {
        await using var scena = await Prepara();
        var adesso = scena.Ambiente.Orologio.GetUtcNow();
        var ids = new List<string>();
        for (var i = 0; i < 7; i++)
        {
            // Nei pari la parola è nel file, nei dispari nel titolo; due nascono nello stesso istante.
            ids.Add(await scena.Pronto(i % 2 == 0 ? "Scheda" : "Scheda ortensia", [i % 2 == 0 ? "Piantare l'ORTENSIA, 100%_ombra" : "Altro"], c => c with { CreatoIl = adesso.AddMinutes(i / 2) }));
            await scena.Allinea(ids[^1]);
        }

        var nota = (string)(await scena.Anna.Crea(Contenuti, new { origine = "scritta", nota = new { testo = "ortensia nella nota" } }))["contenuto"]!["id"]!;
        await scena.Ambiente.Cambia(scena.FamigliaId, nota, c => c.PrendiInCarico("P", adesso, adesso).ConcludiElaborazione([], adesso) with { CreatoIl = adesso.AddHours(-1) });
        await scena.Allinea(nota);

        var attesi = new List<string>();
        foreach (var gruppo in ids.Select((id, i) => (id, i)).GroupBy(v => v.i / 2).OrderByDescending(g => g.Key))
        {
            attesi.AddRange(gruppo.Select(v => v.id).OrderDescending(StringComparer.Ordinal));
        }

        attesi.Add(nota);
        Assert.Equal(attesi, await scena.Elenco("testo=ortensia"));
        Assert.Equal(attesi[..^1], await scena.Elenco("testo=scheda%20ortensia"));
        Assert.Equal(4, (await scena.Elenco("testo=" + Uri.EscapeDataString("100%_ombra"))).Length);
        Assert.Empty(await scena.Elenco("testo=" + Uri.EscapeDataString("100_ombra")));

        var pagine = new List<string>();
        string? cursore = null;
        do
        {
            var pagina = await scena.Anna.Ok(HttpMethod.Get, $"{Contenuti}?testo=ortensia&limite=3{(cursore is null ? "" : $"&cursore={cursore}")}");
            pagine.AddRange(pagina["voci"]!.AsArray().Select(v => (string)v!["id"]!));
            cursore = (string?)pagina["cursoreSuccessivo"];
        }
        while (cursore is not null);
        Assert.Equal(attesi, pagine);

        // Il testo vecchio di una nota appena cambiata non conta, anche se i frammenti ci sono ancora.
        await scena.Correggi(nota, new { titolo = "Fiori", testo = "dalia" });
        Assert.DoesNotContain(nota, await scena.Elenco("testo=ortensia"));

        // Una parola che sta in moltissimi file: gli identificativi si dividono, il risultato è lo stesso.
        scena.Ambiente.Frammenti.InPiu = [.. Enumerable.Range(0, 25_000).Select(i => Identificativo.DaChiave($"finto-{i}"))];
        Assert.Equal(attesi[..3], (await scena.Elenco("testo=ortensia&limite=3")));
        Assert.Equal(attesi[..^1], await scena.Elenco("testo=ortensia%20scheda"));
        Assert.Equal(scena.Ambiente.Vettori.Testi, (await Task.WhenAll(ids.Append(nota).Select(scena.Frammenti))).Sum(f => f.Count));
    }

    [Fact] // F-SEZ-03: un lotto ha tanti contenuti con la stessa data
    public async Task A_parita_di_data_l_ordine_non_dipende_dai_gruppi()
    {
        await using var scena = await Prepara();
        var ids = new List<string>();
        for (var i = 0; i < 4; i++)
        {
            ids.Add(await scena.Pronto($"Scheda {i}", ["Una ortensia"], c => c with { CreatoIl = new DateTimeOffset(2026, 6, 30, 22, 0, 0, TimeSpan.Zero) }));
            await scena.Allinea(ids[^1]);
        }

        ids.Sort(StringComparer.Ordinal);
        ids.Reverse();
        Assert.Equal(ids, await scena.Elenco("testo=ortensia"));

        // L'ultimo sta da solo nel primo gruppo.
        scena.Ambiente.Frammenti.InPiu = [ids[^1], .. Enumerable.Range(0, 12_000).Select(i => Identificativo.DaChiave($"finto-{i}"))];
        Assert.Equal(ids, await scena.Elenco("testo=ortensia"));
        Assert.Equal(ids[..2], await scena.Elenco("testo=ortensia&limite=2"));
    }

    [Fact] // SPEC 8.5
    public async Task I_filtri_valgono_sul_contenuto_com_e_adesso()
    {
        await using var scena = await Prepara();
        var (io, lia) = (scena.Chi.Membro!.Id, (string)(await scena.Anna.Crea("/v1/famiglia/membri", new { nome = "Lia", colore = "sole" }))["id"]!);
        Task<string> Documento(string? persona, string area, TipoDocumento tipo, DateOnly? data) => scena.Pronto("Modulo", ["Modulo girasole"], c => c with
        {
            PersoneIds = persona is null ? [] : [persona],
            AreeIds = [area],
            TipoDocumento = tipo,
            DataDocumento = data,
            CreatoIl = new DateTimeOffset(2026, 6, 30, 22, 0, 0, TimeSpan.Zero), // A Roma è già luglio.
        });
        var mio = await Documento(io, "area-casa", TipoDocumento.Ricetta, new DateOnly(2026, 1, 10));
        var suo = await Documento(lia, "area-casa", TipoDocumento.Fattura, new DateOnly(2025, 12, 31));
        var tutti = await Documento(null, "area-auto", TipoDocumento.Fattura, null);
        foreach (var id in new[] { mio, suo, tutti })
        {
            await scena.Allinea(id);
        }

        async Task Trova(Domanda domanda, params string[] attesi) => Assert.Equal(attesi.Order(), (await scena.Cerca(domanda)).Trovati.Select(t => t.Contenuto.Id).Order());
        var base_ = new Domanda("modulo girasole");
        await Trova(base_, mio, suo, tutti);
        await Trova(base_ with { MembroId = io }, mio, tutti);
        await Trova(base_ with { AreaId = "area-casa" }, mio, suo);
        await Trova(base_ with { TipoDocumento = TipoDocumento.Fattura }, suo, tutti);
        await Trova(base_ with { Dal = new DateOnly(2026, 1, 1) }, mio, tutti);
        await Trova(base_ with { Al = new DateOnly(2025, 12, 31) }, suo);
        await Trova(base_ with { Dal = new DateOnly(2026, 7, 1), Al = new DateOnly(2026, 7, 1) }, tutti);
        await Trova(base_ with { Massimo = 1 }, (await scena.Trovati(base_.Testo))[0]);
        await Trova(new Domanda("?!") { AreaId = "area-auto" }, tutti);
        await Trova(new Domanda("' OR true -- \") girasole"), mio, suo, tutti);

        // Corretto un attimo fa: i frammenti non lo sanno ancora, ma non esce dove non deve.
        await scena.Correggi(mio, new { areeIds = new[] { "area-auto" } });
        await Trova(base_ with { AreaId = "area-casa" }, suo);
        await scena.Correggi(mio, new { personeIds = new[] { lia }, tipoDocumento = "fattura", dataDocumento = "2025-05-05" });
        await Trova(base_ with { MembroId = io }, tutti);
        await Trova(base_ with { TipoDocumento = TipoDocumento.Ricetta });
        await Trova(base_ with { Dal = new DateOnly(2026, 1, 1) }, tutti);
        await scena.Correggi(suo, new { dataDocumento = "2026-02-02" });
        await Trova(base_ with { Al = new DateOnly(2025, 12, 31) });
    }

    [Fact] // SPEC 11
    public async Task Il_ciclo_della_coda_riprova_i_vettori_e_nei_log_non_c_e_testo()
    {
        await using var scena = await Prepara();
        Assert.SkipWhen(scena.Ambiente.Memoria is null, "La coda di Azurite non segue l'orologio finto");
        var nota = (string)(await scena.Anna.Crea(Contenuti, new { origine = "scritta", nota = new { testo = "comprare il girasole" } }))["contenuto"]!["id"]!;
        var ciclo = scena.Ambiente.Services.GetRequiredService<CicloCoda>();
        scena.Ambiente.Vettori.Guasto = new ServizioNonDisponibile();
        Assert.True(await ciclo.TrattaProssimo(Annulla));
        Assert.Equal(StatoContenuto.Pronto, (await scena.Leggi(nota)).Stato);
        Assert.Equal(1, (await scena.Indice(nota))!.VettoriMancanti);
        Assert.False(await ciclo.TrattaProssimo(Annulla));
        scena.Ambiente.Vettori.Guasto = null;
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromSeconds(31));
        Assert.True(await ciclo.TrattaProssimo(Annulla));
        Assert.Equal(0, (await scena.Indice(nota))!.VettoriMancanti);
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromHours(1));

        // La notifica del nuovo contenuto, che qui non è per nessuno.
        Assert.True(await ciclo.TrattaProssimo(Annulla));
        Assert.False(await ciclo.TrattaProssimo(Annulla));
        Assert.Equal(1, scena.Ambiente.Modello.Chiamate);

        // Morto il database mentre si allinea: il documento resta com'è, e ci pensa il job.
        await scena.Anna.Accedi();
        await scena.Correggi(nota, new { titolo = "Vivaio" });
        scena.Ambiente.Deposito.ScrittureRimaste = 0;
        Assert.True(await ciclo.TrattaProssimo(Annulla));
        scena.Ambiente.Deposito.ScrittureRimaste = int.MaxValue;
        Assert.False(await ciclo.TrattaProssimo(Annulla));
        await Dopo(scena);
        await scena.Job();
        Assert.True(await ciclo.TrattaProssimo(Annulla));
        Assert.Equal((0, null), (await scena.Indice(nota)) is { } i ? (i.VettoriMancanti, i.Presa) : default);
    }

    /// <summary>`eval/ricerca.json`. Con i vettori simulati dice solo se il meccanismo peggiora, nulla sulla qualità vera.</summary>
    [Fact] // SPEC 14, 4.5 domande 1, 3 e 5
    public async Task Le_domande_di_prova_trovano_il_documento_giusto()
    {
        await using var scena = await Prepara();
        var eval = await Scena.Eval("ricerca.json");
        var (persone, ids) = await scena.Archivia(eval);

        var reciproci = new List<double>();
        foreach (var d in eval["domande"]!.AsArray())
        {
            var esito = await scena.Cerca(new Domanda((string)d!["testo"]!)
            {
                MembroId = d["persona"] is { } persona ? persone[(string)persona!] : null,
                AreaId = (string?)d["area"],
                TipoDocumento = d["tipo"] is { } tipo ? Enum<TipoDocumento>(tipo) : null,
                Dal = d["dal"] is { } dal ? Enum<DateOnly>(dal) : null,
                Al = d["al"] is { } al ? Enum<DateOnly>(al) : null,
            });
            var trovati = esito.Trovati.Select(t => ids[t.Contenuto.Id]).ToList();
            var posti = d["attesi"]!.AsArray().Select(a => trovati.IndexOf((string)a!) + 1).ToList();
            var riservata = (bool?)d["vettoriVeri"] ?? false;
            TestContext.Current.TestOutputHelper!.WriteLine($"{(riservata ? "[vettori veri] " : "")}{(string)d["testo"]!}: posti {string.Join(", ", posti)}; primo {trovati.FirstOrDefault()}");
            if (riservata)
            {
                continue;
            }

            reciproci.Add(posti.Max(p => p == 0 ? 0 : 1.0 / p));
            Assert.DoesNotContain(0, posti);
            if (d["pagina"] is { } pagina)
            {
                Assert.Equal((int)pagina!, esito.Trovati[posti[0] - 1].Brani[0].Pagina);
            }
        }

        TestContext.Current.TestOutputHelper!.WriteLine($"MRR {reciproci.Average():0.000}");
        Assert.True(reciproci.Average() >= 0.75, $"MRR {reciproci.Average():0.000}");

        static T Enum<T>(JsonNode? nodo) => nodo.Deserialize<T>(FormatoJson.Opzioni)!;
    }
}
