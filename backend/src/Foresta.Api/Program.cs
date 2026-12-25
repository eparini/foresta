using System.Text.Json.Serialization;
using Azure.Storage.Blobs;
using Azure.Storage.Queues;
using Foresta.Api;
using Foresta.Application;
using Foresta.Domain;
using Foresta.Infrastructure;
using Foresta.Infrastructure.Cosmos;
using Microsoft.AspNetCore.HttpOverrides;
using Microsoft.Azure.Cosmos;

var builder = WebApplication.CreateBuilder(args);
var configurazione = builder.Configuration;

// I file passano da Blob Storage: qui arriva al massimo la foto di un membro.
builder.WebHost.ConfigureKestrel(k => k.Limits.MaxRequestBodySize = 2 * ServizioFamiglia.MassimoByteFoto);

builder.Services.AddProblemDetails();
builder.Services.AddExceptionHandler<Errori>();
builder.Services.Configure<RouteHandlerOptions>(o => o.ThrowOnBadRequest = true);
builder.Services.ConfigureHttpJsonOptions(o =>
{
    foreach (var convertitore in FormatoJson.Opzioni.Converters)
    {
        o.SerializerOptions.Converters.Add(convertitore);
    }

    o.SerializerOptions.RespectNullableAnnotations = true;
    o.SerializerOptions.RespectRequiredConstructorParameters = true;
    o.SerializerOptions.NumberHandling = JsonNumberHandling.Strict;
});

// Davanti all'API c'è un solo proxy, quello di Container Apps: vale l'ultimo indirizzo che aggiunge.
builder.Services.Configure<ForwardedHeadersOptions>(o =>
{
    o.ForwardedHeaders = ForwardedHeaders.XForwardedFor;
    o.KnownIPNetworks.Clear();
    o.KnownProxies.Clear();
});

builder.Services.AddSingleton(TimeProvider.System);
builder.Services.AddSingleton(ChiaviSessione.Leggi(configurazione["Foresta:ChiaveSessioni"]));
builder.Services.AddSingleton(s => new Impostazioni
{
    EmailCreatori = (configurazione.GetSection("Foresta:EmailCreatori").Get<string[]>() ?? []).Select(Invito.NormalizzaEmail).ToHashSet(),
    ChiaveRefresh = s.GetRequiredService<ChiaviSessione>().Refresh,
});
builder.Services.AggiungiInfrastruttura(configurazione);
builder.Services.AddSingleton<ServizioAccesso>();
builder.Services.AddSingleton<ServizioDispositivi>();
builder.Services.AddSingleton<ServizioNotifiche>();
builder.Services.AddSingleton<ServizioFamiglia>();
builder.Services.AddSingleton<ServizioInviti>();
builder.Services.AddSingleton<ServizioAree>();
builder.Services.AddSingleton<Etichette>();
builder.Services.AddSingleton<ServizioContenuti>();
builder.Services.AddSingleton<ServizioCestino>();
builder.Services.AddSingleton<Collegati>();
builder.Services.AddSingleton<ServizioProposte>();
builder.Services.AddSingleton<ServizioAgenda>();
builder.Services.AddSingleton<ServizioBriefing>();
builder.Services.AddSingleton<ServizioEventi>();
builder.Services.AddSingleton<ServizioPagamenti>();
builder.Services.AddSingleton<ServizioListe>();
builder.Services.AddSingleton<ServizioEsportazioni>();
builder.Services.AddSingleton<ServizioEliminazione>();
builder.Services.AggiungiChat(configurazione, builder.Environment.EnvironmentName);
builder.Services.AggiungiSessioni();
builder.Services.AggiungiLimiti(configurazione);

var app = builder.Build();

if (app.Environment.IsDevelopment())
{
    await EmulatoriLocali.Prepara(
        app.Services.GetRequiredService<CosmosClient>(),
        app.Services.GetRequiredService<BlobServiceClient>(),
        app.Services.GetRequiredService<QueueServiceClient>(),
        CancellationToken.None,
        configurazione["Cosmos:Database"] ?? SchemaDatabase.Nome,
        configurazione["File:Contenitore"] ?? ArchivioBlob.Contenitore,
        configurazione["Code:Nome"] ?? CodaAzure.Nome,
        configurazione["File:Esportazioni"] ?? ArchivioEsportazioni.Contenitore);
}

app.UseForwardedHeaders();
app.UseExceptionHandler();
app.UseStatusCodePages(Errori.Completa);
app.UseAuthentication();
app.UseRateLimiter();
app.UseAuthorization();

var v1 = app.MapGroup("/v1");
v1.MapSalute();
v1.MapAccesso();
v1.MapFamiglia();
v1.MapInviti();
v1.MapAree();
v1.MapContenuti();
v1.MapHome();
v1.MapEventi();
v1.MapPagamenti();
v1.MapListe();
v1.MapConversazioni();
v1.MapAzioni();
v1.MapNotifiche();
v1.MapEsportazioni();
app.Run();

public partial class Program;
