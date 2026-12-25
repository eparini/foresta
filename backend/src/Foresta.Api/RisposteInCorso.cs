using System.Collections.Concurrent;
using System.Diagnostics;
using System.Threading.Channels;
using Foresta.Application;
using Foresta.Domain;

namespace Foresta.Api;

/// <summary>
/// Le risposte che questa istanza sta preparando. Vivono fuori dalla richiesta: se l'app se ne va, finiscono e si
/// salvano lo stesso (F-CHA-02).
/// </summary>
internal sealed class RisposteInCorso(
    ServizioConversazioni conversazioni, MotoreChat motore, ImpostazioniChat impostazioni, IHostApplicationLifetime vita, ILogger<RisposteInCorso> log)
    : IHostedLifecycleService, IDisposable
{
    private readonly ConcurrentDictionary<Task, bool> inCorso = new();
    private readonly CancellationTokenSource spegnimento = new();
    private volatile bool chiuso;

    /// <summary>Gli eventi della risposta. Un errore precedente all'inizio è un'eccezione.</summary>
    public async Task<ChannelReader<EventoChat>> Avvia(Chiamante chi, string conversazioneId, ChiaveRichiesta richiesta, string testo, CancellationToken annulla)
    {
        // Una domanda salvata deve sempre avere chi risponde, anche se l'app chiude la connessione proprio adesso.
        annulla.ThrowIfCancellationRequested();
        var accolta = await conversazioni.Accogli(chi, conversazioneId, richiesta, testo, async () =>
        {
            if (chiuso || vita.ApplicationStopping.IsCancellationRequested)
            {
                throw new RegolaViolata("chat_non_disponibile");
            }

            await motore.Ammetti(chi, testo, CancellationToken.None);
        }, CancellationToken.None);

        // Senza limite: chi scrive non aspetta mai un'app lenta. Una risposta è comunque breve.
        var eventi = Channel.CreateUnbounded<EventoChat>(new UnboundedChannelOptions { SingleReader = true, SingleWriter = true });
        var lavoro = Task.Run(() => Prepara(chi, accolta, eventi.Writer), CancellationToken.None);
        inCorso.TryAdd(lavoro, true);
        _ = lavoro.ContinueWith(finito => inCorso.TryRemove(finito, out _), CancellationToken.None, TaskContinuationOptions.ExecuteSynchronously, TaskScheduler.Default);
        return eventi.Reader;
    }

    private async Task Prepara(Chiamante chi, DomandaAccolta accolta, ChannelWriter<EventoChat> eventi)
    {
        var inizio = Stopwatch.GetTimestamp();
        try
        {
            var esito = await motore.Rispondi(chi, accolta, e => eventi.TryWrite(e), spegnimento.Token);
            if (!accolta.Ripetuta)
            {
                // Mai domande, risposte o parametri degli strumenti (SPEC 11).
                log.LogInformation(
                    "Chat {ConversazioneId} {RispostaId}: {Codice} {Motivo} in {Durata} ms, {Giri} giri, {Strumenti} strumenti ({Rifiutati} rifiutati), {Token} token, "
                    + "costo {Costo} (+{Possibile} possibile), {Letti} letti, {VociLette} voci lette, {Fonti} fonti ({FontiScartate} scartate), {Voci} voci ({VociScartate} scartate), evidenza scartata {EvidenzaScartata}, {Azioni} azioni ({DaConfermare} da confermare)",
                    accolta.Risposta.ConversazioneId, accolta.Risposta.Id, esito.Codice ?? "completa", esito.Motivo ?? "-", (long)Stopwatch.GetElapsedTime(inizio).TotalMilliseconds,
                    esito.Giri, esito.Strumenti, esito.StrumentiRifiutati, esito.Token, esito.Costo, esito.CostoPossibile, esito.Letti, esito.VociLette, esito.Fonti, esito.FontiScartate, esito.Voci, esito.VociScartate,
                    esito.EvidenzaScartata, esito.Azioni, esito.DaConfermare);
            }
        }
        catch (Exception e)
        {
            eventi.TryWrite(new EventoChat.Errore("errore_interno"));
            log.LogError("Chat {RispostaId}: {Tipo}\n{Posizione}", accolta.Risposta.Id, e.GetType().Name, e.StackTrace);
        }
        finally
        {
            eventi.TryComplete();
        }
    }

    public Task StartAsync(CancellationToken cancellationToken) => Task.CompletedTask;

    public Task StartingAsync(CancellationToken cancellationToken) => Task.CompletedTask;

    public Task StartedAsync(CancellationToken cancellationToken) => Task.CompletedTask;

    /// <summary>
    /// Prima che il server chiuda le connessioni: chi sta ricevendo una risposta fa in tempo a leggerla. Quelle
    /// ancora in corso dopo l'attesa si interrompono e si salvano come errore, senza aspettare che scadano.
    /// </summary>
    public async Task StoppingAsync(CancellationToken cancellationToken)
    {
        chiuso = true;
        await Task.WhenAny(Tutte(), Task.Delay(impostazioni.Spegnimento, cancellationToken));
        await spegnimento.CancelAsync();
        await Task.WhenAny(Tutte(), Task.Delay(TimeSpan.FromSeconds(5), CancellationToken.None));
    }

    public Task StopAsync(CancellationToken cancellationToken) => Task.CompletedTask;

    public Task StoppedAsync(CancellationToken cancellationToken) => Task.CompletedTask;

    public void Dispose() => spegnimento.Dispose();

    private Task Tutte() => Task.WhenAll(inCorso.Keys);
}
