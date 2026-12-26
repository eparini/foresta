using System.Globalization;
using System.Text;

namespace Foresta.Application;

/// <summary>
/// Nomi di file e cartelle da titoli e nomi scritti da chiunque (F-ESP-01): si devono poter estrarre su Windows, macOS e
/// Linux e non possono indicare un altro posto.
/// </summary>
public static class NomiEsportazione
{
    /// <summary>[A] Cartella e file insieme restano sotto i 260 caratteri di Windows, lasciando posto a quella dove si estrae.</summary>
    private const int MassimoCartella = 50;
    private const int MassimoFile = 80;

    /// <summary>Riservati in Windows con qualsiasi estensione, anche con le cifre in apice.</summary>
    private static readonly HashSet<string> Riservati = new(
        [
            "CON", "PRN", "AUX", "NUL", "CONIN$", "CONOUT$", "CLOCK$",
            .. new[] { "COM", "LPT" }.SelectMany(p => "0123456789¹²³".Select(c => $"{p}{c}")),
        ], StringComparer.OrdinalIgnoreCase);

    public static string Cartella(string nome) => Pulisci(nome, MassimoCartella, "Senza nome");

    /// <param name="estensione">Senza il punto. La decide il server.</param>
    public static string File(DateOnly giorno, string titolo, string estensione) =>
        $"{giorno.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture)} {Pulisci(titolo, MassimoFile, "Senza titolo")}.{new string([.. estensione.Where(char.IsAsciiLetterOrDigit)])}";

    /// <summary>
    /// Il nome, oppure con un numero se in quella cartella c'è già. Maiuscole e accenti scritti in un altro modo non
    /// bastano a distinguere due file su Windows e macOS.
    /// </summary>
    /// <param name="usati">Con <see cref="Confronto"/>.</param>
    public static string Unico(string nome, ISet<string> usati, bool cartella)
    {
        var punto = cartella ? -1 : nome.LastIndexOf('.');
        var (corpo, coda) = punto < 0 ? (nome, "") : (nome[..punto], nome[punto..]);
        var unico = nome;
        for (var numero = 2; !usati.Add(unico); numero++)
        {
            unico = $"{corpo} ({numero.ToString(CultureInfo.InvariantCulture)}){coda}";
        }

        return unico;
    }

    public static readonly StringComparer Confronto = StringComparer.OrdinalIgnoreCase;

    private static string Pulisci(string testo, int massimo, string altrimenti)
    {
        var pulito = new StringBuilder();
        foreach (var carattere in Riscontri.Composto(testo).EnumerateRunes())
        {
            // I caratteri di formato cambiano l'ordine con cui si legge il nome, per esempio dell'estensione.
            var categoria = Rune.GetUnicodeCategory(carattere);
            var vietato = carattere == Rune.ReplacementChar || "<>:\"/\\|?*".Contains(carattere.ToString(), StringComparison.Ordinal)
                || categoria is UnicodeCategory.Control or UnicodeCategory.Format or UnicodeCategory.PrivateUse or UnicodeCategory.OtherNotAssigned;
            if (!vietato && !Rune.IsWhiteSpace(carattere))
            {
                pulito.Append(carattere.ToString());
            }
            else if (pulito.Length > 0 && pulito[^1] != ' ')
            {
                pulito.Append(' ');
            }
        }

        var nome = pulito.ToString().Trim(' ', '.');
        if (nome.Length > massimo)
        {
            nome = nome[..StringInfo.ParseCombiningCharacters(nome).Last(i => i <= massimo)].Trim(' ', '.');
        }

        return nome.Length == 0 ? altrimenti : Riservati.Contains(nome.Split('.')[0].TrimEnd()) ? $"_{nome}" : nome;
    }
}
