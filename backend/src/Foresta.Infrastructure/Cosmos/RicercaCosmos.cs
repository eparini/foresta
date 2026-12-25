using System.Globalization;
using System.Text;
using System.Text.Json;
using Foresta.Application;
using Foresta.Domain;
using Microsoft.Azure.Cosmos;

namespace Foresta.Infrastructure.Cosmos;

/// <summary>Il testo delle query è fisso: ogni valore che arriva da fuori è un parametro.</summary>
public sealed class RicercaCosmos(Database database) : IRicercaContenuti
{
    private const string Contenuti = "FROM c WHERE c.tipo = 'contenuto'";
    private const string Attivi = $"{Contenuti} AND c.eliminatoIl = null";

    public Task<IReadOnlyList<Documento<Contenuto>>> Cerca(string famigliaId, FiltroContenuti filtro, CancellationToken annulla)
    {
        var testo = new StringBuilder($"SELECT TOP @massimo * {Contenuti} AND (c.stato != 'in_caricamento' OR c.creatoDa = @lettore)");
        var parametri = new Dictionary<string, object> { ["@massimo"] = filtro.Massimo, ["@lettore"] = filtro.Lettore };
        testo.Append(filtro.Cestino ? " AND c.eliminatoIl != null" : " AND c.eliminatoIl = null");

        for (var i = 0; i < filtro.Parole.Count; i++)
        {
            // CONTAINS cerca il testo così com'è: nessun carattere ha un significato speciale.
            // Delle note si guarda il testo di adesso, non i frammenti: può essere appena cambiato.
            var neiFile = "";
            if (i < filtro.NeiFile.Count && filtro.NeiFile[i].Count > 0)
            {
                neiFile = $" OR (c.categoria != 'nota' AND ARRAY_CONTAINS(@neiFile{i}, c.id))";
                parametri[$"@neiFile{i}"] = filtro.NeiFile[i];
            }

            // Qui il testo è com'è stato scritto: l'apostrofo può essere quello tipografico.
            var parola = filtro.Parole[i];
            var campi = new[] { "c.titolo", "c.riassunto", "c.datiEstratti.fornitore", "c.testo" }
                .Select(c => parola.Contains('\'') ? $"REPLACE(REPLACE({c}, \"\u2019\", \"'\"), \"\u2018\", \"'\")" : c)
                .Select(c => $"CONTAINS({c}, @parola{i}, true)");
            Aggiungi($"({string.Join(" OR ", campi)}{neiFile})", $"@parola{i}", parola);
        }

        Aggiungi("c.categoria = @categoria", "@categoria", Nome(filtro.Categoria));
        Aggiungi("c.tipoDocumento = @tipoDocumento", "@tipoDocumento", Nome(filtro.TipoDocumento));
        Aggiungi("ARRAY_CONTAINS(c.personeIds, @membroId)", "@membroId", filtro.MembroId);
        Aggiungi("ARRAY_CONTAINS(c.areeIds, @areaId)", "@areaId", filtro.AreaId);
        Aggiungi("ARRAY_CONTAINS(@stati, c.stato)", "@stati", filtro.Stati.Count == 0 ? null : filtro.Stati.Select(s => Nome<StatoContenuto>(s)).ToArray());
        Aggiungi("c.lottoId = @lottoId", "@lottoId", filtro.LottoId);
        Aggiungi("ARRAY_CONTAINS(@ids, c.id)", "@ids", filtro.Ids);
        Aggiungi("c.creatoDa = @autoreId", "@autoreId", filtro.AutoreId);
        Aggiungi("c.creatoIl >= @aggiuntiDal", "@aggiuntiDal", filtro.AggiuntiDal is { } aggiuntiDal ? Testo(Roma.InizioDi(aggiuntiDal)) : null);
        if (filtro.Dal is { } dal)
        {
            parametri["@dalIstante"] = Testo(Roma.InizioDi(dal));
            Aggiungi("((c.dataDocumento != null AND c.dataDocumento >= @dal) OR (c.dataDocumento = null AND c.creatoIl >= @dalIstante))", "@dal", Testo(dal));
        }

        if (filtro.Al is { } al)
        {
            parametri["@alIstante"] = Testo(Roma.InizioDi(al.AddDays(1)));
            Aggiungi("((c.dataDocumento != null AND c.dataDocumento <= @al) OR (c.dataDocumento = null AND c.creatoIl < @alIstante))", "@al", Testo(al));
        }

        var ordine = filtro.Cestino ? "c.eliminatoIl" : "c.creatoIl";
        if (filtro.Dopo is { } dopo)
        {
            parametri["@dopoId"] = dopo.Id;
            Aggiungi($"({ordine} < @dopo OR ({ordine} = @dopo AND c.id < @dopoId))", "@dopo", Testo(dopo.Istante));
        }

        // Due campi: serve l'indice composto di SchemaDatabase.
        testo.Append(CultureInfo.InvariantCulture, $" ORDER BY {ordine} DESC, c.id DESC");
        return Contenitore.Cerca(Query(testo.ToString(), parametri), new PartitionKey(famigliaId), DepositoCosmos.Converti<Contenuto>, annulla);

        void Aggiungi(string condizione, string nome, object? valore)
        {
            if (valore is not null)
            {
                testo.Append(" AND ").Append(condizione);
                parametri[nome] = valore;
            }
        }
    }

