using Azure.Storage.Blobs;
using Foresta.Application;

namespace Foresta.Infrastructure;

/// <summary>Contenitore a parte: il deploy gli dà una regola che cancella i file dopo 2 giorni (SPEC 7.1).</summary>
public sealed class ArchivioEsportazioni(BlobServiceClient servizio, TimeProvider orologio, string nome = ArchivioEsportazioni.Contenitore) : IArchivioEsportazioni, IDisposable
{
    public const string Contenitore = "esportazioni";
    private const string Mime = "application/zip";

    private readonly ArchivioBlob archivio = new(servizio, orologio, nome);

    public Task<long> Scrivi(string percorso, Func<Stream, Task> scrivi, CancellationToken annulla) => archivio.Scrivi(percorso, Mime, scrivi, annulla);

    public Task<UrlLettura> FirmaLettura(string percorso, string nome, DateTimeOffset scadeIl, CancellationToken annulla) =>
        archivio.FirmaLettura(percorso, Mime, $"attachment; filename=\"{nome}\"", scadeIl, annulla);

    public Task EliminaCartella(string cartella, CancellationToken annulla) => archivio.EliminaCartella(cartella, annulla);

    public void Dispose() => archivio.Dispose();
}
