using System.Net;
using System.Text.Json;
using Foresta.Application;
using Foresta.Domain;
using Microsoft.Azure.Cosmos;

namespace Foresta.Infrastructure.Cosmos;

public sealed class DepositoCosmos(Database database) : IDeposito
{
    public async Task<Documento<T>?> Leggi<T>(string partizione, string id, CancellationToken annulla) where T : class, IDocumento
    {
        using var risposta = await Contenitore(typeof(T)).ReadItemStreamAsync(id, new PartitionKey(partizione), cancellationToken: annulla);
        if (risposta.StatusCode == HttpStatusCode.NotFound)
        {
            return null;
        }

        risposta.EnsureSuccessStatusCode();
        using var json = await JsonDocument.ParseAsync(risposta.Content, cancellationToken: annulla);
        var documento = json.RootElement;

        // Nella stessa partizione convivono tipi diversi: un'area non si legge come membro.
        return SchemaDatabase.TipoDi(typeof(T)) is { } tipo && documento.GetProperty("tipo").GetString() != tipo
            ? null
            : Converti<T>(documento);
    }

    public Task<IReadOnlyList<Documento<T>>> Elenca<T>(string partizione, CancellationToken annulla) where T : class, IDocumento
    {
        var query = SchemaDatabase.TipoDi(typeof(T)) is { } tipo
            ? new QueryDefinition("SELECT * FROM c WHERE c.tipo = @tipo").WithParameter("@tipo", tipo)
            : new QueryDefinition("SELECT * FROM c");
        return Contenitore(typeof(T)).Cerca(query, new PartitionKey(partizione), Converti<T>, annulla);
    }

    public Task<IReadOnlyList<Documento<Invito>>> InvitiInAttesa(string famigliaId, CancellationToken annulla) =>
        Contenitore(typeof(Invito)).Cerca(
            new QueryDefinition("SELECT * FROM c WHERE c.famigliaId = @famigliaId AND c.stato = 'in_attesa'").WithParameter("@famigliaId", famigliaId),
            null,
            Converti<Invito>,
            annulla);

    public Task<IReadOnlyList<Membro>> MembriConAccount(CancellationToken annulla) =>
        Contenitore(typeof(Membro)).Cerca(
            new QueryDefinition("SELECT * FROM c WHERE c.tipo = 'membro' AND c.rimossoIl = null AND c.utenteId != null"), null, r => Converti<Membro>(r).Valore, annulla);

    public Task<IReadOnlyList<Documento<Utente>>> UtentiConFid(string fid, CancellationToken annulla) =>
        Contenitore(typeof(Utente)).Cerca(
            new QueryDefinition("SELECT * FROM c WHERE ARRAY_CONTAINS(c.dispositivi, { 'fid': @fid }, true)").WithParameter("@fid", fid), null, Converti<Utente>, annulla);

    public async Task<IReadOnlyList<string>> Scrivi(string partizione, IReadOnlyList<Scrittura> scritture, CancellationToken annulla)
    {
        var contenitore = SchemaDatabase.ContenitoreDi(scritture);
        var transazione = database.GetContainer(contenitore).CreateTransactionalBatch(new PartitionKey(partizione));
        foreach (var scrittura in scritture)
        {
            _ = scrittura switch
            {
                Scrittura.Crea(var documento) => transazione.CreateItemStream(Serializza(documento)),
                Scrittura.Sostituisci(var documento, var etag) => transazione.ReplaceItemStream(
                    documento.Id, Serializza(documento), new TransactionalBatchItemRequestOptions { IfMatchEtag = etag }),
                _ => throw new ArgumentOutOfRangeException(nameof(scritture)),
            };
        }

        using var risposta = await transazione.ExecuteAsync(annulla);
        if (risposta.IsSuccessStatusCode)
        {
            return [.. risposta.Select(r => r.ETag)];
        }

        if (risposta.StatusCode is HttpStatusCode.Conflict or HttpStatusCode.PreconditionFailed or HttpStatusCode.NotFound
            || risposta.Any(r => r.StatusCode is HttpStatusCode.Conflict or HttpStatusCode.PreconditionFailed or HttpStatusCode.NotFound))
        {
            throw new ConflittoScrittura();
        }

        // Solo numeri: il testo dell'errore di Cosmos DB può contenere i dati del documento.
        _ = int.TryParse(risposta.Headers["x-ms-substatus"], out var sottostato);
        throw new CosmosException(
            $"Scrittura non riuscita: stato {(int)risposta.StatusCode}, sottostato {sottostato}", risposta.StatusCode, sottostato, risposta.ActivityId, risposta.RequestCharge);
    }

    public async Task Elimina<T>(string partizione, string id, CancellationToken annulla) where T : class, IDocumento
    {
        using var risposta = await Contenitore(typeof(T)).DeleteItemStreamAsync(id, new PartitionKey(partizione), cancellationToken: annulla);
        if (risposta.StatusCode != HttpStatusCode.NotFound)
        {
            risposta.EnsureSuccessStatusCode();
        }
    }

    private Container Contenitore(Type tipo) => database.GetContainer(SchemaDatabase.ContenitoreDi(tipo));

    internal static Documento<T> Converti<T>(JsonElement json) where T : class, IDocumento =>
        new(json.Deserialize<T>(FormatoJson.Opzioni)!, json.GetProperty("_etag").GetString()!);

    private static MemoryStream Serializza(IDocumento documento) =>
        new(JsonSerializer.SerializeToUtf8Bytes(documento, documento.GetType(), FormatoJson.Opzioni));
}
