using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json.Nodes;
using Foresta.Api.Tests;
using Foresta.Application;
using Foresta.Infrastructure;
using Foresta.Infrastructure.Ai;
using Foresta.Infrastructure.Cosmos;
using Foresta.Worker;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.TestHost;
using Microsoft.Extensions.AI;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;

[assembly: AssemblyFixture(typeof(Ambiente))]

namespace Foresta.Api.Tests;

public sealed class OrologioFinto : TimeProvider
{
    private long avanti;

    public override DateTimeOffset GetUtcNow() => base.GetUtcNow() + TimeSpan.FromTicks(Interlocked.Read(ref avanti));

    public void Avanza(TimeSpan tempo) => Interlocked.Add(ref avanti, tempo.Ticks);
}

/// <summary>
/// L'API vera con Google finto. Di norma i dati stanno in memoria; con FORESTA_EMULATORI=1 le
/// stesse prove girano su Cosmos DB e Azurite di `compose.yaml`.
/// </summary>
public class Ambiente : WebApplicationFactory<Program>, IAsyncLifetime
{
    /// <summary>
    /// Nome di database, contenitore dei file e coda: mai quelli predefiniti, usati da chi sviluppa. Le
    /// prove del job e del worker, che lavorano su tutti i nuclei, ne usano uno a parte.
    /// </summary>
    public string Database { get; init => field = value + Suffisso; } = "foresta-prove" + Suffisso;

    /// <summary>FORESTA_PROVE_SUFFISSO: per provare su un database nuovo, senza i documenti salvati da versioni vecchie.</summary>
    private static readonly string? Suffisso = Environment.GetEnvironmentVariable("FORESTA_PROVE_SUFFISSO");

    /// <summary>Se vale solo per questo ambiente la coda si elimina alla fine: nessuna prova tratta i messaggi di un'altra.</summary>
    public string? CodaPropria { get; init; }
    private static readonly bool Emulatori = Environment.GetEnvironmentVariable("FORESTA_EMULATORI") == "1";

    public OrologioFinto Orologio { get; } = new();

    public int AccessiAlMinuto { get; init; } = 100_000;

    /// <summary>Configurazione solo di questo ambiente.</summary>
    public IReadOnlyDictionary<string, string> Valori { get; init; } = new Dictionary<string, string>();

    /// <summary>Tutto ciò che si scrive nei log.</summary>
    internal RegistroLog Log { get; } = new();

