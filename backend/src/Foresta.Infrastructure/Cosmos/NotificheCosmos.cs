using System.Text.Json;
using Foresta.Application;
using Foresta.Domain;
using Microsoft.Azure.Cosmos;

namespace Foresta.Infrastructure.Cosmos;

public sealed class NotificheCosmos(Database database) : IRicercaNotifiche
{
    public Task<IReadOnlyList<LavoroNotifica>> DaRiaccodare(DateTimeOffset adesso, CancellationToken annulla) =>
        Cerca<Notifica, LavoroNotifica>(
            "SELECT c.famigliaId, c.id FROM c WHERE c.tipo = 'notifica' AND c.conclusaIl = null AND c.riaccodaDal <= @istante", adesso,
            r => new LavoroNotifica(r.GetProperty("famigliaId").GetString()!, r.GetProperty("id").GetString()!), annulla);

    public Task<IReadOnlyList<RiferimentoContenuto>> DaAnnunciare(DateTimeOffset istante, CancellationToken annulla) =>
        Cerca<AvvisoContenuto, RiferimentoContenuto>(
            "SELECT c.famigliaId, c.contenutoId FROM c WHERE c.tipo = 'avviso' AND c.creatoIl <= @istante", istante,
            r => new RiferimentoContenuto(r.GetProperty("famigliaId").GetString()!, r.GetProperty("contenutoId").GetString()!), annulla);

    /// <summary>L'istante va confrontato con lo stesso testo dei documenti salvati.</summary>
    private Task<IReadOnlyList<R>> Cerca<T, R>(string testo, DateTimeOffset istante, Func<JsonElement, R> converti, CancellationToken annulla) =>
        database.GetContainer(SchemaDatabase.ContenitoreDi(typeof(T))).Cerca(
            new QueryDefinition(testo).WithParameter("@istante", JsonSerializer.SerializeToElement(istante, FormatoJson.Opzioni).GetString()), null, converti, annulla);
}
