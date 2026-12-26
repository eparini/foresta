package app.foresta.dati

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import androidx.core.content.edit

/** Dove sta il refresh token tra un avvio e l'altro. Le chiamate sono bloccanti e, se il telefono è guasto, falliscono. */
interface DepositoToken {
    fun leggi(): String?
    fun scrivi(token: String)

    /** Di chi è il token: serve ad accettare file anche senza rete. */
    fun leggiUtente(): String?
    fun scriviUtente(utente: String?)

    /** Toglie tutto. */
    fun cancella()

    /** Dopo [cancella]. */
    fun eliminaChiave() {}
}

/** SPEC 11: su disco c'è solo il testo cifrato. */
class DepositoCifrato(contesto: Context) : DepositoToken {
    private val preferenze: SharedPreferences = contesto.getSharedPreferences("sessione", Context.MODE_PRIVATE)
    private val cifrario = Cifrario("foresta.sessione")

    override fun leggi(): String? {
        val salvato = preferenze.getString(VOCE, null) ?: return null
        return try {
            cifrario.decifra(Base64.decode(salvato, Base64.NO_WRAP))
        } catch (_: Exception) {
            // Chiave persa o dato rovinato: non si recupera, si torna all'accesso.
            cancella()
            cifrario.eliminaChiave()
            null
        }
    }

    override fun scrivi(token: String) {
        val dati = Base64.encodeToString(cifrario.cifra(token), Base64.NO_WRAP)
        // Subito su disco: il token precedente vale solo altri 60 secondi.
        preferenze.edit(commit = true) { putString(VOCE, dati) }
    }

    override fun leggiUtente(): String? = preferenze.getString(UTENTE, null)

    override fun scriviUtente(utente: String?) = preferenze.edit(commit = true) { putString(UTENTE, utente) }

    override fun cancella() = preferenze.edit(commit = true) { clear() }

    override fun eliminaChiave() = cifrario.eliminaChiave()

    private companion object {
        const val VOCE = "refresh"
        const val UTENTE = "utente"
    }
}
