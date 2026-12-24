using System.Diagnostics;
using Foresta.Application;
using Foresta.Domain;
using Foresta.Worker;
using Microsoft.Extensions.DependencyInjection;

namespace Foresta.Api.Tests;

/// <summary>
/// L'indice di ricerca quando qualcosa va storto (SPEC 8.1 passo 9, 11; F-CHA-01, F-SEZ-03): servizio dei vettori
/// bloccato, risposte inutilizzabili, modello cambiato, regole cambiate.
/// </summary>
public class IndiceTest
{
    private const string Contenuti = "/v1/contenuti";

    private static CancellationToken Annulla => TestContext.Current.CancellationToken;

    private static Task<Scena> Prepara(params (string Nome, string Valore)[] valori) =>
        Scena.Prepara("foresta-prove-indice", valori.ToDictionary(v => v.Nome, v => v.Valore));

    private static string Lungo(int frammenti, string seme = "voce") =>
        string.Join(' ', Enumerable.Range(0, frammenti * 1500 / 10).Select(i => $"{seme}{i:00000}"));

    private static async Task Avanza(Scena scena, TimeSpan tempo)
    {
        scena.Ambiente.Orologio.Avanza(tempo);
        await scena.Anna.Accedi();
    }

    [Fact] // F-CHA-01, SPEC 7.4: anche chi è finito in errore prima che il testo fosse estratto
    public async Task Un_contenuto_in_errore_senza_testo_ha_la_sua_scheda()
    {
        await using var scena = await Prepara();
        var id = await scena.Pronto("Libretto della caldaia", ["x"], c => c with { Stato = StatoContenuto.Errore });
        await scena.Ambiente.Archivio.Elimina(PercorsiFile.Testo(await scena.Leggi(id)), Annulla);
        Assert.Equal((TipoIndice.Allineato, 1), ((await scena.Allinea(id)) is var e ? (e.Tipo, e.Frammenti) : default));
        Assert.True(Assert.Single(await scena.Frammenti(id)).Scheda);
        Assert.Equal([id], await scena.Trovati("libretto caldaia"));
    }

    [Fact] // SPEC 7.4: chi risultava già a posto con le regole di prima si rifà
    public async Task Se_cambiano_le_regole_il_job_rifa_anche_gli_indici_gia_allineati()
    {
        await using var scena = await Prepara();
        var id = await scena.Pronto("Fotografia della caldaia", [" "]);
        await scena.Allinea(id);
        await Avanza(scena, TimeSpan.FromHours(2));
        var volte = scena.Ambiente.Coda.Volte(id);
        await scena.Job();
        Assert.Equal(volte, scena.Ambiente.Coda.Volte(id));

        // Com'era da6d3cb: nessun frammento, e per l'indice andava bene così.
        await scena.Ambiente.Frammenti.Elimina(scena.FamigliaId, [Frammento.IdDi(id, 0)], Annulla);
        await CambiaIndice(scena, id, i => i with { Versione = "frammenti-1", Frammenti = 0 });
        await scena.Job();
        Assert.Equal(volte + 1, scena.Ambiente.Coda.Volte(id));
        Assert.Equal(TipoIndice.Allineato, (await scena.Allinea(id)).Tipo);
        Assert.Equal([id], await scena.Trovati("caldaia"));
        Assert.Equal(Frammentazione.Versione, (await scena.Indice(id))!.Versione);
    }

