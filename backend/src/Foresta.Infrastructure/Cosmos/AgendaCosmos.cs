using System.Text;
using System.Text.Json;
using Foresta.Application;
using Foresta.Domain;
using Microsoft.Azure.Cosmos;

namespace Foresta.Infrastructure.Cosmos;

/// <summary>Il testo delle query è fisso: ogni valore che arriva da fuori è un parametro.</summary>
public sealed class AgendaCosmos(Database database) : IRicercaAgenda
{
    public Task<IReadOnlyList<Evento>> EventiTra(string famigliaId, DateOnly dal, DateOnly al, string? membroId, string? areaId, CancellationToken annulla) =>
        Voci<Evento>(famigliaId, new Condizioni("c.eliminatoIl = null AND c.stato = 'confermato'")
            .E("c.giorno <= @al", "@al", al)
            // Di una ricorrenza lunga più giorni, l'ultima può finire dopo `finoAl`.
            .E("""
                ((c.ripetizione = null AND (c.giorno >= @dal OR (c.giornoFine != null AND c.giornoFine >= @dal)))
                OR (c.ripetizione != null AND (c.ripetizione.finoAl = null OR c.ripetizione.finoAl >= @dal OR c.giornoFine != null)))
                """, "@dal", dal)
            .E("ARRAY_CONTAINS(c.personeIds, @membroId)", "@membroId", membroId)
            .E("ARRAY_CONTAINS(c.areeIds, @areaId)", "@areaId", areaId), annulla);

    public Task<IReadOnlyList<Pagamento>> ScadenzeTra(string famigliaId, DateOnly dal, DateOnly al, string? membroId, string? areaId, CancellationToken annulla) =>
        Voci<Pagamento>(famigliaId, new Condizioni("c.eliminatoIl = null AND c.stato IN ('da_pagare', 'pagato')")
            .E("c.scadenza != null AND c.scadenza >= @dal", "@dal", dal)
            .E("c.scadenza <= @al", "@al", al)
            .E("ARRAY_CONTAINS(c.personeIds, @membroId)", "@membroId", membroId)
            .E("c.areaId = @areaId", "@areaId", areaId), annulla);

    public async Task<IReadOnlyList<Documento<Pagamento>>> Pagamenti(
        string famigliaId, FiltroPagamenti filtro, PosizionePagamento? dopo, int massimo, CancellationToken annulla)
    {
        // Due campi: servono gli indici composti di SchemaDatabase.
        var (campo, verso) = filtro.Stato switch
        {
            StatoPagamento.DaPagare => ("c.scadenza", "ASC"),
            StatoPagamento.Pagato => ("c.pagatoIl", "DESC"),
            _ => ("c.creatoIl", "DESC"),
        };
        var trovati = dopo is null or { Chiave: not null } ? await Pagina($"{campo} != null", dopo, massimo) : [];

        // Cosmos DB metterebbe chi non ha scadenza davanti a tutti: si cercano a parte, quando gli altri sono finiti.
        return filtro is { Stato: StatoPagamento.DaPagare, Dal: null, Al: null } && trovati.Count < massimo
            ? [.. trovati, .. await Pagina("c.scadenza = null", dopo is { Chiave: null } ? dopo : null, massimo - trovati.Count)]
            : trovati;

        Task<IReadOnlyList<Documento<Pagamento>>> Pagina(string quali, PosizionePagamento? da, int quanti)
        {
            var oltre = verso == "ASC" ? ">" : "<";
            var condizioni = Filtro(filtro).E(quali)
                .E(da?.Chiave is null ? $"c.id {oltre} @dopoId" : $"({campo} {oltre} @dopo OR ({campo} = @dopo AND c.id {oltre} @dopoId))", "@dopoId", da?.Id)
                .Con("@dopo", da?.Chiave).Con("@massimo", quanti);
            return Cerca<Documento<Pagamento>, Pagamento>(
                $"SELECT TOP @massimo * FROM c WHERE {condizioni.Testo} ORDER BY {campo} {verso}, c.id {verso}", condizioni, famigliaId, DepositoCosmos.Converti<Pagamento>, annulla);
        }
    }

    public Task<Totale> Totale(string famigliaId, FiltroPagamenti filtro, CancellationToken annulla) => Totale(famigliaId, Filtro(filtro), annulla);

    public Task<Totale> Somma(string famigliaId, IReadOnlyCollection<string> ids, CancellationToken annulla) => Totale(famigliaId, Presenti(ids), annulla);

    public Task<IReadOnlyList<string>> NonEliminate<T>(string famigliaId, IReadOnlyCollection<string> ids, CancellationToken annulla) where T : VoceAgenda
    {
        var condizioni = Presenti(ids);
        return Cerca<string, T>($"SELECT c.id FROM c WHERE {condizioni.Testo}", condizioni, famigliaId, r => r.GetProperty("id").GetString()!, annulla);
    }