    protected override void ConfigureWebHost(IWebHostBuilder builder)
    {
        builder.UseEnvironment("Prova");
        builder.UseSetting("Foresta:ChiaveSessioni", Convert.ToBase64String(new byte[32]));
        builder.UseSetting("Foresta:AccessiAlMinuto", AccessiAlMinuto.ToString());
        builder.UseSetting("Cosmos:Endpoint", "http://localhost:18081");
        builder.UseSetting("File:Endpoint", "http://localhost:11000/devstoreaccount1");
        builder.UseSetting("Code:Endpoint", "http://localhost:11001/devstoreaccount1");
        builder.UseSetting("Cosmos:Database", Database);
        builder.UseSetting("File:Contenitore", Database);
        builder.UseSetting("File:Esportazioni", $"{Database}-zip");
        builder.UseSetting("Code:Nome", CodaPropria ?? Database);

        // Qui non è Development: i simulati li mette AggiungiWorker.
        builder.UseSetting("Ai:Fornitore", "nessuno");
        foreach (var (nome, valore) in Valori)
        {
            builder.UseSetting(nome, valore);
        }

        builder.ConfigureTestServices(servizi =>
        {
            servizi.AddSingleton<Microsoft.Extensions.Logging.ILoggerProvider>(Log);
            servizi.AddSingleton<TimeProvider>(Orologio);
            servizi.AddSingleton<IVerificaGoogle, GoogleFinto>();
            servizi.AddSingleton(s => new Impostazioni
            {
                EmailCreatori = new Creatori(),
                ChiaveRefresh = new byte[32],
            });
            if (Emulatori)
            {
                servizi.AddSingleton<IDeposito>(s => new DepositoFragile(
                    new DepositoCosmos(s.GetRequiredService<Microsoft.Azure.Cosmos.CosmosClient>().GetDatabase(Database))));
                servizi.AddSingleton<IRicercaContenuti>(s => new RicercaCosmos(s.GetRequiredService<Microsoft.Azure.Cosmos.CosmosClient>().GetDatabase(Database)));
                servizi.AddSingleton<IRicercaAgenda>(s => new AgendaCosmos(s.GetRequiredService<Microsoft.Azure.Cosmos.CosmosClient>().GetDatabase(Database)));
                servizi.AddSingleton<IArchivioFrammenti>(s => new FrammentiFragile(
                    new FrammentiCosmos(s.GetRequiredService<Microsoft.Azure.Cosmos.CosmosClient>().GetDatabase(Database), testoItaliano: false),
                    (DepositoFragile)s.GetRequiredService<IDeposito>()));
                servizi.AddSingleton<IArchivioFile>(s => new ArchivioFragile(
                    new ArchivioBlob(s.GetRequiredService<Azure.Storage.Blobs.BlobServiceClient>(), s.GetRequiredService<TimeProvider>(), Database)));
                servizi.AddSingleton<ICodaElaborazione>(s => new CodaFragile(s.GetRequiredService<CodaAzure>()));
                servizi.AddSingleton<IArchivioNuclei>(s => new NucleiFragile(
                    new NucleiCosmos(s.GetRequiredService<Microsoft.Azure.Cosmos.CosmosClient>().GetDatabase(Database)), (DepositoFragile)s.GetRequiredService<IDeposito>()));
                servizi.AddSingleton<IArchivioEsportazioni>(s => new EsportazioniFragile(
                    new ArchivioEsportazioni(s.GetRequiredService<Azure.Storage.Blobs.BlobServiceClient>(), s.GetRequiredService<TimeProvider>(), $"{Database}-zip")));
                servizi.AddSingleton<IRicercaListe>(s => new ListeCosmos(s.GetRequiredService<Microsoft.Azure.Cosmos.CosmosClient>().GetDatabase(Database)));
                servizi.AddSingleton<IRicercaNotifiche>(s => new NotificheCosmos(s.GetRequiredService<Microsoft.Azure.Cosmos.CosmosClient>().GetDatabase(Database)));
            }
            else
            {
                var deposito = new DepositoInMemoria();
                var fragile = new DepositoFragile(deposito);
                servizi.AddSingleton<IDeposito>(fragile);
                var frammenti = new FrammentiInMemoria();
                servizi.AddSingleton<IArchivioFrammenti>(new FrammentiFragile(frammenti, fragile));
                servizi.AddSingleton<IArchivioNuclei>(new NucleiFragile(new NucleiInMemoria(deposito, frammenti), fragile));
                servizi.AddSingleton<IArchivioEsportazioni>(new EsportazioniFragile(new EsportazioniInMemoria()));
                servizi.AddSingleton<IRicercaContenuti>(deposito);
                servizi.AddSingleton<IRicercaAgenda>(deposito);
                servizi.AddSingleton<IRicercaConversazioni>(deposito);
                servizi.AddSingleton<IRicercaNotifiche>(deposito);
                servizi.AddSingleton<IRicercaListe>(deposito);
                var coda = new CodaInMemoria(Orologio);
                servizi.AddSingleton<ICodaElaborazione>(new CodaFragile(coda));
                servizi.AddSingleton<ICodaLavori>(coda);
                servizi.AddSingleton<IArchivioFile>(new ArchivioFragile(new ArchivioInMemoria()));
            }

            servizi.AddSingleton<ICodaNotifiche>(s => (CodaFragile)s.GetRequiredService<ICodaElaborazione>());
            servizi.AddSingleton<ICodaNuclei>(s => (CodaFragile)s.GetRequiredService<ICodaElaborazione>());
            servizi.AddSingleton<IInvioNotifiche>(new InvioFinto());
            AggiungiWorker(servizi, Valori);
        });
    }