    [Fact] // SPEC 8.1: il servizio non risponde mai, e i documenti in coda sono tanti
    public async Task Con_i_vettori_bloccati_una_nota_nuova_e_subito_pronta()
    {
        await using var scena = await Prepara(Scena.VettoriSenzaFretta);
        var ids = new List<string>();
        for (var i = 0; i < 40; i++)
        {
            ids.Add(await scena.Pronto($"Documento {i}", [$"Testo inventato {i}"]));
            await scena.Ambiente.Coda.Accoda(new LavoroContenuto(scena.FamigliaId, ids[^1]), Annulla);
        }

        var bloccato = new TaskCompletionSource();
        scena.Ambiente.Vettori.Durante = scadenza =>
        {
            bloccato.TrySetResult();
            return Task.Delay(Timeout.Infinite, scadenza);
        };
        var ciclo = scena.Ambiente.Services.GetRequiredService<CicloCoda>();
        await ciclo.StartAsync(Annulla);
        try
        {
            await bloccato.Task.WaitAsync(TimeSpan.FromSeconds(20), Annulla);
            var nota = (string)(await scena.Anna.Crea(Contenuti, new { origine = "scritta", nota = new { testo = "comprare il girasole" } }))["contenuto"]!["id"]!;
            var inizio = Stopwatch.GetTimestamp();
            while ((await scena.Leggi(nota)).Stato != StatoContenuto.Pronto)
            {
                Assert.True(Stopwatch.GetElapsedTime(inizio) < TimeSpan.FromSeconds(20), "La nota è ancora in attesa");
                await Task.Delay(20, Annulla);
            }

            // Non è servito che la chiamata scadesse: è ancora la prima, e occupa un posto solo.
            Assert.Equal(1, scena.Ambiente.Vettori.Chiamate);
        }
        finally
        {
            await ciclo.StopAsync(CancellationToken.None);
        }

        // Spento a metà: niente di perso, e l'indice è libero.
        Assert.All(await Task.WhenAll(ids.Select(scena.Indice)), i => Assert.Null(i?.Presa));
    }

    [Fact] // SPEC 11: una scadenza può essere già stata pagata, quindi si conta e non si insiste
    public async Task Dopo_tre_scadenze_di_seguito_non_si_chiama_piu_per_un_po()
    {
        await using var scena = await Prepara(("Elaborazione:TempoVettori", "00:00:00.25"));
        var vettori = scena.Ambiente.Vettori;
        var ids = new List<string>();
        for (var i = 0; i < 9; i++)
        {
            ids.Add(await scena.Pronto($"Documento {i}", [$"Testo inventato parola{i}"]));
        }

        vettori.Durante = scadenza => Task.Delay(Timeout.Infinite, scadenza);
        var possibile = 0L;
        for (var i = 0; i < 3; i++)
        {
            var esito = await scena.Allinea(ids[i]);
            Assert.Equal((TipoIndice.DaRiprovare, "ServizioNonDisponibile tempo_scaduto", 0L), (esito.Tipo, esito.Causa, esito.Costo));
            Assert.True(esito.CostoPossibile > 0);
            possibile += esito.CostoPossibile;
        }

        // In pausa il testo si salva e si trova, ma non si chiama e non si paga.
        var fermo = await scena.Allinea(ids[3]);
        Assert.Equal((TipoIndice.Rinviato, null, nameof(VettoriInPausa), 0L), (fermo.Tipo, fermo.Fra, fermo.Causa, fermo.CostoPossibile));
        Assert.Equal([ids[3]], await scena.Elenco("testo=parola3"));
        var ricerca = await scena.Cerca(new Domanda("parola3"));
        Assert.Equal((ids[3], nameof(VettoriInPausa), 0L), (Assert.Single(ricerca.Trovati).Contenuto.Id, ricerca.SoloTesto, ricerca.CostoPossibile));
        Assert.Equal((3, 0), (vettori.Chiamate, (await scena.Indice(ids[3]))!.Falliti));
        Assert.Equal(possibile, await Spesi(scena));

        // Finita la pausa ne basta una andata male, e la successiva è più lunga.
        await Avanza(scena, ServizioVettori.PrimaPausa);
        Assert.Equal(TipoIndice.DaRiprovare, (await scena.Allinea(ids[4])).Tipo);
        var adesso = scena.Ambiente.Orologio.GetUtcNow();
        Assert.Equal(nameof(VettoriInPausa), (await scena.Allinea(ids[5])).Causa);
        Assert.InRange((await scena.Indice(ids[5]))!.RiprovaDopo!.Value - adesso, ServizioVettori.PrimaPausa * 1.5, ServizioVettori.PrimaPausa * 2);
        Assert.Equal(4, vettori.Chiamate);

        // Una riuscita azzera il conto.
        vettori.Durante = null;
        await Avanza(scena, ServizioVettori.PrimaPausa * 2);
        Assert.Equal(TipoIndice.Allineato, (await scena.Allinea(ids[5])).Tipo);
        vettori.Guasto = new ServizioNonDisponibile();
        Assert.Equal(TipoIndice.DaRiprovare, (await scena.Allinea(ids[6])).Tipo);
        Assert.Equal(TipoIndice.DaRiprovare, (await scena.Allinea(ids[7])).Tipo);
        vettori.Guasto = null;
        Assert.Equal(TipoIndice.Allineato, (await scena.Allinea(ids[8])).Tipo);
    }

