using Azure.Identity;
using Azure.Storage;
using Azure.Storage.Blobs;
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
        var cosmos = Indirizzo(configurazione, "Cosmos:Endpoint");
        var file = Indirizzo(configurazione, "File:Endpoint");
        var clientId = Richiesto(configurazione, "Google:ClientId");
        return servizi
            .AddSingleton(_ => CreaCosmos(cosmos))
            .AddSingleton<IDeposito>(s => new DepositoCosmos(s.GetRequiredService<CosmosClient>().GetDatabase(SchemaDatabase.Nome)))
            .AddSingleton(_ => CreaBlob(file))
            .AddSingleton<IArchivioFile>(s => new ArchivioBlob(s.GetRequiredService<BlobServiceClient>().GetBlobContainerClient(ArchivioBlob.Contenitore)))
            .AddSingleton<IVerificaGoogle>(_ => new VerificaGoogle(
                new ConfigurationManager<OpenIdConnectConfiguration>(VerificaGoogle.Metadati, new OpenIdConnectConfigurationRetriever()), clientId));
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

    private static Uri Indirizzo(IConfiguration configurazione, string nome) => new(Richiesto(configurazione, nome));

    private static string Richiesto(IConfiguration configurazione, string nome) =>
        configurazione[nome] is { Length: > 0 } valore ? valore : throw new InvalidOperationException($"Manca {nome} in configurazione");
}
