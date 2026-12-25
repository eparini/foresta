using Azure.Storage.Blobs;
using Azure.Storage.Queues;
using Foresta.Infrastructure.Cosmos;
using Microsoft.Azure.Cosmos;

namespace Foresta.Infrastructure;

/// <summary>
/// Emulatori di `compose.yaml`. Le chiavi sono quelle pubbliche, uguali per tutti, della
/// documentazione Microsoft: non sono segreti e non aprono nulla fuori da questo computer.
/// </summary>
public static class EmulatoriLocali
{
    internal const string ChiaveCosmos = "C2y6yDjf5/R+ob0N8A7Cgv30VRDJIWEHLM+4QDU5DE2nQ9nDuVTqobD4b8mGGyPMbIZnqyMsEcaGQy67XIw/Jw==";
    internal const string AccountStorage = "devstoreaccount1";
    internal const string ChiaveStorage = "Eby8vdM02xNOcqFlqUwJPLlmEtlCDXJ1OUzFT50uSRZ6IFsuFq2UVErCz4I6tq/K1SZFPTOtr/KBHBeksoGMGw==";

    /// <summary>Altrove li crea il deploy.</summary>
    public static async Task Prepara(CosmosClient cosmos, BlobServiceClient blob, QueueServiceClient code, CancellationToken annulla,
        string database = SchemaDatabase.Nome, string file = ArchivioBlob.Contenitore, string coda = CodaAzure.Nome, string esportazioni = ArchivioEsportazioni.Contenitore)
    {
        if (!cosmos.Endpoint.IsLoopback || !blob.Uri.IsLoopback || !code.Uri.IsLoopback)
        {
            throw new InvalidOperationException("Solo per gli emulatori locali");
        }

        Database creato = await cosmos.CreateDatabaseIfNotExistsAsync(database, cancellationToken: annulla);
        foreach (var contenitore in SchemaDatabase.Contenitori(testoItaliano: false, VectorIndexType.DiskANN))
        {
            await creato.CreateContainerIfNotExistsAsync(contenitore, cancellationToken: annulla);
        }

        await blob.GetBlobContainerClient(file).CreateIfNotExistsAsync(cancellationToken: annulla);
        await blob.GetBlobContainerClient(esportazioni).CreateIfNotExistsAsync(cancellationToken: annulla);
        await code.GetQueueClient(coda).CreateIfNotExistsAsync(cancellationToken: annulla);
        await code.GetQueueClient(CodaAzure.Errori(coda)).CreateIfNotExistsAsync(cancellationToken: annulla);
    }
}