    [Fact]
    public void La_pausa_non_cresce_senza_limite_e_i_tempi_devono_stare_insieme()
    {
        var limiti = new ImpostazioniElaborazione();
        Assert.Same(limiti, limiti.Verifica());
        Assert.Equal(TimeSpan.FromSeconds(30), limiti.TempoVettori);
        Assert.Throws<InvalidOperationException>(() => (limiti with { TempoVettori = TimeSpan.Zero }).Verifica());
        Assert.Throws<InvalidOperationException>(() => (limiti with { TempoVettori = TimeSpan.FromMinutes(1) }).Verifica());
    }

    [Fact]
    public async Task La_pausa_arriva_al_massimo_a_un_quarto_d_ora()
    {
        await using var scena = await Prepara();
        var servizio = scena.Ambiente.Services.GetRequiredService<ServizioVettori>();
        scena.Ambiente.Vettori.Guasto = new ServizioNonDisponibile();
        var conto = new ContoAi(scena.Ambiente.Services.GetRequiredService<BudgetAi>());
        for (var i = 0; i < 12; i++)
        {
            await Assert.ThrowsAsync<ServizioNonDisponibile>(() => servizio.Calcola(scena.FamigliaId, ["a"], conto, Annulla));
            scena.Ambiente.Orologio.Avanza(i < 11 ? ServizioVettori.MassimaPausa : TimeSpan.Zero);
        }

        var pausa = await Assert.ThrowsAsync<VettoriInPausa>(() => servizio.Calcola(scena.FamigliaId, ["a"], conto, Annulla));
        Assert.InRange(pausa.Riprende - scena.Ambiente.Orologio.GetUtcNow(), ServizioVettori.MassimaPausa * 0.9, ServizioVettori.MassimaPausa);
        Assert.Equal(0, conto.Possibile);
    }

    [Fact] // SPEC 10
    public async Task Il_job_non_riaccoda_chi_ha_gia_un_messaggio()
    {
        await using var scena = await Prepara();
        var id = await scena.Pronto("Garanzia", ["Aspirapolvere Ciclone"]);
        int Volte() => scena.Ambiente.Coda.Volte(id);

        // Appena aggiunto o corretto: il messaggio di quella modifica è ancora in coda.
        await scena.Job();
        Assert.Equal(0, Volte());
        await Avanza(scena, TimeSpan.FromMinutes(61));
        await scena.Job();
        await scena.Job();
        Assert.Equal(1, Volte());

        // Un nuovo tentativo già previsto.
        scena.Ambiente.Vettori.Guasto = new ServizioNonDisponibile();
        Assert.Equal(TipoIndice.DaRiprovare, (await scena.Allinea(id)).Tipo);
        await Avanza(scena, TimeSpan.FromHours(2));
        await scena.Job();
        Assert.Equal(1, Volte());

        // Un messaggio perso non blocca per sempre.
        await Avanza(scena, TimeSpan.FromHours(5));
        await scena.Job();
        Assert.Equal(2, Volte());
        scena.Ambiente.Vettori.Guasto = null;
        Assert.Equal(TipoIndice.Allineato, (await scena.Allinea(id)).Tipo);
        Assert.Null((await scena.Indice(id))!.AccodatoIl);

        await scena.Correggi(id, new { titolo = "Garanzia dell'aspirapolvere" });
        Assert.Equal(3, Volte());
        await scena.Job();
        Assert.Equal(3, Volte());
        await Avanza(scena, TimeSpan.FromMinutes(61));
        await scena.Job();
        Assert.Equal(4, Volte());
    }

