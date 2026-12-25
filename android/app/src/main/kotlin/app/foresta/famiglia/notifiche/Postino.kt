package app.foresta.famiglia.notifiche

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/** Il servizio che consegna i messaggi. Le prove ne usano uno finto. */
interface Postino {
    /** L'identificativo arriva dopo, a [Ricezione.registra]. */
    fun iscrivi()

    /**
     * Dopo, a questa installazione non arriva più nulla, anche se il server non lo sa ancora.
     *
     * @return falso se non è riuscita, per esempio senza rete: allora non è cambiato nulla.
     */
    suspend fun disiscrivi(): Boolean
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

    /**
     * Senza un limite di attesa: scaduto quello, una disiscrizione ancora in corso potrebbe togliere chi intanto
     * è entrato. Se Google non rispondesse mai, si riparte dal prossimo avvio dell'app.
     */
    override suspend fun disiscrivi(): Boolean = suspendCancellableCoroutine { attesa ->
        val richiesta = messaggi()?.unregister()
        if (richiesta == null) attesa.resume(true) else richiesta.addOnCompleteListener { attesa.resume(it.isSuccessful) }
    }

    private fun messaggi() = if (FirebaseApp.getApps(contesto).isEmpty()) null else FirebaseMessaging.getInstance()
}
