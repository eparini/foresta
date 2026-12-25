package app.foresta.famiglia.caricamento

import android.content.Context
import android.content.pm.ServiceInfo
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import app.foresta.famiglia.Dipendenze
import app.foresta.famiglia.liste.LavoroListe
import app.foresta.famiglia.notifiche.LavoroNotifica
import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * F-ACQ-08. Un solo lavoro per tutta la coda, che sa da sola che cosa manca: qui non passano né nomi né
 * indirizzi, perché WorkManager li scriverebbe nel suo database.
 */
class LavoroCaricamenti(contesto: Context, parametri: WorkerParameters, private val dipendenze: Dipendenze) :
    CoroutineWorker(contesto, parametri) {
    override suspend fun doWork(): Result = coroutineScope {
        val primoPiano = launch { restaVivo() }
        try {
            if (dipendenze.caricamenti.carica()) dopo() else Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            dopo() // WorkManager scriverebbe nei log l'eccezione, che può contenere un indirizzo.
        } finally {
            primoPiano.cancel()
        }
    }

    /**
     * WorkManager allunga la pausa fino a cinque ore e non permette un tetto più basso. Arrivati al
     * nostro, al posto di questo lavoro se ne mette in fila un altro, che parte dopo [PAUSA_MASSIMA].
     */
    private fun dopo(): Result {
        val alTetto = AL_TETTO in tags || PAUSA.multipliedBy(runAttemptCount + 1L) >= PAUSA_MASSIMA
        if (!alTetto) return Result.retry()
        val prossimo = lavoroCaricamenti().addTag(AL_TETTO).setInitialDelay(PAUSA_MASSIMA).build()
        WorkManager.getInstance(applicationContext).enqueueUniqueWork(LAVORO_CARICAMENTI, ExistingWorkPolicy.APPEND_OR_REPLACE, prossimo)
        return Result.success()
    }

    /**
     * Quando nessuna schermata mostra più l'avanzamento, lo mostra una notifica che tiene viva l'app
     * (F-ACQ-13). Appena chiuso il pannello Android lo permette ancora. Se no il lavoro continua lo stesso,
     * con il tempo che gli resta, e si riprova quando l'app torna davanti.
     */
    private suspend fun restaVivo() {
        combine(dipendenze.notifiche.nascosto, dipendenze.notifiche.aperture, ::Pair).first { (nascosto, _) -> nascosto && inPrimoPiano() }
    }

    private suspend fun inPrimoPiano(): Boolean = try {
        setForeground(
            ForegroundInfo(Notifiche.AVANZAMENTO, dipendenze.notifiche.avanzamento(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC),
        )
        true
    } catch (_: IllegalStateException) {
        false // Avviato da Android con l'app chiusa: vedi sopra.
    }
}

/** I lavori hanno bisogno di ciò che dura quanto l'app. */
class FabbricaLavori(private val dipendenze: () -> Dipendenze) : WorkerFactory() {
    override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker? =
        when (workerClassName) {
            LavoroCaricamenti::class.java.name -> LavoroCaricamenti(appContext, workerParameters, dipendenze())
            LavoroNotifica::class.java.name -> LavoroNotifica(appContext, workerParameters, dipendenze())
            LavoroListe::class.java.name -> LavoroListe(appContext, workerParameters, dipendenze())
            else -> null
        }
}

const val LAVORO_CARICAMENTI = "caricamenti"
private val PAUSA: Duration = Duration.ofSeconds(30)

/** Quanto può tardare un file dopo un guasto lungo di Foresta, se nessuno riapre l'app. */
val PAUSA_MASSIMA: Duration = Duration.ofMinutes(30)
private const val AL_TETTO = "al tetto"

private fun lavoroCaricamenti() = OneTimeWorkRequestBuilder<LavoroCaricamenti>()
    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
    .setBackoffCriteria(BackoffPolicy.LINEAR, PAUSA)

/**
 * La pausa tra due giri cresce di [PAUSA] ogni volta fino a [PAUSA_MASSIMA], senza un numero massimo di giri.
 *
 * @param subito sostituisce il lavoro che aspettava, e la pausa ricomincia da capo: chi aggiunge un file o
 * riapre l'app non deve attendere. Se no quello che c'è già basta.
 */
fun pianificaCaricamenti(contesto: Context, subito: Boolean = true) {
    WorkManager.getInstance(contesto).enqueueUniqueWork(
        LAVORO_CARICAMENTI,
        if (subito) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
        lavoroCaricamenti().build(),
    )
}
