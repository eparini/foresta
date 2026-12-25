using System.Text.RegularExpressions;
using Foresta.Domain;

namespace Foresta.Application;

/// <summary>Un pezzo di contenuto che uno strumento ha restituito al modello.</summary>
/// <param name="Secondi">Solo per un audio: quando comincia ogni riga del testo.</param>
public sealed record PezzoLetto(Contenuto Contenuto, int? Pagina, string Testo, IReadOnlyList<int>? Secondi = null)
{
    internal DatiLetti Dati => new(
        Contenuto.Titolo, Testo, [.. new[] { Contenuto.DatiEstratti.ImportoCentesimi }.OfType<long>()],
        [.. new[] { Contenuto.DataDocumento, Contenuto.DatiEstratti.Scadenza }.OfType<DateOnly>()]);
}

/// <summary>Ciò che uno strumento ha restituito, da un contenuto o dal database: solo qui si può ritrovare un'evidenza.</summary>
/// <param name="Importi">In centesimi di euro, anche se non sono scritti nel testo.</param>
/// <param name="Date">Anche se non sono scritte nel testo.</param>
/// <param name="ImportiNelTesto">Falso se valgono solo quelli di `Importi`.</param>
public sealed record DatiLetti(string Titolo, string Testo, IReadOnlyList<long> Importi, IReadOnlyList<DateOnly> Date, bool ImportiNelTesto = true);

/// <summary>
/// Il dato da mostrare in grande (F-CHA-02). Lo propone il modello, ma vale solo se è in ciò che cita o in una somma del
/// database: una somma o un confronto fatti dal modello non ci sono, e quindi non passano.
/// </summary>
public static partial class Evidenza
{
    private const int CaratteriMassimi = 40;

    /// <param name="letti">Solo i pezzi dei contenuti citati, letti per questa risposta.</param>
    /// <returns>L'evidenza da mostrare, o nullo.</returns>
    public static string? Verifica(string? proposta, IReadOnlyList<PezzoLetto> letti, DateOnly oggi) => VerificaDati(proposta, [.. letti.Select(l => l.Dati)], oggi);

    /// <inheritdoc cref="Verifica"/>
    public static string? VerificaDati(string? proposta, IReadOnlyList<DatiLetti> letti, DateOnly oggi)
    {
        if (proposta is null)
        {
            return null;
        }

        var evidenza = string.Join(' ', Riscontri.Pulisci(proposta).Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries));
        if (evidenza.Length is 0 or > CaratteriMassimi || Riscontri.CaratteriUtili(evidenza) == 0 || Indirizzo().IsMatch(evidenza))
        {
            return null;
        }

