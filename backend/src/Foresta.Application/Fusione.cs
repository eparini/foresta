namespace Foresta.Application;

/// <summary>Ordine dei risultati dove il database non lo calcola da solo.</summary>
public static class Fusione
{
    /// <summary>Costante abituale della Reciprocal Rank Fusion.</summary>
    private const double Costante = 60;

    /// <summary>Unisce più classifiche contando solo le posizioni: distanze e punteggi di testo non si possono sommare.</summary>
    public static IReadOnlyList<string> Unisci(params IReadOnlyList<IReadOnlyList<string>> classifiche) =>
    [
        .. classifiche.SelectMany(c => c.Select((id, posto) => (Id: id, Punti: 1 / (Costante + posto + 1))))
            .GroupBy(v => v.Id)
            .OrderByDescending(g => g.Sum(v => v.Punti))
            .ThenBy(g => g.Key, StringComparer.Ordinal)
            .Select(g => g.Key),
    ];

    /// <summary>Prima chi ha più termini, pesando di più quelli rari.</summary>
    /// <param name="trovati">Per ogni frammento, quali termini contiene.</param>
    public static IReadOnlyList<string> PerTermini(IReadOnlyList<(string Id, IReadOnlyList<bool> Presenti)> trovati)
    {
        if (trovati.Count == 0)
        {
            return [];
        }

        var pesi = Enumerable.Range(0, trovati[0].Presenti.Count)
            .Select(i => Math.Log(1 + (trovati.Count / (double)Math.Max(1, trovati.Count(t => t.Presenti[i]))))).ToArray();
        return
        [
            .. trovati.OrderByDescending(t => t.Presenti.Select((presente, i) => presente ? pesi[i] : 0).Sum())
                .ThenBy(t => t.Id, StringComparer.Ordinal).Select(t => t.Id),
        ];
    }
}
