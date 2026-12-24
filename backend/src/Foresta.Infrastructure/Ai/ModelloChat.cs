using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Unicode;
using Foresta.Application;
using Microsoft.Extensions.AI;

namespace Foresta.Infrastructure.Ai;

/// <summary>
/// Prompt, schema e strumenti del ruolo `Chat`. Come per la catalogazione, una versione pubblicata non si modifica.
/// </summary>
internal static class PromptChat
{
    public const string Versione = "chat-1";

    private static readonly JsonSerializerOptions Formato = new(JsonSerializerDefaults.Web) { Encoder = JavaScriptEncoder.Create(UnicodeRanges.All) };

    private sealed record Dichiarazione(string Nome, string Descrizione, JsonElement Parametri);

    public static string Istruzioni { get; } = PromptEstrazione.Leggi($"{Versione}.md");

    public static JsonElement Schema { get; } = JsonDocument.Parse(PromptEstrazione.Leggi($"{Versione}.schema.json")).RootElement;

    private static readonly string TestoStrumenti = PromptEstrazione.Leggi($"{Versione}.strumenti.json");

    /// <summary>Solo dichiarati: chi li esegue, con quali limiti, lo decide <see cref="MotoreChat"/>.</summary>
    public static IReadOnlyList<AITool> Strumenti { get; } =
        [.. JsonSerializer.Deserialize<Dichiarazione[]>(TestoStrumenti, Formato)!.Select(d => AIFunctionFactory.CreateDeclaration(d.Nome, d.Descrizione, d.Parametri))];

    /// <summary>Caratteri che accompagnano ogni richiesta.</summary>
    public static int Fissi { get; } = Istruzioni.Length + Schema.GetRawText().Length + TestoStrumenti.Length;

    public static string Contesto(ContestoChat contesto) => JsonSerializer.Serialize(contesto, Formato);
}

/// <summary>Ruolo `Chat`.</summary>
public sealed class ModelloChat(RuoloModello ruolo) : IModelloChat
{
    /// <summary>Per eccesso: in italiano un token è in media più lungo.</summary>
    private const int CaratteriPerToken = 3;

    /// <summary>Ruolo, nomi e separatori di ogni messaggio.</summary>
    private const int TokenPerMessaggio = 10;

    public bool Disponibile => true;

    public string Modello => ruolo.Modello;

    public string VersionePrompt => PromptChat.Versione;

    public long Token(RichiestaChat richiesta) => TokenIngresso(richiesta) + ruolo.TokenUscita;

    public long Stima(RichiestaChat richiesta) => ruolo.Stima(TokenIngresso(richiesta));

    public async Task<EsitoModelloChat> Rispondi(RichiestaChat richiesta, Action<string> pezzo, CancellationToken annulla)
    {
        var (testo, chiamate, token, costo) = await ruolo.Conversa(
            Messaggi(richiesta), [.. PromptChat.Strumenti], richiesta.Conclusiva, TokenIngresso(richiesta),
            ChatResponseFormat.ForJsonSchema(PromptChat.Schema, "risposta"), pezzo, annulla);
        return new EsitoModelloChat(testo, [.. chiamate.Select(c => new ChiamataStrumento(c.CallId, c.Name, Argomenti(c)))], token, costo);
    }

    /// <summary>Argomenti illeggibili diventano un testo che nessuno strumento accetta.</summary>
    private static string Argomenti(FunctionCallContent chiamata) =>
        chiamata.Exception is null && chiamata.Arguments is { } argomenti ? JsonSerializer.Serialize(argomenti, JsonSerializerOptions.Web) : "";

    private static List<ChatMessage> Messaggi(RichiestaChat richiesta)
    {
        var messaggi = new List<ChatMessage>
        {
            new(ChatRole.System, PromptChat.Istruzioni),
            new(ChatRole.User, PromptChat.Contesto(richiesta.Contesto)),
        };
        foreach (var turno in richiesta.Turni)
        {
            switch (turno)
            {
                case TurnoChat.Persona(var testo):
                    messaggi.Add(new(ChatRole.User, testo));
                    break;
                case TurnoChat.Foresta(var json):
                    messaggi.Add(new(ChatRole.Assistant, json));
                    break;
                case TurnoChat.Strumenti(var testo, var chiamate, var esiti):
                    messaggi.Add(new(ChatRole.Assistant,
                    [
                        .. testo.Length > 0 ? new AIContent[] { new TextContent(testo) } : [],
                        .. chiamate.Select(c => new FunctionCallContent(c.Id, c.Nome, Dizionario(c.Argomenti))),
                    ]));
                    messaggi.AddRange(chiamate.Zip(esiti, (c, esito) => new ChatMessage(ChatRole.Tool, [new FunctionResultContent(c.Id, esito)])));
                    break;
            }
        }

        return messaggi;
    }

    private static Dictionary<string, object?> Dizionario(string json)
    {
        try
        {
            return JsonSerializer.Deserialize<Dictionary<string, object?>>(json) ?? [];
        }
        catch (JsonException)
        {
            return [];
        }
    }

    private static long TokenIngresso(RichiestaChat richiesta)
    {
        long caratteri = PromptChat.Fissi + PromptChat.Contesto(richiesta.Contesto).Length;
        var messaggi = 2;
        foreach (var turno in richiesta.Turni)
        {
            caratteri += turno switch
            {
                TurnoChat.Persona(var testo) => testo.Length,
                TurnoChat.Foresta(var json) => json.Length,
                TurnoChat.Strumenti(var testo, var chiamate, var esiti) =>
                    testo.Length + chiamate.Sum(c => c.Id.Length + c.Nome.Length + c.Argomenti.Length) + esiti.Sum(e => e.Length),
                _ => 0,
            };
            messaggi += turno is TurnoChat.Strumenti(_, _, { Count: var numero }) ? numero + 1 : 1;
        }

        return (caratteri / CaratteriPerToken) + (messaggi * TokenPerMessaggio);
    }
}

/// <summary>Per avviare l'API dove non c'è ancora un modello: la chat risponde `chat_non_disponibile`, il resto funziona.</summary>
internal sealed class ModelloAssente : IModelloChat, IVettori
{
    public bool Disponibile => false;

    public string Modello => "nessuno";

    public string VersionePrompt => PromptChat.Versione;

    public long Token(RichiestaChat richiesta) => 0;

    public long Stima(RichiestaChat richiesta) => 0;

    public long Stima(IReadOnlyList<string> testi) => 0;

    public Task<EsitoModelloChat> Rispondi(RichiestaChat richiesta, Action<string> pezzo, CancellationToken annulla) =>
        Task.FromException<EsitoModelloChat>(new ServizioNonDisponibile { Motivo = "assente" });

    public Task<VettoriCalcolati> Calcola(IReadOnlyList<string> testi, CancellationToken annulla) =>
        Task.FromException<VettoriCalcolati>(new ServizioNonDisponibile { Motivo = "assente" });
}
