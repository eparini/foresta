using Azure.Storage.Queues;
using Foresta.Application;
using Foresta.Domain;
using Foresta.Infrastructure;
using Foresta.Prove;
using Foresta.Worker;
using Microsoft.Extensions.DependencyInjection;
using static Foresta.Api.Tests.NucleoPieno;

namespace Foresta.Api.Tests;

/// <summary>
/// SPEC 8.1, 11: il worker resta acceso finché in coda c'è un messaggio, anche nascosto. I rinvii lunghi li riprende il
/// job. Per le notifiche vedi <see cref="NotificheTest"/>.
/// </summary>
public class RinviiTest
{
    private static CancellationToken Annulla => TestContext.Current.CancellationToken;

    private static Task<Scena> Prepara() => Scena.Prepara("foresta-prove-rinvii");

    private static ServizioNonDisponibile Chiede(int minuti) => new() { Motivo = "http_429", Attesa = TimeSpan.FromMinutes(minuti) };

    /// <summary>Quante volte il job lo rimette in coda.</summary>
    private static async Task<int> Riaccodato(Scena scena, string id)
    {
        var prima = scena.Ambiente.Coda.Volte(id);
        await scena.Job();
        return scena.Ambiente.Coda.Volte(id) - prima;
    }

    [Theory]
    [InlineData(10, false)]
    [InlineData(40, false)]
    [InlineData(40, true)] // Il worker muore dopo aver salvato e prima di eliminare il messaggio
    public async Task Un_contenuto_che_aspetta_a_lungo_non_resta_in_coda(int minuti, bool interrotto)
    {
        await using var scena = await Prepara();
        var ciclo = scena.Ambiente.Services.GetRequiredService<CicloCoda>();
        var id = await File(scena.Ambiente, scena.Anna, Documenti.Foto("Ricetta inventata"), "r.jpg", "image/jpeg");
        scena.Ambiente.Ocr.Guasto = Chiede(minuti);
        if (interrotto)
        {
            await scena.Ambiente.Services.GetRequiredService<Elaboratore>().Elabora(new LavoroContenuto(scena.FamigliaId, id), Annulla);
            scena.Ambiente.Ocr.Guasto = null;
        }

        Assert.True(await ciclo.TrattaProssimo(Annulla));
        scena.Ambiente.Ocr.Guasto = null;
        Assert.Equal(minuti == 10 ? 1 : 0, await scena.Ambiente.InCoda());
        Assert.Equal((StatoContenuto.InElaborazione, 1, null), await Leggi() is var c ? (c.Stato, c.Elaborazione.Tentativi, c.Elaborazione.RinviataAl) : default);

        // Con un margine: l'orologio delle prove va avanti anche da solo.
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromMinutes(minuti - 5));
        Assert.Equal(0, await Riaccodato(scena, id));
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromMinutes(6));
        Assert.Equal(minuti == 10 ? 0 : 1, await Riaccodato(scena, id));
        if (minuti == 40)
        {
            await Consuma(scena.Ambiente);
            Assert.Equal((false, null), await Leggi() is var fatto ? (fatto.Stato == StatoContenuto.InElaborazione, fatto.Elaborazione.RiprendeDal) : default);
            Assert.Equal(0, await Riaccodato(scena, id));
        }

        async Task<Contenuto> Leggi() => (await scena.Ambiente.Deposito.Leggi<Contenuto>(scena.FamigliaId, id, Annulla))!.Valore;
    }

    [Theory]
    [InlineData(10, false)]
    [InlineData(40, false)]
    [InlineData(40, true)]
    public async Task Un_indice_che_aspetta_a_lungo_non_resta_in_coda(int minuti, bool interrotto)
    {
        await using var scena = await Prepara();
        var id = await scena.Pronto("Garanzia", ["Aspirapolvere Ciclone"]);
        await scena.Ambiente.Coda.Accoda(new LavoroContenuto(scena.FamigliaId, id), Annulla);
        scena.Ambiente.Vettori.Guasto = Chiede(minuti);
        if (interrotto)
        {
            Assert.Equal(TipoIndice.DaRiprovare, (await scena.Allinea(id)).Tipo);
        }

        Assert.True(await scena.Ambiente.Services.GetRequiredService<CicloCoda>().TrattaProssimo(Annulla));
        scena.Ambiente.Vettori.Guasto = null;
        Assert.Equal(minuti == 10 ? 1 : 0, await scena.Ambiente.InCoda());
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromMinutes(minuti - 5));
        Assert.Equal(0, await Riaccodato(scena, id));
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromMinutes(6));
        Assert.Equal(minuti == 10 ? 0 : 1, await Riaccodato(scena, id));
        Assert.Equal(0, await Riaccodato(scena, id));
        if (minuti == 40)
        {
            await Consuma(scena.Ambiente);
            Assert.Equal(0, (await scena.Indice(id))!.VettoriMancanti);
        }
    }

    [Fact] // Il messaggio di un lavoro lungo ricompare prima che sia finito: senza messaggi il worker si spegnerebbe a metà
    public async Task Finche_un_esportazione_e_in_corso_il_suo_messaggio_resta()
    {
        await using var scena = await Prepara();
        var id = Id(await scena.Anna.Crea("/v1/esportazioni", new { }));
        var visto = 0;
        scena.Ambiente.Esportazioni.PrimaDiScrivere = async () =>
        {
            Assert.True(await scena.Ambiente.Services.GetRequiredService<CicloCoda>().TrattaProssimo(Annulla));
            Assert.Equal(1, await scena.Ambiente.InCoda());
            visto++;
        };
        var esito = await scena.Ambiente.Services.GetRequiredService<Esportatore>().Prepara(new LavoroEsportazione(scena.FamigliaId, id), Annulla);
        Assert.Equal((TipoEsitoEsportazione.Pronta, 1), (esito.Tipo, visto));
    }

    [Fact] // Qui l'altro è lo stesso worker, che non ha più posti per le esportazioni
    public async Task Resta_anche_quando_ricompare_al_worker_che_ci_sta_lavorando()
    {
        await using var scena = await Prepara();
        Assert.SkipWhen(scena.Ambiente.Memoria is null, "La coda di Azurite non segue l'orologio finto");
        await scena.Anna.Crea("/v1/esportazioni", new { });
        var ciclo = scena.Ambiente.Services.GetRequiredService<CicloCoda>();
        var visto = 0;
        scena.Ambiente.Esportazioni.PrimaDiScrivere = async () =>
        {
            for (; visto < 2; visto++)
            {
                scena.Ambiente.Orologio.Avanza(TimeSpan.FromMinutes(13));
                Assert.True(await ciclo.TrattaProssimo(Annulla));
                Assert.Equal(1, await scena.Ambiente.InCoda());
            }
        };
        Assert.True(await ciclo.TrattaProssimo(Annulla));
        Assert.Equal((2, 1), (visto, await scena.Ambiente.InCoda()));

        // Finita: il messaggio rimasto non serve più.
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromMinutes(13));
        await Consuma(scena.Ambiente);
        Assert.Equal(0, await scena.Ambiente.InCoda());
    }

    [Fact]
    public async Task Finche_un_documento_e_in_mano_a_un_altro_il_suo_messaggio_resta()
    {
        // Con i valori predefiniti la presa dura meno della soglia: qui di più.
        await using var scena = await Scena.Prepara(
            "foresta-prove-rinvii", new Dictionary<string, string> { ["Elaborazione:DurataPresa"] = "00:40:00", ["Elaborazione:MessaggioNascosto"] = "00:45:00" });
        var id = await Nota(scena.Anna, "nota di prova");
        var visto = 0;
        scena.Ambiente.Modello.Durante = async () =>
        {
            Assert.True(await scena.Ambiente.Services.GetRequiredService<CicloCoda>().TrattaProssimo(Annulla));
            Assert.Equal(1, await scena.Ambiente.InCoda());
            visto++;
        };
        var esito = await scena.Ambiente.Services.GetRequiredService<Elaboratore>().Elabora(new LavoroContenuto(scena.FamigliaId, id), Annulla);
        Assert.Equal((TipoEsito.Concluso, 1), (esito.Tipo, visto));
    }

    [Theory] // Un altro worker deve poter riprendere subito
    [InlineData(false)]
    [InlineData(true)]
    public async Task Un_lavoro_interrotto_dallo_spegnimento_resta_in_coda(bool esportazione)
    {
        await using var scena = await Prepara();
        using var spegni = CancellationTokenSource.CreateLinkedTokenSource(Annulla);
        if (esportazione)
        {
            await scena.Anna.Crea("/v1/esportazioni", new { });
            scena.Ambiente.Esportazioni.PrimaDiScrivere = spegni.CancelAsync;
        }
        else
        {
            await Nota(scena.Anna, "nota di prova");
            scena.Ambiente.Modello.Durante = spegni.CancelAsync;
        }

        Assert.True(await scena.Ambiente.Services.GetRequiredService<CicloCoda>().TrattaProssimo(spegni.Token));
        Assert.True(spegni.IsCancellationRequested);
        Assert.Equal(1, await scena.Ambiente.InCoda());
    }

    [Fact]
    public async Task In_coda_non_si_puo_mettere_un_attesa_lunga()
    {
        var coda = new CodaAzure(new QueueServiceClient(new Uri("http://localhost:1/inventato")));
        var lunga = Rinvii.Massimo + TimeSpan.FromSeconds(1);
        await Assert.ThrowsAsync<ArgumentOutOfRangeException>(() => coda.Accoda(new LavoroNotifica(Nuovo(), Nuovo()), lunga, Annulla));
        await Assert.ThrowsAsync<ArgumentOutOfRangeException>(() => coda.Rimanda(new MessaggioLavoro("1", "1", 1, "", null), lunga, Annulla));
    }
}
