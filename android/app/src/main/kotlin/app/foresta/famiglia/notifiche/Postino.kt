package app.foresta.famiglia.notifiche

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging

/** Il servizio che consegna i messaggi. Le prove ne usano uno finto. */
interface Postino {
    /** L'identificativo arriva dopo, a [Ricezione.registra]. */
    fun iscrivi()

    /** Da quel momento a questa installazione non arriva più nulla, anche se il server non lo sa ancora. */
    fun disiscrivi()
}

/**
 * Firebase Cloud Messaging, con il Firebase Installation ID al posto dei token deprecati. Non si avvia da
 * solo (vedi il manifest): solo quando qualcuno è dentro. Senza `google-services.json` non fa nulla.
 */
class PostinoFirebase(private val contesto: Context) : Postino {
    // Un errore qui non serve a nessuno: si riprova alla prossima apertura.
    override fun iscrivi() {
        messaggi()?.register()
    }

    override fun disiscrivi() {
        messaggi()?.unregister()
    }

    private fun messaggi() = if (FirebaseApp.getApps(contesto).isEmpty()) null else FirebaseMessaging.getInstance()
}
