package app.foresta.dati

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Le chiamate sono bloccanti e, se il telefono è guasto, falliscono. */
interface Cifra {
    fun cifra(testo: String): ByteArray
    fun decifra(dati: ByteArray): String
}

/** Per le voci di [Caricamenti]: cambiare chiave farebbe perdere quelle già scritte. */
fun cifraCaricamenti(): Cifra = Cifrario("foresta.caricamenti", sostituibile = false)

/**
 * SPEC 11: la chiave non esce da Android Keystore.
 *
 * @param sostituibile falso se con la chiave si perderebbero altri dati già cifrati.
 */
internal class Cifrario(private val alias: String, private val sostituibile: Boolean = true) : Cifra {
    override fun cifra(testo: String): ByteArray = try {
        prova(testo)
    } catch (e: Exception) {
        if (!sostituibile) throw e
        // Una chiave guasta non deve impedire anche le scritture future: se ne crea un'altra.
        eliminaChiave()
        prova(testo)
    }

    private fun prova(testo: String): ByteArray {
        val cifrario = Cipher.getInstance(TRASFORMAZIONE)
        cifrario.init(Cipher.ENCRYPT_MODE, chiave())
        return cifrario.iv + cifrario.doFinal(testo.encodeToByteArray())
    }

    /** Un guasto passeggero del Keystore non fa perdere nulla: si riprova. Fallisce al secondo. */
    override fun decifra(dati: ByteArray): String = try {
        leggi(dati)
    } catch (_: Exception) { // Il tipo cambia da un telefono all'altro: ProviderException, KeyStoreException…
        Thread.sleep(PAUSA)
        leggi(dati)
    }

    private fun leggi(dati: ByteArray): String {
        val cifrario = Cipher.getInstance(TRASFORMAZIONE)
        cifrario.init(Cipher.DECRYPT_MODE, chiave(), GCMParameterSpec(BIT_ETICHETTA, dati, 0, BYTE_VETTORE))
        return cifrario.doFinal(dati, BYTE_VETTORE, dati.size - BYTE_VETTORE).decodeToString()
    }

    private fun archivio() = KeyStore.getInstance(ARCHIVIO).apply { load(null) }

    fun eliminaChiave() = try {
        archivio().deleteEntry(alias)
    } catch (_: Exception) {
        // Non c'è altro da tentare: chi chiama prova comunque a crearne una nuova.
    }

    private fun chiave(): SecretKey {
        (archivio().getKey(alias, null) as? SecretKey)?.let { return it }
        val generatore = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ARCHIVIO)
        generatore.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generatore.generateKey()
    }

    private companion object {
        const val ARCHIVIO = "AndroidKeyStore"
        const val TRASFORMAZIONE = "AES/GCM/NoPadding"
        const val BIT_ETICHETTA = 128
        const val BYTE_VETTORE = 12
        const val PAUSA = 100L
    }
}
