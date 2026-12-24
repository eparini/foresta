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
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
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
            if (dipendenze.caricamenti.carica()) Result.retry() else Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.retry() // WorkManager scriverebbe nei log l'eccezione, che può contenere un indirizzo.
        } finally {
            primoPiano.cancel()
        }
    }

    /**
     * Quando nessuna schermata mostra più l'avanzamento, lo mostra una notifica che tiene viva l'app
     * (F-ACQ-13). Appena chiuso il pannello Android lo permette ancora. Se no il lavoro continua lo stesso,
     * con il tempo che gli resta, e poi riprende.
     */
    private suspend fun restaVivo() {
        dipendenze.notifiche.nascosto.first { it }
        try {
            setForeground(
                ForegroundInfo(Notifiche.AVANZAMENTO, dipendenze.notifiche.avanzamento(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC),
            )
        } catch (_: IllegalStateException) {
            // Avviato da Android con l'app chiusa: vedi sopra.
        }
    }
}

/** I lavori hanno bisogno di ciò che dura quanto l'app. */
class FabbricaLavori(private val dipendenze: () -> Dipendenze) : WorkerFactory() {
    override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker? =
        if (workerClassName == LavoroCaricamenti::class.java.name) {
            LavoroCaricamenti(appContext, workerParameters, dipendenze())
        } else {
            null
        }
}

const val LAVORO_CARICAMENTI = "caricamenti"

/** Sostituisce quello che aspettava: chi aggiunge un file o riapre l'app non deve attendere la fine di una pausa. */
fun pianificaCaricamenti(contesto: Context) {
    val lavoro = OneTimeWorkRequestBuilder<LavoroCaricamenti>()
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
        .build()
    WorkManager.getInstance(contesto).enqueueUniqueWork(LAVORO_CARICAMENTI, ExistingWorkPolicy.REPLACE, lavoro)
}
