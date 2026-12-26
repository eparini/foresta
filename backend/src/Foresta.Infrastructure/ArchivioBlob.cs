using Azure;
using Azure.Storage.Blobs;
using Azure.Storage.Blobs.Models;
using Azure.Storage.Blobs.Specialized;
using Azure.Storage.Sas;
using Foresta.Application;

namespace Foresta.Infrastructure;

public sealed class ArchivioBlob(BlobServiceClient servizio, TimeProvider orologio, string nome = ArchivioBlob.Contenitore) : IArchivioFile, IDisposable
{
    public const string Contenitore = "contenuti";

    private static readonly TimeSpan DurataChiave = TimeSpan.FromDays(1);
    private static readonly TimeSpan DurataCopia = TimeSpan.FromMinutes(5);

    private readonly BlobContainerClient contenitore = servizio.GetBlobContainerClient(nome);
    private readonly SemaphoreSlim rinnovo = new(1);
    private UserDelegationKey? chiave;

    public Task Salva(string percorso, byte[] dati, string mime, CancellationToken annulla) =>
        contenitore.GetBlobClient(percorso).UploadAsync(
            BinaryData.FromBytes(dati), new BlobUploadOptions { HttpHeaders = new BlobHttpHeaders { ContentType = mime } }, annulla);

    public async Task<Stream?> Leggi(string percorso, CancellationToken annulla)
    {
        try
        {
            return await contenitore.GetBlobClient(percorso).OpenReadAsync(new BlobOpenReadOptions(allowModifications: false), annulla);
        }
        catch (RequestFailedException e) when (e.Status == 404)
        {
            return null;
        }
    }

    public async Task<T> Esamina<T>(string percorso, Func<FileAperto, Task<T>> esame, CancellationToken annulla)
    {
        try
        {
            var blob = contenitore.GetBlobClient(percorso);
            BlobProperties proprieta = await blob.GetPropertiesAsync(cancellationToken: annulla);

            // Legge a blocchi, tutti della stessa versione: se il file cambia a metà la lettura fallisce.
            var opzioni = new BlobOpenReadOptions(allowModifications: false) { Conditions = new BlobRequestConditions { IfMatch = proprieta.ETag } };
            await using var contenuto = await blob.OpenReadAsync(opzioni, annulla);
            return await esame(new FileAperto(contenuto, proprieta.ContentLength, proprieta.ETag.ToString()));
        }
        catch (RequestFailedException e) when (e.Status is 404 or 412)
        {
            throw new FileCambiato(mancante: e.Status == 404);
        }
    }

    /// <summary>
    /// "Copy Blob From URL", che è sincrona fino a 256 MiB. "Copy Blob" non promette tempi, nemmeno
    /// per file piccoli, e intanto lascia una destinazione vuota.
    /// </summary>
    public async Task<long> Copia(string origine, string versione, string destinazione, CancellationToken annulla)
    {
        try
        {
            var nuovo = contenitore.GetBlobClient(destinazione);
            var firmata = await Firma(new BlobSasBuilder(BlobSasPermissions.Read, orologio.GetUtcNow() + DurataCopia), origine, annulla);
            BlobCopyInfo esito = await nuovo.SyncCopyFromUriAsync(new Uri(firmata), new BlobCopyFromUriOptions
            {
                SourceConditions = new BlobRequestConditions { IfMatch = new ETag(versione) },
                DestinationConditions = new BlobRequestConditions { IfNoneMatch = ETag.All },
            }, annulla);

            if (esito.CopyStatus != CopyStatus.Success)
            {
                throw new IOException("Copia non conclusa");
            }

            BlobProperties proprieta = await nuovo.GetPropertiesAsync(cancellationToken: annulla);
            return proprieta.ContentLength;
        }
        catch (RequestFailedException e) when (e.Status is 404 or 409 or 412)
        {
            throw new FileCambiato(mancante: e.Status == 404);
        }
    }

    public async Task<Caricamento> FirmaScrittura(string percorso, string mime, DateTimeOffset scadeIl, CancellationToken annulla)
    {
        scadeIl = AlSecondo(scadeIl);
        var url = await Firma(new BlobSasBuilder(BlobSasPermissions.Write, scadeIl), percorso, annulla);
        return new Caricamento(url, new Dictionary<string, string> { ["Content-Type"] = mime, ["x-ms-blob-type"] = "BlockBlob" }, scadeIl);
    }

