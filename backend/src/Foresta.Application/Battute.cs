using System.Globalization;
using System.Text.RegularExpressions;
using Foresta.Domain;

namespace Foresta.Application;

/// <param name="Secondo">Da dove ascoltarla.</param>
public sealed record Battuta(int Secondo, string Testo);

/// <summary>
/// Il testo di un audio è una pagina sola con una battuta per riga, così lo si tratta come ogni altro testo;
/// <see cref="TestoEstratto.Secondi"/> dice quando comincia ogni riga. Un pezzo qualsiasi di quel testo ritrova i suoi
/// tempi contando gli a capo che ha prima.
/// </summary>
internal static class Battute
{
    /// <summary>Un audio senza parole ha una pagina vuota e nessun tempo.</summary>
    public static (IReadOnlyList<PaginaTesto> Pagine, IReadOnlyList<int> Secondi) Da(Trascrizione trascrizione)
    {
        var battute = trascrizione.Brani.OrderBy(b => b.Inizio)
            .Select(b => new Battuta((int)Math.Max(0, b.Inizio.TotalSeconds), Riscontri.Riga(b.Testo, int.MaxValue)))
            .Where(b => b.Testo.Length > 0).ToList();
        return ([new PaginaTesto(1, string.Join('\n', battute.Select(b => b.Testo)), OrigineTesto.Trascrizione)], [.. battute.Select(b => b.Secondo)]);
    }

    public static IReadOnlyList<Battuta> Tutte(TestoEstratto testo) => testo.Secondi is { } secondi ? Dividi(testo.Pagine[0].Testo, secondi) : [];

    /// <summary>I tempi delle righe di `testo[inizio..fine]`: la prima può cominciare prima di `inizio`.</summary>
    public static IReadOnlyList<int> Secondi(string testo, IReadOnlyList<int> secondi, int inizio, int fine) =>
        [.. secondi.Skip(testo.AsSpan(0, inizio).Count('\n')).Take(1 + testo.AsSpan(inizio, fine - inizio).Count('\n'))];

    /// <param name="secondi">Uno per riga.</param>
    public static IReadOnlyList<Battuta> Dividi(string testo, IReadOnlyList<int> secondi) =>
        [.. testo.Split('\n').Zip(secondi, (riga, secondo) => new Battuta(secondo, riga)).Where(b => b.Testo.Length > 0)];
}

/// <summary>
/// Importi e date detti a voce possono arrivare in lettere, e <see cref="TestoCercabile"/> legge solo le cifre. Qui si
/// controlla soltanto se ciò che propone il modello è stato detto: basta per proporlo a una persona, mai per darlo per
/// certo (SPEC 8.3). Un numero vale solo per intero: di "duecento euro" non si riconosce "cento euro". Se non si capisce
/// che numero sia, non c'è.
/// </summary>
public sealed partial class DettoAVoce
{
    private static readonly string[] Unita =
    [
        "", "uno", "due", "tre", "quattro", "cinque", "sei", "sette", "otto", "nove", "dieci", "undici", "dodici", "tredici", "quattordici", "quindici", "sedici",
        "diciassette", "diciotto", "diciannove",
    ];

    private static readonly string[] Decine = ["", "", "venti", "trenta", "quaranta", "cinquanta", "sessanta", "settanta", "ottanta", "novanta"];

    /// <summary>Come si possono scrivere i numeri fino a 999, senza spazi.</summary>
    private static readonly Dictionary<string, int> Scritti = new(Enumerable.Range(1, 999).SelectMany(Modi).Append(KeyValuePair.Create("zero", 0)), StringComparer.Ordinal);

    /// <summary>Se una di queste parole viene prima, "ottantaquattro e trenta euro" è un importo solo.</summary>
    private static readonly HashSet<string> Segni =
    [
        "sono", "costa", "costano", "costava", "costato", "costo", "fa", "fanno", "viene", "vengono", "paga", "pago", "paghi", "paghiamo", "pagare", "pagato", "spesa",
        "speso", "totale", "tutto", "importo", "prezzo", "conto", "bolletta", "fattura", "rata", "saldo",
    ];

    private readonly HashSet<long> importi = [];
    private readonly HashSet<(int Giorno, int Mese)> giorni = [];

    public DettoAVoce(string testo)
    {
        // A capo comincia un'altra battuta.
        var parole = testo.Split('\n').SelectMany(r => Parole().Matches(Riscontri.Normalizza(r)).Select(p => p.Value == "€" ? "euro" : p.Value).Append(".")).ToArray();
        for (var i = 0; i < parole.Length; i++)
        {
            if (parole[i] is "euro" or "centesimi" or "centesimo")
            {
                importi.UnionWith(Vicini(parole, i));
            }

            if (Array.IndexOf(TestoCercabile.Mesi, parole[i]) is >= 0 and var mese && Giorno(parole, i) is { } giorno)
            {
                giorni.Add((giorno, mese + 1));
            }
        }
    }

    /// <summary>In centesimi.</summary>
    public IReadOnlyCollection<long> Importi => importi;

    public bool Importo(long centesimi) => importi.Contains(centesimi);

