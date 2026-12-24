using System.Net;
using System.Security.Cryptography;
using System.Text.Json.Nodes;
using Foresta.Application;
using Foresta.Domain;
using Microsoft.Extensions.DependencyInjection;

namespace Foresta.Api.Tests;

/// <summary>SPEC 10. Il job vede tutti i nuclei e l'orologio va avanti: database e server a parte.</summary>
public class PuliziaTest
{
    private static CancellationToken Annulla => TestContext.Current.CancellationToken;

    private static async Task<Ambiente> Prepara()
    {
        var ambiente = new Ambiente { Database = "foresta-prove-pulizia" };
        await ambiente.InitializeAsync();
        return ambiente;
    }

    private static Task<EsitoPulizia> Esegui(Ambiente ambiente) =>
        ActivatorUtilities.CreateInstance<Pulizia>(ambiente.Services).Esegui(Annulla);

    /// <summary>Porta l'orologio alla prossima volta in cui a Roma è quell'ora.</summary>
    private static void VaiAlle(Ambiente ambiente, int ora)
    {
        var adesso = Roma.Locale(ambiente.Orologio.GetUtcNow());
        ambiente.Orologio.Avanza(TimeSpan.FromHours((ora - adesso.Hour + 24) % 24));
    }

    private static async Task<(string Id, JsonNode Caricamento)> Crea(Persona chi, byte[] dati)
    {
        var creato = await chi.Crea("/v1/contenuti", new
        {
            origine = "file",
            file = new { nomeOriginale = "x.bin", mime = "application/x-prova", @byte = dati.Length, sha256 = Convert.ToHexStringLower(SHA256.HashData(dati)) },
        });
        return ((string)creato["contenuto"]!["id"]!, creato["caricamento"]!);
    }

    [Fact] // F-ELI-02, SPEC 8.1
    public async Task Cestino_vecchio_e_caricamenti_incompleti_si_cancellano_dopo_le_tre()
    {
        await using var ambiente = await Prepara();
        VaiAlle(ambiente, 1);
        var (anna, famiglia) = await ambiente.EntraConFamiglia();
        var famigliaId = (string)famiglia["id"]!;
        var dati = RandomNumberGenerator.GetBytes(100);
        var (vecchio, caricamento) = await Crea(anna, dati);
        await ambiente.Carica(caricamento, dati);
        await anna.Ok(HttpMethod.Post, $"/v1/contenuti/{vecchio}/completa");
        await anna.Ok(HttpMethod.Delete, $"/v1/contenuti/{vecchio}");
        var (incompleto, inSospeso) = await Crea(anna, RandomNumberGenerator.GetBytes(100));
        var tenuta = (string)(await anna.Crea("/v1/contenuti", new { origine = "scritta", nota = new { testo = "resta" } }))["contenuto"]!["id"]!;

        // Dopo 30 giorni all'una di notte non è ancora ora; due ore dopo sì.
        ambiente.Orologio.Avanza(TimeSpan.FromDays(30) + TimeSpan.FromMinutes(1));
        VaiAlle(ambiente, 1);
        await Esegui(ambiente);
        Assert.NotNull(await ambiente.Deposito.Leggi<Contenuto>(famigliaId, vecchio, Annulla));
        VaiAlle(ambiente, 3);
        var esito = await Esegui(ambiente);
        Assert.Empty(esito.Falliti);
        Assert.Null(await ambiente.Deposito.Leggi<Contenuto>(famigliaId, vecchio, Annulla));
        Assert.Null(await ambiente.Deposito.Leggi<Contenuto>(famigliaId, incompleto, Annulla));
        Assert.NotNull(await ambiente.Deposito.Leggi<Contenuto>(famigliaId, tenuta, Annulla));
        Assert.True(ambiente.Coda.Volte(tenuta) > 1, "Una nota ferma in coda si riaccoda");

        // Un invio arrivato a cancellazione avvenuta: i file si cancellano quando nessun URL vale più.
        await ambiente.Carica(inSospeso, [1, 2, 3]);
        var originale = $"{famigliaId}/{vecchio}/originale.bin";
        Assert.NotNull(await ambiente.Archivio.Apri(originale, Annulla).ContinueWith(a => Chiudi(a.Result)));
        ambiente.Orologio.Avanza(CancellazioneContenuto.Attesa);
        Assert.Empty((await Esegui(ambiente)).Falliti);
        Assert.Null(await ambiente.Archivio.Apri(originale, Annulla));
        Assert.Null(await ambiente.Archivio.Apri($"{famigliaId}/{incompleto}/caricamento", Annulla));
        Assert.Null(await ambiente.Deposito.Leggi<CancellazioneContenuto>(famigliaId, vecchio, Annulla));
        Assert.Equal(0, (await Esegui(ambiente)).CartelleCancellate);

        static string? Chiudi(FileAperto? file)
        {
            file?.Contenuto.Dispose();
            return file?.Versione;
        }
    }

    [Fact]
    public async Task Una_pulizia_interrotta_riprende_e_un_ripristino_vince()
    {
        await using var ambiente = await Prepara();
        var (anna, famiglia) = await ambiente.EntraConFamiglia();
        var famigliaId = (string)famiglia["id"]!;
        var ids = new List<string>();
        for (var i = 0; i < 3; i++)
        {
            ids.Add((string)(await anna.Crea("/v1/contenuti", new { origine = "scritta", nota = new { testo = $"n{i}" } }))["contenuto"]!["id"]!);
            await anna.Ok(HttpMethod.Delete, $"/v1/contenuti/{ids[i]}");
        }

        // Svuotamento interrotto: ne passa al massimo uno.
        ambiente.Deposito.ScrittureRimaste = 1;
        await anna.Rifiutata(HttpStatusCode.InternalServerError, "errore_interno", HttpMethod.Delete, "/v1/cestino");
        ambiente.Deposito.ScrittureRimaste = int.MaxValue;
        Assert.InRange((int)(await anna.Ok(HttpMethod.Get, "/v1/archivio/conteggi"))["cestino"]!, 2, 3);

        // Appena cancellato il primo dei rimasti, qualcuno ripristina l'altro.
        string? salvato = null;
        ambiente.Orologio.Avanza(TimeSpan.FromDays(31));
        VaiAlle(ambiente, 12);
        await anna.Accedi();
        ambiente.Deposito.DopoScrittura = (typeof(CancellazioneContenuto), async () =>
        {
            foreach (var id in ids)
            {
                if (await ambiente.Deposito.Leggi<Contenuto>(famigliaId, id, Annulla) is not null)
                {
                    await anna.Ok(HttpMethod.Post, $"/v1/contenuti/{salvato = id}/ripristina");
                    return;
                }
            }
        }
        );
        Assert.Empty((await Esegui(ambiente)).Falliti);
        Assert.NotNull(salvato);
        await anna.Ok(HttpMethod.Get, $"/v1/contenuti/{salvato}");
        await anna.Ok(HttpMethod.Delete, "/v1/cestino");
        await anna.Ok(HttpMethod.Get, $"/v1/contenuti/{salvato}");
    }
}
