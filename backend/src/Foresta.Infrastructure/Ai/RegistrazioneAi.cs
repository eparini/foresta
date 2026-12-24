using System.ClientModel.Primitives;
using System.Globalization;
using Azure.Core;
using Azure.Identity;
using Foresta.Application;
using Microsoft.Extensions.AI;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;
using OpenAI;
using OpenAI.Chat;
using OpenAI.Embeddings;

namespace Foresta.Infrastructure.Ai;

public static class RegistrazioneAi
{
    private const string Simulato = "simulato";
    private const string Vero = "azure";
    private const string Nessuno = "nessuno";

    /// <summary>Milionesimi in un euro.</summary>
    private const int Micro = 1_000_000;

    /// <summary>Per il worker: chi legge le immagini, chi cataloga e chi calcola i vettori.</summary>
    /// <param name="ambiente">Nome dell'ambiente dell'host.</param>
    public static IServiceCollection AggiungiAi(this IServiceCollection servizi, IConfiguration configurazione, string ambiente) =>
        Fornitore(configurazione, ambiente) switch
        {
            Simulato => Simulati(servizi),
            Vero => Veri(servizi, configurazione.GetSection("Ai"), Identita(configurazione["AZURE_CLIENT_ID"])),
            _ => throw SenzaFornitore(),
        };

    /// <summary>Per l'API: solo chat e vettori, con le stesse garanzie. Si può scegliere di partire senza.</summary>
    /// <param name="ambiente">Nome dell'ambiente dell'host.</param>
    public static IServiceCollection AggiungiAiChat(this IServiceCollection servizi, IConfiguration configurazione, string ambiente)
    {
        switch (Fornitore(configurazione, ambiente))
        {
            case Simulato:
                var pausa = configurazione["Ai:Simulato:PausaMs"] is { } scritta ? int.Parse(scritta, NumberStyles.None, CultureInfo.InvariantCulture) : 30;
                return servizi
                    .AddSingleton<IModelloChat>(new ModelloChat(new RuoloModello(new ChatSimulata(TimeSpan.FromMilliseconds(pausa)), ChatSimulata.Nome, PrezzoSimulato)))
                    .AddSingleton(VettoriFinti());
            case Vero:
                var (ai, http, identita) = (configurazione.GetSection("Ai"), Http(), Identita(configurazione["AZURE_CLIENT_ID"]));
                return servizi
                    .AddSingleton<IModelloChat>(new ModelloChat(Ruolo(ai.GetSection("Chat"), Indirizzo(ai, "OpenAi:Endpoint"), identita, http)))
                    .AddSingleton(VettoriVeri(ai, identita, http));
            case Nessuno:
                var assente = new ModelloAssente();
                return servizi.AddSingleton<IModelloChat>(assente).AddSingleton<IVettori>(assente);
            default:
                throw SenzaFornitore();
        }
    }

    /// <summary>
    /// Per il job, che non chiama nessun modello: deve solo accorgersi se quello dei vettori è cambiato. Sono le stesse
    /// impostazioni del worker, `Ai:Fornitore` e `Ai:Embedding:Distribuzione`.
    /// </summary>
    public static ModelloVettori ModelloDeiVettori(IConfiguration configurazione, string ambiente) =>
        new(Fornitore(configurazione, ambiente) switch
        {
            Simulato => VettoriSimulati.Nome,
            Vero => Richiesto(configurazione.GetSection("Ai:Embedding"), "Distribuzione"),
            _ => throw SenzaFornitore(),
        });

    /// <summary>
    /// Senza un `Ai:Fornitore` valido l'avvio si ferma: non si ripiega mai sui simulati, né si paga per caso con
    /// quelli veri.
    /// </summary>
    private static string? Fornitore(IConfiguration configurazione, string ambiente)
    {
        var locali = new[] { "Cosmos:Endpoint", "File:Endpoint", "Code:Endpoint" }
            .Select(nome => Uri.TryCreate(configurazione[nome], UriKind.Absolute, out var indirizzo) ? indirizzo.IsLoopback : (bool?)null)
            .ToList();
        var scelto = configurazione["Ai:Fornitore"];
        return scelto switch
        {
            // Dati inventati in un archivio vero sarebbero indistinguibili da quelli letti. Oltre all'ambiente
            // conta dove finiscono i dati: devono stare tutti su questo computer.
            Simulato when ambiente != "Development" || !locali.TrueForAll(l => l == true) =>
                throw new InvalidOperationException("I fornitori simulati funzionano solo in sviluppo e con gli emulatori locali"),

            // I runner di GitHub impostano CI. Senza una variabile d'ambiente .NET dice "Production": da sola non basta.
            Vero when ambiente != "Production" || !locali.TrueForAll(l => l == false) || !string.IsNullOrEmpty(configurazione["CI"]) =>
                throw new InvalidOperationException("I fornitori veri costano: funzionano solo in produzione, mai con gli emulatori o in CI"),
            _ => scelto,
        };
    }

