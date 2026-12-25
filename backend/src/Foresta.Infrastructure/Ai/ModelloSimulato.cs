using System.Globalization;
using System.Text.Json;
using System.Text.RegularExpressions;
using Foresta.Application;
using Microsoft.Extensions.AI;

namespace Foresta.Infrastructure.Ai;

/// <summary>
/// Modello finto per provare il percorso senza spendere: riceve lo stesso prompt di uno vero e
/// risponde con lo stesso schema, ma cerca parole chiave. Non dice nulla sulla qualità di un modello vero.
/// </summary>
internal sealed partial class ModelloSimulato : IChatClient
{
    public const string Nome = "simulato";

    private static readonly (string Parola, string Tipo, string? Area)[] Tipi =
    [
        ("bolletta", "bolletta", "area-bollette"),
        ("ricevuta", "ricevuta", null),
        ("scontrino", "ricevuta", null),
        ("fattura", "fattura", null),
        ("ricetta", "ricetta", "area-salute"),
        ("referto", "referto", "area-salute"),
        ("circolare", "circolare", "area-scuola"),
        ("polizza", "assicurazione", "area-auto"),
        ("contratto", "contratto", null),
        ("modello f24", "fiscale", "area-redditi"),
        ("dichiarazione dei redditi", "fiscale", "area-redditi"),
        ("garanzia", "garanzia", "area-casa"),
        ("carta d'identita", "identita", null),
    ];

    public Task<ChatResponse> GetResponseAsync(IEnumerable<ChatMessage> messages, ChatOptions? options = null, CancellationToken cancellationToken = default)
    {
        cancellationToken.ThrowIfCancellationRequested();
        var testi = messages.Select(m => m.Text).ToList();
        var risposta = JsonSerializer.Serialize(Cataloga(JsonDocument.Parse(testi[^1]).RootElement), JsonSerializerOptions.Web);
        return Task.FromResult(new ChatResponse(new ChatMessage(ChatRole.Assistant, risposta))
        {
            ModelId = Nome,
            Usage = new UsageDetails { InputTokenCount = testi.Sum(t => t.Length) / 4, OutputTokenCount = risposta.Length / 4 },
        });
    }

    public IAsyncEnumerable<ChatResponseUpdate> GetStreamingResponseAsync(
        IEnumerable<ChatMessage> messages, ChatOptions? options = null, CancellationToken cancellationToken = default) => throw new NotSupportedException();

    public object? GetService(Type serviceType, object? serviceKey = null) => serviceType.IsInstanceOfType(this) ? this : null;

    public void Dispose()
    {
        // Niente da liberare.
    }

    private static object Cataloga(JsonElement dati)
    {
        var righe = dati.GetProperty("pagine").EnumerateArray().SelectMany(p => p.GetProperty("testo").GetString()!.Split('\n'))
            .Select(r => r.Trim()).Where(r => r.Length > 0).ToList();
        var normali = righe.ConvertAll(Riscontri.Normalizza);
        var tutto = string.Join(' ', normali);
        var riferimento = DateOnly.ParseExact(dati.GetProperty("dataRiferimento").GetString()![..10], "yyyy-MM-dd", CultureInfo.InvariantCulture);
        var dubbi = new List<object>();

        var (_, tipo, areaTipo) = Tipi.FirstOrDefault(t => tutto.Contains(t.Parola, StringComparison.Ordinal));
        tipo ??= dati.GetProperty("categoria").GetString() == "nota" ? "nota" : "altro";

        var persone = dati.GetProperty("membri").EnumerateArray()
            .Where(m => m.GetProperty("soprannomi").EnumerateArray().Append(m.GetProperty("nome")).Any(n => Nomina(tutto, n.GetString()!)))
            .Select(m => m.GetProperty("id").GetString()!).ToArray();
        if (persone.Length > 1)
        {
            dubbi.Add(new { campo = "personeIds", domanda = "Più persone nominate", opzioni = persone.Take(3) });
        }

        var aree = dati.GetProperty("aree").EnumerateArray()
            .Where(a => a.GetProperty("id").GetString() == areaTipo || Nomina(tutto, a.GetProperty("nome").GetString()!))
            .Select(a => a.GetProperty("id").GetString()!).ToArray();

        var fornitore = righe.Select(r => Fornitore().Match(r)).FirstOrDefault(m => m.Success)?.Groups[1].Value;
        var rigaData = normali.FirstOrDefault(r => r.StartsWith("data", StringComparison.Ordinal) || r.Contains(" del ", StringComparison.Ordinal));
        var data = rigaData is null ? null : Prima(Intere(rigaData));