    public async ValueTask InitializeAsync()
    {
        // Avvia il server prima dei test: in parallelo ne partirebbero due, con dati diversi.
        var servizi = Services;
        if (Emulatori)
        {
            await EmulatoriLocali.Prepara(
                servizi.GetRequiredService<Microsoft.Azure.Cosmos.CosmosClient>(),
                servizi.GetRequiredService<Azure.Storage.Blobs.BlobServiceClient>(),
                servizi.GetRequiredService<Azure.Storage.Queues.QueueServiceClient>(),
                CancellationToken.None,
                Database, Database, CodaPropria ?? Database, $"{Database}-zip");
        }
    }

    public override async ValueTask DisposeAsync()
    {
        if (Emulatori && CodaPropria is not null)
        {
            var code = Services.GetRequiredService<Azure.Storage.Queues.QueueServiceClient>();
            await code.DeleteQueueAsync(CodaPropria);
            await code.DeleteQueueAsync(CodaAzure.Errori(CodaPropria));
        }

        await base.DisposeAsync();
        GC.SuppressFinalize(this);
    }

    /// <summary>Il worker vero con i fornitori simulati. Non parte da solo: lo muovono le prove.</summary>
    private static void AggiungiWorker(IServiceCollection servizi, IReadOnlyDictionary<string, string> valori)
    {
        var configurazione = new ConfigurationBuilder().AddInMemoryCollection(new Dictionary<string, string?>
        {
            ["Ai:Fornitore"] = "simulato",
            ["Cosmos:Endpoint"] = "http://localhost",
            ["File:Endpoint"] = "http://localhost",
            ["Code:Endpoint"] = "http://localhost",
            ["Ai:Simulato:PausaMs"] = "0",
        }).AddInMemoryCollection(valori.Select(v => KeyValuePair.Create(v.Key, (string?)v.Value))).Build();
        servizi.AggiungiAiChat(configurazione, "Development").AggiungiAi(configurazione, "Development").AggiungiElaborazione(configurazione)
            .AddSingleton(RegistrazioneAi.ModelloDeiVettori(configurazione, "Development"));
        servizi.AddSingleton<IChatClient>(new ModelloFragile(Simulato<IChatClient>()));
        servizi.AddSingleton<IRiconoscimentoTesto>(new OcrFragile(Simulato<IRiconoscimentoTesto>()));
        servizi.AddSingleton<ITrascrizione>(new TrascrizioneFragile(Simulato<ITrascrizione>()));
        servizi.AddSingleton<IDescrizioneImmagini>(new DescrizioneFragile(Simulato<IDescrizioneImmagini>()));
        servizi.AddSingleton<IVettori>(new VettoriFragili(Simulato<IVettori>()));
        servizi.AddSingleton<IModelloChat>(new ChatFragile(Simulato<IModelloChat>()));

        T Simulato<T>() => (T)servizi.Last(s => s.ServiceType == typeof(T)).ImplementationInstance!;
    }

    internal DepositoFragile Deposito => (DepositoFragile)Services.GetRequiredService<IDeposito>();

    internal CodaFragile Coda => (CodaFragile)Services.GetRequiredService<ICodaElaborazione>();

    /// <summary>I messaggi in coda, anche nascosti: finché ce n'è uno il worker resta acceso. Serve <see cref="CodaPropria"/>.</summary>
    internal async Task<int> InCoda() => Services.GetRequiredService<ICodaLavori>() is CodaInMemoria coda
        ? coda.Messaggi
        : (await Services.GetRequiredService<Azure.Storage.Queues.QueueServiceClient>().GetQueueClient(CodaPropria!).GetPropertiesAsync()).Value.ApproximateMessagesCount;

