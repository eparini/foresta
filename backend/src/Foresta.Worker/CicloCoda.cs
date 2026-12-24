using System.Diagnostics;
using Foresta.Application;

namespace Foresta.Worker;

/// <summary>
/// Prende i messaggi dalla coda uno per volta, ne tratta `inParallelo` insieme e decide che cosa farne
/// secondo l'esito. Nei log solo identificativi, durate, costi e tipi di errore (SPEC 11).
/// </summary>
public sealed class CicloCoda(
    ICodaLavori coda, Elaboratore elaboratore, ImpostazioniElaborazione impostazioni, ILogger<CicloCoda> log, int inParallelo) : BackgroundService
{
    private static readonly TimeSpan CodaVuota = TimeSpan.FromSeconds(3);
    private static readonly TimeSpan CodaGuasta = TimeSpan.FromSeconds(15);

    /// <summary>
    /// Dopo tante consegne finite con un'eccezione il messaggio va tra gli errori. Il contenuto non si
    /// perde: se è ancora fermo lo riaccoda il job.
    /// </summary>
    private const int MassimoConsegne = 10;

    protected override Task ExecuteAsync(CancellationToken stoppingToken) =>
        Task.WhenAll(Enumerable.Range(0, inParallelo).Select(_ => Consuma(stoppingToken)));

    private async Task Consuma(CancellationToken annulla)
    {
        // Senza, un ciclo che trova subito messaggi bloccherebbe l'avvio.
        await Task.Yield();
        while (!annulla.IsCancellationRequested)
        {
            try
            {
                if (!await TrattaProssimo(annulla))
                {
                    await Task.Delay(CodaVuota, annulla);
                }
            }
            catch (OperationCanceledException) when (annulla.IsCancellationRequested)
            {
                return;
            }
            catch (Exception e)
            {
                log.LogError("Coda non disponibile: {Errore}", e.GetType().Name);
                await Task.Delay(CodaGuasta, annulla).ConfigureAwait(ConfigureAwaitOptions.SuppressThrowing);
            }
        }
    }

    /// <summary>Falso se la coda è vuota.</summary>
    public async Task<bool> TrattaProssimo(CancellationToken annulla)
    {
        if (await coda.Ricevi(impostazioni.MessaggioNascosto, annulla) is not { } messaggio)
        {
            return false;
        }

        if (messaggio.Lavoro is not { } lavoro)
        {
            log.LogError("Messaggio {MessaggioId} non valido", messaggio.Id);
            await coda.MettiTraGliErrori(messaggio, CancellationToken.None);
            return true;
        }

        var inizio = Stopwatch.GetTimestamp();
        EsitoLavoro esito;
        try
        {
            esito = await elaboratore.Elabora(lavoro, annulla);
        }
        catch (Exception e) when (!annulla.IsCancellationRequested)
        {
            // L'esito non è stato salvato, per esempio per un guasto del database.
            log.LogError("Contenuto {ContenutoId}: esito non salvato, {Errore}", lavoro.ContenutoId, e.GetType().Name);
            if (messaggio.Consegne >= MassimoConsegne)
            {
                await coda.MettiTraGliErrori(messaggio, CancellationToken.None);
            }

            return true;
        }

        var livello = esito.Tipo switch
        {
            TipoEsito.Fallito => LogLevel.Error,
            TipoEsito.DaRiprovare => LogLevel.Warning,
            _ => LogLevel.Information,
        };
        log.Log(
            livello,
            "Contenuto {ContenutoId}: {Esito} {Stato} {Causa} in {Millisecondi} ms, {MicroEuro} milionesimi di euro, {MicroEuroPossibili} possibili, senza anteprima: {SenzaAnteprima}",
            lavoro.ContenutoId, esito.Tipo, esito.Stato, esito.Causa, (long)Stopwatch.GetElapsedTime(inizio).TotalMilliseconds, esito.Costo, esito.CostoPossibile, esito.SenzaAnteprima ?? "no");

        await (esito.Tipo switch
        {
            TipoEsito.Fallito => coda.MettiTraGliErrori(messaggio, CancellationToken.None),
            TipoEsito.DaRiprovare or TipoEsito.InCarico => coda.Rimanda(messaggio, esito.Fra!.Value, CancellationToken.None),
            _ => coda.Elimina(messaggio, CancellationToken.None),
        });
        return true;
    }
}