    /// <summary>Giorni con il mese, in lettere o in cifre.</summary>
    public IReadOnlyCollection<(int Giorno, int Mese)> Giorni => giorni;

    /// <summary>Giorno e mese: l'anno di solito non si dice.</summary>
    public bool Giorno(DateOnly data) => giorni.Contains((data.Day, data.Month));

    /// <summary>Fino a 999.999, come si scrive in italiano e senza accenti.</summary>
    public static string Numero(int n) => n switch
    {
        < 20 => Unita[n],
        < 100 => (n % 10 is 1 or 8 ? Decine[n / 10][..^1] : Decine[n / 10]) + Unita[n % 10],
        < 1000 => (n < 200 ? "" : Unita[n / 100]) + (n % 100 is 8 or (>= 80 and < 90) ? "cent" : "cento") + Numero(n % 100),
        < 2000 => "mille" + Numero(n % 1000),
        _ => Numero(n / 1000) + "mila" + Numero(n % 1000),
    };

    /// <summary>"Centottanta" e "centoottanta", "centouno" e "centuno", "trentuno" e "trentun" prima di un nome.</summary>
    private static IEnumerable<KeyValuePair<string, int>> Modi(int n)
    {
        var resto = Numero(n % 100);
        var centinaia = n < 100 ? "" : (n < 200 ? "" : Unita[n / 100]) + "cento";
        List<string> modi = [centinaia + resto];
        if (centinaia.Length > 0 && resto is ['o' or 'u', ..])
        {
            modi.Add(centinaia[..^1] + resto);
        }

        modi.AddRange(modi.Where(m => m.EndsWith("uno", StringComparison.Ordinal)).Select(m => m[..^1]).ToList());
        return modi.Select(m => KeyValuePair.Create(m, n));
    }

    /// <summary>
    /// In centesimi, gli importi detti prima e dopo "euro" o "centesimi" in `parole[qui]`. Nel dubbio vale solo il numero
    /// più vicino, o nessuno.
    /// </summary>
    private static IEnumerable<long> Vicini(string[] parole, int qui)
    {
        var (altro, vicino, intervallo) = Detti(parole, qui);
        if (parole[qui] != "euro")
        {
            // "Cinquanta centesimi": se prima c'è "euro" sono di quell'importo.
            var suoi = parole[..Prima(parole, qui).Start.Value] is [.., "euro"] or [.., "euro", "e"];
            return !suoi && vicino is ( >= 1 and <= 99 and var pochi, null) ? [pochi] : [];
        }

        if (vicino is not var (euro, centesimi))
        {
            return [];
        }

        IEnumerable<long> primo = altro is var (x, y) ? [(x * 100) + (y ?? 0)] : [];
        var importo = (euro * 100) + (centesimi ?? 0);
        var congiunto = parole[qui + 1] == "e";
        var da = congiunto ? qui + 2 : qui + 1;
        var fine = da;
        while (Numerale().IsMatch(parole[fine]))
        {
            fine++;
        }

        if (centesimi is null && congiunto && fine == da && parole[fine] is "mezzo" or "mezza")
        {
            return [.. primo, importo + 50];
        }

        if (centesimi is not null || Intero(parole[da..fine]) is not (>= 1 and <= 99 and var detti))
        {
            return [.. primo, importo];
        }

        // Ciò che segue può essere un altro numero, come in "ottanta euro e trenta giorni" o "cento euro sei in ritardo".
        return parole[fine] is "centesimi" or "centesimo" ? [.. primo, importo + detti]
            : parole[fine][0] is not ('.' or ',' or ';' or ':' or '!' or '?') ? [.. primo, importo]
            : intervallo && altro is null ? [importo, detti * 100]
            : [.. primo, importo + detti];
    }

    /// <summary>
    /// I numeri che finiscono in `parole[qui]`: quello più vicino e, in un intervallo come "tra venti e trenta" o "da
    /// venti a trenta", anche l'altro.
    /// </summary>
    private static ((long Euro, int? Centesimi)? Altro, (long Euro, int? Centesimi)? Vicino, bool Intervallo) Detti(string[] parole, int qui)
    {
        var prima = Prima(parole, qui);
        var inizio = prima.Start.Value;
        var numero = parole[prima];
        var precede = parole.ElementAtOrDefault(inizio - 1);
        if (numero.Length == 0 || (precede == "per" && numero[0] == "cento"))
        {
            // Una percentuale.
            return default;
        }

        var intero = Valore(numero);
        if (precede == "a" && Prima(parole, inizio - 1) is var primo && parole.ElementAtOrDefault(primo.Start.Value - 1) == "da")
        {
            return (Valore(parole[primo]), intero, false);
        }

        // Dove si può dividere in due numeri.
        var divisioni = Enumerable.Range(0, numero.Length).Where(i => numero[i] == "e")
            .Select(i => (Primo: Valore(numero[..i]), Secondo: Valore(numero[(i + 1)..]))).Where(d => d.Secondo is not null).ToList();
        if (precede is "tra" or "fra" || (precede == "da" && intero is null))
        {
            return !numero.Contains("e") ? (null, intero, true) : divisioni.Where(d => d.Primo is not null).ToList() is [var due] ? (due.Primo, due.Secondo, true) : default;
        }

        return intero is not null ? (null, intero, false)
            : divisioni.Count == 0 ? default
            : precede is not null && Segni.Contains(precede) && divisioni[^1] is ((var euro, null), ( >= 10 and <= 99 and var centesimi, null)) ? (null, (euro, (int)centesimi), false)
            : (null, divisioni[0].Secondo, false);
    }

