using System.Net;
using System.Runtime.CompilerServices;
using System.Text.Json;
using Foresta.Application;
using Foresta.Domain;
using Microsoft.Azure.Cosmos;

namespace Foresta.Infrastructure.Cosmos;

public sealed class NucleiCosmos(Database database) : IArchivioNuclei
{
    /// <summary>[A] Documenti per pagina: una nota o una lista possono essere lunghe.</summary>
    private const int PerPagina = 100;

    /// <summary>
    /// Percorre i contenitori di <see cref="SchemaDatabase"/>: uno nuovo o segue la stessa regola, e i suoi documenti
    /// hanno `famigliaId`, o va aggiunto qui.
    /// </summary>
    public async Task<IReadOnlyList<ChiaveDocumento>> Documenti(string famigliaId, CancellationToken annulla)
    {
        var trovati = new List<ChiaveDocumento>();
        foreach (var contenitore in SchemaDatabase.Contenitori(testoItaliano: false))
        {
            if (contenitore.PartitionKeyPath is "/id" or "/utenteId")
            {
                // Delle persone, non del nucleo.
                continue;
            }

            var chiave = contenitore.PartitionKeyPath[1..];
            trovati.AddRange(await database.GetContainer(contenitore.Id).Cerca(
                new QueryDefinition($"SELECT c.id, c.{chiave} AS partizione FROM c WHERE c.famigliaId = @famigliaId AND NOT (IS_DEFINED(c.tipo) AND c.tipo = 'eliminazione')")
                    .WithParameter("@famigliaId", famigliaId),
                chiave == "famigliaId" ? new PartitionKey(famigliaId) : null,
                r => new ChiaveDocumento(contenitore.Id, r.GetProperty("partizione").GetString()!, r.GetProperty("id").GetString()!),
                annulla));
        }

        return trovati;
    }

    public Task<IReadOnlyList<string>> Utenti(string famigliaId, CancellationToken annulla) =>
        Contenitore<Utente>().Cerca(
            new QueryDefinition("SELECT c.id FROM c WHERE c.famigliaId = @famigliaId").WithParameter("@famigliaId", famigliaId), null, r => r.GetProperty("id").GetString()!, annulla);

    public async Task Cancella(ChiaveDocumento documento, CancellationToken annulla)
    {
        using var risposta = await database.GetContainer(documento.Contenitore).DeleteItemStreamAsync(documento.Id, new PartitionKey(documento.Partizione), cancellationToken: annulla);
        if (risposta.StatusCode != HttpStatusCode.NotFound)
        {
            risposta.EnsureSuccessStatusCode();
        }
    }

    public Task<IReadOnlyList<EliminazioneNucleo>> Eliminati(CancellationToken annulla) =>
        Contenitore<EliminazioneNucleo>().Cerca(
            new QueryDefinition("SELECT * FROM c WHERE c.tipo = 'eliminazione'"), null, r => DepositoCosmos.Converti<EliminazioneNucleo>(r).Valore, annulla);

    public Task<IReadOnlyList<Esportazione>> EsportazioniInSospeso(DateTimeOffset istante, DateTimeOffset adesso, CancellationToken annulla) =>
        Contenitore<Esportazione>().Cerca(
            new QueryDefinition("""
                SELECT * FROM c WHERE c.tipo = 'esportazione' AND (
                    (c.stato = 'in_preparazione' AND c.aggiornataIl <= @istante) OR (c.stato = 'pronta' AND c.scadeIl <= @adesso)
                    OR (c.stato = 'errore' AND c.pulita = false))
                """).WithParameter("@istante", Istante(istante)).WithParameter("@adesso", Istante(adesso)),
            null, r => DepositoCosmos.Converti<Esportazione>(r).Valore, annulla);

    public IAsyncEnumerable<Contenuto> Contenuti(string famigliaId, CancellationToken annulla) =>
        Pagine<Contenuto>(famigliaId, "c.tipo = 'contenuto' AND c.eliminatoIl = null AND c.stato != 'in_caricamento'", annulla);

    public IAsyncEnumerable<T> Voci<T>(string famigliaId, CancellationToken annulla) where T : VoceAgenda =>
        Pagine<T>(famigliaId, "c.eliminatoIl = null AND c.stato NOT IN ('proposto', 'scartato')", annulla);

    public IAsyncEnumerable<Lista> Liste(string famigliaId, CancellationToken annulla) =>
        Pagine<Lista>(famigliaId, "c.tipo = 'lista' AND c.eliminatoIl = null", annulla);

    /// <summary>Gli identificativi ULID sono in ordine di tempo.</summary>
    private async IAsyncEnumerable<T> Pagine<T>(string famigliaId, string filtro, [EnumeratorCancellation] CancellationToken annulla) where T : class, IDocumento
    {
        using var pagine = Contenitore<T>().GetItemQueryStreamIterator(
            new QueryDefinition($"SELECT * FROM c WHERE {filtro} ORDER BY c.id"),
            requestOptions: new QueryRequestOptions { PartitionKey = new PartitionKey(famigliaId), MaxItemCount = PerPagina, MaxBufferedItemCount = PerPagina, MaxConcurrency = 1 });
        while (pagine.HasMoreResults)
        {
            using var risposta = await pagine.ReadNextAsync(annulla);
            risposta.EnsureSuccessStatusCode();
            using var json = await JsonDocument.ParseAsync(risposta.Content, cancellationToken: annulla);
            foreach (var documento in json.RootElement.GetProperty("Documents").EnumerateArray())
            {
                yield return DepositoCosmos.Converti<T>(documento).Valore;
            }
        }
    }

    private Container Contenitore<T>() => database.GetContainer(SchemaDatabase.ContenitoreDi(typeof(T)));

    private static string Istante(DateTimeOffset istante) => JsonSerializer.SerializeToElement(istante, FormatoJson.Opzioni).GetString()!;
}