    public Task<IReadOnlyList<ContenutoAggiunto>> AggiuntiDagliAltri(string famigliaId, string lettore, DateOnly dal, CancellationToken annulla) =>
        Contenitore.Cerca(
            new QueryDefinition($"SELECT c.id, c.creatoDa, c.creatoIl, c.personeIds, c.areeIds {Attivi} AND c.stato != 'in_caricamento' AND c.creatoDa != @lettore AND c.creatoIl >= @dal")
                .WithParameter("@lettore", lettore).WithParameter("@dal", Testo(Roma.InizioDi(dal))),
            new PartitionKey(famigliaId),
            r => new ContenutoAggiunto(
                r.GetProperty("id").GetString()!, r.GetProperty("creatoDa").GetString()!, r.GetProperty("creatoIl").GetDateTimeOffset(), Elenco(r, "personeIds"), Elenco(r, "areeIds")),
            annulla);

    private static IReadOnlyList<string> Elenco(JsonElement riga, string campo) => [.. riga.GetProperty(campo).EnumerateArray().Select(v => v.GetString()!)];

    public async Task<Conteggi> Conta(string famigliaId, CancellationToken annulla)
    {
        var perArea = PerEtichetta("areeIds");
        var perMembro = PerEtichetta("personeIds");
        var note = Numero($"{Attivi} AND c.categoria = 'nota'");
        var daVerificare = Numero($"{Attivi} AND c.stato = 'da_verificare'");
        var cestino = Numero($"{Contenuti} AND c.eliminatoIl != null");
        await Task.WhenAll(perArea, perMembro, note, daVerificare, cestino);
        return new Conteggi(await perArea, await perMembro, await note, await daVerificare, await cestino);

        async Task<IReadOnlyDictionary<string, int>> PerEtichetta(string campo)
        {
            var query = $"SELECT e AS etichetta, COUNT(1) AS numero FROM c JOIN e IN c.{campo} WHERE c.tipo = 'contenuto' AND c.eliminatoIl = null GROUP BY e";
            var righe = await Contenitore.Cerca(
                new QueryDefinition(query),
                new PartitionKey(famigliaId),
                r => (Etichetta: r.GetProperty("etichetta").GetString()!, Numero: Intero(r.GetProperty("numero"))),
                annulla);
            return righe.ToDictionary(r => r.Etichetta, r => r.Numero);
        }

        async Task<int> Numero(string condizioni) => (await Contenitore.Cerca(
            new QueryDefinition($"SELECT VALUE COUNT(1) {condizioni}"), new PartitionKey(famigliaId), Intero, annulla)).Sum();
    }

