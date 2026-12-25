package app.foresta.famiglia.registrazione

import android.app.ActivityManager
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.foresta.famiglia.ConDipendenze
import app.foresta.famiglia.MainActivity
import app.foresta.famiglia.R
import app.foresta.famiglia.Verso
import app.foresta.famiglia.caricamento.CondividiActivity
import app.foresta.famiglia.caricamento.PERMESSO_NOTIFICHE
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * F-ACQ-06. Con lo schermo spento Android toglie il microfono a chi non ha un servizio in primo piano
 * di questo tipo, che può partire solo con l'app davanti. Non registra lui: segue [NoteVocali], e
 * finisce con la nota.
 */
class ServizioRegistrazione : Service() {
    private val ambito = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var segue: Job? = null

    override fun onBind(intento: Intent?): IBinder? = null

    override fun onStartCommand(intento: Intent?, flags: Int, startId: Int): Int {
        val note = (application as ConDipendenze).dipendenze.noteVocali
        canale()
        try {
            // Anche se intanto la nota è finita: Android lo pretende da chi è partito così.
            ServiceCompat.startForeground(this, NOTIFICA, notifica(note.nota.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (_: RuntimeException) { // L'app non è più davanti, o il permesso è stato tolto: si registra finché Android lascia.
            stopSelf(startId)
            return START_NOT_STICKY
        }
        segue?.cancel()
        segue = ambito.launch {
            note.nota.map { nota -> nota?.takeIf { it.fase != Fase.FINITA }?.let { it.fase to it.restano } }.distinctUntilChanged().collect { detto ->
                if (detto == null) {
                    ServiceCompat.stopForeground(this@ServizioRegistrazione, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf(startId)
                } else if (ContextCompat.checkSelfPermission(this@ServizioRegistrazione, PERMESSO_NOTIFICHE) == PackageManager.PERMISSION_GRANTED) {
                    NotificationManagerCompat.from(this@ServizioRegistrazione).notify(NOTIFICA, notifica(note.nota.value))
                }
            }
        }
        return START_NOT_STICKY
    }

    /** Chi toglie Foresta dalle app recenti non si aspetta che continui ad ascoltare. Finita la nota, finisce anche il servizio. */
    override fun onTaskRemoved(intento: Intent?) {
        // Il pannello di Condividi non sta tra le recenti, e Android può toglierlo da solo: se la schermata
        // da cui si registra c'è ancora, non l'ha tolta nessuno.
        val pannello = intento?.component?.className == CondividiActivity::class.java.name
        val rimaste = getSystemService(ActivityManager::class.java).appTasks.map { it.taskInfo?.baseIntent?.component?.className }
        if (pannello && MainActivity::class.java.name in rimaste) return
        (application as ConDipendenze).dipendenze.noteVocali.lascia()
    }

    override fun onDestroy() {
        ambito.cancel()
        super.onDestroy()
    }

    private fun canale() = NotificationManagerCompat.from(this).createNotificationChannel(
        NotificationChannelCompat.Builder(CANALE, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(getString(R.string.nota_vocale))
            .setDescription(getString(R.string.canale_registrazione_testo))
            .setShowBadge(false)
            .build(),
    )

    private fun notifica(nota: NotaInCorso?): Notification {
        val apri = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java).setAction(Verso.AZIONE_REGISTRA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val restano = nota?.restano
        return NotificationCompat.Builder(this, CANALE)
            .setSmallIcon(R.drawable.ic_stat_foresta)
            .setColor(getColor(R.color.bosco))
            .setContentTitle(getString(if (nota?.fase == Fase.PAUSA) R.string.registra_notifica_pausa else R.string.registra_notifica))
            .setContentText(if (restano == null) getString(R.string.registra_notifica_testo) else resources.getQuantityString(R.plurals.registra_restano, restano, restano))
            .setContentIntent(apri)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        /** Diversa da quelle dei caricamenti. */
        const val NOTIFICA = 20
        const val CANALE = "registrazione"

        /** Se Android non lo permette la nota va avanti lo stesso, finché l'app è davanti. */
        fun avvia(contesto: Context) = try {
            ContextCompat.startForegroundService(contesto, Intent(contesto, ServizioRegistrazione::class.java))
        } catch (_: IllegalStateException) {
        }
    }
}
