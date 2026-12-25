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

    /// <summary>
    /// Se sono la stessa parola, al singolare o al plurale. A differenza di <see cref="Radice"/> serve a scegliere che
    /// cosa sommare: nel dubbio no, così "corse" trova "corsa" ma non "corsi", e "bollo" non trova "bolletta".
    /// </summary>
    /// <param name="una">Come la scrive <see cref="Riscontri.Normalizza"/>.</param>
    public static bool StessaParola(string una, string altra) => una == altra || Plurali(una).Contains(altra) || Plurali(altra).Contains(una);

    private static IEnumerable<string> Plurali(string singolare)
    {
        if (singolare.Length < 3 || !singolare.All(char.IsLetter))
        {
            return [];
        }

        var (uno, due) = (singolare[..^1], singolare[..^2]);
        return singolare switch
        {
            [.., 'c' or 'g', 'i', 'a'] => [$"{due}e", $"{uno}e"],
            [.., 'c' or 'g', 'a'] => [$"{uno}he"],
            [.., 'i', 's', 't', 'a'] => [$"{uno}i", $"{uno}e"],
            [.., 'a'] => [$"{uno}e"],
            [.., 'i', 'o'] => [uno, $"{uno}i"],
            [.., 'c' or 'g', 'o'] => [$"{uno}i", $"{uno}hi"],
            [.., 'o'] => [$"{uno}i"],
            [.., 'e'] when SingolariInE.Contains(singolare) || FineSingolare().IsMatch(singolare) => [$"{uno}i"],
            _ => [],
        };
    }

    /// <summary>
    /// Una parola in "e" di solito è già un plurale ("rate", "tasse"). Queste no. [A] L'elenco è corto: chi manca si trova
    /// solo com'è scritto. Limite noto: conta solo come è scritta, e "conto" trova anche il signor Conti, "luce" le luci di Natale.
    /// </summary>
    private static readonly HashSet<string> SingolariInE = new(
        """
        alimentare bidone cane canone carne cellulare chiave classe costume dente dolce esame estate fiore furgone luce mese nave neve
        noce notte ordine paese pallone pane pantalone pesce ponte rete sale sapone siepe televisore utente
        """.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries), StringComparer.Ordinal);

    [GeneratedRegex(@"(?:ione|.{2}iere|.{2}[dtl]ore|.{3}(?:ale|ile|ente|ice)|.{2}[^i]ante)\z", RegexOptions.CultureInvariant)]
    private static partial Regex FineSingolare();

    [GeneratedRegex(@"(?<parola>[\p{L}\p{Nd}]+)(?<apostrofo>'(?=[\p{L}\p{Nd}]))?")]
    private static partial Regex Parola();
}
