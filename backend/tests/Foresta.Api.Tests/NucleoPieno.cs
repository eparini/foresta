using System.Net.Http.Headers;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;
using Foresta.Application;
using Foresta.Domain;
using Foresta.Prove;
using Foresta.Infrastructure.Cosmos;
using Foresta.Worker;
using Microsoft.Azure.Cosmos;
using Microsoft.Extensions.DependencyInjection;

namespace Foresta.Api.Tests;

/// <summary>Un nucleo con qualcosa in ogni contenitore, per le prove di F-ESP-01 e F-ESP-02.</summary>
internal static class NucleoPieno
{
    private const string Contenuti = "/v1/contenuti";

    private static CancellationToken Annulla => TestContext.Current.CancellationToken;

    public static string Nuovo() => Identificativo.DaChiave(Guid.NewGuid().ToString());

    public static string Id(JsonNode? nodo) => (string)nodo!["id"]!;

    public static ByteArrayContent Foto() => new([0xFF, 0xD8, 0xFF, 0xE0]) { Headers = { ContentType = new MediaTypeHeaderValue("image/jpeg") } };

    public static async Task<string> File(Ambiente ambiente, Persona chi, byte[] dati, string nome, string mime)
    {
        var creato = await chi.Crea(Contenuti, new
        {
            origine = "file",
            file = new { nomeOriginale = nome, mime, @byte = dati.Length, sha256 = Convert.ToHexStringLower(SHA256.HashData(dati)) },
        });
        var id = Id(creato["contenuto"]);
        Assert.True(await ambiente.Carica(creato["caricamento"]!, dati));
        await chi.Ok(HttpMethod.Post, $"{Contenuti}/{id}/completa");
        return id;
    }

    public static async Task<string> Nota(Persona chi, string testo) =>
        Id((await chi.Crea(Contenuti, new { origine = "scritta", nota = new { testo } }))["contenuto"]);

    /// <summary>Il worker, finché la coda è vuota.</summary>
    public static async Task Consuma(Ambiente ambiente)
    {
        var ciclo = ambiente.Services.GetRequiredService<CicloCoda>();
        for (var vuote = 0; vuote < 2;)
        {
            vuote = await ciclo.TrattaProssimo(Annulla) ? 0 : vuote + 1;
        }
    }

    public static async Task<Persona> Riempi(Scena scena)
    {
        var (ambiente, anna) = (scena.Ambiente, scena.Anna);
        var (bruno, brunoId) = await ambiente.Aggiungi(anna);
        await anna.Crea("/v1/famiglia/membri", new { nome = "Carla", colore = "sole" });
        await anna.Crea("/v1/famiglia/aree", new { nome = "Viaggi" });
        await anna.Crea("/v1/famiglia/inviti", new { email = $"ospite-{Guid.NewGuid():N}@example.com", nome = "Dario", colore = "lilla" });
        await bruno.Ok(HttpMethod.Put, $"/v1/famiglia/membri/{brunoId}/foto", Foto());
        await File(ambiente, bruno, [.. Documenti.Pdf(Documenti.Bolletta), .. Guid.NewGuid().ToByteArray()], "bolletta.pdf", FormatoFile.Pdf);
        await Nota(anna, "Ricordarsi il latte");
        var cestino = await Nota(anna, "Da buttare");
        await Consuma(ambiente);
        await anna.Ok(HttpMethod.Delete, $"{Contenuti}/{cestino}");
        await File(ambiente, bruno, Encoding.UTF8.GetBytes($"Ancora in coda {Guid.NewGuid()}"), "coda.txt", FormatoFile.Testo);

        await anna.Crea("/v1/eventi", new { titolo = "Dentista", giorno = "2027-01-31" });
        await anna.Crea("/v1/pagamenti", new { fornitore = "Gas Inventato", causale = "Gas", importoCentesimi = 1234, areaId = "area-bollette" });
        await anna.Ok(HttpMethod.Put, $"/v1/liste/{Nuovo()}", new { nome = "Vacanze" });
        foreach (var persona in new[] { anna, bruno })
        {
            await persona.Ok(HttpMethod.Put, $"/v1/dispositivi/{Nuovo()}", new { fid = $"fid-{Guid.NewGuid():N}" });
            await ChatTest.Chiedi(persona, await ChatTest.Apri(persona), "Quando scade la bolletta della luce?");
            await persona.Ok(HttpMethod.Get, "/v1/briefing");
        }

        return bruno;
    }

    public static async Task<IReadOnlyList<Membro>> Membri(Scena scena) =>
        [.. (await scena.Ambiente.Deposito.Elenca<Membro>(scena.FamigliaId, Annulla)).Select(m => m.Valore)];

    /// <summary>
    /// Tutto ciò che nel database e nei file parla ancora di uno di quegli identificativi, cercato senza passare dal
    /// codice che elimina.
    /// </summary>
    public static async Task<IReadOnlyList<string>> Residui(Ambiente ambiente, params string[] ids)
    {
        var trovati = new List<string>();
        foreach (var id in ids)
        {
            trovati.AddRange(await ambiente.Archivio.Elenca($"{id}/", Annulla));
            if (ambiente.Esportazioni.Vero is EsportazioniInMemoria zip)
            {
                trovati.AddRange(zip.File.Keys.Where(f => f.Contains(id, StringComparison.Ordinal)));
            }

            if (((NucleiFragile)ambiente.Nuclei).Vero is NucleiInMemoria memoria)
            {
                trovati.AddRange(memoria.Deposito.Con(id));
                trovati.AddRange((await memoria.Documenti(id, Annulla)).Select(d => $"{d}"));
                continue;
            }

            var blob = ambiente.Services.GetRequiredService<Azure.Storage.Blobs.BlobServiceClient>().GetBlobContainerClient($"{ambiente.Database}-zip");
            await foreach (var file in blob.GetBlobsAsync(new Azure.Storage.Blobs.Models.GetBlobsOptions { Prefix = $"{id}/" }, Annulla))
            {
                trovati.Add(file.Name);
            }

            var database = ambiente.Services.GetRequiredService<CosmosClient>().GetDatabase(ambiente.Database);
            foreach (var contenitore in SchemaDatabase.Contenitori(testoItaliano: false))
            {
                using var righe = database.GetContainer(contenitore.Id).GetItemQueryIterator<Dictionary<string, string>>(
                    new QueryDefinition("SELECT c.id FROM c WHERE c.famigliaId = @id OR c.membroId = @id OR c.id = @id").WithParameter("@id", id));
                while (righe.HasMoreResults)
                {
                    trovati.AddRange((await righe.ReadNextAsync(Annulla)).Select(r => $"{contenitore.Id} {r["id"]}"));
                }
            }
        }

        return trovati;
    }
}
