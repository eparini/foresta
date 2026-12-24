using System.Globalization;
using System.Net;
using System.Text;
using System.Text.Json;
using Foresta.Application;
using Foresta.Domain;
using Microsoft.Azure.Cosmos;

namespace Foresta.Infrastructure.Cosmos;

/// <summary>Il testo delle query è fisso: ogni valore che arriva da fuori è un parametro.</summary>
/// <param name="testoItaliano">
/// Il contenitore ha l'indice full-text: allora classifica e fonde Cosmos DB. È la forma ibrida di
/// https://learn.microsoft.com/azure/cosmos-db/gen-ai/hybrid-search, letta il 24 dicembre 2026 e MAI PROVATA:
/// l'emulatore non la supporta. Senza, si cercano le radici delle parole e si fonde qui.
/// </param>
public sealed class FrammentiCosmos(Database database, bool testoItaliano) : IArchivioFrammenti
{
    /// <summary>Una transazione arriva a 2 MB e un frammento con il vettore supera i 20 KB.</summary>
    private const int PerTransazione = 20;

    private const string Campi =
        "c.id, c.famigliaId, c.contenutoId, c.ordine, c.pagina, c.inizioSecondi, c.testo, c.personeIds, c.areeIds, c.tipoDocumento, c.dataDocumento, c.giorno, c.attivo";

    private Container Contenitore => database.GetContainer(SchemaDatabase.Frammenti);

    public Task<IReadOnlyList<Frammento>> Di(string famigliaId, string contenutoId, CancellationToken annulla) =>
        Contenitore.Cerca(
            new QueryDefinition("SELECT * FROM c WHERE c.contenutoId = @contenutoId").WithParameter("@contenutoId", contenutoId),
            new PartitionKey(famigliaId), Converti, annulla);

    public Task Salva(string famigliaId, IReadOnlyList<Frammento> frammenti, CancellationToken annulla) =>
        Esegui(famigliaId, frammenti, (transazione, f) => transazione.UpsertItemStream(
            new MemoryStream(JsonSerializer.SerializeToUtf8Bytes(f, FormatoJson.Opzioni))), annulla);

    public async Task Elimina(string famigliaId, IReadOnlyList<string> ids, CancellationToken annulla)
    {
        // Non in transazione: se uno manca già, gli altri vanno eliminati lo stesso.
        foreach (var id in ids)
        {
            using var risposta = await Contenitore.DeleteItemStreamAsync(id, new PartitionKey(famigliaId), cancellationToken: annulla);
            if (risposta.StatusCode != HttpStatusCode.NotFound)
            {
                risposta.EnsureSuccessStatusCode();
            }
        }
    }

    public Task<IReadOnlyList<string>> ConParola(string famigliaId, string parola, CancellationToken annulla) =>
        Contenitore.Cerca(
            new QueryDefinition("SELECT DISTINCT VALUE c.contenutoId FROM c WHERE CONTAINS(c.testo, @parola, true) AND NOT IS_DEFINED(c.scheda)").WithParameter("@parola", parola),
            new PartitionKey(famigliaId), r => r.GetString()!, annulla);

    public async Task<IReadOnlyList<Frammento>> Cerca(string famigliaId, FiltroFrammenti filtro, CancellationToken annulla)
    {
        if (filtro.Vettore is null && filtro.Termini.Count == 0)
        {
            return [];
        }

        var partizione = new PartitionKey(famigliaId);
        if (testoItaliano)
        {
            return await Contenitore.Cerca(Ibrida(filtro), partizione, Converti, annulla);
        }

        var perVettore = filtro.Vettore is null
            ? Task.FromResult<IReadOnlyList<string>>([])
            : Contenitore.Cerca(PerVettore("c.id", filtro), partizione, r => r.GetProperty("id").GetString()!, annulla);
        var perTesto = filtro.Termini.Count == 0
            ? Task.FromResult<IReadOnlyList<(string, IReadOnlyList<bool>)>>([])
            : Contenitore.Cerca(PerRadici(filtro), partizione, r => (
                r.GetProperty("id").GetString()!,
                (IReadOnlyList<bool>)[.. r.GetProperty("presenti").EnumerateArray().Select(p => p.ValueKind == JsonValueKind.True)]), annulla);
        await Task.WhenAll(perVettore, perTesto);

        var scelti = Fusione.Unisci(await perVettore, [.. Fusione.PerTermini(await perTesto).Take(filtro.Massimo)]).Take(filtro.Massimo).ToList();
        if (scelti.Count == 0)
        {
            return [];
        }

        var letti = (await Contenitore.Cerca(
            new QueryDefinition($"SELECT {Campi} FROM c WHERE ARRAY_CONTAINS(@ids, c.id)").WithParameter("@ids", scelti),
            partizione, Converti, annulla)).ToDictionary(f => f.Id);
        return [.. scelti.Where(letti.ContainsKey).Select(id => letti[id])];
    }

