package app.foresta.famiglia.registrazione

import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.os.Bundle
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import app.foresta.famiglia.MainActivity

/**
 * F-ACQ-06: se chi registra può vedere che il microfono è acceso, nell'app o nella notifica.
 *
 * Va creato in `Application.onCreate`: dopo l'inizio di una schermata il conto resterebbe indietro per
 * sempre. Conta solo [MainActivity], che mostra la riga «Sto registrando»: il pannello di Condividi non l'ha.
 */
class Segno(private val contesto: Context) {
    private var schermate = 0

    init {
        (contesto.applicationContext as Application).registerActivityLifecycleCallbacks(
            object : Application.ActivityLifecycleCallbacks {
                override fun onActivityStarted(activity: Activity) {
                    if (activity is MainActivity) schermate++
                }
                override fun onActivityStopped(activity: Activity) {
                    if (activity is MainActivity) schermate--
                }
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
                override fun onActivityResumed(activity: Activity) = Unit
                override fun onActivityPaused(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) = Unit
            },
        )
    }

    /**
     * Vero se la persona usa un'altra app e la notifica non si vede. A schermo spento, o acceso ma
     * bloccato [A], non sta usando un'altra app: se poi sblocca il telefono altrove, da lì è vero.
     */
    fun nascosto(): Boolean = schermate <= 0 &&
        contesto.getSystemService(PowerManager::class.java).isInteractive &&
        !contesto.getSystemService(KeyguardManager::class.java).isKeyguardLocked &&
        !notificaVisibile()

    /** Da Android 14 si può anche scartare. */
    private fun notificaVisibile(): Boolean {
        val notifiche = NotificationManagerCompat.from(contesto)
        return notifiche.areNotificationsEnabled() &&
            notifiche.getNotificationChannelCompat(ServizioRegistrazione.CANALE)?.importance != NotificationManager.IMPORTANCE_NONE &&
            notifiche.activeNotifications.any { it.id == ServizioRegistrazione.NOTIFICA }
    }
}
