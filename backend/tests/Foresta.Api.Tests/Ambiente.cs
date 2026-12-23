using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json.Nodes;
using Foresta.Api.Tests;
using Foresta.Application;
using Foresta.Infrastructure;
using Foresta.Infrastructure.Cosmos;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.TestHost;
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
    private const string Database = "foresta-prove";
    private static readonly bool Emulatori = Environment.GetEnvironmentVariable("FORESTA_EMULATORI") == "1";

    public OrologioFinto Orologio { get; } = new();

    public int AccessiAlMinuto { get; init; } = 100_000;

    protected override void ConfigureWebHost(IWebHostBuilder builder)
    {
        builder.UseEnvironment("Prova");
        builder.UseSetting("Foresta:ChiaveSessioni", Convert.ToBase64String(new byte[32]));
        builder.UseSetting("Foresta:AccessiAlMinuto", AccessiAlMinuto.ToString());
        builder.UseSetting("Cosmos:Endpoint", "http://localhost:18081");
        builder.UseSetting("File:Endpoint", "http://localhost:11000/devstoreaccount1");
        builder.ConfigureTestServices(servizi =>
        {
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
            }
            else
            {
                servizi.AddSingleton<IDeposito>(new DepositoFragile(new DepositoInMemoria()));
                servizi.AddSingleton<IArchivioFile, ArchivioInMemoria>();
            }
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
                CancellationToken.None,
                Database);
        }
    }

    internal DepositoFragile Deposito => (DepositoFragile)Services.GetRequiredService<IDeposito>();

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
        HttpMethod metodo, string percorso, object? corpo = null, string? chiave = null, string? etag = null)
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

        return await client.SendAsync(richiesta, Annulla);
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