    internal InvioFinto Invio => (InvioFinto)Services.GetRequiredService<IInvioNotifiche>();

    internal ModelloFragile Modello => (ModelloFragile)Services.GetRequiredService<IChatClient>();

    internal OcrFragile Ocr => (OcrFragile)Services.GetRequiredService<IRiconoscimentoTesto>();

    internal TrascrizioneFragile Trascrizione => (TrascrizioneFragile)Services.GetRequiredService<ITrascrizione>();

    internal DescrizioneFragile Descrizione => (DescrizioneFragile)Services.GetRequiredService<IDescrizioneImmagini>();

    internal ChatFragile Chat => (ChatFragile)Services.GetRequiredService<IModelloChat>();

    internal VettoriFragili Vettori => (VettoriFragili)Services.GetRequiredService<IVettori>();

    internal FrammentiFragile Frammenti => (FrammentiFragile)Services.GetRequiredService<IArchivioFrammenti>();

    internal ArchivioFragile Archivio => (ArchivioFragile)Services.GetRequiredService<IArchivioFile>();

    internal EsportazioniFragile Esportazioni => (EsportazioniFragile)Services.GetRequiredService<IArchivioEsportazioni>();

    internal IArchivioNuclei Nuclei => Services.GetRequiredService<IArchivioNuclei>();

    /// <summary>Nullo sugli emulatori.</summary>
    internal ArchivioInMemoria? Memoria => Archivio.Vero as ArchivioInMemoria;

    /// <summary>Invia il file come farebbe l'app: all'URL firmato e con le sole intestazioni ricevute.</summary>
    public async Task<bool> Carica(JsonNode caricamento, byte[] dati)
    {
        var url = (string)caricamento["url"]!;
        if (Memoria is { } memoria)
        {
            memoria.File[url["memoria:".Length..]] = dati;
            return true;
        }

        using var client = new HttpClient();
        var richiesta = new HttpRequestMessage(HttpMethod.Put, url) { Content = new ByteArrayContent(dati) };
        foreach (var (nome, valore) in caricamento["intestazioni"]!.AsObject())
        {
            Assert.True(richiesta.Headers.TryAddWithoutValidation(nome, (string)valore!) || richiesta.Content.Headers.TryAddWithoutValidation(nome, (string)valore!));
        }

        return (await client.SendAsync(richiesta)).IsSuccessStatusCode;
    }

    public async Task<byte[]> Scarica(JsonNode lettura)
    {
        var url = (string)lettura["url"]!;
        if (Memoria is { } memoria)
        {
            return url.StartsWith(EsportazioniInMemoria.Schema, StringComparison.Ordinal)
                ? ((EsportazioniInMemoria)Esportazioni.Vero).File[url[EsportazioniInMemoria.Schema.Length..]]
                : memoria.File[url["memoria:".Length..]];
        }

        using var client = new HttpClient();
        return await client.GetByteArrayAsync(url);
    }

    /// <summary>Scrive come farebbe il worker, che in queste prove non c'è.</summary>
    public async Task Cambia(string famigliaId, string contenutoId, Func<Domain.Contenuto, Domain.Contenuto> cambia)
    {
        var letto = (await Deposito.Leggi<Domain.Contenuto>(famigliaId, contenutoId, CancellationToken.None))!;
        await Deposito.Scrivi(famigliaId, [new Scrittura.Sostituisci(cambia(letto.Valore), letto.Etag)], CancellationToken.None);
    }

    /// <summary>Una persona inventata, diversa a ogni chiamata, che ha già effettuato l'accesso.</summary>
    public async Task<Persona> Entra(string nome = "crea")
    {
        var persona = new Persona(CreateClient(), $"{nome}-{Guid.NewGuid():N}@example.com");
        await persona.Accedi();
        return persona;
    }

    public async Task<(Persona Persona, JsonObject Famiglia)> EntraConFamiglia()
    {
        var persona = await Entra();
        return (persona, await persona.CreaFamiglia());
    }