    public Task<IReadOnlyList<T>> Alcune<T>(string famigliaId, IReadOnlyCollection<string> ids, CancellationToken annulla) where T : VoceAgenda =>
        Voci<T>(famigliaId, Presenti(ids), annulla);

    private static Condizioni Presenti(IReadOnlyCollection<string> ids) => new Condizioni("c.eliminatoIl = null").E("ARRAY_CONTAINS(@ids, c.id)").Con("@ids", ids);

    private async Task<Totale> Totale(string famigliaId, Condizioni condizioni, CancellationToken annulla)
    {
        var righe = await Cerca<(string Valuta, long Centesimi, int Numero), Pagamento>(
            $"SELECT c.valuta, SUM(c.importoCentesimi) AS centesimi, COUNT(1) AS numero FROM c WHERE {condizioni.Testo} GROUP BY c.valuta",
            condizioni, famigliaId, r => (r.GetProperty("valuta").GetString()!, Intero(r, "centesimi"), (int)Intero(r, "numero")), annulla);
        var euro = righe.Where(r => r.Valuta == Pagamento.Euro).ToList();
        return new Totale(euro.Sum(r => r.Centesimi), euro.Sum(r => r.Numero), righe.Where(r => r.Valuta != Pagamento.Euro).Sum(r => r.Numero));
    }

    public Task<IReadOnlyList<GruppoSpesa>> Raggruppa(string famigliaId, FiltroPagamenti filtro, Raggruppamento per, CancellationToken annulla)
    {
        var condizioni = Filtro(filtro).E("c.valuta = 'EUR'");
        var (campo, nome) = per switch
        {
            Raggruppamento.Area => ("c.areaId", ""),
            Raggruppamento.Fornitore => ("c.fornitoreNormalizzato", ", MAX(c.fornitore) AS nome"),
            _ => ("c.mesePagamento", ""),
        };
        return Cerca<GruppoSpesa, Pagamento>(
            $"SELECT {campo} AS chiave{nome}, SUM(c.importoCentesimi) AS centesimi FROM c WHERE {condizioni.Testo} GROUP BY {campo}",
            condizioni, famigliaId, r => new GruppoSpesa(Testo(r, "chiave"), Testo(r, "nome"), Intero(r, "centesimi")), annulla);

        static string? Testo(JsonElement riga, string campo) => !riga.TryGetProperty(campo, out var valore) ? null : valore.ValueKind switch
        {
            JsonValueKind.String => valore.GetString(),
            JsonValueKind.Number => ((int)valore.GetDouble()).ToString(System.Globalization.CultureInfo.InvariantCulture),
            _ => null,
        };
    }

    public Task<IReadOnlyList<Documento<Pagamento>>> SenzaRicevuta(string famigliaId, IReadOnlyCollection<string> fornitori, DateOnly pagatiDal, CancellationToken annulla)
    {
        var condizioni = new Condizioni("c.eliminatoIl = null AND c.ricevutaContenutoId = null")
            .E("(c.stato = 'da_pagare' OR (c.stato = 'pagato' AND c.pagatoIl >= @pagatiDal))", "@pagatiDal", pagatiDal)
            .E("ARRAY_CONTAINS(@fornitori, c.fornitoreNormalizzato)").Con("@fornitori", fornitori);
        return Cerca<Documento<Pagamento>, Pagamento>($"SELECT * FROM c WHERE {condizioni.Testo}", condizioni, famigliaId, DepositoCosmos.Converti<Pagamento>, annulla);
    }

    public Task<IReadOnlyList<Documento<T>>> Di<T>(string famigliaId, string contenutoId, CancellationToken annulla) where T : VoceAgenda
    {
        var condizioni = new Condizioni("(c.contenutoId = @contenutoId OR c.ricevutaContenutoId = @contenutoId)").Con("@contenutoId", contenutoId);
        return Cerca<Documento<T>, T>($"SELECT * FROM c WHERE {condizioni.Testo}", condizioni, famigliaId, DepositoCosmos.Converti<T>, annulla);
    }

    public Task<IReadOnlyList<Documento<T>>> DaDecidere<T>(string famigliaId, CancellationToken annulla) where T : VoceAgenda =>
        Cerca<Documento<T>, T>("SELECT * FROM c WHERE c.eliminatoIl = null AND c.stato = 'proposto'", new Condizioni(""), famigliaId, DepositoCosmos.Converti<T>, annulla);