    [Fact] // SPEC 8.4: distanze tra vettori di modelli diversi non vogliono dire nulla
    public async Task Cambiato_il_modello_si_rifanno_i_vettori_e_intanto_non_si_confrontano()
    {
        await using var scena = await Prepara();
        var vettori = scena.Ambiente.Vettori;
        var id = await scena.Pronto("Garanzia", ["Aspirapolvere Ciclone"]);
        await scena.Allinea(id);
        await Avanza(scena, TimeSpan.FromHours(2));
        var volte = scena.Ambiente.Coda.Volte(id);
        await scena.Job();
        Assert.Equal(volte, scena.Ambiente.Coda.Volte(id));

        var prima = vettori.Modello;
        vettori.Modello = "modello-nuovo";
        var filtro = new FiltroFrammenti { Vettore = (await scena.Frammenti(id))[0].Vettore, ModelloVettore = prima, Massimo = 5 };
        Assert.Single(await scena.Ambiente.Frammenti.Cerca(scena.FamigliaId, filtro, Annulla));
        Assert.Empty(await scena.Ambiente.Frammenti.Cerca(scena.FamigliaId, filtro with { ModelloVettore = vettori.Modello }, Annulla));
        Assert.Empty(await scena.Trovati("elettrodomestico"));
        Assert.Equal([id], await scena.Trovati("aspirapolvere"));

        await scena.Job();
        Assert.Equal(volte + 1, scena.Ambiente.Coda.Volte(id));
        vettori.Guasto = new ServizioNonDisponibile();
        await scena.Allinea(id);
        Assert.Null(Assert.Single(await scena.Frammenti(id)).Vettore);
        vettori.Guasto = null;
        await Avanza(scena, TimeSpan.FromMinutes(1));
        Assert.Equal((TipoIndice.Allineato, 1), ((await scena.Allinea(id)) is var e ? (e.Tipo, e.Vettori) : default));
        Assert.Equal("modello-nuovo", Assert.Single(await scena.Frammenti(id)).ModelloVettore);
        Assert.Equal(TipoIndice.NonServe, (await scena.Allinea(id)).Tipo);
    }

    [Fact] // SPEC 8.1: una risposta pagata si ripete al massimo una volta, dopo un giorno
    public async Task Un_gruppo_rifiutato_non_ferma_gli_altri_e_si_riprova_una_volta_sola()
    {
        await using var scena = await Prepara();
        var vettori = scena.Ambiente.Vettori;
        const int Gruppo = Indicizzatore.PerRichiesta;
        var id = await scena.Pronto("Manuale", [Lungo(Gruppo + 3)]);
        (vettori.Guasto, vettori.SoloCon) = (new RichiestaRifiutata(7) { Motivo = "risposta_anomala" }, "voce00000");
        var esito = await scena.Allinea(id);
        var altri = esito.Frammenti - Gruppo;
        Assert.Equal((TipoIndice.Rifiutato, null, "RichiestaRifiutata risposta_anomala", altri), (esito.Tipo, esito.Fra, esito.Causa, esito.Vettori));
        Assert.True(altri > 0);
        Assert.Equal((Gruppo, Gruppo, 0), (await scena.Indice(id)) is { } i ? (i.VettoriMancanti, i.DaRifare, i.Rifiutati) : default);

        async Task<int> Chiamate(TimeSpan dopo)
        {
            await Avanza(scena, dopo);
            var volte = scena.Ambiente.Coda.Volte(id);
            await scena.Job();
            var chiamate = vettori.Chiamate;
            var tipo = (await scena.Allinea(id)).Tipo;
            Assert.Equal(scena.Ambiente.Coda.Volte(id) > volte, tipo != TipoIndice.NonServe);
            return vettori.Chiamate - chiamate;
        }

        Assert.Equal(0, await Chiamate(TimeSpan.FromHours(23)));

        // Una correzione che non cambia quel testo non dà un'altra occasione.
        await scena.Correggi(id, new { fornitore = "Ditta Finta" });
        var ferme = vettori.Chiamate;
        Assert.Equal(TipoIndice.Allineato, (await scena.Allinea(id)).Tipo);
        Assert.Equal(ferme, vettori.Chiamate);

        Assert.Equal(1, await Chiamate(TimeSpan.FromHours(2)));
        Assert.Equal((Gruppo, 0, Gruppo), (await scena.Indice(id)) is { } j ? (j.VettoriMancanti, j.DaRifare, j.Rifiutati) : default);
        Assert.Equal(0, await Chiamate(TimeSpan.FromDays(3)));
        Assert.Equal([id], await scena.Elenco("testo=voce00001"));

        // Un testo cambiato riparte da capo.
        vettori.Guasto = null;
        await scena.Correggi(id, new { titolo = "Manuale della caldaia" });
        Assert.Equal((TipoIndice.Allineato, esito.Frammenti), ((await scena.Allinea(id)) is var e ? (e.Tipo, e.Vettori) : default));
        Assert.Equal((0, 0, 0), (await scena.Indice(id)) is { } k ? (k.VettoriMancanti, k.DaRifare, k.Rifiutati) : default);
    }