        object? pagamento = null;
        var importi = Righe(r => Totale().IsMatch(r) && Importi(r).Count > 0);
        if (importi.Count > 0)
        {
            var possibili = importi.SelectMany(i => Importi(normali[i])).Distinct().ToList();
            if (possibili.Count > 1)
            {
                dubbi.Add(new { campo = "importoCentesimi", domanda = "Più totali", opzioni = possibili.Take(3).Select(p => p.ToString(CultureInfo.InvariantCulture)) });
            }

            var scadenze = Righe(r => Scadenza().IsMatch(r) && Date(r).Count > 0);
            var periodo = normali.Where(r => r.StartsWith("periodo", StringComparison.Ordinal)).Select(r => Intere(r).Order().ToList()).FirstOrDefault(d => d.Count == 2);
            pagamento = new
            {
                fornitore = fornitore ?? righe[0],
                causale = righe[0],
                importoCentesimi = possibili[0],
                scadenza = scadenze.Count == 0 ? null : Prima(Date(normali[scadenze[0]])),
                periodoDa = periodo is null ? null : Scritta(periodo[0]),
                periodoA = periodo is null ? null : Scritta(periodo[1]),
                areaId = aree.FirstOrDefault() ?? "area-altro",
                giaPagato = tipo == "ricevuta",
                citazione = string.Join(" … ", importi.Take(1).Concat(scadenze.Take(1)).Distinct().Select(i => righe[i])),
            };
        }

        var eventi = Righe(r => Impegno().IsMatch(r) && Date(r).Count > 0).ConvertAll(i =>
        {
            var ora = Ora().Match(normali[i]);
            var minuti = ora.Groups[2].Success ? ora.Groups[2].Value : "00";
            return new
            {
                titolo = Riscontri.Riga(righe[i], 80),
                inizio = $"{Scritta(Date(normali[i])[0])}{(ora.Success ? $"T{ora.Groups[1].Value.PadLeft(2, '0')}:{minuti}" : "")}",
                interaGiornata = !ora.Success,
                citazione = righe[i],
            };
        });

        return new
        {
            titolo = Riscontri.Riga(righe[0], 80),
            tipoDocumento = tipo,
            riassunto = Riscontri.Riga(string.Join(' ', righe.Take(3)), 200),
            personeIds = persone,
            areeIds = aree,
            dataDocumento = data,
            pagamento,
            eventi,
            dubbi,
        };

        List<int> Righe(Func<string, bool> filtro) => [.. Enumerable.Range(0, normali.Count).Where(i => filtro(normali[i]))];

        List<long> Importi(string riga) => [.. new TestoCercabile(riga, riferimento).Importi.GroupBy(i => i.Inizio, (_, letture) => letture.First().Centesimi)];

        List<DateOnly> Date(string riga) => [.. new TestoCercabile(riga, riferimento).Date.GroupBy(d => d.Inizio, (_, letture) => letture.First().Valore)];

        List<DateOnly> Intere(string riga) => [.. new TestoCercabile(riga, riferimento).Date.Where(d => d.Intera).Select(d => d.Valore)];

        static string? Prima(List<DateOnly> date) => date.Count == 0 ? null : Scritta(date.Min());

        static string Scritta(DateOnly data) => data.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);

        static bool Nomina(string testo, string nome) =>
            Regex.IsMatch(testo, $@"\b{Regex.Escape(Riscontri.Normalizza(nome))}\b", RegexOptions.CultureInvariant, TimeSpan.FromSeconds(2));
    }

    [GeneratedRegex(@"^(?:fornitore|esercente)\s*:\s*(.+)$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant, 2000)]
    private static partial Regex Fornitore();

    [GeneratedRegex(@"\b(totale|importo|da pagare|pagare|pagato)\b", RegexOptions.CultureInvariant, 2000)]
    private static partial Regex Totale();

    [GeneratedRegex(@"\b(appuntamento|assemblea|colloquio|controllo|dentista|festa|gita|recita|riunione|saggio|visita)\b", RegexOptions.CultureInvariant, 2000)]
    private static partial Regex Impegno();

    [GeneratedRegex(@"\b(?:ore|alle) (\d{1,2})(?:[:.](\d{2}))?\b", RegexOptions.CultureInvariant, 2000)]
    private static partial Regex Ora();

    [GeneratedRegex(@"\b(scad\w*|entro)\b", RegexOptions.CultureInvariant, 2000)]
    private static partial Regex Scadenza();
}