    private static InvalidOperationException SenzaFornitore() => new("Manca un fornitore valido in Ai:Fornitore");

    private static IServiceCollection Simulati(IServiceCollection servizi) => servizi
        .AddSingleton<IChatClient>(new ModelloSimulato())
        .AddSingleton<ICatalogatore>(s => new CatalogatoreChat(
            new RuoloModello(s.GetRequiredService<IChatClient>(), ModelloSimulato.Nome, PrezzoSimulato)))
        .AddSingleton<IRiconoscimentoTesto>(new OcrSimulato())
        .AddSingleton<IDescrizioneImmagini>(new DescrizioneSimulata())
        .AddSingleton(VettoriFinti());

    /// <summary>Costi verosimili, perché anche in sviluppo il tetto si raggiunga.</summary>
    private static readonly PrezzoModello PrezzoSimulato = new(250_000, 2_000_000);

    private static IVettori VettoriFinti() => new VettoriModello(new VettoriSimulati(), VettoriSimulati.Nome, 20_000);

    /// <summary>
    /// Solo l'identità gestita, che fuori da Azure non esiste: a differenza di `DefaultAzureCredential`
    /// non usa l'accesso di chi sviluppa.
    /// </summary>
    private static ManagedIdentityCredential Identita(string? clientId) =>
        new(string.IsNullOrEmpty(clientId) ? ManagedIdentityId.SystemAssigned : ManagedIdentityId.FromUserAssignedClientId(clientId));

    /// <summary>Legge subito tutta la configurazione: se manca qualcosa si ferma l'avvio, non il primo documento.</summary>
    private static IServiceCollection Veri(IServiceCollection servizi, IConfigurationSection ai, TokenCredential identita)
    {
        var http = Http();
        var openAi = Indirizzo(ai, "OpenAi:Endpoint");
        var estrazione = Ruolo(ai.GetSection("Estrazione"), openAi, identita, http);
        var visione = Ruolo(ai.GetSection("Visione"), openAi, identita, http);
        var ocr = new ClientAzure(http, Indirizzo(ai, "Ocr:Endpoint"), identita);
        var prezzoMillePagine = Prezzo(ai, "Ocr:PrezzoMillePagine");
        servizi
            .AddSingleton(VettoriVeri(ai, identita, http))
            .AddSingleton<ICatalogatore>(new CatalogatoreChat(estrazione))
            .AddSingleton<IDescrizioneImmagini>(s => new DescrizioneChat(visione, s.GetRequiredService<IAnteprime>()))
            .AddSingleton<IRiconoscimentoTesto>(s => new OcrDocumentIntelligence(ocr, s.GetRequiredService<IConversioneImmagini>(), prezzoMillePagine));

        // Fino alla fase 4 nessuno la usa e la risorsa può non esistere.
        return ai.GetSection("Trascrizione").Exists()
            ? servizi.AddSingleton<ITrascrizione>(new TrascrizioneSpeech(
                new ClientAzure(http, Indirizzo(ai, "Trascrizione:Endpoint"), identita), Prezzo(ai, "Trascrizione:PrezzoOra")))
            : servizi;
    }

    /// <summary>Il limite di tempo generale è quello dell'elaborazione o della risposta; questo ferma una singola richiesta bloccata.</summary>
    private static HttpClient Http() =>
        new(new SocketsHttpHandler { AllowAutoRedirect = false, PooledConnectionLifetime = TimeSpan.FromMinutes(5) }) { Timeout = TimeSpan.FromMinutes(4) };

    /// <summary>Gli stessi per worker e API: una domanda si confronta solo con vettori dello stesso modello.</summary>
    private static IVettori VettoriVeri(IConfigurationSection ai, TokenCredential identita, HttpClient http)
    {
        var embedding = ai.GetSection("Embedding");
        var distribuzione = Richiesto(embedding, "Distribuzione");
        return new VettoriModello(ClientVettori(Indirizzo(ai, "OpenAi:Endpoint"), distribuzione, identita, http), distribuzione, Prezzo(embedding, "PrezzoIngresso"));
    }