    [Fact]
    public async Task Una_risposta_anomala_passeggera_si_recupera_il_giorno_dopo()
    {
        await using var scena = await Prepara();
        var id = await scena.Pronto("Garanzia", ["Aspirapolvere Ciclone"]);
        scena.Ambiente.Vettori.Guasto = new RichiestaRifiutata(7) { Motivo = "risposta_anomala" };
        Assert.Equal((TipoIndice.Rifiutato, 7L), ((await scena.Allinea(id)) is var e ? (e.Tipo, e.Costo) : default));
        scena.Ambiente.Vettori.Guasto = null;
        Assert.Equal(TipoIndice.NonServe, (await scena.Allinea(id)).Tipo);
        await Avanza(scena, TimeSpan.FromHours(25));
        await scena.Job();
        Assert.Equal(1, scena.Ambiente.Coda.Volte(id));
        Assert.Equal((TipoIndice.Allineato, 1), ((await scena.Allinea(id)) is var f ? (f.Tipo, f.Vettori) : default));
        Assert.Equal((0, 0), (await scena.Indice(id)) is { } i ? (i.VettoriMancanti, i.DaRifare) : default);
        Assert.Equal(0, Assert.Single(await scena.Frammenti(id)).Rifiuti);
    }

    [Fact] // SPEC 8.1
    public async Task Si_aspetta_quanto_chiede_il_servizio_ma_mai_piu_di_un_giorno()
    {
        await using var scena = await Prepara();
        var id = await scena.Pronto("Garanzia", ["Aspirapolvere Ciclone"]);
        scena.Ambiente.Vettori.Guasto = new ServizioNonDisponibile { Attesa = TimeSpan.FromMinutes(10) };
        Assert.Equal(TimeSpan.FromMinutes(10), (await scena.Allinea(id)).Fra);
        await Avanza(scena, TimeSpan.FromMinutes(11));
        scena.Ambiente.Vettori.Guasto = new ServizioNonDisponibile { Attesa = TimeSpan.FromHours(5) };
        Assert.Equal(TimeSpan.FromHours(1), (await scena.Allinea(id)).Fra);

        var attese = new List<double>();
        for (var i = 0; i < 9; i++)
        {
            await Avanza(scena, TimeSpan.FromHours(25));
            var adesso = scena.Ambiente.Orologio.GetUtcNow();
            var esito = await scena.Allinea(id);
            Assert.Equal((TipoIndice.Rinviato, null), (esito.Tipo, esito.Fra));
            attese.Add(Math.Round(((await scena.Indice(id))!.RiprovaDopo!.Value - adesso).TotalHours));
        }

        Assert.Equal([1, 2, 4, 8, 16, 24, 24, 24, 24], attese);
    }

    [Fact] // Una correzione cambia il testo, non la salute del servizio
    public async Task Una_correzione_non_fa_richiamare_un_servizio_guasto_prima_del_tempo()
    {
        await using var scena = await Prepara();
        var id = await scena.Pronto("Garanzia", ["Aspirapolvere Ciclone"]);
        scena.Ambiente.Vettori.Guasto = new ServizioNonDisponibile();
        await scena.Allinea(id);
        await scena.Correggi(id, new { titolo = "Garanzia tulipano" });
        Assert.Equal(TipoIndice.Rinviato, (await scena.Allinea(id)).Tipo);
        Assert.Equal(1, scena.Ambiente.Vettori.Chiamate);
        Assert.Equal([id], await scena.Trovati("tulipano"));
    }

