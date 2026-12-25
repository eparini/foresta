using System.Globalization;
using System.Text;
using System.Text.RegularExpressions;

namespace Foresta.Application;

/// <summary>Pulizia dei testi che arrivano da file e modello. Tutto è lineare nella lunghezza.</summary>
public static class Riscontri
{
    /// <summary>
    /// Testo che si può salvare e mostrare: senza caratteri di controllo, invisibili o che cambiano la
    /// direzione di lettura. Un file ostile o rovinato può contenerli.
    /// </summary>
    public static string Pulisci(string testo)
    {
        var pulito = new StringBuilder(testo.Length);
        foreach (var carattere in testo.Replace("\r\n", "\n").EnumerateRunes())
        {
            // Le metà spaiate di un carattere diventano U+FFFD. U+200D tiene insieme alcune emoji.
            if (carattere.Value is '\r' or '\f' or '\v' or 0x85)
            {
                pulito.Append('\n');
            }
            else if (carattere.Value is '\n' or '\t' or 0x200D)
            {
                pulito.Append((char)carattere.Value);
            }
            else if (Rune.GetUnicodeCategory(carattere) is var categoria && categoria != UnicodeCategory.Format)
            {
                // Un separatore, non niente: due numeri vicini non devono diventare uno solo.
                pulito.Append(categoria == UnicodeCategory.Control ? " " : carattere.ToString());
            }
        }

        return pulito.ToString();
    }

    /// <summary>Pulito, su una riga sola e non più lungo di `massimo`.</summary>
    public static string Riga(string testo, int massimo)
    {
        var riga = string.Join(' ', Pulisci(testo).Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries));
        if (riga.Length <= massimo)
        {
            return Composto(riga) is { } composta && composta.Length <= massimo ? composta : riga;
        }

        var fine = char.IsHighSurrogate(riga[massimo - 2]) ? massimo - 2 : massimo - 1;
        return $"{riga[..fine].TrimEnd()}…";
    }

    /// <summary>
    /// Le lettere accentate in un carattere solo (NFC): alcuni programmi le scrivono come lettera e accento. Solo per
    /// testi brevi: con molti segni combinati di seguito il tempo non è lineare.
    /// </summary>
    public static string Composto(string testo)
    {
        try
        {
            return testo.Normalize(NormalizationForm.FormC);
        }
        catch (ArgumentException)
        {
            // Mezzo carattere spaiato: resta com'è.
            return testo;
        }
    }

    /// <summary>Lettere e cifre: gli altri caratteri non dicono se una pagina è leggibile.</summary>
    public static int CaratteriUtili(string testo) => testo.Count(char.IsLetterOrDigit);

    /// <summary>Forma in cui si confrontano i testi: maiuscole, accenti, spazi e apostrofi non contano.</summary>
    public static string Normalizza(string testo) => TestoNormale.Di(testo).Testo;

    /// <summary>
    /// Su cosa si confrontano due fornitori. Un nome senza lettere né cifre resta com'è scritto, ed esponenti e
    /// frazioni, che altrove valgono tutti lo stesso segno, restano diversi tra loro.
    /// </summary>
    public static string Fornitore(string nome)
    {
        var normale = Normalizza(Regex.Replace(nome, @"\p{No}", c => $"<{(int)c.Value[0]:x}>", RegexOptions.CultureInvariant));
        return normale.Any(char.IsLetterOrDigit) ? normale : Riga(nome, 200);
    }
}

/// <summary>`Vuoto` è almeno una riga vuota.</summary>
internal enum Spazio : byte { Nessuno, Spazi, Tabulazione, Riga, Vuoto }

/// <param name="Spazi">Per ogni spazio di `Testo`, da che cosa veniva: "84,30 €" sulla stessa riga e in due celle sono cose diverse.</param>
internal sealed record TestoNormale(string Testo, IReadOnlyList<Spazio> Spazi)
{
    public static TestoNormale Di(string testo)
    {
        var normale = new StringBuilder(testo.Length);
        var spazi = new List<Spazio>(testo.Length);
        var attesa = Spazio.Nessuno;
        foreach (var carattere in Riscontri.Pulisci(testo).EnumerateRunes())
        {
            if (Rune.IsWhiteSpace(carattere))
            {
                var questo = carattere.Value switch
                {
                    '\n' or 0x2028 or 0x2029 => Spazio.Riga,
                    '\t' => Spazio.Tabulazione,
                    _ => Spazio.Spazi,
                };
                attesa = (attesa, questo) is (Spazio.Riga, Spazio.Riga) ? Spazio.Vuoto : (Spazio)Math.Max((byte)attesa, (byte)questo);
                continue;
            }

            if (attesa != Spazio.Nessuno && normale.Length > 0)
            {
                normale.Append(' ');
                spazi.Add(attesa);
            }

            attesa = Spazio.Nessuno;
            foreach (var c in Semplifica(carattere))
            {
                normale.Append(c);
                spazi.Add(c == ' ' ? Spazio.Spazi : Spazio.Nessuno);
            }
        }

        return new TestoNormale(normale.ToString(), spazi);
    }

    /// <summary>Un carattere alla volta: normalizzare tutto il testo insieme non è lineare con i segni combinati.</summary>
    private static string Semplifica(Rune carattere)
    {
        if (carattere.IsAscii)
        {
            return carattere.Value == '`' ? "'" : char.ToLowerInvariant((char)carattere.Value).ToString();
        }

        switch (carattere.Value)
        {
            case 0x2018 or 0x2019 or 0x02BC:
                return "'";
            case 0x201C or 0x201D or 0xAB or 0xBB:
                return "\"";
            case (>= 0x2010 and <= 0x2015) or 0x2212:
                return "-";
        }

        // Esponenti e frazioni: "8¹" non è 81 e "1½" non è 1.
        if (Rune.GetUnicodeCategory(carattere) == UnicodeCategory.OtherNumber)
        {
            return "#";
        }

        return string.Concat(carattere.ToString().Normalize(NormalizationForm.FormKD)
            .Where(c => CharUnicodeInfo.GetUnicodeCategory(c) != UnicodeCategory.NonSpacingMark).Select(char.ToLowerInvariant));
    }
}
