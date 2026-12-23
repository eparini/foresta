using System.Collections.Concurrent;
using System.Text.Json;
using Foresta.Application;
using Foresta.Domain;
using Foresta.Infrastructure.Cosmos;

namespace Foresta.Api.Tests;

/// <summary>Stesse regole di Cosmos DB: transazioni per partizione, ETag, documenti salvati come JSON.</summary>
internal sealed class DepositoInMemoria : IDeposito
{
    private readonly Dictionary<(string Contenitore, string Partizione, string Id), (Type Tipo, byte[] Json, string Etag)> dati = [];
    private int versione;

    public async Task<Documento<T>?> Leggi<T>(string partizione, string id, CancellationToken annulla) where T : class, IDocumento
    {
        await Task.Yield();
        lock (dati)
        {
            return dati.TryGetValue((SchemaDatabase.ContenitoreDi(typeof(T)), partizione, id), out var d) && d.Tipo == typeof(T) ? Converti<T>(d) : null;
        }
    }

    public Task<IReadOnlyList<Documento<T>>> Elenca<T>(string partizione, CancellationToken annulla) where T : class, IDocumento =>
        Cerca<T>(chiave => chiave.Partizione == partizione, _ => true);

    public Task<IReadOnlyList<Documento<Invito>>> InvitiInAttesa(string famigliaId, CancellationToken annulla) =>
        Cerca<Invito>(_ => true, i => i.FamigliaId == famigliaId && i.Stato == StatoInvito.InAttesa);

    public async Task<IReadOnlyList<string>> Scrivi(string partizione, IReadOnlyList<Scrittura> scritture, CancellationToken annulla)
    {
        await Task.Yield();
        Assert.InRange(scritture.Count, 1, 100);
        var contenitore = SchemaDatabase.ContenitoreDi(scritture);
        lock (dati)
        {
            foreach (var scrittura in scritture)
            {
                var valida = scrittura switch
                {
                    Scrittura.Crea(var d) => !dati.ContainsKey((contenitore, partizione, d.Id)),
                    Scrittura.Sostituisci(var d, var etag) => dati.TryGetValue((contenitore, partizione, d.Id), out var attuale) && attuale.Etag == etag,
                    _ => false,
                };
                if (!valida)
                {
                    throw new ConflittoScrittura();
                }
            }

            var etags = new List<string>();
            foreach (var documento in scritture.Select(s => s is Scrittura.Crea c ? c.Documento : ((Scrittura.Sostituisci)s).Documento))
            {
                etags.Add($"\"v{++versione}\"");
                dati[(contenitore, partizione, documento.Id)] =
                    (documento.GetType(), JsonSerializer.SerializeToUtf8Bytes(documento, documento.GetType(), FormatoJson.Opzioni), etags[^1]);
            }

            return etags;
        }
    }

    public Task Elimina<T>(string partizione, string id, CancellationToken annulla) where T : class, IDocumento
    {
        lock (dati)
        {
            dati.Remove((SchemaDatabase.ContenitoreDi(typeof(T)), partizione, id));
        }

        return Task.CompletedTask;
    }

    private async Task<IReadOnlyList<Documento<T>>> Cerca<T>(Func<(string Contenitore, string Partizione, string Id), bool> dove, Func<T, bool> filtro)
        where T : class, IDocumento
    {
        await Task.Yield();
        lock (dati)
        {
            return [.. dati.Where(d => d.Value.Tipo == typeof(T) && dove(d.Key)).Select(d => Converti<T>(d.Value)).Where(d => filtro(d.Valore))];
        }
    }

    private static Documento<T> Converti<T>((Type, byte[] Json, string Etag) d) where T : class, IDocumento =>
        new(JsonSerializer.Deserialize<T>(d.Json, FormatoJson.Opzioni)!, d.Etag);
}

internal sealed class ArchivioInMemoria : IArchivioFile
{
    public ConcurrentDictionary<string, byte[]> File { get; } = [];

    public Task Salva(string percorso, byte[] dati, string mime, CancellationToken annulla)
    {
        File[percorso] = dati;
        return Task.CompletedTask;
    }

    public Task<Stream?> Leggi(string percorso, CancellationToken annulla) =>
        Task.FromResult<Stream?>(File.TryGetValue(percorso, out var dati) ? new MemoryStream(dati) : null);

    public Task Elimina(string percorso, CancellationToken annulla)
    {
        File.TryRemove(percorso, out _);
        return Task.CompletedTask;
    }

    public Task EliminaCartella(string cartella, CancellationToken annulla) =>
        Task.WhenAll(File.Keys.Where(p => p.StartsWith(cartella, StringComparison.Ordinal)).Select(p => Elimina(p, annulla)));
}

/// <summary>Il token di prova è l'email: chi la scrive è quella persona.</summary>
internal sealed class GoogleFinto : IVerificaGoogle
{
    public Task<IdentitaGoogle> Verifica(string idToken, CancellationToken annulla) =>
        idToken.Contains('@') ? Task.FromResult(new IdentitaGoogle($"google-{idToken}", idToken)) : throw new RegolaViolata("token_google_non_valido");
}

/// <summary>Lascia passare un numero fisso di scritture, poi si interrompe come farebbe un processo che muore.</summary>
internal sealed class DepositoFragile(IDeposito vero) : IDeposito
{
    public int ScrittureRimaste { get; set; } = int.MaxValue;

    /// <summary>Eseguita una volta sola, subito dopo la scrittura di un documento di quel tipo.</summary>
    public (Type Tipo, Func<Task> Azione)? DopoScrittura { get; set; }

    public Task<Documento<T>?> Leggi<T>(string partizione, string id, CancellationToken annulla) where T : class, IDocumento =>
        vero.Leggi<T>(partizione, id, annulla);

    public Task<IReadOnlyList<Documento<T>>> Elenca<T>(string partizione, CancellationToken annulla) where T : class, IDocumento =>
        vero.Elenca<T>(partizione, annulla);

    public Task<IReadOnlyList<Documento<Invito>>> InvitiInAttesa(string famigliaId, CancellationToken annulla) =>
        vero.InvitiInAttesa(famigliaId, annulla);

    public async Task<IReadOnlyList<string>> Scrivi(string partizione, IReadOnlyList<Scrittura> scritture, CancellationToken annulla)
    {
        if (ScrittureRimaste-- <= 0)
        {
            throw new IOException("Interrotto");
        }

        var etags = await vero.Scrivi(partizione, scritture, annulla);
        if (DopoScrittura is var (tipo, azione)
            && scritture.Any(s => (s is Scrittura.Crea c ? c.Documento : ((Scrittura.Sostituisci)s).Documento).GetType() == tipo))
        {
            DopoScrittura = null;
            await azione();
        }

        return etags;
    }

    public Task Elimina<T>(string partizione, string id, CancellationToken annulla) where T : class, IDocumento =>
        ScrittureRimaste-- > 0 ? vero.Elimina<T>(partizione, id, annulla) : throw new IOException("Interrotto");
}