    [Fact] // SPEC 11: chi ha perso l'indice non paga
    public async Task Persa_la_presa_prima_di_pagare_ci_si_ferma()
    {
        await using var scena = await Prepara();
        var id = await scena.Pronto("Garanzia", ["Aspirapolvere Ciclone"]);

        // Subito dopo la seconda scrittura dell'indice, cioè appena prima di chiedere i vettori.
        scena.Ambiente.Deposito.DopoScrittura = (typeof(IndiceContenuto), () =>
        {
            scena.Ambiente.Deposito.DopoScrittura = (typeof(IndiceContenuto), () => CambiaIndice(scena, id, i => i with { Presa = "ALTRO" }));
            return Task.CompletedTask;
        }
        );
        Assert.Equal((TipoIndice.Rinviato, "Superato"), ((await scena.Allinea(id)) is var e ? (e.Tipo, e.Causa) : default));
        Assert.Equal(0, scena.Ambiente.Vettori.Chiamate);
        Assert.Equal("ALTRO", (await scena.Indice(id))!.Presa);
    }

    [Fact] // SPEC 8.1: ciò che è pagato si salva, anche se ci si sta spegnendo
    public async Task Vettori_arrivati_durante_lo_spegnimento_non_si_ripagano()
    {
        await using var scena = await Prepara();
        var id = await scena.Pronto("Garanzia", ["Aspirapolvere Ciclone"]);
        using var spegnimento = new CancellationTokenSource();
        scena.Ambiente.Vettori.Arrivata = spegnimento.Cancel;
        await scena.Ambiente.Services.GetRequiredService<Indicizzatore>().Allinea(new(scena.FamigliaId, id), spegnimento.Token);
        Assert.NotNull(Assert.Single(await scena.Frammenti(id)).Vettore);
        await scena.Allinea(id);
        Assert.Equal((1, 0), (scena.Ambiente.Vettori.Chiamate, (await scena.Indice(id))!.VettoriMancanti));
    }

    [Fact] // SPEC 8.1, 12
    public async Task Uno_spegnimento_a_meta_non_e_un_guasto()
    {
        await using var scena = await Prepara();
        var id = await scena.Pronto("Garanzia", ["Aspirapolvere Ciclone"]);
        using var spegnimento = new CancellationTokenSource();
        scena.Ambiente.Vettori.Durante = async annulla =>
        {
            await spegnimento.CancelAsync();
            annulla.ThrowIfCancellationRequested();
        };
        var esito = await scena.Ambiente.Services.GetRequiredService<Indicizzatore>().Allinea(new(scena.FamigliaId, id), spegnimento.Token);
        Assert.Equal((TipoIndice.DaRiprovare, TimeSpan.Zero, "Spegnimento"), (esito.Tipo, esito.Fra, esito.Causa));
        var indice = (await scena.Indice(id))!;
        Assert.Equal((0, null, null, true), (indice.Falliti, indice.RiprovaDopo, indice.Presa, indice.AccodatoIl is not null));

        scena.Ambiente.Vettori.Durante = null;
        Assert.Equal(TipoIndice.Allineato, (await scena.Allinea(id)).Tipo);
    }

    [Fact] // SPEC 8.1: a ogni esecuzione un pezzo, senza ripagare i precedenti
    public async Task Un_documento_lungo_oltre_il_tempo_continua_da_dov_era()
    {
        await using var scena = await Prepara(("Elaborazione:TempoIndice", "00:00:08"));
        var vettori = scena.Ambiente.Vettori;
        var id = await scena.Pronto("Manuale", [Lungo(70)]);
        vettori.Guasto = new ServizioNonDisponibile();
        await scena.Allinea(id);
        Assert.Equal(1, (await scena.Indice(id))!.Falliti);

        vettori.Guasto = null;
        await Avanza(scena, TimeSpan.FromMinutes(5));
        vettori.Arrivata = () => Thread.Sleep(TimeSpan.FromSeconds(8.5));
        var esito = await scena.Allinea(id);
        Assert.Equal((TipoIndice.DaRiprovare, TimeSpan.Zero, "TempoScaduto", Indicizzatore.PerRichiesta), (esito.Tipo, esito.Fra, esito.Causa, esito.Vettori));
        var indice = (await scena.Indice(id))!;
        Assert.Equal((0, null, true), (indice.Falliti, indice.Presa, indice.AccodatoIl is not null));

        vettori.Arrivata = null;
        esito = await scena.Allinea(id);
        Assert.Equal((TipoIndice.Allineato, esito.Frammenti - Indicizzatore.PerRichiesta), (esito.Tipo, esito.Vettori));
        Assert.Equal(esito.Frammenti, vettori.Testi);
    }

