package app.foresta.dati

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Dove sta il refresh token tra un avvio e l'altro. Le chiamate sono bloccanti e, se il telefono è guasto, falliscono. */
interface DepositoToken {
    fun leggi(): String?
    fun scrivi(token: String)
    fun cancella()
}

/** SPEC 11: su disco c'è solo il testo cifrato, la chiave non esce da Android Keystore. */
class DepositoCifrato(contesto: Context) : DepositoToken {
    private val preferenze: SharedPreferences = contesto.getSharedPreferences("sessione", Context.MODE_PRIVATE)

    override fun leggi(): String? {
        val salvato = preferenze.getString(VOCE, null) ?: return null
        return try {
            decifra(salvato)
        } catch (_: Exception) { // Il tipo cambia da un telefono all'altro: ProviderException, KeyStoreException…
            Thread.sleep(PAUSA)
            decifraOElimina(salvato)
        }
    }

    /** Un guasto passeggero del Keystore non vale un nuovo accesso: si elimina solo al secondo. */
    private fun decifraOElimina(salvato: String): String? = try {
        decifra(salvato)
    } catch (_: Exception) {
        // Chiave persa o dato rovinato: non si recupera, si torna all'accesso.
        cancella()
        eliminaChiave()
        null
    }

    private fun decifra(salvato: String): String {
        val dati = Base64.decode(salvato, Base64.NO_WRAP)
        val cifrario = Cipher.getInstance(TRASFORMAZIONE)
        cifrario.init(Cipher.DECRYPT_MODE, chiave(), GCMParameterSpec(BIT_ETICHETTA, dati, 0, BYTE_VETTORE))
        return cifrario.doFinal(dati, BYTE_VETTORE, dati.size - BYTE_VETTORE).decodeToString()
    }

    override fun scrivi(token: String) = try {
        cifra(token)
    } catch (_: Exception) {
        // Una chiave guasta non deve impedire anche gli accessi futuri: se ne crea un'altra.
        eliminaChiave()
        cifra(token)
    }

    private fun cifra(token: String) {
        val cifrario = Cipher.getInstance(TRASFORMAZIONE)
        cifrario.init(Cipher.ENCRYPT_MODE, chiave())
        val dati = cifrario.iv + cifrario.doFinal(token.encodeToByteArray())
        // Subito su disco: il token precedente vale solo altri 60 secondi.
        preferenze.edit(commit = true) { putString(VOCE, Base64.encodeToString(dati, Base64.NO_WRAP)) }
    }

    override fun cancella() = preferenze.edit(commit = true) { clear() }

    private fun archivio() = KeyStore.getInstance(ARCHIVIO).apply { load(null) }

    private fun eliminaChiave() = try {
        archivio().deleteEntry(ALIAS)
    } catch (_: Exception) {
        // Non c'è altro da tentare: chi chiama prova comunque a crearne una nuova.
    }

    private fun chiave(): SecretKey {
        val archivio = archivio()
        (archivio.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generatore = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ARCHIVIO)
        generatore.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generatore.generateKey()
    }

    private companion object {
        const val ARCHIVIO = "AndroidKeyStore"
        const val ALIAS = "foresta.sessione"
        const val VOCE = "refresh"
        const val TRASFORMAZIONE = "AES/GCM/NoPadding"
        const val BIT_ETICHETTA = 128
        const val BYTE_VETTORE = 12
        const val PAUSA = 100L
    }
}