    private static int? Giorno(string[] parole, int mese)
    {
        var fine = mese > 0 && parole[mese - 1] == "di" ? mese - 1 : mese;
        if (fine > 0 && parole[fine - 1] == "primo")
        {
            return 1;
        }

        if (fine > 0 && int.TryParse(parole[fine - 1], NumberStyles.None, CultureInfo.InvariantCulture, out var cifre))
        {
            // "3.12 marzo" non è il 12 marzo.
            return cifre is >= 1 and <= 31 && !(fine > 2 && !char.IsLetterOrDigit(parole[fine - 2][0]) && char.IsDigit(parole[fine - 3][0])) ? cifre : null;
        }

        return parole[..fine] is not [.., "un"] && Intero(parole[Prima(parole, fine)]) is >= 1 and <= 31 and var giorno ? giorno : null;
    }

    /// <summary>Tutte le parole di un numero che finisce lì: vuoto se non ce n'è uno, o se ne comincia uno in cifre o in milioni.</summary>
    private static Range Prima(string[] parole, int fine)
    {
        var inizio = fine;
        while (inizio > 0 && (Numerale().IsMatch(parole[inizio - 1])
            || (inizio < fine && parole[inizio - 1] is "e" or "virgola" && inizio > 1 && Numerale().IsMatch(parole[inizio - 2]))))
        {
            inizio--;
        }

        var precede = inizio == 0 ? "." : parole[inizio - 1] is "e" or "virgola" && inizio > 1 ? parole[inizio - 2] : parole[inizio - 1];
        return char.IsDigit(precede[0]) || precede.StartsWith("milion", StringComparison.Ordinal) || precede.StartsWith("miliard", StringComparison.Ordinal) ? fine..fine : inizio..fine;
    }

    /// <summary>"Ottantaquattro" o "ottantaquattro virgola trenta".</summary>
    private static (long Euro, int? Centesimi)? Valore(string[] parole)
    {
        if (Array.IndexOf(parole, "virgola") is not (>= 0 and var virgola))
        {
            return Intero(parole) is { } intero ? (intero, null) : null;
        }

        // Dopo la virgola "cinque" sono 50 centesimi, "zero cinque" 5.
        var decimali = parole[(virgola + 1)..];
        int? centesimi = decimali is ["zero", var unita] ? Intero([unita]) is <= 9 and var una ? una : null
            : Intero(decimali) is <= 99 and var valore ? (valore < 10 ? valore * 10 : valore) : null;
        return Intero(parole[..virgola]) is { } euro && centesimi is not null ? (euro, centesimi) : null;
    }

    /// <summary>Il numero scritto da tutte quelle parole. Una "e" ci può stare solo dopo le centinaia e le migliaia: "cento e venti".</summary>
    private static int? Intero(string[] parole)
    {
        for (var i = 0; i < parole.Length; i++)
        {
            if (parole[i] == "e" && (i == 0 || !Tondo().IsMatch(parole[i - 1])))
            {
                return null;
            }
        }

        var scritto = string.Concat(parole.Where(p => p != "e"));
        if (scritto.StartsWith("mille", StringComparison.Ordinal))
        {
            return Fino999(scritto[5..]) is { } resto ? 1000 + resto : null;
        }

        return scritto.IndexOf("mila", StringComparison.Ordinal) is > 0 and var mila
            ? Scritti.TryGetValue(scritto[..mila], out var migliaia) && migliaia > 1 && Fino999(scritto[(mila + 4)..]) is { } dopo ? (migliaia * 1000) + dopo : null
            : Scritti.TryGetValue(scritto, out var numero) ? numero : null;

        static int? Fino999(string resto) => resto.Length == 0 ? 0 : Scritti.TryGetValue(resto, out var n) && n > 0 ? n : null;
    }

    [GeneratedRegex(@"[a-z]+|\d+|[^\sa-z\d]", RegexOptions.CultureInvariant)]
    private static partial Regex Parole();

    [GeneratedRegex(@"^(?:zero|uno?|due|tre|quattro|cinque|sei|sette|otto|nove|dieci|undici|dodici|tredici|quattordici|quindici|sedici|diciassette|diciotto|diciannove|venti?|trenta?|quaranta?|cinquanta?|sessanta?|settanta?|ottanta?|novanta?|cento?|mille|mila)+\z", RegexOptions.CultureInvariant)]
    private static partial Regex Numerale();

    [GeneratedRegex(@"(?:cento|mille|mila)\z", RegexOptions.CultureInvariant)]
    private static partial Regex Tondo();
}
