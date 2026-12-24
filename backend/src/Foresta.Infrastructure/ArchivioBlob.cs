using Azure;
using Azure.Storage.Blobs;
using Azure.Storage.Blobs.Models;
using Azure.Storage.Blobs.Specialized;
using Azure.Storage.Sas;
using Foresta.Application;

namespace Foresta.Infrastructure;

public sealed class ArchivioBlob(BlobServiceClient servizio, TimeProvider orologio) : IArchivioFile, IDisposable
{
    public const string Contenitore = "contenuti";

    private static readonly TimeSpan DurataChiave = TimeSpan.FromDays(1);

    private readonly BlobContainerClient contenitore = servizio.GetBlobContainerClient(Contenitore);
    private readonly SemaphoreSlim rinnovo = new(1);
    private UserDelegationKey? chiave;

    public Task Salva(string percorso, byte[] dati, string mime, CancellationToken annulla) =>
        contenitore.GetBlobClient(percorso).UploadAsync(
            BinaryData.FromBytes(dati), new BlobUploadOptions { HttpHeaders = new BlobHttpHeaders { ContentType = mime } }, annulla);

    public async Task<Stream?> Leggi(string percorso, CancellationToken annulla) => (await Apri(percorso, annulla))?.Contenuto;

    public async Task<FileAperto?> Apri(string percorso, CancellationToken annulla)
    {
        try
        {
            var blob = contenitore.GetBlobClient(percorso);
            BlobProperties proprieta = await blob.GetPropertiesAsync(cancellationToken: annulla);

            // Legge a blocchi, tutti della stessa versione: se il file cambia a metà la lettura fallisce.
            var opzioni = new BlobOpenReadOptions(allowModifications: false) { Conditions = new BlobRequestConditions { IfMatch = proprieta.ETag } };
            return new FileAperto(await blob.OpenReadAsync(opzioni, annulla), proprieta.ContentLength, proprieta.ETag.ToString());
        }
        catch (RequestFailedException e) when (e.Status == 404)
        {
            return null;
        }
    }

    public async Task<bool> Copia(string origine, string versione, string destinazione, CancellationToken annulla)
    {
        try
        {
            // Nello stesso account l'origine si legge con le stesse credenziali: non serve firmarla.
            var nuovo = contenitore.GetBlobClient(destinazione);
            await nuovo.StartCopyFromUriAsync(
                contenitore.GetBlobClient(origine).Uri,
                new BlobCopyFromUriOptions { SourceConditions = new BlobRequestConditions { IfMatch = new ETag(versione) } },
                annulla);

            // Di solito è già finita. Si guarda la destinazione, e non questa copia: due richieste
            // uguali insieme si sovrascrivono a vicenda, con lo stesso contenuto.
            while (true)
            {
                BlobProperties proprieta = await nuovo.GetPropertiesAsync(cancellationToken: annulla);
                if (proprieta.BlobCopyStatus != CopyStatus.Pending)
                {
                    return proprieta.BlobCopyStatus == CopyStatus.Success;
                }

                await Task.Delay(250, annulla);
            }
        }
        catch (RequestFailedException e) when (e.Status is 404 or 409 or 412)
        {
            return false;
        }
    }

    public async Task<Caricamento> FirmaScrittura(string percorso, string mime, DateTimeOffset scadeIl, CancellationToken annulla)
    {
        scadeIl = AlSecondo(scadeIl);
        var url = await Firma(new BlobSasBuilder(BlobSasPermissions.Write, scadeIl), percorso, annulla);
        return new Caricamento(url, new Dictionary<string, string> { ["Content-Type"] = mime, ["x-ms-blob-type"] = "BlockBlob" }, scadeIl);
    }

    public async Task<UrlLettura> FirmaLettura(string percorso, string mime, DateTimeOffset scadeIl, CancellationToken annulla)
    {
        scadeIl = AlSecondo(scadeIl);

        // Il tipo è quello verificato, non quello scritto da chi ha caricato. Un browser scarica e non esegue.
        var firma = new BlobSasBuilder(BlobSasPermissions.Read, scadeIl) { ContentType = mime, ContentDisposition = "attachment" };
        return new UrlLettura(await Firma(firma, percorso, annulla), scadeIl);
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
