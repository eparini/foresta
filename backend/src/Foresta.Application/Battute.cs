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
/// Importi e date detti a voce possono arrivare in lettere, e <see cref="TestoCercabile"/> legge solo le cifre e non sa
/// come si parla: "80 euro e 30" sono 80,30. Qui si controlla soltanto se ciò che propone il modello è stato detto: basta
/// per proporlo a una persona, mai per darlo per certo (SPEC 8.3). Un numero vale solo per intero: di "duecento euro" non
/// si riconosce "cento euro". Se non si capisce che numero sia, non c'è.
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

    /// <summary>Il primo numero può anche essere un'altra cosa: "la fattura dodici e ottanta euro di mora".</summary>
    private static readonly HashSet<string> Deboli = [Verbo, "conto", "bolletta", "fattura", "rata", "paga", "pago", "paghi", "paghiamo", "pagare"];

    /// <summary>
    /// Se una di queste parole viene prima, "ottantaquattro e trenta euro" è un importo solo. Un plurale non basta, e
    /// nemmeno una spesa già fatta: "sono venti e trenta euro" e "ho pagato venti e trenta euro" possono essere due.
    /// </summary>
    private static readonly HashSet<string> Segni =
    [
        .. Deboli, "costa", "costava", "costato", "costo", "fa", "viene", "spesa", "totale", "tutto", "importo", "prezzo", "saldo",
    ];

    /// <summary>
    /// Con queste la frase può continuare dopo i centesimi: "quarantadue euro e cinquanta al supermercato". Con altre, come
    /// in "venti di mancia", "trenta giorni" o "trenta per cento", il secondo numero è un'altra cosa.
    /// </summary>
    private static readonly HashSet<string> Continuano =
    [
        "a", "ad", "al", "allo", "alla", "ai", "agli", "alle", "in", "nel", "nella", "da", "dal", "dallo", "dalla", "con", "entro", "e", "ed", "o", "ma", "che", "il", "lo", "la",
        "l", "non", "ogni", "circa", "oggi", "ieri", "domani", "compreso", "compresa", "poi", "quindi", "se", "invece", "come",
    ];

    /// <summary>Al posto di "è", che senza accento non si distingue da "e".</summary>
    private const string Verbo = "vale";

    private enum Lettura
    {
        Chiara,

        /// <summary>"Tra venti e trenta euro".</summary>
        Intervallo,

        /// <summary>"Ne prendo due e dieci euro": si considera solo il numero più vicino.</summary>
        Ambigua,
    }

    private sealed record Cifra(long Euro, int? Centesimi)
    {
        public long Totale => (Euro * 100) + (Centesimi ?? 0);
    }

    private readonly HashSet<long> importi = [];
    private readonly HashSet<long> possibili = [];
    private readonly HashSet<long> esclusi = [];
    private readonly HashSet<long> incerti = [];
    private readonly HashSet<(int Giorno, int Mese)> giorni = [];

    public DettoAVoce(string testo)
    {
        // A capo comincia un'altra battuta.
        var parole = testo.Split('\n').SelectMany(r => Parole().Matches(Riscontri.Normalizza(E().Replace(r, Verbo))).Select(p => p.Value == "€" ? "euro" : p.Value).Append(".")).ToArray();
        for (var i = 0; i < parole.Length; i++)
        {
            i = EuroDopo(parole, i);
        }

        for (var i = 0; i < parole.Length; i++)
        {
            if (parole[i] is "euro" or "centesimi" or "centesimo")
            {
                Leggi(parole, i);
            }

            if (Array.IndexOf(TestoCercabile.Mesi, parole[i]) is >= 0 and var mese && Giorno(parole, i) is { } giorno)
            {
                giorni.Add((giorno, mese + 1));
            }
        }

        // Detto da solo in un altro punto si può proporre.
        esclusi.ExceptWith(importi);
    }

    /// <summary>In centesimi. Se il modello li propone, si propongono.</summary>
    public IReadOnlyCollection<long> Importi => importi;

    /// <summary>Come `Importi`, se la frase che continua non cambia il senso: di "42 euro e 50 al mese", 42,50.</summary>
    public IReadOnlyCollection<long> Possibili => possibili;

    public bool Importo(long centesimi) => importi.Contains(centesimi) || possibili.Contains(centesimi);

    /// <summary>Un pezzo di un altro importo, come 80,00 in "80 euro e 30", o un'ora: scritto in cifre, non si propone.</summary>
    public bool Escluso(long centesimi) => esclusi.Contains(centesimi);

    /// <summary>Anche in cifre non può essere certo, come in un intervallo.</summary>
    public bool Incerto(long centesimi) => incerti.Contains(centesimi) || esclusi.Contains(centesimi);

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

    /// <summary>"Totale euro 80 e 30" si legge "totale 80 euro e 30", se "euro" non è del numero prima.</summary>
    private static int EuroDopo(string[] parole, int qui)
    {
        if (parole[qui] != "euro" || !Numero(parole[qui + 1]) || (qui > 0 && Numero(parole[qui - 1])))
        {
            return qui;
        }

        var fine = qui + 1;
        while (Numero(parole[fine]) || (parole[fine] == "virgola" && Numero(parole[fine + 1])))
        {
            parole[fine - 1] = parole[fine];
            fine++;
        }

        parole[fine - 1] = "euro";
        return fine - 1;
    }

    /// <summary>Gli importi detti prima e dopo "euro" o "centesimi" in `parole[qui]`.</summary>
    private void Leggi(string[] parole, int qui)
    {
        var (altro, vicino, lettura) = Detti(parole, qui);
        if (parole[qui] != "euro")
        {
            // "Cinquanta centesimi": se prima c'è "euro" sono di quell'importo.
            var suoi = parole[..Prima(parole, qui).Start.Value] is [.., "euro"] or [.., "euro", "e"];
            if (!suoi && vicino is { Euro: >= 1 and <= 99, Centesimi: null })
            {
                importi.Add(vicino.Euro);
            }

            return;
        }

        if (altro is not null)
        {
            Aggiungi(altro.Totale);
        }

        if (vicino is null)
        {
            return;
        }

        var congiunto = parole[qui + 1] == "e";
        var da = congiunto ? qui + 2 : qui + 1;
        var fine = da;
        while (Numero(parole[fine]))
        {
            fine++;
        }

        var dopo = parole[fine];
        if (vicino.Centesimi is null && congiunto && fine == da && dopo is "mezzo" or "mezza")
        {
            Unisci(50);
            return;
        }

        // "80 euro 20/01/2027", "80 euro venti gennaio", "80 euro e 20:30".
        var data = Array.IndexOf(TestoCercabile.Mesi, dopo) >= 0 || (dopo is "/" or "-" or ":" && Cifre(fine + 1)) || (dopo == "." && Cifre(fine + 1) && parole[fine + 2] == "." && Cifre(fine + 3));
        if (data || vicino.Centesimi is not null || Intero(parole[da..fine]) is not (>= 1 and <= 99 and var centesimi))
        {
            Aggiungi(vicino.Totale);
            return;
        }

        // Ciò che segue può essere un altro numero, come in "ottanta euro e trenta giorni" o "cento euro sei in ritardo".
        var segno = dopo[0] is '.' or ',' or ';' or ':' or '!' or '?';
        var finita = segno && !(dopo == "." && Cifre(fine + 1));
        if (dopo is "centesimi" or "centesimo" || (finita && lettura == Lettura.Chiara) || (finita && altro is not null))
        {
            Unisci(centesimi);
            return;
        }

        incerti.Add(vicino.Totale);
        Aggiungi(vicino.Totale);
        if (finita && lettura == Lettura.Intervallo)
        {
            Aggiungi(centesimi * 100);
        }
        else if (finita || (congiunto && (segno || (Continuano.Contains(dopo) && parole[da..fine] is not ["sei" or "6"]))))
        {
            possibili.Add(vicino.Totale + centesimi);
        }

        bool Cifre(int i) => i < parole.Length && char.IsDigit(parole[i][0]);

        void Unisci(int suoi)
        {
            Aggiungi(vicino.Totale + suoi);
            esclusi.Add(vicino.Totale);
            incerti.Add(vicino.Totale);
        }

        void Aggiungi(long importo)
        {
            importi.Add(importo);
            if (lettura != Lettura.Chiara)
            {
                incerti.Add(importo);
            }
        }
    }

    /// <summary>
    /// I numeri che finiscono in `parole[qui]`: quello più vicino e, in un intervallo come "tra venti e trenta" o "da
    /// venti a trenta", anche l'altro.
    /// </summary>
    private (Cifra? Altro, Cifra? Vicino, Lettura Lettura) Detti(string[] parole, int qui)
    {
        var prima = Prima(parole, qui);
        var inizio = prima.Start.Value;
        var numero = parole[prima];
        if (numero.Length == 0 || (numero[0] == "cento" && parole[..inizio] is [.., "per"]))
        {
            // Una percentuale.
            return default;
        }

        var intero = Valore(numero);

        // Dove si può dividere in due numeri.
        var divisioni = Enumerable.Range(0, numero.Length).Where(i => numero[i] == "e")
            .Select(i => (Primo: Valore(numero[..i]), Secondo: Valore(numero[(i + 1)..]))).Where(d => d.Secondo is not null).ToList();

        // "Tra 20 euro e 30 euro", "dai venti ai trenta", "dalle 80 alle 100".
        var precede = SenzaArticolo(parole[..inizio]);
        if (precede is [.., "e" or "a" or "ai" or "agli" or "alle"])
        {
            var fine = precede.Length - (precede is [.., "euro", _] ? 2 : 1);
            var primo = Prima(parole, fine);
            if (SenzaArticolo(parole[..primo.Start.Value]) is [.., var apre] && !primo.Equals(fine..fine)
                && precede[^1] switch { "e" => apre is "tra" or "fra", "alle" => apre == "dalle", _ => apre is "da" or "dai" or "dagli" })
            {
                return (Valore(parole[primo]), intero ?? divisioni.FirstOrDefault().Secondo, Lettura.Intervallo);
            }
        }

        if (parole[..inizio] is [.., "alle" or "ore"] or [.., "siamo" or "eravamo" or "saremo" or "sono" or "erano", "in"])
        {
            // Un'ora, o quante persone.
            if (intero is not null)
            {
                esclusi.Add(intero.Totale);
            }

            return (null, divisioni.FirstOrDefault().Secondo, Lettura.Ambigua);
        }

        if (precede is [.., "tra" or "fra"] || (precede is [.., "da"] && intero is null))
        {
            return !numero.Contains("e") ? (null, intero, Lettura.Intervallo)
                : divisioni.Where(d => d.Primo is not null).ToList() is [var due] ? (due.Primo, due.Secondo, Lettura.Intervallo) : default;
        }

        if (intero is not null || divisioni.Count == 0)
        {
            // "Parte dalle 80 euro": potrebbe costare di più.
            return (null, intero, precede is [.., "dalle"] ? Lettura.Ambigua : Lettura.Chiara);
        }

        if (precede is [.., var segno] && Segni.Contains(segno) && divisioni[^1] is ({ Centesimi: null } euro, { Euro: >= 10 and <= 99, Centesimi: null } centesimi))
        {
            (Deboli.Contains(segno) ? importi : esclusi).Add(centesimi.Totale);
            incerti.Add(centesimi.Totale);
            return (null, new Cifra(euro.Euro, (int)centesimi.Euro), Lettura.Chiara);
        }

        return (null, divisioni[0].Secondo, Lettura.Ambigua);
    }

    private static string[] SenzaArticolo(string[] parole) => parole is [.. var prima, "i" or "gli" or "le"] ? prima : parole;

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

    private static bool Numero(string parola) => char.IsDigit(parola[0]) || Numerale().IsMatch(parola);

    /// <summary>Tutte le parole di un numero che finisce lì: vuoto se non ce n'è uno, o se è un pezzo di "12:30" o di "due milioni e trecento".</summary>
    private static Range Prima(string[] parole, int fine)
    {
        var inizio = fine;
        while (inizio > 0 && (Numero(parole[inizio - 1])
            || (inizio < fine && parole[inizio - 1] is "e" or "virgola" && inizio > 1 && Numero(parole[inizio - 2]))))
        {
            inizio--;
        }

        var precede = inizio == 0 ? "." : parole[inizio - 1] is "e" or "virgola" && inizio > 1 ? parole[inizio - 2] : parole[inizio - 1];
        var pezzo = inizio > 1 && inizio < fine && precede is "." or ":" or "/" or "-" && char.IsDigit(parole[inizio][0]) && char.IsDigit(parole[inizio - 2][0]);
        return pezzo || precede.StartsWith("milion", StringComparison.Ordinal) || precede.StartsWith("miliard", StringComparison.Ordinal) ? fine..fine : inizio..fine;
    }

    /// <summary>"Ottantaquattro", "ottantaquattro virgola trenta" o "84,30".</summary>
    private static Cifra? Valore(string[] parole)
    {
        if (parole is [var cifre] && cifre.Split(',') is [var unita, var parte])
        {
            return Intero([unita]) is { } scritti ? new Cifra(scritti, Decimali(parte)) : null;
        }

        if (Array.IndexOf(parole, "virgola") is not (>= 0 and var virgola))
        {
            return Intero(parole) is { } intero ? new Cifra(intero, null) : null;
        }

        // Dopo la virgola "cinque" sono 50 centesimi, "zero cinque" 5.
        var decimali = parole[(virgola + 1)..];
        int? centesimi = decimali is [var solo] && char.IsDigit(solo[0]) ? (solo.Length <= 2 ? Decimali(solo) : null)
            : decimali is ["zero", var una] ? (Intero([una]) is <= 9 and var poche ? poche : null)
            : Intero(decimali) is <= 99 and var valore ? (valore < 10 ? valore * 10 : valore) : null;
        return Intero(parole[..virgola]) is { } euro && centesimi is not null ? new Cifra(euro, centesimi) : null;

        static int Decimali(string scritti) => int.Parse(scritti.PadRight(2, '0'), CultureInfo.InvariantCulture);
    }

    /// <summary>Il numero scritto da tutte quelle parole. Una "e" ci può stare solo dopo le centinaia e le migliaia: "cento e venti".</summary>
    private static int? Intero(string[] parole)
    {
        if (parole is [var cifre] && char.IsDigit(cifre[0]))
        {
            return int.TryParse(cifre.Replace(".", ""), NumberStyles.None, CultureInfo.InvariantCulture, out var intero) ? intero : null;
        }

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

    [GeneratedRegex(@"[a-z]+|\d{1,3}(?:\.\d{3})+(?!\d)(?:,\d{1,2}(?!\d))?|\d+(?:,\d{1,2}(?!\d))?|[^\sa-z\d]", RegexOptions.CultureInvariant)]
    private static partial Regex Parole();

    [GeneratedRegex(@"(?<!\p{L})(?:[èÈ]|[eE]\u0300)(?!\p{L})", RegexOptions.CultureInvariant)]
    private static partial Regex E();

    [GeneratedRegex(@"^(?:zero|uno?|due|tre|quattro|cinque|sei|sette|otto|nove|dieci|undici|dodici|tredici|quattordici|quindici|sedici|diciassette|diciotto|diciannove|venti?|trenta?|quaranta?|cinquanta?|sessanta?|settanta?|ottanta?|novanta?|cento?|mille|mila)+\z", RegexOptions.CultureInvariant)]
    private static partial Regex Numerale();

    [GeneratedRegex(@"(?:cento|mille|mila)\z", RegexOptions.CultureInvariant)]
    private static partial Regex Tondo();
}