    public Task<IReadOnlyList<string>> ConEtichetta<T>(string famigliaId, string membroId, CancellationToken annulla) where T : VoceAgenda
    {
        var condizioni = new Condizioni("ARRAY_CONTAINS(c.personeIds, @membroId)").Con("@membroId", membroId);
        return Cerca<string, T>($"SELECT c.id FROM c WHERE {condizioni.Testo}", condizioni, famigliaId, r => r.GetProperty("id").GetString()!, annulla);
    }

    public Task<IReadOnlyList<RiferimentoVoce>> EliminatiEntro<T>(DateTimeOffset istante, CancellationToken annulla) where T : VoceAgenda
    {
        var condizioni = new Condizioni("c.cancellatoIl = null AND (c.eliminatoCon = null OR c.eliminatoCon = @ritirata OR c.eliminatoCon = @annullata)")
            .Con("@ritirata", VoceAgenda.Ritirata).Con("@annullata", VoceAgenda.Annullata)
            .E("c.eliminatoIl != null AND c.eliminatoIl <= @istante").Con("@istante", Salvato(istante));
        return Cerca<RiferimentoVoce, T>(
            $"SELECT c.famigliaId, c.id FROM c WHERE {condizioni.Testo}", condizioni, null,
            r => new RiferimentoVoce(r.GetProperty("famigliaId").GetString()!, r.GetProperty("id").GetString()!), annulla);
    }

    private static Condizioni Filtro(FiltroPagamenti filtro)
    {
        var condizioni = new Condizioni("c.eliminatoIl = null AND c.stato = @stato").Con("@stato", Salvato(filtro.Stato))
            .E("ARRAY_CONTAINS(c.personeIds, @membroId)", "@membroId", filtro.MembroId)
            .E("c.areaId = @areaId", "@areaId", filtro.AreaId)
            .E("c.fornitoreNormalizzato = @fornitore", "@fornitore", filtro.Fornitore);
        if (filtro.GiaPagateAncheSenzaData is { } senzaData)
        {
            return condizioni
                .E($"c.propostoPagato = true AND ({(senzaData ? "c.dataDocumento = null OR " : "")}(c.dataDocumento != null AND c.dataDocumento >= @dal AND c.dataDocumento <= @al))")
                .Con("@dal", Salvato(filtro.Dal!.Value)).Con("@al", Salvato(filtro.Al!.Value));
        }

        var data = filtro.Stato == StatoPagamento.Pagato ? "c.pagatoIl" : "c.scadenza";
        return condizioni.E($"{data} != null AND {data} >= @dal", "@dal", filtro.Dal).E($"{data} != null AND {data} <= @al", "@al", filtro.Al);
    }

    private async Task<IReadOnlyList<T>> Voci<T>(string famigliaId, Condizioni condizioni, CancellationToken annulla) where T : VoceAgenda =>
        await Cerca<T, T>($"SELECT * FROM c WHERE {condizioni.Testo}", condizioni, famigliaId, r => DepositoCosmos.Converti<T>(r).Valore, annulla);

    private Task<IReadOnlyList<R>> Cerca<R, T>(string testo, Condizioni condizioni, string? famigliaId, Func<JsonElement, R> converti, CancellationToken annulla) =>
        database.GetContainer(SchemaDatabase.ContenitoreDi(typeof(T))).Cerca(
            condizioni.Parametri.Aggregate(new QueryDefinition(testo), (query, p) => query.WithParameter(p.Key, p.Value)),
            famigliaId is null ? null : new PartitionKey(famigliaId), converti, annulla);

    /// <summary>Somme e conteggi possono arrivare come numeri con la virgola. Fino a 2^53 centesimi sono esatti.</summary>
    private static long Intero(JsonElement riga, string campo) => (long)riga.GetProperty(campo).GetDouble();

    /// <summary>Stesso testo dei documenti salvati, altrimenti il confronto non funziona.</summary>
    private static string Salvato<T>(T valore) => JsonSerializer.SerializeToElement(valore, FormatoJson.Opzioni).GetString()!;

    private sealed class Condizioni(string prima)
    {
        private readonly StringBuilder testo = new(prima);

        public string Testo => testo.ToString();

        public Dictionary<string, object> Parametri { get; } = [];

        public Condizioni E(string condizione)
        {
            testo.Append(" AND ").Append(condizione);
            return this;
        }

        /// <summary>Con un valore nullo la condizione non c'è.</summary>
        public Condizioni E(string condizione, string nome, string? valore) => valore is null ? this : E(condizione).Con(nome, valore);

        public Condizioni E(string condizione, string nome, DateOnly? valore) => E(condizione, nome, valore is { } giorno ? Salvato(giorno) : null);

        public Condizioni Con(string nome, object? valore)
        {
            if (valore is not null)
            {
                Parametri[nome] = valore;
            }

            return this;
        }
    }
}