    [Fact] // F-SEZ-03
    public async Task Apostrofi_e_accenti_si_trovano_comunque_siano_scritti()
    {
        await using var scena = await Prepara();
        const string Scomposto = "Caffe\u0300";
        var file = await scena.Pronto("Ricevuta", [$"L\u2019ortensia, {Scomposto} e perche\u0301"]);
        await scena.Allinea(file);
        var titolo = await scena.Pronto("x", ["altro"]);
        await scena.Correggi(titolo, new { titolo = $"{Scomposto} dell\u2019alba" });
        await scena.Allinea(titolo);

        Task<string[]> Elenco(string testo) => scena.Elenco("testo=" + Uri.EscapeDataString(testo));
        foreach (var forma in new[] { "l'ortensia", "l\u2019ortensia", "L\u2018ORTENSIA", "perch\u00e9", "perche\u0301" })
        {
            Assert.Equal([file], await Elenco(forma));
        }

        Assert.Equal([titolo], await Elenco("dell'alba"));
        Assert.Equal([titolo], await Elenco("dell\u2019alba"));
        Assert.Equal(new[] { file, titolo }.Order(), (await Elenco("caff\u00e8")).Order());
        Assert.Equal(new[] { file, titolo }.Order(), (await Elenco(Scomposto)).Order());
        Assert.Equal(new[] { file, titolo }.Order(), (await Elenco("caff")).Order());
        Assert.Empty(await Elenco("caffe"));
        Assert.Contains(file, await scena.Trovati($"dov\u2019è l\u2019ortensia?"));
    }

    [Fact] // SPEC 8.5
    public async Task Senza_vettori_contano_anche_le_parole_del_titolo()
    {
        await using var scena = await Prepara();
        scena.Ambiente.Vettori.Guasto = new ServizioNonDisponibile();
        var titolo = await scena.Pronto("Polizza motorino", ["Premio annuo 480,00 euro"]);
        var testo = await scena.Pronto("Lettera", ["La polizza scade a maggio"]);
        var nulla = await scena.Pronto("Altro", ["Niente"]);
        foreach (var id in new[] { titolo, testo, nulla })
        {
            await scena.Allinea(id);
        }

        Assert.Equal([titolo], await scena.Trovati("motorino"));

        // Scritta nel brano vale di più.
        Assert.Equal([testo, titolo], await scena.Trovati("polizza"));
        Assert.Equal([titolo, testo], await scena.Trovati("polizza motorino"));

        // Il titolo non è testo del file: l'elenco lo cerca per conto suo, com'è adesso.
        Assert.Empty(await scena.Ambiente.Frammenti.ConParola(scena.FamigliaId, "motorino", Annulla));
    }

    private static async Task<long> Spesi(Scena scena) =>
        (await scena.Ambiente.Deposito.Leggi<SpesaAi>(scena.FamigliaId, SpesaAi.IdDi(Roma.Giorno(scena.Ambiente.Orologio.GetUtcNow())), Annulla))?.Valore.MicroEuro ?? 0;

    private static async Task CambiaIndice(Scena scena, string id, Func<IndiceContenuto, IndiceContenuto> cambia)
    {
        var letto = (await scena.Ambiente.Deposito.Leggi<IndiceContenuto>(scena.FamigliaId, IndiceContenuto.IdDi(id), Annulla))!;
        await scena.Ambiente.Deposito.Scrivi(scena.FamigliaId, [new Scrittura.Sostituisci(cambia(letto.Valore), letto.Etag)], Annulla);
    }
}
