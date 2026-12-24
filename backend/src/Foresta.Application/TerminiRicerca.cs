using System.Text.RegularExpressions;

namespace Foresta.Application;

/// <summary>Le parole di una domanda che vale la pena cercare.</summary>
public static partial class TerminiRicerca
{
    private const int Massimo = 12;
    private const int RadiceMinima = 4;

    /// <summary>Cosmos DB le toglie solo in inglese.</summary>
    private static readonly HashSet<string> Vuote = new(
        """
        ad ai al ce ci co da de di do ed eh fa fu ha ho in io là lì ma me ne no od oh ok po sa se sì so sto su te ti tu un va ve vi
        alla allo alle agli anche ancora che chi come con così cosa cui dal dalla dalle dallo dai dagli degli dei del della delle dello
        devo deve dove due dopo era essere fare fra gli hai hanno il io la le lei li lo loro lui ma mai mia mie miei mio mi ne nei negli nel nella
        nelle nello noi non nostra nostro nostri nostre ogni per perché però più poi posso può puoi qual quale quali quando quanta quante quanti
        quanto quella quelle quelli quello questa queste questi questo qui sei senza secondo si sia siamo sono sta stata stato su sua sue sugli sui sul
        sulla sulle suo suoi tra tua tuo tutta tutte tutti tutto una uno voi vostra vostro
        """.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries), StringComparer.Ordinal);

    /// <summary>Ciò che resta di una parola davanti all'apostrofo: "dov'è", "quant'è", "dell'auto".</summary>
    private static readonly HashSet<string> Elise = new(
        """
        all anch c ciascun com cos d dall dell dev dov ecc l m n nell nessun nient quand quant quell quest qual s
        senz sull t tant tutt un v
        """.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries), StringComparer.Ordinal);

    /// <summary>Minuscole, senza parole vuote né ripetizioni. Restano i numeri e le sigle di due lettere, come "TV".</summary>
    public static IReadOnlyList<string> Di(string testo) =>
    [
        .. Parola().Matches(Frammentazione.Cercabile(testo).ToLowerInvariant())
            .Where(p => !(p.Groups["apostrofo"].Success && Elise.Contains(p.Groups["parola"].Value)))
            .Select(p => p.Groups["parola"].Value)
            .Where(p => (p.Length > 1 || char.IsDigit(p[0])) && !Vuote.Contains(p))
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

    [GeneratedRegex(@"(?<parola>[\p{L}\p{Nd}]+)(?<apostrofo>'(?=[\p{L}\p{Nd}]))?")]
    private static partial Regex Parola();
}
