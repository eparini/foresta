using Azure;
using Azure.Storage.Blobs;
using Azure.Storage.Blobs.Models;
using Foresta.Application;

namespace Foresta.Infrastructure;

public sealed class ArchivioBlob(BlobContainerClient contenitore) : IArchivioFile
{
    public const string Contenitore = "contenuti";

    public Task Salva(string percorso, byte[] dati, string mime, CancellationToken annulla) =>
        contenitore.GetBlobClient(percorso).UploadAsync(
            BinaryData.FromBytes(dati), new BlobUploadOptions { HttpHeaders = new BlobHttpHeaders { ContentType = mime } }, annulla);

    public async Task<Stream?> Leggi(string percorso, CancellationToken annulla)
    {
        try
        {
            return await contenitore.GetBlobClient(percorso).OpenReadAsync(cancellationToken: annulla);
        }
        catch (RequestFailedException e) when (e.Status == 404)
        {
            return null;
        }
    }

    public Task Elimina(string percorso, CancellationToken annulla) =>
        contenitore.GetBlobClient(percorso).DeleteIfExistsAsync(cancellationToken: annulla);

    public async Task EliminaCartella(string cartella, CancellationToken annulla)
    {
        await foreach (var blob in contenitore.GetBlobsAsync(new GetBlobsOptions { Prefix = cartella }, annulla))
        {
            await Elimina(blob.Name, annulla);
        }
    }
}
