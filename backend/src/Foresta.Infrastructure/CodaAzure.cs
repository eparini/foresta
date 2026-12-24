using System.Text.Json;
using Azure.Storage.Queues;
using Foresta.Application;
using Foresta.Infrastructure.Cosmos;

namespace Foresta.Infrastructure;

/// <summary>Azure Storage Queue. Messaggi in chiaro, senza Base64.</summary>
public sealed class CodaAzure(QueueClient coda) : ICodaElaborazione
{
    public const string Nome = "elaborazione";

    public Task Accoda(LavoroContenuto lavoro, CancellationToken annulla) =>
        coda.SendMessageAsync(JsonSerializer.Serialize(lavoro, FormatoJson.Opzioni), annulla);
}
