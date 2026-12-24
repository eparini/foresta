using System.Globalization;
using System.Runtime.CompilerServices;
using System.Text.Json;
using System.Text.RegularExpressions;
using Foresta.Application;
using Microsoft.Extensions.AI;

namespace Foresta.Infrastructure.Ai;

/// <summary>
/// Modello finto per provare la chat senza spendere: riceve gli stessi messaggi di uno vero, cerca davvero con gli
/// strumenti, risponde con la riga più vicina alla domanda e cita ciò che ha usato. Non dice nulla sulla qualità di un
/// modello vero.
/// </summary>
/// <param name="pausa">Tra un pezzo e l'altro, per vedere nell'app una risposta che arriva.</param>
internal sealed partial class ChatSimulata(TimeSpan pausa) : IChatClient
{
    public const string Nome = "chat-simulata";

    private const int CaratteriPerPezzo = 12;

    private static readonly string[] Tipi = ["bolletta", "fattura", "ricevuta", "ricetta", "referto", "circolare", "contratto", "garanzia"];

    private sealed record Brano(int? Pagina, string? Testo);

    private sealed record Scheda(string Id, string Titolo, string? Data, string AggiuntoIl, string? Importo, string? Scadenza);

    private sealed record Trovato(Scheda Contenuto, IReadOnlyList<Brano> Brani);

    private sealed record Ricerca(IReadOnlyList<Trovato>? Trovati);

    private sealed record Lettura(Scheda? Contenuto, IReadOnlyList<Brano>? Pagine);

    public async IAsyncEnumerable<ChatResponseUpdate> GetStreamingResponseAsync(
        IEnumerable<ChatMessage> messages, ChatOptions? options = null, [EnumeratorCancellation] CancellationToken cancellationToken = default)
    {
        var messaggi = messages.ToList();
        var ultima = messaggi.FindLastIndex(m => m.Role == ChatRole.User);
        var domanda = Riscontri.Normalizza(messaggi[ultima].Text);
        var esiti = messaggi.Skip(ultima + 1).SelectMany(m => m.Contents).OfType<FunctionResultContent>().Select(r => r.Result?.ToString() ?? "{}").ToList();
        var contesto = JsonSerializer.Deserialize<ContestoChat>(messaggi[1].Text, JsonSerializerOptions.Web)!;

        var chiamata = options?.ToolMode is NoneChatToolMode ? null : Prossima(domanda, contesto, esiti);
        var ingresso = messaggi.SelectMany(m => m.Contents).Sum(Lunghezza) / 4;
        if (chiamata is not null)
        {
            yield return new ChatResponseUpdate(ChatRole.Assistant, [chiamata]) { FinishReason = ChatFinishReason.ToolCalls };
            yield return Consumo(ingresso, 40);
            yield break;
        }

        var risposta = Rispondi(domanda, esiti).InJson();
        for (var i = 0; i < risposta.Length; i += CaratteriPerPezzo)
        {
            cancellationToken.ThrowIfCancellationRequested();
            if (pausa > TimeSpan.Zero)
            {
                await Task.Delay(pausa, cancellationToken);
            }

            yield return new ChatResponseUpdate(ChatRole.Assistant, risposta.Substring(i, Math.Min(CaratteriPerPezzo, risposta.Length - i)));
        }

        yield return new ChatResponseUpdate { FinishReason = ChatFinishReason.Stop };
        yield return Consumo(ingresso, (risposta.Length / 4) + 1);
    }

    public async Task<ChatResponse> GetResponseAsync(IEnumerable<ChatMessage> messages, ChatOptions? options = null, CancellationToken cancellationToken = default) =>
        await GetStreamingResponseAsync(messages, options, cancellationToken).ToChatResponseAsync(cancellationToken);

    public object? GetService(Type serviceType, object? serviceKey = null) => serviceType.IsInstanceOfType(this) ? this : null;

    public void Dispose()
    {
        // Niente da liberare.
    }

    /// <summary>Prima con i filtri che si capiscono dalla domanda, poi senza, poi il documento intero se lo si chiede.</summary>
    private static FunctionCallContent? Prossima(string domanda, ContestoChat contesto, List<string> esiti)
    {
        if (esiti.Count == 0)
        {
            var persona = contesto.Membri.FirstOrDefault(m => m.Soprannomi.Append(m.Nome).Any(n => Contiene(domanda, Riscontri.Normalizza(n))))?.Id;
            var tipo = Tipi.FirstOrDefault(t => Contiene(domanda, t));
            var anno = Anno().Match(domanda) is { Success: true } scritto ? scritto.Value
                : domanda.Contains("l'anno scorso", StringComparison.Ordinal) ? (int.Parse(contesto.Oggi[..4], CultureInfo.InvariantCulture) - 1).ToString(CultureInfo.InvariantCulture)
                : null;
            return Cerca(persona, tipo, anno);
        }

        var trovati = Trovati(esiti[^1]);
        if (esiti.Count == 1 && trovati is { Count: 0 })
        {
            return Cerca(null, null, null);
        }

        return trovati is { Count: > 0 } && LeggiTutto().IsMatch(domanda)
            ? new FunctionCallContent("leggi-1", StrumentiChat.Leggi, new Dictionary<string, object?>
            {
                ["id"] = Scelto(domanda, trovati).Contenuto.Id,
                ["daPagina"] = null,
                ["daParte"] = null,
                ["aPagina"] = null,
            })
            : null;

        FunctionCallContent Cerca(string? persona, string? tipo, string? anno) => new($"cerca-{esiti.Count + 1}", StrumentiChat.Cerca, new Dictionary<string, object?>
        {
            ["testo"] = Riscontri.Riga(domanda, 300),
            ["personaId"] = persona,
            ["areaId"] = null,
            ["tipo"] = tipo,
            ["dal"] = anno is null ? null : $"{anno}-01-01",
            ["al"] = anno is null ? null : $"{anno}-12-31",
        });
    }