    private static RuoloModello Ruolo(IConfigurationSection ruolo, Uri indirizzo, TokenCredential identita, HttpClient http)
    {
        var distribuzione = Richiesto(ruolo, "Distribuzione");
        var ragionamento = ruolo["Ragionamento"] ?? "low";
        return new RuoloModello(
            ClientOpenAi(indirizzo, distribuzione, identita, http),
            distribuzione,
            new PrezzoModello(Prezzo(ruolo, "PrezzoIngresso"), Prezzo(ruolo, "PrezzoUscita")),
            TokenUscita(ruolo),
            ragionamento switch
            {
                "nessuno" => null,
                "low" => ReasoningEffort.Low,
                "medium" => ReasoningEffort.Medium,
                "high" => ReasoningEffort.High,
                _ => throw new InvalidOperationException($"Valore non valido in {ruolo.Path}:Ragionamento"),
            });
    }

    private static int TokenUscita(IConfigurationSection ruolo) =>
        ruolo["TokenUscita"] is not { } scritto ? 8000
        : int.TryParse(scritto, NumberStyles.None, CultureInfo.InvariantCulture, out var token) && token > 0 ? token
        : throw new InvalidOperationException($"Valore non valido in {ruolo.Path}:TokenUscita");

    /// <summary>
    /// API `v1` di Azure OpenAI, la stessa di OpenAI. Nessun nuovo tentativo automatico: ognuno può costare,
    /// e li decide la coda.
    /// </summary>
#pragma warning disable OPENAI001 // Unico modo di usare un'identità senza chiave, indicato dalla documentazione di Azure.
    internal static IChatClient ClientOpenAi(Uri indirizzo, string distribuzione, TokenCredential identita, HttpClient http) =>
        new ChatClient(distribuzione, Token(identita), Opzioni(indirizzo, http)).AsIChatClient();

    internal static IEmbeddingGenerator<string, Embedding<float>> ClientVettori(Uri indirizzo, string distribuzione, TokenCredential identita, HttpClient http) =>
        new EmbeddingClient(distribuzione, Token(identita), Opzioni(indirizzo, http)).AsIEmbeddingGenerator();

    private static BearerTokenPolicy Token(TokenCredential identita) => new(identita, "https://ai.azure.com/.default");
#pragma warning restore OPENAI001

    private static OpenAIClientOptions Opzioni(Uri indirizzo, HttpClient http) => new()
    {
        Endpoint = new Uri(indirizzo, "openai/v1/"),
        Transport = new HttpClientPipelineTransport(http),
        RetryPolicy = new ClientRetryPolicy(0),
        NetworkTimeout = Timeout.InfiniteTimeSpan,
    };

    /// <summary>Al servizio arrivano i documenti e il token dell'identità: solo HTTPS e solo Azure.</summary>
    private static Uri Indirizzo(IConfigurationSection sezione, string nome) =>
        Uri.TryCreate(Richiesto(sezione, nome), UriKind.Absolute, out var indirizzo)
        && indirizzo.Scheme == Uri.UriSchemeHttps
        && indirizzo.Host.EndsWith(".azure.com", StringComparison.OrdinalIgnoreCase)
        && indirizzo.AbsolutePath == "/"
            ? indirizzo
            : throw new InvalidOperationException($"Indirizzo non valido in {sezione.Path}:{nome}");

    /// <summary>In configurazione è in euro, come nei listini. Uno zero toglierebbe il tetto di spesa.</summary>
    private static long Prezzo(IConfigurationSection sezione, string nome) =>
        decimal.TryParse(Richiesto(sezione, nome), NumberStyles.AllowDecimalPoint, CultureInfo.InvariantCulture, out var euro) && euro is > 0 and < 1000
            ? (long)Math.Ceiling(euro * Micro)
            : throw new InvalidOperationException($"Prezzo non valido in {sezione.Path}:{nome}");

    private static string Richiesto(IConfigurationSection sezione, string nome) =>
        sezione[nome] is { Length: > 0 } valore ? valore : throw new InvalidOperationException($"Manca {sezione.Path}:{nome} in configurazione");
}
