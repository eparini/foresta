using System.Globalization;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Unicode;
using Foresta.Application;

namespace Foresta.Infrastructure.Ai;

/// <summary>
/// Prompt e schema del ruolo `Estrazione`. Un prompt pubblicato non si modifica: se ne aggiunge uno
/// nuovo e si cambia <see cref="Versione"/>, che resta scritta in ogni contenuto catalogato.
/// </summary>
internal static class PromptEstrazione
{
    public const string Versione = "estrazione-2";

    /// <summary>Lettere accentate leggibili e meno token. Virgolette e a capo restano sempre protetti.</summary>
    private static readonly JsonSerializerOptions Formato = new(JsonSerializerDefaults.Web) { Encoder = JavaScriptEncoder.Create(UnicodeRanges.All) };

    public static string Istruzioni { get; } = Leggi($"{Versione}.md");

    public static JsonElement Schema { get; } = JsonDocument.Parse(Leggi($"{Versione}.schema.json")).RootElement;

    /// <summary>
    /// SPEC 8.6: il documento viaggia dentro stringhe JSON, separato dalle istruzioni. Qualunque cosa
    /// contenga, non può chiudere la stringa e fingersi altro.
    /// </summary>
    public static string Dati(RichiestaCatalogo richiesta) => JsonSerializer.Serialize(new
    {
        categoria = richiesta.Categoria.ToString().ToLowerInvariant(),
        nomeFile = richiesta.NomeFile,
        dataRiferimento = Roma.Locale(richiesta.DataRiferimento).ToString("yyyy-MM-dd'T'HH:mm", CultureInfo.InvariantCulture),
        fuso = "Europe/Rome",
        membri = richiesta.Membri,
        aree = richiesta.Aree,
        troncato = richiesta.Troncato,
        pagine = richiesta.Pagine.Select(p => new { p.Numero, p.Nome, p.Testo }),
    }, Formato);

    internal static string Leggi(string nome)
    {
        using var risorsa = typeof(PromptEstrazione).Assembly.GetManifestResourceStream(nome) ?? throw new InvalidOperationException($"Manca {nome}");
        using var lettore = new StreamReader(risorsa);
        return lettore.ReadToEnd();
    }
}