        var normale = Riscontri.Normalizza(evidenza);
        var scritta = Valuta().IsMatch(normale) ? Importo(evidenza, normale, letti, oggi)
            : !SoloNumero().IsMatch(normale) && !APagamento().IsMatch(evidenza) && (AllaLettera(normale, letti) || Data(evidenza, letti, oggi));
        return scritta ? evidenza : null;
    }

    /// <summary>Solo l'importo, senza altre parole: "speso nel 2026: 84,30 €" direbbe più di ciò che è scritto.</summary>
    private static bool Importo(string evidenza, string normale, IReadOnlyList<DatiLetti> letti, DateOnly oggi) =>
        Valuta().Replace(normale, "").All(c => !char.IsLetter(c))
        && new TestoCercabile(evidenza, oggi).Importi is [{ Certo: true, Centesimi: var centesimi }]
        && letti.Any(l => l.Importi.Contains(centesimi)
            || l.ImportiNelTesto && new TestoCercabile(l.Testo, oggi).Importi.Any(i => i.Certo && i.Centesimi == centesimi));

    /// <summary>Una data si può scrivere in un altro modo, purché sia tutta l'evidenza.</summary>
    private static bool Data(string evidenza, IReadOnlyList<DatiLetti> letti, DateOnly oggi) =>
        new TestoCercabile(evidenza, oggi).Date is [{ Certa: true, Intera: true } data]
        && data.Inizio == 0 && data.Fine >= Riscontri.Normalizza(evidenza).Length
        && letti.Any(l => l.Date.Contains(data.Valore)
            || new TestoCercabile(l.Testo, oggi).Date.Any(d => d.Certa && d.Intera && d.Valore == data.Valore));

    /// <summary>Su una riga sola e a parole intere: "18 kWh" non è scritto dove si legge "218 kWh".</summary>
    private static bool AllaLettera(string normale, IReadOnlyList<DatiLetti> letti) =>
        letti.SelectMany(l => l.Testo.Split('\n').Append(l.Titolo)).Select(Riscontri.Normalizza).Any(riga =>
        {
            for (var inizio = riga.IndexOf(normale, StringComparison.Ordinal); inizio >= 0; inizio = riga.IndexOf(normale, inizio + 1, StringComparison.Ordinal))
            {
                if (Confine(riga, inizio - 1, inizio - 2) && Confine(riga, inizio + normale.Length, inizio + normale.Length + 1))
                {
                    return true;
                }
            }

            return false;
        });

    /// <summary>Una cifra dopo un segno, come in "1.284" o "84,30", fa ancora parte del numero.</summary>
    private static bool Confine(string riga, int vicino, int oltre) =>
        vicino < 0 || vicino >= riga.Length
        || (!char.IsLetterOrDigit(riga[vicino])
            && !(riga[vicino] is '.' or ',' or '/' or '-' or ':' && oltre >= 0 && oltre < riga.Length && char.IsDigit(riga[oltre])));

    [GeneratedRegex(@"€|\beuro\b|\beur\b")]
    private static partial Regex Valuta();

    /// <summary>In grande sembrerebbe un invito a visitarlo, e può averlo scritto un documento ostile (SPEC 8.6).</summary>
    /// <remarks>
    /// Anche senza "www": lettere dopo un punto. Restano i mesi ("12.gen.2026") e le abbreviazioni attaccate alla parola
    /// dopo ("S.Agostino", "P.zza", "Dott.Finti"), se non sembrano un dominio. Riduce il rischio, non lo toglie: non
    /// riconosce ogni modo di scrivere un indirizzo.
    /// </remarks>
    [GeneratedRegex(
        """
        ://|\bwww\.|@|\bxn--
        |(?<![\p{L}\d])
        (?!\d{1,2}\.(?:gen|feb|mar|apr|mag|giu|lug|ago|set|ott|nov|dic)[a-z]*\b)
        (?!(?<![\p{L}\d-][\p{L}\d][.。．-])
            (?:\p{L}|arch|avv|dott|dr|egr|fraz|geom|gent|ing|loc|on|prof|rag|sig|spett|ss|str)
            \.(?!(?:app|biz|co|com|eu|gd|info|io|it|ly|me|net|org|to)\b)(?>\p{L}+)(?!/|\.\p{L}{2}))
        [\p{L}\d][\p{L}\d-]*[.。．]\p{L}{2,}(?![\p{L}\d])
        """,
        RegexOptions.IgnoreCase | RegexOptions.CultureInvariant | RegexOptions.IgnorePatternWhitespace)]
    private static partial Regex Indirizzo();

    /// <summary>
    /// 144, 166, 199, 892, 894, 895, 899. Un numero di telefono normale resta, e resta un codice che comincia allo
    /// stesso modo se una parola dice che lo è. Gli importi non passano di qui. Anche questo riduce il rischio, non lo
    /// toglie: un numero scritto in un altro modo passa.
    /// </summary>
    [GeneratedRegex(
        """
        (?<!\d[\s./()-]{0,2})(?<!\p{L})
        (?<!\b(?:biglietto|bollettino|codice|cod|cliente|contatore|contratto|fattura|iban|matricola|ordine|pdr|pod|polizza|pratica|prenotazione|protocollo|prot|rata|ricevuta|rif|targa|tessera|utenza|verbale)\b[\s.:°-]{0,3}(?:n[\s.:°-]{1,3})?)
        (?:(?:\+|00)39[\s./()-]{0,3})?
        (?:89[24](?:[\s./()-]{0,3}\d){3}|(?:144|166|199|89[459])(?:[\s./()-]{0,3}\d){6,7})
        (?![\s./-]?\d)(?!\p{L}|\s(?:kwh|smc|mc|km|kg)\b)
        """,
        RegexOptions.IgnoreCase | RegexOptions.CultureInvariant | RegexOptions.IgnorePatternWhitespace)]
    private static partial Regex APagamento();

    /// <summary>Senza unità non dice che cos'è, e potrebbe essere un calcolo.</summary>
    [GeneratedRegex(@"^[\d.,\s%+-]+\z")]
    private static partial Regex SoloNumero();
}
