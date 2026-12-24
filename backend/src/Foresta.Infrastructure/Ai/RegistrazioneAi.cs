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

    /// <summary>Milionesimi in un euro.</summary>
    private const int Micro = 1_000_000;

    /// <summary>
    /// Sceglie chi legge le immagini e chi cataloga. Senza un `Ai:Fornitore` valido l'avvio si ferma: non
    /// si ripiega mai sui simulati, né si paga per caso con quelli veri.
    /// </summary>
    /// <param name="ambiente">Nome dell'ambiente dell'host.</param>
    public static IServiceCollection AggiungiAi(this IServiceCollection servizi, IConfiguration configurazione, string ambiente)
    {
        var locali = new[] { "Cosmos:Endpoint", "File:Endpoint", "Code:Endpoint" }
            .Select(nome => Uri.TryCreate(configurazione[nome], UriKind.Absolute, out var indirizzo) ? indirizzo.IsLoopback : (bool?)null)
            .ToList();
        return configurazione["Ai:Fornitore"] switch
        {
            // Dati inventati in un archivio vero sarebbero indistinguibili da quelli letti. Oltre all'ambiente
            // conta dove finiscono i dati: devono stare tutti su questo computer.
            Simulato => ambiente == "Development" && locali.TrueForAll(l => l == true)
                ? Simulati(servizi)
                : throw new InvalidOperationException("I fornitori simulati funzionano solo in sviluppo e con gli emulatori locali"),

            // I runner di GitHub impostano CI. Senza una variabile d'ambiente .NET dice "Production": da sola non basta.
            Vero => ambiente == "Production" && locali.TrueForAll(l => l == false) && string.IsNullOrEmpty(configurazione["CI"])
                ? Veri(servizi, configurazione.GetSection("Ai"), Identita(configurazione["AZURE_CLIENT_ID"]))
                : throw new InvalidOperationException("I fornitori veri costano: funzionano solo in produzione, mai con gli emulatori o in CI"),
            _ => throw new InvalidOperationException("Manca un fornitore valido in Ai:Fornitore"),
        };
    }

    private static IServiceCollection Simulati(IServiceCollection servizi) => servizi
        .AddSingleton<IChatClient>(new ModelloSimulato())
        .AddSingleton<ICatalogatore>(s => new CatalogatoreChat(
            new RuoloModello(s.GetRequiredService<IChatClient>(), ModelloSimulato.Nome, new PrezzoModello(250_000, 2_000_000))))
        .AddSingleton<IRiconoscimentoTesto>(new OcrSimulato())
        .AddSingleton<IDescrizioneImmagini>(new DescrizioneSimulata())
        .AddSingleton<IVettori>(new VettoriModello(new VettoriSimulati(), VettoriSimulati.Nome, 20_000));

    /// <summary>
    /// Solo l'identità gestita, che fuori da Azure non esiste: a differenza di `DefaultAzureCredential`
    /// non usa l'accesso di chi sviluppa.
    /// </summary>
    private static ManagedIdentityCredential Identita(string? clientId) =>
        new(string.IsNullOrEmpty(clientId) ? ManagedIdentityId.SystemAssigned : ManagedIdentityId.FromUserAssignedClientId(clientId));

    /// <summary>Legge subito tutta la configurazione: se manca qualcosa si ferma l'avvio, non il primo documento.</summary>
    private static IServiceCollection Veri(IServiceCollection servizi, IConfigurationSection ai, TokenCredential identita)
    {
        // Il limite di tempo generale è quello dell'elaborazione; questo ferma una singola richiesta bloccata.
        var http = new HttpClient(new SocketsHttpHandler { AllowAutoRedirect = false, PooledConnectionLifetime = TimeSpan.FromMinutes(5) }) { Timeout = TimeSpan.FromMinutes(4) };
        var openAi = Indirizzo(ai, "OpenAi:Endpoint");
        var estrazione = Ruolo(ai.GetSection("Estrazione"), openAi, identita, http);
        var visione = Ruolo(ai.GetSection("Visione"), openAi, identita, http);
        var ocr = new ClientAzure(http, Indirizzo(ai, "Ocr:Endpoint"), identita);
        var prezzoMillePagine = Prezzo(ai, "Ocr:PrezzoMillePagine");
        var embedding = ai.GetSection("Embedding");
        var vettori = Richiesto(embedding, "Distribuzione");
        servizi
            .AddSingleton<IVettori>(new VettoriModello(ClientVettori(openAi, vettori, identita, http), vettori, Prezzo(embedding, "PrezzoIngresso")))
            .AddSingleton<ICatalogatore>(new CatalogatoreChat(estrazione))
            .AddSingleton<IDescrizioneImmagini>(s => new DescrizioneChat(visione, s.GetRequiredService<IAnteprime>()))
            .AddSingleton<IRiconoscimentoTesto>(s => new OcrDocumentIntelligence(ocr, s.GetRequiredService<IConversioneImmagini>(), prezzoMillePagine));

        // Fino alla fase 4 nessuno la usa e la risorsa può non esistere.
        return ai.GetSection("Trascrizione").Exists()
            ? servizi.AddSingleton<ITrascrizione>(new TrascrizioneSpeech(
                new ClientAzure(http, Indirizzo(ai, "Trascrizione:Endpoint"), identita), Prezzo(ai, "Trascrizione:PrezzoOra")))
            : servizi;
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
