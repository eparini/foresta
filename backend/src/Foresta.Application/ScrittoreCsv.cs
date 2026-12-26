using System.Buffers;
using System.Globalization;
using System.Text;

namespace Foresta.Application;

/// <summary>
/// Un indice dell'esportazione (F-ESP-01). [A] Come lo apre Excel in italiano: UTF-8 con BOM, punto e virgola, virgola
/// nei decimali.
/// </summary>
public sealed class ScrittoreCsv : IAsyncDisposable
{
    /// <summary>Spazi, caratteri di controllo e di formato: davanti a una formula non si vedono.</summary>
    private static readonly SearchValues<char> Invisibili = SearchValues.Create(
        [.. Enumerable.Range(0, char.MaxValue + 1).Select(c => (char)c).Where(c => char.IsWhiteSpace(c) || char.IsControl(c) || char.GetUnicodeCategory(c) == UnicodeCategory.Format)]);

    private readonly StreamWriter testo;

    /// <param name="flusso">Resta aperto.</param>
    public ScrittoreCsv(Stream flusso) => testo = new StreamWriter(flusso, new UTF8Encoding(encoderShouldEmitUTF8Identifier: true), leaveOpen: true) { NewLine = "\r\n" };

    /// <summary>Testo, giorni, istanti (in ora di Roma), ore, sì e no. Nullo è una cella vuota.</summary>
    public async Task Riga(params object?[] celle) => await testo.WriteLineAsync(string.Join(';', celle.Select(Cella)));

    /// <summary>Da scrivere com'è, senza passare per il modello né per la virgola mobile.</summary>
    public static decimal? Euro(long? centesimi) => centesimi / 100m;

    public ValueTask DisposeAsync() => testo.DisposeAsync();

    private static string Cella(object? valore) => valore switch
    {
        null => "",
        string s => $"\"{Innocuo(s).Replace("\"", "\"\"", StringComparison.Ordinal)}\"",
        decimal d => d.ToString("0.00", CultureInfo.InvariantCulture).Replace('.', ','),
        bool b => b ? "sì" : "no",
        int i => i.ToString(CultureInfo.InvariantCulture),
        DateOnly g => g.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture),
        TimeOnly o => o.ToString("HH:mm", CultureInfo.InvariantCulture),
        DateTimeOffset i => Roma.Locale(i).ToString("yyyy-MM-dd HH:mm", CultureInfo.InvariantCulture),
        _ => throw new ArgumentOutOfRangeException(nameof(valore), valore.GetType().Name, null),
    };

    /// <summary>
    /// Una cella che comincia così un foglio di calcolo la esegue, anche tra virgolette. L'apostrofo la fa leggere come
    /// testo. Gli spazi iniziali non bastano a proteggerla, e i segni a tutta larghezza valgono come gli altri.
    /// </summary>
    private static string Innocuo(string testo)
    {
        // Un NUL può nascondere il resto a chi legge.
        testo = testo.Replace("\0", "", StringComparison.Ordinal);
        var visibile = testo.AsSpan().IndexOfAnyExcept(Invisibili);
        return testo.Length > 0 && (char.IsControl(testo[0]) || (visibile >= 0 && testo[visibile] is '=' or '+' or '-' or '@' or '＝' or '＋' or '－' or '＠'))
            ? $"'{testo}"
            : testo;
    }
}