    /// <summary>Un blocco per volta. Finché non è finito il file non si vede; se `scrivi` fallisce non resta.</summary>
    /// <returns>I byte scritti.</returns>
    public async Task<long> Scrivi(string percorso, string mime, Func<Stream, Task> scrivi, CancellationToken annulla)
    {
        var blob = contenitore.GetBlockBlobClient(percorso);
        try
        {
            await using (var flusso = await blob.OpenWriteAsync(
                overwrite: true, new BlockBlobOpenWriteOptions { HttpHeaders = new BlobHttpHeaders { ContentType = mime } }, annulla))
            {
                await scrivi(flusso);
            }

            BlobProperties proprieta = await blob.GetPropertiesAsync(cancellationToken: annulla);
            return proprieta.ContentLength;
        }
        catch
        {
            // Chiudere il flusso salva anche un file a metà.
            await blob.DeleteIfExistsAsync(cancellationToken: CancellationToken.None);
            throw;
        }
    }

    public Task<UrlLettura> FirmaLettura(string percorso, string mime, DateTimeOffset scadeIl, CancellationToken annulla) =>
        FirmaLettura(percorso, mime, "attachment", scadeIl, annulla);

    /// <param name="disposizione">`Content-Disposition`, con un nome che non viene da fuori.</param>
    internal async Task<UrlLettura> FirmaLettura(string percorso, string mime, string disposizione, DateTimeOffset scadeIl, CancellationToken annulla)
    {
        scadeIl = AlSecondo(scadeIl);

        // Il tipo è quello verificato, non quello scritto da chi ha caricato. Un browser scarica e non esegue.
        var firma = new BlobSasBuilder(BlobSasPermissions.Read, scadeIl) { ContentType = mime, ContentDisposition = disposizione };
        return new UrlLettura(await Firma(firma, percorso, annulla), scadeIl);
    }

    public Task Elimina(string percorso, CancellationToken annulla) =>
        contenitore.GetBlobClient(percorso).DeleteIfExistsAsync(cancellationToken: annulla);

    public async Task EliminaCartella(string cartella, CancellationToken annulla)
    {
        foreach (var percorso in await Elenca(cartella, annulla))
        {
            await Elimina(percorso, annulla);
        }
    }

    public async Task<IReadOnlyList<string>> Elenca(string inizio, CancellationToken annulla)
    {
        var percorsi = new List<string>();
        await foreach (var blob in contenitore.GetBlobsAsync(new GetBlobsOptions { Prefix = inizio }, annulla))
        {
            percorsi.Add(blob.Name);
        }

        return percorsi;
    }

    public void Dispose() => rinnovo.Dispose();

    /// <summary>
    /// Sull'emulatore firma con la chiave locale. In Azure le chiavi dell'account sono disattivate:
    /// si firma con una chiave di delega ottenuta dall'identità gestita.
    /// </summary>
    private async Task<string> Firma(BlobSasBuilder firma, string percorso, CancellationToken annulla)
    {
        var blob = contenitore.GetBlobClient(percorso);
        (firma.BlobContainerName, firma.BlobName, firma.Resource) = (contenitore.Name, percorso, "b");
        if (blob.CanGenerateSasUri)
        {
            return blob.GenerateSasUri(firma).AbsoluteUri;
        }

        firma.Protocol = SasProtocol.Https;
        var parametri = firma.ToSasQueryParameters(await ChiaveDelega(firma.ExpiresOn, annulla), servizio.AccountName);
        return new BlobUriBuilder(blob.Uri) { Sas = parametri }.ToUri().AbsoluteUri;
    }

    /// <summary>Una firma non vale oltre la sua chiave: si rinnova prima.</summary>
    private async Task<UserDelegationKey> ChiaveDelega(DateTimeOffset finoA, CancellationToken annulla)
    {
        if (chiave is { } attuale && finoA < attuale.SignedExpiresOn)
        {
            return attuale;
        }

        await rinnovo.WaitAsync(annulla);
        try
        {
            if (chiave is null || finoA >= chiave.SignedExpiresOn)
            {
                chiave = await servizio.GetUserDelegationKeyAsync(new BlobGetUserDelegationKeyOptions(orologio.GetUtcNow() + DurataChiave), annulla);
            }

            return chiave;
        }
        finally
        {
            rinnovo.Release();
        }
    }

    /// <summary>La scadenza dentro la firma non ha frazioni di secondo.</summary>
    private static DateTimeOffset AlSecondo(DateTimeOffset istante) => DateTimeOffset.FromUnixTimeSeconds(istante.ToUnixTimeSeconds());
}
