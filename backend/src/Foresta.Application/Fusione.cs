namespace Foresta.Application;

/// <summary>Ordine dei risultati dove il database non lo calcola da solo.</summary>
public static class Fusione
{
    /// <summary>Costante abituale della Reciprocal Rank Fusion.</summary>
    private const double Costante = 60;

    /// <summary>
    /// Unisce più classifiche contando solo le posizioni: distanze e punteggi di testo non si possono sommare. A pari
    /// merito vale l'ordine della prima, che non ne ha: quella per termini ne ha spesso, e lì il posto è casuale.
    /// </summary>
    public static IReadOnlyList<string> Unisci(params IReadOnlyList<IReadOnlyList<string>> classifiche) =>
    [
        .. classifiche.SelectMany(c => c.Select((id, posto) => (Id: id, Punti: 1 / (Costante + posto + 1))))
            .GroupBy(v => v.Id)
            .OrderByDescending(g => g.Sum(v => v.Punti))
            .Select(g => g.Key),
    ];

    /// <summary>[A] Una parola del titolo vale per tutti i brani del documento: meno di una scritta proprio lì.</summary>
    private const double PesoTitolo = 0.5;

    /// <summary>Prima chi ha più termini, pesando di più quelli rari.</summary>
    public static IReadOnlyList<string> PerTermini(IReadOnlyList<TerminiTrovati> trovati)
    {
        if (trovati.Count == 0)
        {
            return [];
        }

        var pesi = Enumerable.Range(0, trovati[0].NelTesto.Count)
            .Select(i => Math.Log(1 + (trovati.Count / (double)Math.Max(1, trovati.Count(t => t.NelTesto[i] || t.NelTitolo[i]))))).ToArray();
        return
        [
            .. trovati.OrderByDescending(t => pesi.Select((peso, i) => t.NelTesto[i] ? peso : t.NelTitolo[i] ? peso * PesoTitolo : 0).Sum())
                .ThenBy(t => t.Id, StringComparer.Ordinal).Select(t => t.Id),
        ];
    }
}

/// <summary>Per ogni termine cercato, se compare nel testo di un frammento e se compare nel suo titolo.</summary>
public sealed record TerminiTrovati(string Id, IReadOnlyList<bool> NelTesto, IReadOnlyList<bool> NelTitolo);
