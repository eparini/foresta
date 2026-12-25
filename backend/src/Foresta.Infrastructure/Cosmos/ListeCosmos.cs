using System.Text.Json;
using Foresta.Application;
using Foresta.Domain;
using Microsoft.Azure.Cosmos;

namespace Foresta.Infrastructure.Cosmos;

public sealed class ListeCosmos(Database database) : IRicercaListe
{
    public Task<IReadOnlyList<RiferimentoLista>> ConEliminateEntro(DateTimeOffset istante, CancellationToken annulla) =>
        database.GetContainer(SchemaDatabase.ContenitoreDi(typeof(Lista))).Cerca(
            new QueryDefinition("""
                SELECT c.famigliaId, c.id FROM c WHERE c.tipo = 'lista' AND (
                    (c.eliminatoIl != null AND c.eliminatoIl <= @istante)
                    OR EXISTS(SELECT VALUE v FROM v IN c.voci WHERE v.eliminataIl != null AND v.eliminataIl <= @istante))
                """).WithParameter("@istante", JsonSerializer.SerializeToElement(istante, FormatoJson.Opzioni).GetString()),
            null,
            r => new RiferimentoLista(r.GetProperty("famigliaId").GetString()!, r.GetProperty("id").GetString()!),
            annulla);
}
