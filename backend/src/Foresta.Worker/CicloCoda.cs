using System.Diagnostics;
using Foresta.Application;

namespace Foresta.Worker;

/// <summary>
/// Prende i messaggi dalla coda uno per volta, ne tratta `inParallelo` insieme e decide che cosa farne
/// secondo l'esito. Nei log solo identificativi, durate, costi e tipi di errore (SPEC 11).
/// </summary>
public sealed class CicloCoda(
    ICodaLavori coda, Elaboratore elaboratore, Indicizzatore indicizzatore, Consegna consegna,
    Esportatore esportatore, ServizioEliminazione eliminazione, ImpostazioniElaborazione impostazioni, ILogger<CicloCoda> log, int inParallelo) : BackgroundService
{
    /// <summary>Uno per indici, notifiche, esportazioni ed eliminazioni e uno che resta sempre alla catalogazione. Con meno il worker non parte.</summary>
    public const int MinimoInParallelo = 2;

    /// <summary>[A] Dopo un'eliminazione interrotta da un guasto.</summary>
    private static readonly TimeSpan DopoGuasto = TimeSpan.FromMinutes(1);

    /// <summary>[A] Quando ripassa chi trova occupati i posti di indici e notifiche.</summary>
    private static readonly TimeSpan PostiOccupati = TimeSpan.FromSeconds(15);

    private static readonly TimeSpan CodaVuota = TimeSpan.FromSeconds(3);
    private static readonly TimeSpan CodaGuasta = TimeSpan.FromSeconds(15);

    /// <summary>
    /// Dopo tante consegne finite con un'eccezione il messaggio va tra gli errori. Il contenuto non si
    /// perde: se è ancora fermo lo riaccoda il job.
    /// </summary>
    private const int MassimoConsegne = 10;

    private readonly int posti = inParallelo >= MinimoInParallelo ? inParallelo
        : throw new InvalidOperationException($"Worker:InParallelo: almeno {MinimoInParallelo}, o indici, notifiche ed esportazioni fermerebbero la catalogazione");

    /// <summary>
    /// Frammenti, vettori, notifiche, esportazioni ed eliminazioni usano la stessa coda, ma insieme mai tutti i posti: anche con un servizio bloccato,
    /// molti contenuti da riallineare o molte notifiche da inviare, un documento nuovo trova subito chi lo elabora.
    /// </summary>
    private readonly SemaphoreSlim secondari = new(Math.Max(MinimoInParallelo, inParallelo) - 1);

    protected override Task ExecuteAsync(CancellationToken stoppingToken) =>
        Task.WhenAll(Enumerable.Range(0, posti).Select(_ => Consuma(stoppingToken)));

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

        if (messaggio is not { Notifica: null, Esportazione: null, Eliminazione: null })
        {
            if (!secondari.Wait(0, CancellationToken.None))
            {
                await coda.Rimetti(messaggio, PostiOccupati, CancellationToken.None);
                return true;
            }

            try
            {
                await Secondario(messaggio, annulla);
            }
            finally
            {
                secondari.Release();
            }

            return true;
        }

        if (messaggio.Lavoro is not { } lavoro)
        {
            log.LogError("Messaggio {MessaggioId} non valido", messaggio.Id);
            await coda.MettiTraGliErrori(messaggio, CancellationToken.None);
            return true;
        }

        if (await NucleoEliminato(messaggio, lavoro.FamigliaId, annulla))
        {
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

            // Capita a ogni messaggio che serve solo all'indice, anche più volte.
            TipoEsito.Superato => LogLevel.Debug,
            _ => LogLevel.Information,
        };
        log.Log(
            livello,
            "Contenuto {ContenutoId}: {Esito} {Stato} {Causa} in {Millisecondi} ms, {MicroEuro} milionesimi di euro, {MicroEuroPossibili} possibili, senza anteprima: {SenzaAnteprima}, proposte da allineare: {SenzaProposte}, senza annuncio: {SenzaAnnuncio}",
            lavoro.ContenutoId, esito.Tipo, esito.Stato, esito.Causa, (long)Stopwatch.GetElapsedTime(inizio).TotalMilliseconds, esito.Costo, esito.CostoPossibile, esito.SenzaAnteprima ?? "no", esito.SenzaProposte ?? "no", esito.SenzaAnnuncio ?? "no");

        if (esito.Tipo is TipoEsito.DaRiprovare or TipoEsito.InCarico)
        {
            await Rimanda(messaggio, esito.Fra!.Value, esito.Tipo == TipoEsito.InCarico);
            return true;
        }

        // Il contenuto è già salvato: da qui in poi un guasto non ne cambia lo stato (SPEC 8.1, passo 9).
        if (!secondari.Wait(0, CancellationToken.None))
        {
            // Per un contenuto finito in errore il messaggio è già servito: ci pensa il job.
            await (esito.Tipo == TipoEsito.Fallito
                ? coda.MettiTraGliErrori(messaggio, CancellationToken.None)
                : coda.Rimetti(messaggio, PostiOccupati, CancellationToken.None));
            return true;
        }

        EsitoIndice? indice;
        try
        {
            indice = await Allinea(lavoro, annulla);
        }
        finally
        {
            secondari.Release();
        }

        await (esito.Tipo == TipoEsito.Fallito ? coda.MettiTraGliErrori(messaggio, CancellationToken.None)
            : indice?.Fra is { } fra ? Rimanda(messaggio, fra)
            : coda.Elimina(messaggio, CancellationToken.None));
        return true;
    }

    /// <summary>Quando riprendere è già salvato: oltre <see cref="Rinvii.Massimo"/> ci pensa il job, e il worker si può spegnere.</summary>
    /// <param name="resta">
    /// Aspetta comunque in coda, un tratto per volta: un altro ci sta lavorando e il worker si spegnerebbe a metà, o il job
    /// arriverebbe tardi.
    /// </param>
    private Task Rimanda(MessaggioLavoro messaggio, TimeSpan fra, bool resta = false) =>
        Rinvii.InCoda(fra) ? coda.Rimanda(messaggio, fra, CancellationToken.None)
            : resta ? coda.Rimanda(messaggio, Rinvii.Massimo, CancellationToken.None)
            : coda.Elimina(messaggio, CancellationToken.None);

    /// <summary>F-ESP-02: per un nucleo eliminato non si spende e non si scrive più nulla.</summary>
    private async Task<bool> NucleoEliminato(MessaggioLavoro messaggio, string famigliaId, CancellationToken annulla)
    {
        if (!await eliminazione.Eliminato(famigliaId, annulla))
        {
            return false;
        }

        await coda.Elimina(messaggio, CancellationToken.None);
        return true;
    }

    private async Task Secondario(MessaggioLavoro messaggio, CancellationToken annulla)
    {
        if (messaggio.Eliminazione is { } daEliminare)
        {
            await Elimina(messaggio, daEliminare, annulla);
        }
        else if (await NucleoEliminato(messaggio, (messaggio.Notifica?.FamigliaId ?? messaggio.Esportazione?.FamigliaId)!, annulla))
        {
            // Non c'è altro da fare.
        }
        else if (messaggio.Notifica is { } notifica)
        {
            await Consegna(messaggio, notifica, annulla);
        }
        else
        {
            await Esporta(messaggio, messaggio.Esportazione!, annulla);
        }
    }

    /// <summary>Se si interrompe riprende da ciò che resta. Se il messaggio si perde ci pensa il job, che ripassa comunque.</summary>
    private async Task Elimina(MessaggioLavoro messaggio, LavoroEliminazione lavoro, CancellationToken annulla)
    {
        var inizio = Stopwatch.GetTimestamp();
        try
        {
            var esito = await eliminazione.Completa(lavoro.NucleoEliminatoId, annulla);
            log.LogInformation(
                "Nucleo {FamigliaId} eliminato: {Documenti} documenti in {Millisecondi} ms", lavoro.NucleoEliminatoId, esito?.Documenti ?? 0, (long)Stopwatch.GetElapsedTime(inizio).TotalMilliseconds);
            await coda.Elimina(messaggio, CancellationToken.None);
        }
        catch (Exception e) when (!annulla.IsCancellationRequested)
        {
            log.LogError("Eliminazione del nucleo {FamigliaId} da riprendere: {Errore}", lavoro.NucleoEliminatoId, e.GetType().Name);
            await (messaggio.Consegne >= MassimoConsegne
                ? coda.MettiTraGliErrori(messaggio, CancellationToken.None)
                : coda.Rimanda(messaggio, DopoGuasto, CancellationToken.None));
        }
    }

    /// <summary>Se l'esito non si salva il messaggio ricompare da solo, e se si perde ci pensa il job.</summary>
    private async Task Esporta(MessaggioLavoro messaggio, LavoroEsportazione lavoro, CancellationToken annulla)
    {
        var inizio = Stopwatch.GetTimestamp();
        EsitoEsportazione esito;
        try
        {
            esito = await esportatore.Prepara(lavoro, annulla);
        }
        catch (Exception e) when (!annulla.IsCancellationRequested)
        {
            log.LogError("Esportazione {EsportazioneId}: esito non salvato, {Errore}", lavoro.EsportazioneId, e.GetType().Name);
            if (messaggio.Consegne >= MassimoConsegne)
            {
                await coda.MettiTraGliErrori(messaggio, CancellationToken.None);
            }

            return;
        }

        log.Log(
            esito.Tipo switch
            {
                TipoEsitoEsportazione.Fallita => LogLevel.Error,
                TipoEsitoEsportazione.DaRiprovare => LogLevel.Warning,
                TipoEsitoEsportazione.Pronta => LogLevel.Information,
                _ => LogLevel.Debug,
            },
            "Esportazione {EsportazioneId}: {Esito} {Causa}, {File} file, {Mancanti} mancanti, {Byte} byte in {Millisecondi} ms",
            lavoro.EsportazioneId, esito.Tipo, esito.Causa, esito.File, esito.Mancanti, esito.Byte, (long)Stopwatch.GetElapsedTime(inizio).TotalMilliseconds);
        await (esito.Fra is { } fra ? Rimanda(messaggio, fra, esito.Tipo == TipoEsitoEsportazione.InCarico)
            : esito.Tipo == TipoEsitoEsportazione.Fallita ? coda.MettiTraGliErrori(messaggio, CancellationToken.None)
            : coda.Elimina(messaggio, CancellationToken.None));
    }

    /// <summary>Se l'esito non si salva il messaggio ricompare da solo, e se si perde ci pensa il job.</summary>
    private async Task Consegna(MessaggioLavoro messaggio, LavoroNotifica lavoro, CancellationToken annulla)
    {
        EsitoConsegna esito;
        try
        {
            esito = await consegna.Invia(lavoro, annulla);
        }
        catch (Exception e) when (!annulla.IsCancellationRequested)
        {
            log.LogError("Notifica {NotificaId}: esito non salvato, {Errore}", lavoro.NotificaId, e.GetType().Name);
            if (messaggio.Consegne >= MassimoConsegne)
            {
                await coda.MettiTraGliErrori(messaggio, CancellationToken.None);
            }

            return;
        }

        log.Log(
            esito.Tipo switch
            {
                TipoConsegna.Fallita => LogLevel.Error,
                TipoConsegna.DaRiprovare => LogLevel.Warning,
                TipoConsegna.Conclusa => LogLevel.Information,
                _ => LogLevel.Debug,
            },
            "Notifica {NotificaId}: {Esito} {Causa}, {Inviati} telefoni avvisati", lavoro.NotificaId, esito.Tipo, esito.Causa, esito.Inviati);
        await (esito.Fra is { } fra ? Rimanda(messaggio, fra, esito.Resta)
            : esito.Tipo == TipoConsegna.Fallita ? coda.MettiTraGliErrori(messaggio, CancellationToken.None)
            : coda.Elimina(messaggio, CancellationToken.None));
    }

    /// <summary>Nullo se non è riuscito nemmeno a salvare l'esito: ci riprova il job.</summary>
    private async Task<EsitoIndice?> Allinea(LavoroContenuto lavoro, CancellationToken annulla)
    {
        var inizio = Stopwatch.GetTimestamp();
        try
        {
            var esito = await indicizzatore.Allinea(lavoro, annulla);
            if (esito.Tipo != TipoIndice.NonServe)
            {
                log.Log(
                    esito.Tipo is TipoIndice.DaRiprovare or TipoIndice.Rifiutato ? LogLevel.Warning : LogLevel.Information,
                    "Indice di {ContenutoId}: {Esito} {Causa}, {Frammenti} frammenti e {Vettori} vettori in {Millisecondi} ms, {MicroEuro} milionesimi di euro, {MicroEuroPossibili} possibili",
                    lavoro.ContenutoId, esito.Tipo, esito.Causa, esito.Frammenti, esito.Vettori, (long)Stopwatch.GetElapsedTime(inizio).TotalMilliseconds, esito.Costo, esito.CostoPossibile);
            }

            return esito;
        }
        catch (Exception e)
        {
            log.LogError("Indice di {ContenutoId}: esito non salvato, {Errore}", lavoro.ContenutoId, e.GetType().Name);
            return null;
        }
    }
}
