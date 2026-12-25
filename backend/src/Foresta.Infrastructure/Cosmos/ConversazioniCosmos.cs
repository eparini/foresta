using System.Text.Json;
using Foresta.Application;
using Foresta.Domain;
using Microsoft.Azure.Cosmos;

namespace Foresta.Infrastructure.Cosmos;

/// <summary>Il membro non è mai un filtro: è la partizione (F-CHA-03).</summary>
public sealed class ConversazioniCosmos(Database database) : IRicercaConversazioni
{
    public Task<IReadOnlyList<Conversazione>> Conversazioni(string membroId, string? dopo, int massimo, CancellationToken annulla)
    {
        var query = new QueryDefinition($"""
            SELECT TOP @massimo * FROM c WHERE c.tipo = 'conversazione' AND c.eliminata = false AND c.messaggi > 0
            {(dopo is null ? "" : "AND c.ordine < @dopo")} ORDER BY c.ordine DESC
            """).WithParameter("@massimo", massimo);
        return Contenitore.Cerca(
            dopo is null ? query : query.WithParameter("@dopo", dopo), new PartitionKey(membroId), r => DepositoCosmos.Converti<Conversazione>(r).Valore, annulla);
    }

    public Task<IReadOnlyList<MessaggioChat>> Messaggi(string membroId, string conversazioneId, int? prima, int massimo, CancellationToken annulla) =>
        Contenitore.Cerca(
            new QueryDefinition("""
                SELECT TOP @massimo * FROM c WHERE c.tipo = 'messaggio' AND c.conversazioneId = @conversazioneId AND c.numero < @prima
                ORDER BY c.numero DESC
                """)
                .WithParameter("@massimo", massimo).WithParameter("@conversazioneId", conversazioneId).WithParameter("@prima", prima ?? int.MaxValue),
            new PartitionKey(membroId), r => DepositoCosmos.Converti<MessaggioChat>(r).Valore, annulla);

    public Task<IReadOnlyList<Provenienza>> Provenienze(string membroId, string conversazioneId, CancellationToken annulla) =>
        Contenitore.Cerca(
            new QueryDefinition("""
                SELECT c.numero, c.visti, c.vociViste, c.escluse FROM c
                WHERE c.tipo = 'messaggio' AND c.conversazioneId = @conversazioneId AND c.autore = 'foresta' ORDER BY c.numero
                """).WithParameter("@conversazioneId", conversazioneId),
            new PartitionKey(membroId),
            r => new Provenienza(
                r.GetProperty("numero").GetInt32(),
                [.. r.GetProperty("visti").EnumerateArray().Select(v => Testo(v, "contenutoId"))],

                // I primi messaggi non le avevano.
                r.TryGetProperty("vociViste", out var voci) && voci.ValueKind == JsonValueKind.Array ? voci.Deserialize<List<VoceCitata>>(FormatoJson.Opzioni)! : [],
                r.TryGetProperty("escluse", out var escluse) && escluse.ValueKind == JsonValueKind.Array ? [.. escluse.EnumerateArray().Select(n => n.GetInt32())] : []),
            annulla);

    public Task<IReadOnlyList<string>> IdMessaggi(string membroId, string conversazioneId, CancellationToken annulla) =>
        Contenitore.Cerca(
            new QueryDefinition("SELECT c.id FROM c WHERE c.tipo = 'messaggio' AND c.conversazioneId = @conversazioneId").WithParameter("@conversazioneId", conversazioneId),
            new PartitionKey(membroId), r => Testo(r, "id"), annulla);

    public Task<IReadOnlyList<string>> IdConversazioni(string membroId, CancellationToken annulla) => Ids("conversazione", membroId, annulla);

    public Task<IReadOnlyList<string>> IdMessaggi(string membroId, CancellationToken annulla) => Ids("messaggio", membroId, annulla);

    public Task<IReadOnlyList<AzioneChat>> Azioni(string membroId, IReadOnlyCollection<string> messaggiIds, CancellationToken annulla) =>
        Contenitore.Cerca(
            new QueryDefinition("SELECT * FROM c WHERE c.tipo = 'azione' AND ARRAY_CONTAINS(@messaggi, c.messaggioId) ORDER BY c.numero").WithParameter("@messaggi", messaggiIds),
            new PartitionKey(membroId), r => DepositoCosmos.Converti<AzioneChat>(r).Valore, annulla);

    public Task<IReadOnlyList<string>> IdAzioni(string membroId, string? conversazioneId, CancellationToken annulla) =>
        conversazioneId is null ? Ids("azione", membroId, annulla) : Contenitore.Cerca(
            new QueryDefinition("SELECT c.id FROM c WHERE c.tipo = 'azione' AND c.conversazioneId = @conversazioneId").WithParameter("@conversazioneId", conversazioneId),
            new PartitionKey(membroId), r => Testo(r, "id"), annulla);

    public Task<IReadOnlyList<(string MembroId, string Id)>> InEliminazione(CancellationToken annulla) =>
        Contenitore.Cerca(
            new QueryDefinition("SELECT c.membroId, c.id FROM c WHERE c.tipo = 'conversazione' AND c.eliminata = true"),
            null, r => (Testo(r, "membroId"), Testo(r, "id")), annulla);

    public Task<IReadOnlyList<(string FamigliaId, string MembroId)>> Proprietari(CancellationToken annulla) =>
        Contenitore.Cerca(
            new QueryDefinition("SELECT DISTINCT c.famigliaId, c.membroId FROM c"), null, r => (Testo(r, "famigliaId"), Testo(r, "membroId")), annulla);

    private Task<IReadOnlyList<string>> Ids(string tipo, string membroId, CancellationToken annulla) =>
        Contenitore.Cerca(
            new QueryDefinition("SELECT c.id FROM c WHERE c.tipo = @tipo").WithParameter("@tipo", tipo), new PartitionKey(membroId), r => Testo(r, "id"), annulla);

    private Container Contenitore => database.GetContainer(SchemaDatabase.ContenitoreDi(typeof(Conversazione)));

    private static string Testo(System.Text.Json.JsonElement riga, string nome) => riga.GetProperty(nome).GetString()!;
}