    /// <summary>Invita e fa entrare un secondo membro con account.</summary>
    public async Task<(Persona Persona, string MembroId)> Aggiungi(Persona amministratore, string nome = "Bruno")
    {
        var persona = await Entra("ospite");
        var invito = await amministratore.Crea("/v1/famiglia/inviti", new { email = persona.Email, nome, colore = "cielo" });
        await persona.Ok(HttpMethod.Post, $"/v1/inviti/{invito["id"]}/accetta");
        return (persona, (string)(await persona.Io())["membroId"]!);
    }

    /// <summary>Può creare un nucleo chi ha un'email che inizia con "crea-".</summary>
    private sealed class Creatori : HashSet<string>, IReadOnlySet<string>
    {
        bool IReadOnlySet<string>.Contains(string email) => email.StartsWith("crea-", StringComparison.Ordinal);
    }
}

public sealed class Persona(HttpClient client, string email)
{
    private static CancellationToken Annulla => TestContext.Current.CancellationToken;

    public string Email => email;

    public JsonObject Sessione { get; private set; } = [];

    public async Task Accedi()
    {
        Usa(await Ok(HttpMethod.Post, "/v1/auth/google", new { idToken = email }));
    }

    public void Usa(JsonObject sessione)
    {
        Sessione = sessione;
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", (string)sessione["tokenAccesso"]!);
    }

    public async Task<HttpResponseMessage> Invia(
        HttpMethod metodo, string percorso, object? corpo = null, string? chiave = null, string? etag = null,
        HttpCompletionOption fino = HttpCompletionOption.ResponseContentRead)
    {
        var richiesta = new HttpRequestMessage(metodo, percorso)
        {
            Content = corpo as HttpContent ?? (corpo is null ? null : JsonContent.Create(corpo)),
        };
        if (chiave is not null)
        {
            richiesta.Headers.Add("Idempotency-Key", chiave);
        }

        if (etag is not null)
        {
            richiesta.Headers.TryAddWithoutValidation("If-Match", etag);
        }

        return await client.SendAsync(richiesta, fino, Annulla);
    }

    public async Task<JsonObject> Ok(HttpMethod metodo, string percorso, object? corpo = null, string? chiave = null, string? etag = null)
    {
        var risposta = await Invia(metodo, percorso, corpo, chiave, etag);
        var testo = await risposta.Content.ReadAsStringAsync(Annulla);
        Assert.True(risposta.IsSuccessStatusCode, $"{metodo} {percorso}: {(int)risposta.StatusCode} {testo}");
        return testo.StartsWith('{') ? JsonNode.Parse(testo)!.AsObject() : [];
    }

    public async Task Rifiutata(
        HttpStatusCode stato, string codice, HttpMethod metodo, string percorso, object? corpo = null, string? chiave = null, string? etag = null)
    {
        var risposta = await Invia(metodo, percorso, corpo, chiave, etag);
        var testo = await risposta.Content.ReadAsStringAsync(Annulla);
        Assert.True(stato == risposta.StatusCode, $"{metodo} {percorso}: {(int)risposta.StatusCode} {testo}");
        Assert.Equal("application/problem+json", risposta.Content.Headers.ContentType?.MediaType);
        Assert.Equal(codice, (string?)JsonNode.Parse(testo)!["codice"]);
    }

    public Task<JsonObject> Crea(string percorso, object corpo) => Ok(HttpMethod.Post, percorso, corpo, NuovaChiave());

    public Task<JsonObject> CreaFamiglia() => Crea("/v1/famiglia", new { nome = "Prova", nomeMembro = "Anna", colore = "bosco" });

    public Task<JsonObject> Io() => Ok(HttpMethod.Get, "/v1/io");

    public Task<JsonObject> Famiglia() => Ok(HttpMethod.Get, "/v1/famiglia");

    public static string NuovaChiave() => Guid.NewGuid().ToString();
}
