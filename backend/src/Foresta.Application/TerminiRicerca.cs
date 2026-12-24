namespace Foresta.Application;

/// <summary>Le parole di una domanda che vale la pena cercare.</summary>
public static class TerminiRicerca
{
    private const int Massimo = 12;
    private const int RadiceMinima = 4;

    /// <summary>Cosmos DB le toglie solo in inglese.</summary>
    private static readonly HashSet<string> Vuote = new(
        """
        alla allo alle agli anche ancora che chi come con così cosa cui dal dalla dalle dallo dai dagli degli dei del della delle dello
        devo deve dove due dopo era essere fare fra gli hai hanno il io la le lei li lo loro lui ma mai mia mie miei mio mi ne nei negli nel nella
        nelle nello noi non nostra nostro nostri nostre ogni per perché però più poi posso può puoi qual quale quali quando quanta quante quanti
        quanto quella quelle quelli quello questa queste questi questo qui sei senza secondo si sia siamo sono sta stata stato su sua sue sugli sui sul
        sulla sulle suo suoi tra tua tuo tutta tutte tutti tutto una uno voi vostra vostro
        """.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries), StringComparer.Ordinal);

    /// <summary>Minuscole, senza parole vuote né ripetizioni. Un numero vale anche se corto.</summary>
    public static IReadOnlyList<string> Di(string testo) =>
    [
        .. new string([.. testo.Select(c => char.IsLetterOrDigit(c) ? char.ToLowerInvariant(c) : ' ')])
            .Split(' ', StringSplitOptions.RemoveEmptyEntries)
            .Where(p => (p.Length > 2 || p.All(char.IsDigit)) && !Vuote.Contains(p))
            .Distinct()
            .Take(Massimo),
    ];

    /// <summary>
    /// Per dove non c'è un indice full-text: l'inizio comune a singolare e plurale ("spesa" e "spese",
    /// "medica" e "mediche"). Grossolano, ma serve solo a non perdere un documento.
    /// </summary>
    public static string Radice(string termine)
    {
        var radice = termine.TrimEnd('a', 'e', 'i', 'o', 'u', 'à', 'è', 'é', 'ì', 'ò', 'ù').TrimEnd('h');
        return radice.Length >= RadiceMinima ? radice : termine;
    }
}
