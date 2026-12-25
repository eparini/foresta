using System.Text.Json;
using Azure;
using Azure.Storage.Queues;
using Azure.Storage.Queues.Models;
using Foresta.Application;
using Foresta.Domain;
using Foresta.Infrastructure.Cosmos;

namespace Foresta.Infrastructure;

/// <summary>Azure Storage Queue. Messaggi in chiaro, senza Base64.</summary>
public sealed class CodaAzure(QueueServiceClient servizio, string nome = CodaAzure.Nome) : ICodaElaborazione, ICodaNotifiche, ICodaNuclei, ICodaLavori
{
    public const string Nome = "elaborazione";

    /// <summary>
    /// [A] Un messaggio non può restare nascosto per più di 7 giorni né oltre la sua scadenza, che è di 7 giorni. Se
    /// ricompare presto, chi lo riceve lo rimanda ancora.
    /// </summary>
    private static readonly TimeSpan NascostoMassimo = TimeSpan.FromDays(1);

    private readonly QueueClient coda = servizio.GetQueueClient(nome);
    private readonly QueueClient errori = servizio.GetQueueClient(Errori(nome));

    /// <summary>Coda separata dei messaggi falliti (SPEC 8.1). La crea il deploy, come la principale.</summary>
    public static string Errori(string nome) => $"{nome}-errori";

    public Task Accoda(LavoroContenuto lavoro, CancellationToken annulla) =>
        coda.SendMessageAsync(JsonSerializer.Serialize(lavoro, FormatoJson.Opzioni), annulla);

    public Task Accoda(LavoroNotifica lavoro, TimeSpan fra, CancellationToken annulla) =>
        coda.SendMessageAsync(JsonSerializer.Serialize(lavoro, FormatoJson.Opzioni), visibilityTimeout: fra, cancellationToken: annulla);

    public Task Accoda(LavoroEsportazione lavoro, CancellationToken annulla) =>
        coda.SendMessageAsync(JsonSerializer.Serialize(lavoro, FormatoJson.Opzioni), annulla);

    public Task Accoda(LavoroEliminazione lavoro, CancellationToken annulla) =>
        coda.SendMessageAsync(JsonSerializer.Serialize(lavoro, FormatoJson.Opzioni), annulla);

    public async Task<MessaggioLavoro?> Ricevi(TimeSpan nascosto, CancellationToken annulla)
    {
        QueueMessage? messaggio = await coda.ReceiveMessageAsync(nascosto, annulla);
        return messaggio is null
            ? null
            : new MessaggioLavoro(
                messaggio.MessageId, messaggio.PopReceipt, messaggio.DequeueCount, messaggio.Body.ToString(),
                Leggi<LavoroContenuto>(messaggio.Body, l => Identificativo.Valido(l.FamigliaId) && Identificativo.Valido(l.ContenutoId)),
                Leggi<LavoroNotifica>(messaggio.Body, l => Identificativo.Valido(l.FamigliaId) && Identificativo.Valido(l.NotificaId)),
                Leggi<LavoroEsportazione>(messaggio.Body, l => Identificativo.Valido(l.FamigliaId) && Identificativo.Valido(l.EsportazioneId)),
                Leggi<LavoroEliminazione>(messaggio.Body, l => Identificativo.Valido(l.NucleoEliminatoId)));
    }

    public Task Elimina(MessaggioLavoro messaggio, CancellationToken annulla) =>
        SeAncoraNostro(() => coda.DeleteMessageAsync(messaggio.Id, messaggio.Ricevuta, annulla));

    public Task Rimanda(MessaggioLavoro messaggio, TimeSpan fra, CancellationToken annulla) =>
        SeAncoraNostro(() => coda.UpdateMessageAsync(messaggio.Id, messaggio.Ricevuta, visibilityTimeout: fra < NascostoMassimo ? fra : NascostoMassimo, cancellationToken: annulla));

    /// <summary>Le consegne le conta il servizio e non si azzerano: serve un messaggio nuovo.</summary>
    public async Task Rimetti(MessaggioLavoro messaggio, TimeSpan fra, CancellationToken annulla)
    {
        await coda.SendMessageAsync(messaggio.Testo, visibilityTimeout: fra, cancellationToken: annulla);
        await Elimina(messaggio, annulla);
    }

    /// <summary>Prima si copia e poi si elimina: interrotto a metà lascia un doppione, non una perdita.</summary>
    public async Task MettiTraGliErrori(MessaggioLavoro messaggio, CancellationToken annulla)
    {
        await errori.SendMessageAsync(messaggio.Testo, annulla);
        await Elimina(messaggio, annulla);
    }

    private static T? Leggi<T>(BinaryData corpo, Func<T, bool> valido) where T : class
    {
        try
        {
            return JsonSerializer.Deserialize<T>(corpo, FormatoJson.Opzioni) is { } lavoro && valido(lavoro) ? lavoro : null;
        }
        catch (JsonException)
        {
            return null;
        }
    }

    /// <summary>Tornato visibile, il messaggio può essere già di un altro worker: se ne occupa lui.</summary>
    private static async Task SeAncoraNostro(Func<Task> azione)
    {
        try
        {
            await azione();
        }
        catch (RequestFailedException e) when (e.Status == 404 || e.ErrorCode == QueueErrorCode.PopReceiptMismatch)
        {
            // Vedi sopra.
        }
    }
}
