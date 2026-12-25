package app.foresta.famiglia.liste

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.foresta.dati.ErroreForesta
import app.foresta.famiglia.Dipendenze
import java.time.Duration
import kotlinx.coroutines.CancellationException

/** F-LIS-05: manda le modifiche in attesa anche ad app chiusa. Che cosa manca lo sanno le liste: qui non passa niente. */
class LavoroListe(contesto: Context, parametri: WorkerParameters, private val dipendenze: Dipendenze) : CoroutineWorker(contesto, parametri) {
    override suspend fun doWork(): Result = try {
        val foresta = dipendenze.foresta
        foresta.avvia()
        if (foresta.liste.invia(foresta.turno)) Result.success() else Result.retry()
    } catch (e: CancellationException) {
        throw e
    } catch (_: ErroreForesta.SessioneFinita) {
        Result.success() // Ciò che aspetta riparte quando rientra chi l'ha fatto.
    } catch (_: Exception) {
        Result.retry() // WorkManager scriverebbe nei log l'eccezione.
    }
}

const val LAVORO_LISTE = "liste"

/** Prima prova chi ha l'app aperta: il lavoro serve se si chiude, o se la rete torna dopo. */
private val MARGINE: Duration = Duration.ofSeconds(10)

fun pianificaListe(contesto: Context) {
    WorkManager.getInstance(contesto).enqueueUniqueWork(
        LAVORO_LISTE,
        ExistingWorkPolicy.REPLACE,
        OneTimeWorkRequestBuilder<LavoroListe>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.LINEAR, Duration.ofSeconds(30))
            .setInitialDelay(MARGINE)
            .build(),
    )
}