    public async Task<string?> Doppione(string famigliaId, string lettore, string sha256, string escluso, DateTimeOffset adesso, CancellationToken annulla) =>
        (await Contenitore.Cerca(
            new QueryDefinition($"""
                SELECT c.id {Attivi} AND c.file.sha256 = @sha256 AND c.id != @escluso
                AND (c.stato != 'in_caricamento' OR (c.creatoDa = @lettore AND c.caricamentoScadeIl > @adesso))
                """)
                .WithParameter("@sha256", sha256).WithParameter("@lettore", lettore).WithParameter("@escluso", escluso).WithParameter("@adesso", Testo(adesso)),
            new PartitionKey(famigliaId), Id, annulla)).Order(StringComparer.Ordinal).FirstOrDefault();

    public Task<IReadOnlyList<Contenuto>> Alcuni(string famigliaId, IReadOnlyCollection<string> ids, CancellationToken annulla) =>
        Contenitore.Cerca(
            new QueryDefinition($"SELECT * {Contenuti} AND ARRAY_CONTAINS(@ids, c.id)").WithParameter("@ids", ids),
            new PartitionKey(famigliaId), r => DepositoCosmos.Converti<Contenuto>(r).Valore, annulla);

    public Task<IReadOnlyList<string>> Consultabili(string famigliaId, IReadOnlyCollection<string> ids, CancellationToken annulla) =>
        Contenitore.Cerca(
            new QueryDefinition($"SELECT c.id {Attivi} AND c.stato != 'in_caricamento' AND ARRAY_CONTAINS(@ids, c.id)").WithParameter("@ids", ids),
            new PartitionKey(famigliaId), Id, annulla);

    public Task<IReadOnlyList<string>> ConEtichetta(string famigliaId, string membroId, CancellationToken annulla) =>
        Contenitore.Cerca(
            new QueryDefinition($"SELECT c.id {Contenuti} AND ARRAY_CONTAINS(c.personeIds, @membroId)").WithParameter("@membroId", membroId),
            new PartitionKey(famigliaId), Id, annulla);

    public Task<IReadOnlyList<string>> NelCestino(string famigliaId, DateTimeOffset entro, CancellationToken annulla) =>
        Contenitore.Cerca(
            new QueryDefinition($"SELECT c.id {Contenuti} AND c.eliminatoIl != null AND c.eliminatoIl <= @entro").WithParameter("@entro", Testo(entro)),
            new PartitionKey(famigliaId), Id, annulla);

    public Task<IReadOnlyList<RiferimentoContenuto>> EliminatiEntro(DateTimeOffset istante, CancellationToken annulla) =>
        DiTutti($"{Contenuti} AND c.eliminatoIl != null AND c.eliminatoIl <= @istante", istante, null, annulla);

    public Task<IReadOnlyList<RiferimentoContenuto>> InCaricamentoDaPrima(DateTimeOffset istante, CancellationToken annulla) =>
        DiTutti($"{Contenuti} AND c.stato = 'in_caricamento' AND c.creatoIl <= @istante", istante, null, annulla);

    public Task<IReadOnlyList<RiferimentoContenuto>> FermiInCoda(DateTimeOffset istante, DateTimeOffset adesso, CancellationToken annulla) =>
        DiTutti($"""
            {Attivi} AND c.stato = 'in_elaborazione'
            AND (c.aggiornatoIl <= @istante OR (IS_STRING(c.elaborazione.riprendeDal) AND c.elaborazione.riprendeDal <= @adesso))
            AND (c.elaborazione.rinviataAl = null OR c.elaborazione.rinviataAl <= @adesso)
            """, istante, adesso, annulla);

    public Task<IReadOnlyList<RiferimentoContenuto>> CancellatiEntro(DateTimeOffset istante, CancellationToken annulla) =>
        DiTutti("FROM c WHERE c.tipo = 'cancellazione' AND c.fileCancellatiIl = null AND c.cancellatoIl <= @istante", istante, null, annulla);

