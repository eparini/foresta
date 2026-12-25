package app.foresta.famiglia.notifiche

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.foresta.famiglia.ConDipendenze
import app.foresta.famiglia.Dipendenze
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.launch

/** Firebase lascia pochi secondi: qui non si chiama il server, lo fa [LavoroNotifica]. */
@SuppressLint("MissingFirebaseInstanceTokenRefresh") // I token sono deprecati: al loro posto c'è `onRegistered`.
class MessaggiFirebase : FirebaseMessagingService() {
    private val dipendenze: Dipendenze get() = (application as ConDipendenze).dipendenze

    override fun onRegistered(installationId: String) {
        dipendenze.operazioni.ambito.launch { dipendenze.ricezione.registra(installationId) }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        pianificaNotifica(this, Messaggio.da(message.data) ?: return, message.priority == RemoteMessage.PRIORITY_HIGH)
    }
}

/**
 * Un lavoro per notifica. Se il messaggio arriva di nuovo mentre il primo aspetta, o dopo che è finito, non
 * succede nulla: WorkManager ricorda i lavori finiti per almeno un giorno. Nei suoi dati vanno solo
 * identificativi.
 *
 * @param urgente come consiglia Firebase, solo se il messaggio è arrivato con priorità alta. Prima di
 * Android 12 un lavoro urgente vorrebbe una notifica sua: lì parte come gli altri.
 */
fun pianificaNotifica(contesto: Context, messaggio: Messaggio, urgente: Boolean) {
    val gestore = WorkManager.getInstance(contesto)
    val nome = "notifica-" + messaggio.notificaId
    if (gestore.getWorkInfosForUniqueWork(nome).get().isNotEmpty()) return
    val lavoro = OneTimeWorkRequestBuilder<LavoroNotifica>()
        .setInputData(workDataOf("tipo" to messaggio.tipo.canale, "notificaId" to messaggio.notificaId, "membroId" to messaggio.membroId))
    if (urgente && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) lavoro.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
    gestore.enqueueUniqueWork(nome, ExistingWorkPolicy.KEEP, lavoro.build())
}

class LavoroNotifica(contesto: Context, parametri: WorkerParameters, private val dipendenze: Dipendenze) :
    CoroutineWorker(contesto, parametri) {
    override suspend fun doWork(): Result {
        val dati = listOf("tipo", "notificaId", "membroId").associateWith { inputData.getString(it) }
        Messaggio.da(dati)?.let { dipendenze.ricezione.ricevi(it) }
        return Result.success()
    }
}
