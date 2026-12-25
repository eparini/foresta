using System.Globalization;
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
/// certo (SPEC 8.3).
/// </summary>
public sealed class DettoAVoce(string testo)
{
    private static readonly string[] Unita =
    [
        "", "uno", "due", "tre", "quattro", "cinque", "sei", "sette", "otto", "nove", "dieci", "undici", "dodici", "tredici", "quattordici", "quindici", "sedici",
        "diciassette", "diciotto", "diciannove",
    ];

    private static readonly string[] Decine = ["", "", "venti", "trenta", "quaranta", "cinquanta", "sessanta", "settanta", "ottanta", "novanta"];

    /// <summary>Senza spazi: chi trascrive può scrivere "mille duecento".</summary>
    private readonly string lettere = Solo(testo);

    public bool Importo(long centesimi) =>
        centesimi is >= 100 and < 100_000_000
        && lettere.Contains($"{(centesimi / 100 == 1 ? "un" : Numero((int)(centesimi / 100)))}euro", StringComparison.Ordinal)
        && (centesimi % 100 == 0 || lettere.Contains(Numero((int)(centesimi % 100)), StringComparison.Ordinal));

    /// <summary>Giorno e mese: l'anno di solito non si dice.</summary>
    public bool Giorno(DateOnly data) =>
        (data.Day == 1 ? ["primo"] : new[] { Numero(data.Day), data.Day.ToString(CultureInfo.InvariantCulture) })
        .Any(giorno => lettere.Contains($"{giorno}{TestoCercabile.Mesi[data.Month - 1]}", StringComparison.Ordinal));

    /// <summary>Fino a 999.999, come si scrive in italiano e senza accenti.</summary>
    public static string Numero(int n) => n switch
    {
        < 20 => Unita[n],
        < 100 => (n % 10 is 1 or 8 ? Decine[n / 10][..^1] : Decine[n / 10]) + Unita[n % 10],
        < 1000 => (n < 200 ? "" : Unita[n / 100]) + (n % 100 is 8 or (>= 80 and < 90) ? "cent" : "cento") + Numero(n % 100),
        < 2000 => "mille" + Numero(n % 1000),
        _ => Numero(n / 1000) + "mila" + Numero(n % 1000),
    };

    /// <summary>"Centoottanta" e "centottanta" sono lo stesso numero.</summary>
    private static string Solo(string testo) =>
        string.Concat(Riscontri.Normalizza(testo).Where(char.IsLetterOrDigit)).Replace("centoott", "centott", StringComparison.Ordinal);
}
