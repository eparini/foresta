using System.Globalization;
using System.Text;
using System.Text.RegularExpressions;

namespace Foresta.Application;

/// <summary>Cerca nel testo ciò che il modello dice di averci letto: citazioni, importi e date (SPEC 8.3).</summary>
public static partial class Riscontri
{
    private const int MassimoMillisecondi = 2000;
    private const RegexOptions Opzioni = RegexOptions.CultureInvariant | RegexOptions.ExplicitCapture;

    private static readonly string[] Mesi = ["gen", "feb", "mar", "apr", "mag", "giu", "lug", "ago", "set", "ott", "nov", "dic"];
    private static readonly string[] Giorni = ["domenica", "lunedi", "martedi", "mercoledi", "giovedi", "venerdi", "sabato"];

    /// <summary>
    /// Testo che si può salvare e mostrare: senza caratteri di controllo, invisibili o che cambiano la
    /// direzione di lettura. Un file ostile o rovinato può contenerli.
    /// </summary>
    public static string Pulisci(string testo)
    {
        var pulito = new StringBuilder(testo.Length);
        foreach (var carattere in testo.EnumerateRunes())
        {
            // Le metà spaiate di un carattere diventano U+FFFD. U+200D tiene insieme alcune emoji.
            if (carattere.Value is '\n' or '\t' or 0x200D
                || Rune.GetUnicodeCategory(carattere) is not (UnicodeCategory.Control or UnicodeCategory.Format))
            {
                pulito.Append(carattere.ToString());
            }
        }

        return pulito.ToString();
    }

    /// <summary>Pulito, su una riga sola e non più lungo di `massimo`.</summary>
    public static string Riga(string testo, int massimo)
    {
        var riga = Spazi().Replace(Pulisci(testo.Replace('\r', '\n')), " ").Trim();
        if (riga.Length <= massimo)
        {
            return riga;
        }

        var fine = char.IsHighSurrogate(riga[massimo - 2]) ? massimo - 2 : massimo - 1;
        return $"{riga[..fine].TrimEnd()}…";
    }

    /// <summary>Lettere e cifre: gli altri caratteri non dicono se una pagina è leggibile.</summary>
    public static int CaratteriUtili(string testo) => testo.Count(char.IsLetterOrDigit);

    /// <summary>Forma in cui si confrontano i testi: maiuscole, accenti, spazi e apostrofi non contano.</summary>
    public static string Normalizza(string testo)
    {
        var scomposto = Pulisci(testo).Normalize(NormalizationForm.FormKD);
        var normale = new StringBuilder(scomposto.Length);
        foreach (var c in scomposto)
        {
            if (CharUnicodeInfo.GetUnicodeCategory(c) != UnicodeCategory.NonSpacingMark)
            {
                normale.Append(c switch
                {
                    '\u2018' or '\u2019' or '\u02BC' or '`' => '\'',
                    '\u201C' or '\u201D' or '\u00AB' or '\u00BB' => '"',
                    '\u2010' or '\u2011' or '\u2012' or '\u2013' or '\u2014' or '\u2212' => '-',
                    _ => char.ToLowerInvariant(c),
                });
            }
        }

        return Spazi().Replace(normale.ToString(), " ").Trim();
    }

    /// <summary>
    /// Vero se la citazione si ritrova nel testo. Può essere fatta di più pezzi uniti da "…": importo e
    /// scadenza stanno spesso in punti diversi della pagina.
    /// </summary>
    /// <param name="testoNormale">Passato da <see cref="Normalizza"/>.</param>
    public static bool Citato(string citazione, string testoNormale)
    {
        var pezzi = Omissioni().Split(citazione).Select(Normalizza).Where(p => p.Length > 0).ToList();
        return pezzi.Count > 0 && pezzi.All(p => p.Length >= 3 && testoNormale.Contains(p, StringComparison.Ordinal));
    }

    /// <summary>
    /// Importi in centesimi di euro. Un numero senza decimali conta solo accanto alla valuta; quelli in
    /// un'altra valuta non contano.
    /// </summary>
    public static IReadOnlySet<long> Importi(string testoNormale)
    {
        var trovati = new HashSet<long>();
        foreach (Match m in Importo().Matches(testoNormale))
        {
            var decimali = m.Groups["decimali"];
            if (m.Groups["altra"].Success || !(decimali.Success || m.Groups["euro"].Success))
            {
                continue;
            }

            var intero = m.Groups["intero"].Value.Replace(".", "").Replace(",", "").Replace("'", "");
            trovati.Add((long.Parse(intero, CultureInfo.InvariantCulture) * 100)
                + (decimali.Success ? long.Parse(decimali.Value, CultureInfo.InvariantCulture) : 0));
        }

        return trovati;
    }