    /// <summary>TOP è necessario: senza, la ricerca vettoriale legge quasi tutto.</summary>
    private static QueryDefinition PerVettore(string campi, FiltroFrammenti filtro) => Query(
        filtro, $"SELECT TOP @massimo {campi} FROM c", "IS_DEFINED(c.vettore)", "ORDER BY VectorDistance(c.vettore, @vettore)",
        ("@massimo", filtro.Massimo), ("@vettore", filtro.Vettore!));

    private static QueryDefinition PerRadici(FiltroFrammenti filtro)
    {
        var condizioni = filtro.Termini.Select((_, i) => $"CONTAINS(c.testo, @t{i}, true)").ToList();
        return Query(
            filtro, $"SELECT c.id, [{string.Join(", ", condizioni)}] AS presenti FROM c", $"({string.Join(" OR ", condizioni)})", "",
            [.. filtro.Termini.Select((t, i) => ($"@t{i}", (object)TerminiRicerca.Radice(t)))]);
    }

    /// <summary>
    /// La fusione è la RRF di Cosmos DB. Le parole vuote sono già tolte: per l'italiano non lo fa. Senza vettore
    /// serve un filtro, perché FullTextScore da solo mette in fila anche chi non contiene nessun termine.
    /// </summary>
    internal static QueryDefinition Ibrida(FiltroFrammenti filtro)
    {
        if (filtro.Termini.Count == 0)
        {
            return PerVettore(Campi, filtro);
        }

        var nomi = string.Join(", ", filtro.Termini.Select((_, i) => $"@t{i}"));
        var punteggio = $"FullTextScore(c.testo, {nomi})";
        var valori = filtro.Termini.Select((t, i) => ($"@t{i}", (object)t)).Append(("@massimo", filtro.Massimo));
        var inizio = $"SELECT TOP @massimo {Campi} FROM c";
        return filtro.Vettore is null
            ? Query(filtro, inizio, $"FullTextContainsAny(c.testo, {nomi})", $"ORDER BY RANK {punteggio}", [.. valori])
            : Query(filtro, inizio, null, $"ORDER BY RANK RRF(VectorDistance(c.vettore, @vettore), {punteggio})", [.. valori, ("@vettore", filtro.Vettore)]);
    }

    private static QueryDefinition Query(FiltroFrammenti filtro, string inizio, string? condizione, string ordine, params (string Nome, object Valore)[] valori)
    {
        var testo = new StringBuilder(inizio).Append(" WHERE c.attivo = true");
        var parametri = new Dictionary<string, object>();
        Aggiungi("(ARRAY_LENGTH(c.personeIds) = 0 OR ARRAY_CONTAINS(c.personeIds, @membroId))", "@membroId", filtro.MembroId);
        Aggiungi("ARRAY_CONTAINS(c.areeIds, @areaId)", "@areaId", filtro.AreaId);
        Aggiungi("c.tipoDocumento = @tipoDocumento", "@tipoDocumento", filtro.TipoDocumento is { } tipo ? Testo(tipo) : null);
        Aggiungi("c.giorno >= @dal", "@dal", filtro.Dal is { } dal ? Testo(dal) : null);
        Aggiungi("c.giorno <= @al", "@al", filtro.Al is { } al ? Testo(al) : null);
        if (condizione is not null)
        {
            testo.Append(" AND ").Append(condizione);
        }

        testo.Append(CultureInfo.InvariantCulture, $" {ordine}");
        return parametri.Concat(valori.Select(v => KeyValuePair.Create(v.Nome, v.Valore)))
            .Aggregate(new QueryDefinition(testo.ToString().TrimEnd()), (query, p) => query.WithParameter(p.Key, p.Value));

        void Aggiungi(string filtro, string nome, object? valore)
        {
            if (valore is not null)
            {
                testo.Append(" AND ").Append(filtro);
                parametri[nome] = valore;
            }
        }
    }

    private async Task Esegui(string famigliaId, IReadOnlyList<Frammento> frammenti, Action<TransactionalBatch, Frammento> aggiungi, CancellationToken annulla)
    {
        foreach (var gruppo in frammenti.Chunk(PerTransazione))
        {
            var transazione = Contenitore.CreateTransactionalBatch(new PartitionKey(famigliaId));
            foreach (var frammento in gruppo)
            {
                aggiungi(transazione, frammento);
            }

            using var risposta = await transazione.ExecuteAsync(annulla);
            if (!risposta.IsSuccessStatusCode)
            {
                throw new CosmosException("Scrittura non riuscita", risposta.StatusCode, 0, risposta.ActivityId, risposta.RequestCharge);
            }
        }
    }

    private static Frammento Converti(JsonElement json) => json.Deserialize<Frammento>(FormatoJson.Opzioni)!;

    private static string Testo<T>(T valore) => JsonSerializer.SerializeToElement(valore, FormatoJson.Opzioni).GetString()!;
}