    public Task<IReadOnlyList<RiferimentoContenuto>> DaRiordinare(DateTimeOffset istante, CancellationToken annulla) =>
        DiTutti("FROM c WHERE c.tipo = 'riordino' AND c.creatoIl <= @istante", istante, null, annulla, "contenutoId");

    public Task<IReadOnlyList<RiferimentoContenuto>> CollegatiInSospeso(DateTimeOffset istante, CancellationToken annulla) =>
        DiTutti("FROM c WHERE c.tipo = 'collegati' AND c.fatto = false AND c.creatoIl <= @istante", istante, null, annulla, "contenutoId");

    public Task<IReadOnlyList<RiferimentoContenuto>> ProposteInSospeso(DateTimeOffset istante, CancellationToken annulla) =>
        DiTutti("FROM c WHERE c.tipo = 'estrazione' AND c.daAllineareDal != null AND c.daAllineareDal <= @istante", istante, null, annulla, "contenutoId");

    public Task<IReadOnlyList<RiferimentoContenuto>> ConEstrazione(CancellationToken annulla) =>
        Contenitore.Cerca(
            new QueryDefinition("SELECT c.famigliaId, c.contenutoId AS id FROM c WHERE c.tipo = 'estrazione'"),
            null, r => new RiferimentoContenuto(r.GetProperty("famigliaId").GetString()!, Id(r)), annulla);

    public Task<IReadOnlyList<ContenutoIndicizzabile>> Indicizzabili(CancellationToken annulla) =>
        Contenitore.Cerca(
            new QueryDefinition($"SELECT c.famigliaId, c.id, c._etag, c.aggiornatoIl, c.eliminatoIl != null AS nelCestino {Contenuti} AND c.stato IN ('pronto', 'da_verificare', 'errore')"),
            null,
            r => new ContenutoIndicizzabile(
                r.GetProperty("famigliaId").GetString()!, Id(r), r.GetProperty("_etag").GetString()!,
                r.TryGetProperty("nelCestino", out var cestino) && cestino.ValueKind == JsonValueKind.True, r.GetProperty("aggiornatoIl").GetDateTimeOffset()),
            annulla);

    public Task<IReadOnlyList<IndiceContenuto>> Indici(CancellationToken annulla) =>
        Contenitore.Cerca(new QueryDefinition("SELECT * FROM c WHERE c.tipo = 'indice'"), null, r => DepositoCosmos.Converti<IndiceContenuto>(r).Valore, annulla);

    private Container Contenitore => database.GetContainer(SchemaDatabase.ContenitoreDi(typeof(Contenuto)));

    private Task<IReadOnlyList<RiferimentoContenuto>> DiTutti(string condizioni, DateTimeOffset istante, DateTimeOffset? adesso, CancellationToken annulla, string id = "id")
    {
        var query = new QueryDefinition($"SELECT c.famigliaId, c.{id} AS id {condizioni}").WithParameter("@istante", Testo(istante));
        if (adesso is { } ora)
        {
            query.WithParameter("@adesso", Testo(ora));
        }

        return Contenitore.Cerca(query, null, r => new RiferimentoContenuto(r.GetProperty("famigliaId").GetString()!, Id(r)), annulla);
    }

    private static QueryDefinition Query(string testo, IReadOnlyDictionary<string, object> parametri) =>
        parametri.Aggregate(new QueryDefinition(testo), (query, p) => query.WithParameter(p.Key, p.Value));

    private static string Id(JsonElement riga) => riga.GetProperty("id").GetString()!;

    /// <summary>I conteggi possono arrivare come numeri con la virgola.</summary>
    private static int Intero(JsonElement numero) => (int)numero.GetDouble();

    /// <summary>Stesso testo dei documenti salvati, altrimenti il confronto non funziona.</summary>
    private static string Testo<T>(T valore) => JsonSerializer.SerializeToElement(valore, FormatoJson.Opzioni).GetString()!;

    private static string? Nome<T>(T? valore) where T : struct, Enum => valore is { } presente ? Testo(presente) : null;
}