    /// <summary>
    /// Date nel testo. Quelle senza anno, "domani" e "giovedì" valgono rispetto a ognuna delle `basi`:
    /// la prima ricorrenza da quel giorno in poi.
    /// </summary>
    public static IReadOnlySet<DateOnly> Date(string testoNormale, IReadOnlyCollection<DateOnly> basi)
    {
        var trovate = new HashSet<DateOnly>();
        foreach (Match m in DataIso().Matches(testoNormale))
        {
            Aggiungi(Numero(m, "anno"), Numero(m, "mese"), Numero(m, "giorno"));
        }

        foreach (Match m in DataNumerica().Matches(testoNormale))
        {
            ConAnnoFacoltativo(m, Numero(m, "mese"));
        }

        foreach (Match m in DataConMese().Matches(testoNormale))
        {
            ConAnnoFacoltativo(m, Array.IndexOf(Mesi, m.Groups["mese"].Value[..3]) + 1);
        }

        foreach (Match m in DataRelativa().Matches(testoNormale))
        {
            foreach (var oggi in basi)
            {
                var giorno = Array.IndexOf(Giorni, m.Value);
                trovate.Add(oggi.AddDays(m.Value switch
                {
                    "oggi" or "stasera" => 0,
                    "domani" => 1,
                    "dopodomani" => 2,

                    // Detto di giovedì, "giovedì" è il prossimo.
                    _ => ((giorno - (int)oggi.DayOfWeek + 6) % 7) + 1,
                }));
            }
        }

        return trovate;

        void ConAnnoFacoltativo(Match m, int mese)
        {
            if (m.Groups["anno"].Success)
            {
                var anno = Numero(m, "anno");
                Aggiungi(anno < 100 ? 2000 + anno : anno, mese, Numero(m, "giorno"));
                return;
            }

            foreach (var da in basi)
            {
                // Quattro anni in più per il 29 febbraio.
                for (var anno = da.Year; anno <= da.Year + 4; anno++)
                {
                    if (Data(anno, mese, Numero(m, "giorno")) is { } data && data >= da)
                    {
                        trovate.Add(data);
                        break;
                    }
                }
            }
        }

        void Aggiungi(int anno, int mese, int giorno)
        {
            if (Data(anno, mese, giorno) is { } data)
            {
                trovate.Add(data);
            }
        }

        static int Numero(Match m, string gruppo) => int.Parse(m.Groups[gruppo].Value, CultureInfo.InvariantCulture);

        static DateOnly? Data(int anno, int mese, int giorno) =>
            anno is >= 1900 and <= 2200 && mese is >= 1 and <= 12 && giorno >= 1 && giorno <= DateTime.DaysInMonth(anno, mese)
                ? new DateOnly(anno, mese, giorno)
                : null;
    }

    [GeneratedRegex(@"\s+", Opzioni, MassimoMillisecondi)]
    private static partial Regex Spazi();

    [GeneratedRegex(@"\[\s*(\.\.\.|…)\s*\]|…|\.{3,}", Opzioni, MassimoMillisecondi)]
    private static partial Regex Omissioni();

    [GeneratedRegex(
        @"(?<![\w.,/-])((?<altra>[$£]|usd|gbp|chf)|(?<euro>€|euro?))?\s?" +
        @"(?<![\d.,/-])(?<intero>\d{1,3}((\.\d{3})+|('\d{3})+|(,\d{3})+(?=\.\d{2}))|\d{1,9})([.,](?<decimali>\d{2}))?(?![\d/%]|[.,]\d)" +
        @"(\s?((?<altra>[$£]|(usd|gbp|chf)\b)|(?<euro>€|euro?\b)))?",
        Opzioni, MassimoMillisecondi)]
    private static partial Regex Importo();

    [GeneratedRegex(@"(?<![\d-])(?<anno>\d{4})-(?<mese>\d{2})-(?<giorno>\d{2})(?![\d-])", Opzioni, MassimoMillisecondi)]
    private static partial Regex DataIso();

    [GeneratedRegex(@"(?<![\d./,-])(?<giorno>\d{1,2})(?<segno>[/.-])(?<mese>\d{1,2})(\k<segno>(?<anno>\d{4}|\d{2}))?(?![\d/€%-]|[.,]\d|\s?(€|eur))", Opzioni, MassimoMillisecondi)]
    private static partial Regex DataNumerica();

    [GeneratedRegex(
        @"(?<!\d)(?<giorno>\d{1,2})(°|o\b)?\s?(?<mese>gennaio|febbraio|marzo|aprile|maggio|giugno|luglio|agosto|settembre|ottobre|novembre|dicembre|(gen|feb|mar|apr|mag|giu|lug|ago|sett?|ott|nov|dic)\b)\.?(\s(?<anno>\d{4})(?!\d))?",
        Opzioni, MassimoMillisecondi)]
    private static partial Regex DataConMese();

    [GeneratedRegex(@"\b(oggi|stasera|domani|dopodomani|lunedi|martedi|mercoledi|giovedi|venerdi|sabato|domenica)\b", Opzioni, MassimoMillisecondi)]
    private static partial Regex DataRelativa();
}
