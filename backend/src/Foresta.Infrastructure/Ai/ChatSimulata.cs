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

    private sealed record Brano(int? Pagina, int? Secondo, string? Testo);

    private sealed record Scheda(string Id, string Titolo, string? Data, string AggiuntoIl, string? Importo, string? Scadenza);

    private sealed record Trovato(Scheda Contenuto, IReadOnlyList<Brano> Brani);

    private sealed record Ricerca(IReadOnlyList<Trovato>? Trovati);

    private sealed record Voce(string Id, string Tipo, string? Titolo, IReadOnlyList<string>? Giorni, string? Fornitore, string? Causale, string? Importo, string? Scadenza, bool PropostaDaConfermare)
    {
        public string Riga => $"{Titolo ?? Causale ?? Fornitore}: {string.Join(", ", new[] { Giorni?[0] ?? Scadenza, Importo }.OfType<string>())}{(PropostaDaConfermare ? " (da confermare)" : "")}";
    }

    private sealed record Precedente(string Totale, int Numero);

    /// <summary>L'esito di uno dei tre strumenti su eventi e pagamenti.</summary>
    private sealed record Agenda(IReadOnlyList<Voce>? Voci, IReadOnlyList<Voce>? Pagamenti, string? Totale, int Numero, Precedente? PeriodoPrecedente, string? Differenza, string? Andamento)
    {
        public bool Vuota => Totale is null ? (Voci ?? Pagamenti) is not { Count: > 0 } : Numero == 0;
    }

    private sealed record Liste([property: System.Text.Json.Serialization.JsonPropertyName("liste")] IReadOnlyList<ListaNota>? Elenco);

    private sealed record ListaNota(string Id, string Nome);

    private sealed record Esito(string? Azione);

    private sealed record Lettura(Scheda? Contenuto, IReadOnlyList<Brano>? Pagine);

    public async IAsyncEnumerable<ChatResponseUpdate> GetStreamingResponseAsync(
        IEnumerable<ChatMessage> messages, ChatOptions? options = null, [EnumeratorCancellation] CancellationToken cancellationToken = default)
    {
        var messaggi = messages.ToList();
        var ultima = messaggi.FindLastIndex(m => m.Role == ChatRole.User);
        var domanda = Riscontri.Normalizza(messaggi[ultima].Text);
        var esiti = messaggi.Skip(ultima + 1).SelectMany(m => m.Contents).OfType<FunctionResultContent>().Select(r => r.Result?.ToString() ?? "{}").ToList();
        var contesto = JsonSerializer.Deserialize<ContestoChat>(messaggi[1].Text, JsonSerializerOptions.Web)!;

        if (Aggiungi().Match(domanda) is { Success: true } richiesta)
        {
            await foreach (var pezzo in PerLista(richiesta, esiti, options?.ToolMode is NoneChatToolMode, cancellationToken))
            {
                yield return pezzo;
            }

            yield break;
        }

        // Prima il calendario e i pagamenti, se la domanda ne parla; se lì non c'è nulla, i documenti.
        var agenda = messaggi.Skip(ultima + 1).SelectMany(m => m.Contents).OfType<FunctionCallContent>().TakeWhile(c => c.Name is not (StrumentiChat.Cerca or StrumentiChat.Leggi)).Count();
        var deiDocumenti = esiti.Skip(agenda).ToList();
        var chiamata = options?.ToolMode is NoneChatToolMode ? null
            : (deiDocumenti.Count == 0 ? ProssimaAgenda(domanda, contesto, [.. esiti.Select(e => Leggi<Agenda>(e)!)]) : null)
                ?? (agenda > 0 && !Leggi<Agenda>(esiti[agenda - 1])!.Vuota ? null : Prossima(domanda, contesto, deiDocumenti));
        var ingresso = messaggi.SelectMany(m => m.Contents).Sum(Lunghezza) / 4;
        if (chiamata is not null)
        {
            yield return new ChatResponseUpdate(ChatRole.Assistant, [chiamata]) { FinishReason = ChatFinishReason.ToolCalls };
            yield return Consumo(ingresso, 40);
            yield break;
        }

        var risposta = (agenda > 0 && Leggi<Agenda>(esiti[agenda - 1]) is { Vuota: false } trovata ? Rispondi(trovata) : Rispondi(domanda, deiDocumenti)).InJson();
        await foreach (var pezzo in Scrivi(risposta, ingresso, cancellationToken))
        {
            yield return pezzo;
        }
    }

    private async IAsyncEnumerable<ChatResponseUpdate> Scrivi(string risposta, long ingresso, [EnumeratorCancellation] CancellationToken annulla)
    {
        for (var i = 0; i < risposta.Length; i += CaratteriPerPezzo)
        {
            annulla.ThrowIfCancellationRequested();
            if (pausa > TimeSpan.Zero)
            {
                await Task.Delay(pausa, annulla);
            }

            yield return new ChatResponseUpdate(ChatRole.Assistant, risposta.Substring(i, Math.Min(CaratteriPerPezzo, risposta.Length - i)));
        }

        yield return new ChatResponseUpdate { FinishReason = ChatFinishReason.Stop };
        yield return Consumo(ingresso, (risposta.Length / 4) + 1);
    }

    /// <summary>"Aggiungi latte e pane alla spesa" (F-CHA-04): cerca la lista per nome, poi aggiunge.</summary>
    private async IAsyncEnumerable<ChatResponseUpdate> PerLista(Match richiesta, List<string> esiti, bool conclusiva, [EnumeratorCancellation] CancellationToken annulla)
    {
        var liste = esiti.Count == 0 ? null : Leggi<Liste>(esiti[0])?.Elenco;
        var scelta = liste?.FirstOrDefault(l => Riscontri.Normalizza(l.Nome) == richiesta.Groups["lista"].Value);
        var chiamata = conclusiva ? null : esiti.Count switch
        {
            0 => new FunctionCallContent("liste-1", StrumentiAzioni.Liste, new Dictionary<string, object?> { ["listaId"] = null }),
            1 when scelta is not null => new FunctionCallContent("liste-2", StrumentiAzioni.Lista, new Dictionary<string, object?>
            {
                ["listaId"] = scelta.Id,
                ["nuovaLista"] = null,
                ["aggiungi"] = Separatore().Split(richiesta.Groups["voci"].Value).Where(v => v.Length > 0).Select(v => new { testo = v, quantita = (string?)null }).ToArray(),
                ["spunta"] = Array.Empty<string>(),
            }),
            _ => null,
        };
        if (chiamata is not null)
        {
            yield return new ChatResponseUpdate(ChatRole.Assistant, [chiamata]) { FinishReason = ChatFinishReason.ToolCalls };
            yield return Consumo(500, 40);
            yield break;
        }

        var testo = scelta is null ? $"Quale lista? Ci sono: {string.Join(", ", (liste ?? []).Select(l => l.Nome))}."
            : Leggi<Esito>(esiti[^1])?.Azione switch
            {
                "eseguita" => "Ecco la scheda di ciò che ho aggiunto.",
                "da_confermare" => "Manca la tua conferma sulla scheda.",
                "nessuna" => "C'è già tutto nella lista.",
                _ => "Non ci sono riuscita.",
            };
        await foreach (var pezzo in Scrivi(new RispostaScritta(testo, null, []).InJson(), 500, annulla))
        {
            yield return pezzo;
        }
    }

    public async Task<ChatResponse> GetResponseAsync(IEnumerable<ChatMessage> messages, ChatOptions? options = null, CancellationToken cancellationToken = default) =>
        await GetStreamingResponseAsync(messages, options, cancellationToken).ToChatResponseAsync(cancellationToken);

    public object? GetService(Type serviceType, object? serviceKey = null) => serviceType.IsInstanceOfType(this) ? this : null;

    public void Dispose()
    {
        // Niente da liberare.
    }

    /// <param name="esiti">Quelli su eventi e pagamenti: finora sono gli unici.</param>
    private static FunctionCallContent? ProssimaAgenda(string domanda, ContestoChat contesto, List<Agenda> esiti)
    {
        var bolletta = Bolletta().Match(domanda) is { Success: true } detta ? detta.Groups[1].Value : null;
        if (Confronto().IsMatch(domanda) && bolletta is not null)
        {
            // L'ultima bolletta, poi il suo mese con quello di un anno prima.
            return esiti switch
            {
                [] => Chiama(StrumentiAgenda.Pagamenti, null, null, ("stato", null)),
                [{ Pagamenti: { } pagamenti }] when pagamenti.Where(p => p.Scadenza is not null).MaxBy(p => p.Scadenza, StringComparer.Ordinal) is { Scadenza: { } scadenza } =>
                    Mese(DateOnly.ParseExact(scadenza, "yyyy-MM-dd", CultureInfo.InvariantCulture)),
                _ => null,
            };
        }

        if (esiti.Count > 0)
        {
            return null;
        }

        var anno = AnnoDetto(domanda, contesto) ?? contesto.Oggi[..4];
        return Speso().IsMatch(domanda) ? Chiama(StrumentiAgenda.Somma, $"{anno}-01-01", $"{anno}-12-31", ("stato", "pagato"), ("confronta", null))
            : Calendario().IsMatch(domanda) ? Chiama(StrumentiAgenda.Eventi, null, null)
            : null;

        FunctionCallContent Mese(DateOnly scadenza)
        {
            var primo = new DateOnly(scadenza.Year, scadenza.Month, 1);
            return Chiama(StrumentiAgenda.Somma, Scritto(primo), Scritto(primo.AddMonths(1).AddDays(-1)), ("stato", "tutti"), ("confronta", "anno_prima"));
        }

        static string Scritto(DateOnly giorno) => giorno.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);

        FunctionCallContent Chiama(string nome, string? dal, string? al, params (string Nome, string? Valore)[] altri)
        {
            // "Per la salute" è un'area, "per il bollo auto" no, anche se c'è un'area che si chiama Auto.
            var perChe = nome == StrumentiAgenda.Somma && PerChe().Match(domanda) is { Success: true } per ? per.Groups[1].Value : null;
            var area = contesto.Aree.FirstOrDefault(a => perChe is null ? Contiene(domanda, Riscontri.Normalizza(a.Nome)) : perChe == Riscontri.Normalizza(a.Nome))?.Id;
            var argomenti = new Dictionary<string, object?>
            {
                ["testo"] = bolletta ?? (area is null ? perChe : null),
                ["personaId"] = contesto.Membri.FirstOrDefault(m => m.Soprannomi.Append(m.Nome).Any(n => Contiene(domanda, Riscontri.Normalizza(n))))?.Id,
                ["areaId"] = area,
                ["dal"] = dal,
                ["al"] = al,
            };
            foreach (var (chiave, valore) in altri)
            {
                argomenti[chiave] = valore;
            }

            return new FunctionCallContent($"agenda-{esiti.Count + 1}", nome, argomenti);
        }
    }

    private static string? AnnoDetto(string domanda, ContestoChat contesto) => Anno().Match(domanda) is { Success: true } scritto ? scritto.Value
        : domanda.Contains("l'anno scorso", StringComparison.Ordinal) ? (int.Parse(contesto.Oggi[..4], CultureInfo.InvariantCulture) - 1).ToString(CultureInfo.InvariantCulture)
        : null;

    private static RispostaScritta Rispondi(Agenda trovata)
    {
        var voci = (trovata.Voci ?? trovata.Pagamenti ?? []).Take(20).ToList();
        List<string> ids = [.. voci.Select(v => v.Id)];
        return trovata switch
        {
            { Totale: null } => new RispostaScritta($"Ho trovato:\n{string.Join('\n', voci.Select(v => v.Riga))}", voci.Count == 1 ? voci[0].Importo : null, [], ids),
            { PeriodoPrecedente: { Numero: > 0 } prima } => new RispostaScritta(
                $"{(trovata.Andamento == "uguale" ? "È uguale" : $"È {trovata.Andamento} di {trovata.Differenza}")}: {trovata.Totale} adesso, {prima.Totale} nel periodo precedente.",
                trovata.Andamento == "uguale" ? trovata.Totale : trovata.Differenza, [], ids),
            { PeriodoPrecedente: not null } => new RispostaScritta($"Adesso {trovata.Totale}. Nel periodo precedente non ho trovato pagamenti con cui confrontarli.", trovata.Totale, [], ids),

            // Quanti pagamenti e le proposte non comprese li deve aggiungere il motore.
            _ => new RispostaScritta($"In tutto {trovata.Totale}.", trovata.Totale, [], ids),
        };
    }

    /// <summary>Prima con i filtri che si capiscono dalla domanda, poi senza, poi il documento intero se lo si chiede.</summary>
    private static FunctionCallContent? Prossima(string domanda, ContestoChat contesto, List<string> esiti)
    {
        if (esiti.Count == 0)
        {
            var persona = contesto.Membri.FirstOrDefault(m => m.Soprannomi.Append(m.Nome).Any(n => Contiene(domanda, Riscontri.Normalizza(n))))?.Id;
            var tipo = Tipi.FirstOrDefault(t => Contiene(domanda, t));
            return Cerca(persona, tipo, AnnoDetto(domanda, contesto));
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
                    $"Nei documenti ho trovato questi importi, che non sommo e a cui può mancarne qualcuno:\n{string.Join('\n', conImporto.Select(t => $"{t.Contenuto.Titolo}: {t.Contenuto.Importo}"))}",
                    null, [.. conImporto.Select(t => new FonteScritta(t.Contenuto.Id, t.Brani[0].Pagina, t.Brani[0].Secondo))]);
        }

        var scelto = Scelto(domanda, trovati);
        var letto = Leggi<Lettura>(esiti[^1]) is { Contenuto: not null, Pagine.Count: > 0 } lettura ? lettura.Pagine : scelto.Brani;
        var parole = TerminiRicerca.Di(domanda).Select(TerminiRicerca.Radice).ToHashSet();
        var (pagina, secondo, riga) = letto.SelectMany(b => (b.Testo ?? "").Split('\n').Select(r => (b.Pagina, b.Secondo, Riga: Riscontri.Riga(r, 300))))
            .Where(r => r.Riga.Length > 0)
            .DefaultIfEmpty((letto[0].Pagina, letto[0].Secondo, scelto.Contenuto.Titolo))
            .MaxBy(r => TerminiRicerca.Di(r.Item3).Select(TerminiRicerca.Radice).Distinct().Count(parole.Contains));
        var evidenza = domanda.Contains("quanto", StringComparison.Ordinal) ? scelto.Contenuto.Importo
            : domanda.Contains("quando", StringComparison.Ordinal) ? Data().Match(Riscontri.Normalizza(riga)) is { Success: true } data ? data.Value : scelto.Contenuto.Scadenza
            : null;
        return new RispostaScritta($"In «{scelto.Contenuto.Titolo}» leggo: {riga}", evidenza, [new FonteScritta(scelto.Contenuto.Id, pagina, secondo)]);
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

    [GeneratedRegex(@"^(?:aggiungi|metti) (?<voci>.+) (?:alla|nella|a|in) (?:lista (?:della |del |dei |di )?)?(?<lista>[\w ]+?)[.!]?\z", RegexOptions.CultureInvariant)]
    private static partial Regex Aggiungi();

    [GeneratedRegex(@"\s*,\s*|\s+e\s+", RegexOptions.CultureInvariant)]
    private static partial Regex Separatore();

    [GeneratedRegex(@"\b20\d\d\b", RegexOptions.CultureInvariant)]
    private static partial Regex Anno();

    [GeneratedRegex(@"\bultim[aoei]\b", RegexOptions.CultureInvariant)]
    private static partial Regex Ultimo();

    [GeneratedRegex(@"\b(totale|in tutto|somma|sommami|aumentat[aoei]|quanto ho speso|quanto abbiamo speso|quali spese)\b", RegexOptions.CultureInvariant)]
    private static partial Regex Totale();

    [GeneratedRegex(@"\b(quanto ho speso|quanto abbiamo speso|sommami)\b", RegexOptions.CultureInvariant)]
    private static partial Regex Speso();

    [GeneratedRegex(@"\bper (?:il |lo |la |l'|i |gli |le )?([\w ]+)", RegexOptions.CultureInvariant)]
    private static partial Regex PerChe();

    [GeneratedRegex(@"\b(aumentat[aoei]|diminuit[aoei])\b", RegexOptions.CultureInvariant)]
    private static partial Regex Confronto();

    [GeneratedRegex(@"\bbollett[ae] (?:della |del |dell'|di )(\w+)", RegexOptions.CultureInvariant)]
    private static partial Regex Bolletta();

    [GeneratedRegex(@"\b(calendario|scadenze|appuntament[oi]|impegni|in programma)\b", RegexOptions.CultureInvariant)]
    private static partial Regex Calendario();

    [GeneratedRegex(@"\b(leggi|leggimi|cosa dice|che cosa dice|secondo)\b", RegexOptions.CultureInvariant)]
    private static partial Regex LeggiTutto();

    [GeneratedRegex(@"\b\d{1,2}[ /.-](\d{1,2}|[a-z]{3,9})[ /.-]\d{4}\b", RegexOptions.CultureInvariant)]
    private static partial Regex Data();
}