    private static RispostaScritta Rispondi(string domanda, List<string> esiti)
    {
        var trovati = esiti.Select(Trovati).LastOrDefault(t => t is { Count: > 0 });
        if (trovati is null)
        {
            return new RispostaScritta("Non ho trovato nulla su questo nell'archivio.", null, []);
        }

        if (Totale().IsMatch(domanda))
        {
            var conImporto = trovati.Where(t => t.Contenuto.Importo is not null).ToList();
            return conImporto.Count == 0
                ? new RispostaScritta("Non ho trovato importi su questo nell'archivio.", null, [])
                : new RispostaScritta(
                    $"Ho trovato questi importi, ma non posso ancora sommarli o confrontarli, e possono mancarne:\n{string.Join('\n', conImporto.Select(t => $"{t.Contenuto.Titolo}: {t.Contenuto.Importo}"))}",
                    null, [.. conImporto.Select(t => new FonteScritta(t.Contenuto.Id, t.Brani[0].Pagina))]);
        }

        var scelto = Scelto(domanda, trovati);
        var letto = Leggi<Lettura>(esiti[^1]) is { Contenuto: not null, Pagine.Count: > 0 } lettura ? lettura.Pagine : scelto.Brani;
        var parole = TerminiRicerca.Di(domanda).Select(TerminiRicerca.Radice).ToHashSet();
        var (pagina, riga) = letto.SelectMany(b => (b.Testo ?? "").Split('\n').Select(r => (b.Pagina, Riga: Riscontri.Riga(r, 300))))
            .Where(r => r.Riga.Length > 0)
            .DefaultIfEmpty((letto[0].Pagina, scelto.Contenuto.Titolo))
            .MaxBy(r => TerminiRicerca.Di(r.Item2).Select(TerminiRicerca.Radice).Distinct().Count(parole.Contains));
        var evidenza = domanda.Contains("quanto", StringComparison.Ordinal) ? scelto.Contenuto.Importo
            : domanda.Contains("quando", StringComparison.Ordinal) ? Data().Match(Riscontri.Normalizza(riga)) is { Success: true } data ? data.Value : scelto.Contenuto.Scadenza
            : null;
        return new RispostaScritta($"In «{scelto.Contenuto.Titolo}» leggo: {riga}", evidenza, [new FonteScritta(scelto.Contenuto.Id, pagina)]);
    }

    /// <summary>Il più pertinente, o il più recente dei primi tre se la domanda dice "ultimo".</summary>
    private static Trovato Scelto(string domanda, IReadOnlyList<Trovato> trovati) => Ultimo().IsMatch(domanda)
        ? trovati.Take(3).MaxBy(t => t.Contenuto.Data ?? t.Contenuto.AggiuntoIl, StringComparer.Ordinal)!
        : trovati[0];

    private static IReadOnlyList<Trovato>? Trovati(string esito) => Leggi<Ricerca>(esito)?.Trovati;

    private static T? Leggi<T>(string esito) => JsonSerializer.Deserialize<T>(esito, JsonSerializerOptions.Web);

    private static bool Contiene(string testo, string parola) =>
        parola.Length > 0 && Regex.IsMatch(testo, $@"\b{Regex.Escape(parola)}\b", RegexOptions.CultureInvariant, TimeSpan.FromSeconds(2));

    private static int Lunghezza(AIContent contenuto) => contenuto switch
    {
        TextContent testo => testo.Text.Length,
        FunctionResultContent esito => esito.Result?.ToString()?.Length ?? 0,
        _ => 50,
    };

    private static ChatResponseUpdate Consumo(long ingresso, long uscita) =>
        new() { Contents = [new UsageContent(new UsageDetails { InputTokenCount = ingresso + 1, OutputTokenCount = uscita })] };

    [GeneratedRegex(@"\b20\d\d\b", RegexOptions.CultureInvariant)]
    private static partial Regex Anno();

    [GeneratedRegex(@"\bultim[aoei]\b", RegexOptions.CultureInvariant)]
    private static partial Regex Ultimo();

    [GeneratedRegex(@"\b(totale|in tutto|somma|sommami|aumentat[aoei]|quanto ho speso|quanto abbiamo speso|quali spese)\b", RegexOptions.CultureInvariant)]
    private static partial Regex Totale();

    [GeneratedRegex(@"\b(leggi|leggimi|cosa dice|che cosa dice|secondo)\b", RegexOptions.CultureInvariant)]
    private static partial Regex LeggiTutto();

    [GeneratedRegex(@"\b\d{1,2}[ /.-](\d{1,2}|[a-z]{3,9})[ /.-]\d{4}\b", RegexOptions.CultureInvariant)]
    private static partial Regex Data();
}
