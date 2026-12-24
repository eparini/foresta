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
        foreach (var derivato in new[] { "anteprima.jpg", "testo.json" })
        {
            await ambiente.Archivio.Salva($"{famigliaId}/{vecchio}/{derivato}", [7], "application/x-prova", Annulla);
        }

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
        Assert.Single(await ambiente.Archivio.Elenca($"{famigliaId}/{vecchio}/originale-", Annulla));
        ambiente.Orologio.Avanza(CancellazioneContenuto.Attesa);
        Assert.Empty((await Esegui(ambiente)).Falliti);
        Assert.Empty(await ambiente.Archivio.Elenca($"{famigliaId}/", Annulla));
        Assert.True((await ambiente.Deposito.Leggi<CancellazioneContenuto>(famigliaId, vecchio, Annulla))!.Valore.Ttl > 24 * 60 * 60);
        Assert.Equal(0, (await Esegui(ambiente)).CartelleCancellate);
    }

    [Fact] // SPEC 7.2: la chiave di idempotenza vale 24 ore
    public async Task Un_contenuto_cancellato_non_rinasce_ripetendo_la_richiesta()
    {
        await using var ambiente = await Prepara();
        VaiAlle(ambiente, 12);
        var (anna, _) = await ambiente.EntraConFamiglia();
        var chiave = Persona.NuovaChiave();
        var nota = new { origine = "scritta", nota = new { testo = "da dimenticare" } };
        var id = (string)(await anna.Ok(HttpMethod.Post, "/v1/contenuti", nota, chiave))["contenuto"]!["id"]!;
        await anna.Ok(HttpMethod.Delete, $"/v1/contenuti/{id}");
        await anna.Ok(HttpMethod.Delete, "/v1/cestino");
        for (var ore = 0; ore < 23; ore += 11)
        {
            ambiente.Orologio.Avanza(TimeSpan.FromHours(11));
            Assert.Empty((await Esegui(ambiente)).Falliti);
            await anna.Accedi();
            await anna.Rifiutata(HttpStatusCode.Conflict, "stato_non_compatibile", HttpMethod.Post, "/v1/contenuti", nota, chiave);
        }
    }

    [Fact] // SPEC 7.1
    public async Task I_resti_di_un_caricamento_accettato_si_cancellano_e_l_originale_resta()
    {
        await using var ambiente = await Prepara();
        var (anna, famiglia) = await ambiente.EntraConFamiglia();
        var cartella = $"{famiglia["id"]}/";
        var dati = RandomNumberGenerator.GetBytes(100);
        var (id, caricamento) = await Crea(anna, dati);
        await ambiente.Carica(caricamento, dati);
        await anna.Ok(HttpMethod.Post, $"/v1/contenuti/{id}/completa");
        var originale = Assert.Single(await ambiente.Archivio.Elenca(cartella, Annulla));

        // Tipo e nome corretti dopo l'accettazione: il file salvato resta quello.
        await ambiente.Cambia((string)famiglia["id"]!, id, c => c with { File = c.File! with { Mime = "application/pdf", NomeOriginale = "nuovo.pdf" } });

        // Un invio tardivo e la copia di una `completa` interrotta.
        await ambiente.Carica(caricamento, [1, 2, 3]);
        await ambiente.Archivio.Salva($"{cartella}{id}/originale-{Identificativo.Nuovo(DateTimeOffset.UtcNow)}.bin", [4], "application/x-prova", Annulla);
        await ambiente.Archivio.Salva($"{cartella}{id}/testo.json", [5], "application/json", Annulla);
        Assert.Empty((await Esegui(ambiente)).Falliti);
        Assert.Equal(4, (await ambiente.Archivio.Elenca(cartella, Annulla)).Count);

        ambiente.Orologio.Avanza(RiordinoFile.Attesa);
        var esito = await Esegui(ambiente);
        Assert.Empty(esito.Falliti);
        Assert.True(esito.Riordinati >= 1);
        Assert.Equal([originale, $"{cartella}{id}/testo.json"], (await ambiente.Archivio.Elenca(cartella, Annulla)).Order(StringComparer.Ordinal));
        await anna.Accedi();
        Assert.Equal(dati, await ambiente.Scarica(await anna.Ok(HttpMethod.Get, $"/v1/contenuti/{id}/file")));
        Assert.Equal(0, (await Esegui(ambiente)).Riordinati);
    }

    [Fact] // SPEC 7.1
    public async Task Se_l_originale_accettato_manca_il_riordino_non_elimina_nulla()
    {
        await using var ambiente = await Prepara();
        var (anna, famiglia) = await ambiente.EntraConFamiglia();
        var dati = RandomNumberGenerator.GetBytes(100);
        var (id, caricamento) = await Crea(anna, dati);
        await ambiente.Carica(caricamento, dati);
        await anna.Ok(HttpMethod.Post, $"/v1/contenuti/{id}/completa");
        var cartella = $"{famiglia["id"]}/{id}/";
        var originale = Assert.Single(await ambiente.Archivio.Elenca(cartella, Annulla));
        var altra = $"{cartella}originale-{Identificativo.Nuovo(DateTimeOffset.UtcNow)}.bin";
        await ambiente.Archivio.Salva(altra, dati, "application/x-prova", Annulla);
        await ambiente.Archivio.Elimina(originale, Annulla);

        ambiente.Orologio.Avanza(RiordinoFile.Attesa);
        Assert.Equal((id, nameof(FileNotFoundException)), Assert.Single((await Esegui(ambiente)).Falliti));
        Assert.Equal([altra], await ambiente.Archivio.Elenca(cartella, Annulla));

        // Tornato l'originale, il riordino si conclude.
        await ambiente.Archivio.Salva(originale, dati, "application/x-prova", Annulla);
        Assert.Empty((await Esegui(ambiente)).Falliti);
        Assert.Equal([originale], await ambiente.Archivio.Elenca(cartella, Annulla));
    }

    [Fact] // F-ACQ-10
    public async Task Un_invio_abbandonato_smette_di_contare_come_doppione_quando_scade_il_suo_url()
    {
        await using var ambiente = await Prepara();
        var (anna, _) = await ambiente.EntraConFamiglia();
        var dati = RandomNumberGenerator.GetBytes(100);
        var (id, _) = await Crea(anna, dati);
        var corpo = new
        {
            origine = "file",
            file = new { nomeOriginale = "x.bin", mime = "application/x-prova", @byte = dati.Length, sha256 = Convert.ToHexStringLower(SHA256.HashData(dati)) },
        };
        Task Rifiutato() => anna.Rifiutata(HttpStatusCode.Conflict, "file_gia_presente", HttpMethod.Post, "/v1/contenuti", corpo, Persona.NuovaChiave());

        ambiente.Orologio.Avanza(TimeSpan.FromMinutes(14));
        await Rifiutato();
        await anna.Ok(HttpMethod.Post, $"/v1/contenuti/{id}/caricamento");
        ambiente.Orologio.Avanza(TimeSpan.FromMinutes(14));
        await anna.Accedi();
        await Rifiutato();
        ambiente.Orologio.Avanza(TimeSpan.FromMinutes(2));
        await Crea(anna, dati);
        await Rifiutato();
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
