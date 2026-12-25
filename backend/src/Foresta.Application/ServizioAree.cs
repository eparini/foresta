using Foresta.Domain;

namespace Foresta.Application;

/// <summary>
/// F-NUC-10. Nomi e ordine riguardano l'insieme delle aree: ogni modifica riscrive anche la
/// famiglia, così due modifiche contemporanee non si sovrappongono.
/// </summary>
public sealed class ServizioAree(IDeposito deposito, TimeProvider orologio)
{
    /// <summary>Archiviate comprese. Una transazione di Cosmos DB ammette 100 operazioni.</summary>
    public const int Massimo = 50;

    public async Task<Documento<Area>> Crea(Chiamante chi, ChiaveRichiesta richiesta, string nome, CancellationToken annulla)
    {
        chi.RichiediAmministratore();
        var convalida = new Convalida();
        nome = convalida.Nome("nome", nome);
        convalida.Concludi();

        var id = await deposito.Riserva(chi.Utente.Id, richiesta, "creaArea", orologio.GetUtcNow(), annulla);
        var aree = await Cambia(chi, aree =>
        {
            if (aree.Any(a => a.Id == id))
            {
                return aree;
            }

            if (aree.Count >= Massimo)
            {
                throw new DatiNonValidi("", $"Al massimo {Massimo} aree, comprese quelle archiviate");
            }

            RichiediNomeLibero(aree, id, nome);
            var nuova = new Area { Id = id, FamigliaId = chi.FamigliaId, Nome = nome, Icona = IconaArea.Altro, Ordine = 0 };
            var attive = aree.Where(a => !a.Archiviata).ToList();
            attive.Insert(attive[^1].Protetta ? attive.Count - 1 : attive.Count, nuova);
            return [.. attive, .. aree.Where(a => a.Archiviata)];
        }, annulla);
        return aree.Single(a => a.Valore.Id == id);
    }

    public async Task<Documento<Area>> Modifica(
        Chiamante chi, string areaId, string etag, string? nome, bool? archiviata, CancellationToken annulla)
    {
        chi.RichiediAmministratore();
        var convalida = new Convalida();
        nome = convalida.NomeFacoltativo("nome", nome);
        convalida.Richiedi("", nome is not null || archiviata is not null, "Nessun campo da modificare");
        convalida.Concludi();

        var aree = await Cambia(chi, aree =>
        {
            if (nome is not null)
            {
                RichiediNomeLibero(aree, areaId, nome);
            }

            return [.. aree.Select(a => a.Id != areaId ? a : (archiviata switch
            {
                true => a.Archivia(),
                false => a with { Archiviata = false },
                null => a,
            }) with { Nome = nome ?? a.Nome })];
        }, annulla, (areaId, etag));
        return aree.Single(a => a.Valore.Id == areaId);
    }

    public Task<IReadOnlyList<Documento<Area>>> Ordina(Chiamante chi, IReadOnlyList<string> areeIds, CancellationToken annulla)
    {
        chi.RichiediAmministratore();
        if (areeIds.Distinct().Count() != areeIds.Count)
        {
            throw new DatiNonValidi("areeIds", "Aree ripetute");
        }

        return Cambia(chi, aree =>
        {
            var attive = aree.Where(a => !a.Archiviata).ToDictionary(a => a.Id);
            if (!attive.Keys.ToHashSet().SetEquals(areeIds))
            {
                throw new RegolaViolata("elenco_aree_superato");
            }

            return [.. areeIds.Select(id => attive[id]), .. aree.Where(a => a.Archiviata)];
        }, annulla);
    }

    /// <summary>L'ordine è la posizione nell'elenco restituito da `cambia`. Si scrive solo ciò che cambia.</summary>
    private Task<IReadOnlyList<Documento<Area>>> Cambia(
        Chiamante chi,
        Func<IReadOnlyList<Area>, IReadOnlyList<Area>> cambia,
        CancellationToken annulla,
        (string AreaId, string Etag)? versione = null) =>
        Ripetizioni.SuConflitto<IReadOnlyList<Documento<Area>>>(async () =>
        {
            var famigliaId = chi.FamigliaId;
            var famiglia = await deposito.Leggi<Famiglia>(famigliaId, famigliaId, annulla) ?? throw new RegolaViolata("non_trovato");
            var prima = (await deposito.Elenca<Area>(famigliaId, annulla)).OrderBy(a => a.Valore.Ordine).ToList();
            var perId = prima.ToDictionary(a => a.Valore.Id);
            if (versione is var (areaId, etag))
            {
                Versione.Verifica(etag, perId.TryGetValue(areaId, out var area) ? area.Etag : throw new RegolaViolata("non_trovato"));
            }

            var dopo = cambia([.. prima.Select(a => a.Valore)]).Select((a, posizione) => a with { Ordine = posizione }).ToList();
            var cambiate = dopo.Where(a => !perId.TryGetValue(a.Id, out var vecchia) || vecchia.Valore != a).ToList();
            if (cambiate.Count > 0)
            {
                var etags = await deposito.Scrivi(famigliaId,
                [
                    .. cambiate.Select(a => perId.TryGetValue(a.Id, out var vecchia)
                        ? (Scrittura)new Scrittura.Sostituisci(a, vecchia.Etag)
                        : new Scrittura.Crea(a)),
                    new Scrittura.Sostituisci(famiglia.Valore, famiglia.Etag),
                ], annulla);
                foreach (var (area, nuovoEtag) in cambiate.Zip(etags))
                {
                    perId[area.Id] = new Documento<Area>(area, nuovoEtag);
                }
            }

            return [.. dopo.Select(a => perId[a.Id])];
        });

    /// <summary>Anche tra le archiviate, che si possono riattivare.</summary>
    private static void RichiediNomeLibero(IEnumerable<Area> aree, string areaId, string nome)
    {
        if (aree.Any(a => a.Id != areaId && string.Equals(a.Nome, nome, StringComparison.OrdinalIgnoreCase)))
        {
            throw new RegolaViolata("nome_gia_usato");
        }
    }
}
