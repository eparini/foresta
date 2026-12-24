using System.Text.Json;
using Microsoft.Azure.Cosmos;

namespace Foresta.Infrastructure.Cosmos;

internal static class QueryCosmos
{
    /// <summary>Tutte le righe del risultato. Senza partizione cerca in tutto il contenitore.</summary>
    public static async Task<IReadOnlyList<T>> Cerca<T>(
        this Container contenitore, QueryDefinition query, PartitionKey? partizione, Func<JsonElement, T> converti, CancellationToken annulla)
    {
        var trovati = new List<T>();
        using var pagine = contenitore.GetItemQueryStreamIterator(
            query, requestOptions: new QueryRequestOptions { PartitionKey = partizione });
        while (pagine.HasMoreResults)
        {
            using var risposta = await pagine.ReadNextAsync(annulla);
            risposta.EnsureSuccessStatusCode();
            using var json = await JsonDocument.ParseAsync(risposta.Content, cancellationToken: annulla);
            trovati.AddRange(json.RootElement.GetProperty("Documents").EnumerateArray().Select(converti));
        }

        return trovati;
    }
}
