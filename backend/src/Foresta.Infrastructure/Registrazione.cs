using Azure.Identity;
using Azure.Storage;
using Azure.Storage.Blobs;
using Azure.Storage.Queues;
using Foresta.Application;
using Foresta.Infrastructure.Cosmos;
using Microsoft.Azure.Cosmos;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.IdentityModel.Protocols;
using Microsoft.IdentityModel.Protocols.OpenIdConnect;

namespace Foresta.Infrastructure;

public static class Registrazione
{
    /// <summary>Legge subito la configurazione: se manca qualcosa si ferma l'avvio, non la prima richiesta.</summary>
    public static IServiceCollection AggiungiInfrastruttura(this IServiceCollection servizi, IConfiguration configurazione)
    {
        var clientId = Richiesto(configurazione, "Google:ClientId");
        return servizi
            .AggiungiDati(configurazione)
            .AddSingleton<IVerificaGoogle>(_ => new VerificaGoogle(
                new ConfigurationManager<OpenIdConnectConfiguration>(VerificaGoogle.Metadati, new OpenIdConnectConfigurationRetriever()), clientId));
    }

    /// <summary>Database, file e coda: ciò che serve anche a worker e job.</summary>
    public static IServiceCollection AggiungiDati(this IServiceCollection servizi, IConfiguration configurazione)
    {
        var cosmos = Indirizzo(configurazione, "Cosmos:Endpoint");
        var file = Indirizzo(configurazione, "File:Endpoint");
        var code = Indirizzo(configurazione, "Code:Endpoint");

        // Nomi diversi da quelli predefiniti servono solo alle prove sugli emulatori.
        var database = configurazione["Cosmos:Database"] ?? SchemaDatabase.Nome;
        var contenitore = configurazione["File:Contenitore"] ?? ArchivioBlob.Contenitore;
        var esportazioni = configurazione["File:Esportazioni"] ?? ArchivioEsportazioni.Contenitore;
        var coda = configurazione["Code:Nome"] ?? CodaAzure.Nome;

        // Solo dove il contenitore è stato creato con l'indice full-text (SchemaDatabase): mai sull'emulatore.
        var testoItaliano = configurazione["Cosmos:TestoItaliano"] == "true" && !cosmos.IsLoopback;
        return servizi
            .AddSingleton(_ => CreaCosmos(cosmos))
            .AddSingleton<IDeposito>(s => new DepositoCosmos(s.GetRequiredService<CosmosClient>().GetDatabase(database)))
            .AddSingleton<IRicercaContenuti>(s => new RicercaCosmos(s.GetRequiredService<CosmosClient>().GetDatabase(database)))
            .AddSingleton<IRicercaAgenda>(s => new AgendaCosmos(s.GetRequiredService<CosmosClient>().GetDatabase(database)))
            .AddSingleton<IRicercaListe>(s => new ListeCosmos(s.GetRequiredService<CosmosClient>().GetDatabase(database)))
            .AddSingleton<IRicercaNotifiche>(s => new NotificheCosmos(s.GetRequiredService<CosmosClient>().GetDatabase(database)))
            .AddSingleton<IRicercaConversazioni>(s => new ConversazioniCosmos(s.GetRequiredService<CosmosClient>().GetDatabase(database)))
            .AddSingleton<IArchivioNuclei>(s => new NucleiCosmos(s.GetRequiredService<CosmosClient>().GetDatabase(database)))
            .AddSingleton<IArchivioFrammenti>(s => new FrammentiCosmos(s.GetRequiredService<CosmosClient>().GetDatabase(database), testoItaliano))
            .AddSingleton(_ => CreaBlob(file))
            .AddSingleton<IArchivioFile>(s => new ArchivioBlob(s.GetRequiredService<BlobServiceClient>(), s.GetRequiredService<TimeProvider>(), contenitore))
            .AddSingleton<IArchivioEsportazioni>(s => new ArchivioEsportazioni(s.GetRequiredService<BlobServiceClient>(), s.GetRequiredService<TimeProvider>(), esportazioni))
            .AddSingleton<ArchivioTesti>()
            .AddSingleton(_ => CreaCode(code))
            .AddSingleton(s => new CodaAzure(s.GetRequiredService<QueueServiceClient>(), coda))
            .AddSingleton<ICodaElaborazione>(s => s.GetRequiredService<CodaAzure>())
            .AddSingleton<ICodaNotifiche>(s => s.GetRequiredService<CodaAzure>())
            .AddSingleton<ICodaNuclei>(s => s.GetRequiredService<CodaAzure>())
            .AddSingleton<ICodaLavori>(s => s.GetRequiredService<CodaAzure>());
    }

    /// <summary>Su questo computer usa l'emulatore, altrove l'identità gestita: nessuna chiave in configurazione.</summary>
    public static CosmosClient CreaCosmos(Uri indirizzo) => indirizzo.IsLoopback
        ? new CosmosClient(indirizzo.ToString(), EmulatoriLocali.ChiaveCosmos, new CosmosClientOptions
        {
            ConnectionMode = ConnectionMode.Gateway,
            LimitToEndpoint = true,
        })
        : new CosmosClient(indirizzo.ToString(), new DefaultAzureCredential());

    public static BlobServiceClient CreaBlob(Uri indirizzo) => indirizzo.IsLoopback
        ? new BlobServiceClient(indirizzo, new StorageSharedKeyCredential(EmulatoriLocali.AccountStorage, EmulatoriLocali.ChiaveStorage))
        : new BlobServiceClient(indirizzo, new DefaultAzureCredential());

    public static QueueServiceClient CreaCode(Uri indirizzo) => indirizzo.IsLoopback
        ? new QueueServiceClient(indirizzo, new StorageSharedKeyCredential(EmulatoriLocali.AccountStorage, EmulatoriLocali.ChiaveStorage))
        : new QueueServiceClient(indirizzo, new DefaultAzureCredential());

    private static Uri Indirizzo(IConfiguration configurazione, string nome) => new(Richiesto(configurazione, nome));

    private static string Richiesto(IConfiguration configurazione, string nome) =>
        configurazione[nome] is { Length: > 0 } valore ? valore : throw new InvalidOperationException($"Manca {nome} in configurazione");
}
