using Azure.Storage.Blobs;
using Azure.Storage.Queues;
using Foresta.Application;
using Foresta.Infrastructure;
using Foresta.Infrastructure.Ai;
using Foresta.Infrastructure.Cosmos;
using Foresta.Infrastructure.Notifiche;
using Microsoft.Azure.Cosmos;

namespace Foresta.Worker;

internal static class Avvio
{
    public static async Task<int> Esegui(string[] args)
    {
        var builder = Host.CreateApplicationBuilder(args);
        var configurazione = builder.Configuration;
        builder.Services.AddSingleton(TimeProvider.System);
        builder.Services.AggiungiDati(configurazione);
        builder.Services.AggiungiAi(configurazione, builder.Environment.EnvironmentName);
        builder.Services.AggiungiNotifiche(configurazione, builder.Environment.EnvironmentName);
        builder.Services.AggiungiElaborazione(configurazione);
        builder.Services.AddHostedService(s => s.GetRequiredService<CicloCoda>());
        using var host = builder.Build();

        if (builder.Environment.IsDevelopment())
        {
            await EmulatoriLocali.Prepara(
                host.Services.GetRequiredService<CosmosClient>(),
                host.Services.GetRequiredService<BlobServiceClient>(),
                host.Services.GetRequiredService<QueueServiceClient>(),
                CancellationToken.None,
                configurazione["Cosmos:Database"] ?? SchemaDatabase.Nome,
                configurazione["File:Contenitore"] ?? ArchivioBlob.Contenitore,
                configurazione["Code:Nome"] ?? CodaAzure.Nome,
                configurazione["File:Esportazioni"] ?? ArchivioEsportazioni.Contenitore);
        }

        await host.RunAsync();
        return 0;
    }
}
