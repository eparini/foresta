package app.foresta.dati

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Le chiamate sono bloccanti e, se il telefono è guasto, falliscono. */
interface Cifra {
    fun cifra(testo: String): ByteArray
    fun decifra(dati: ByteArray): String

    /** Solo se non c'è più nulla da decifrare: la prossima scrittura ne crea un'altra. */
    fun eliminaChiave() {}
}

/** Per le voci di [Caricamenti]: cambiare chiave farebbe perdere quelle già scritte. */
fun cifraCaricamenti(): Cifra = cifraConRiserva("foresta.caricamenti")

/** Per ciò che non si può riscaricare: le chiavi guaste non si eliminano. */
internal fun cifraConRiserva(alias: String): Cifra =
    CifraConRiserva(Cifrario(alias, sostituibile = false), Cifrario("$alias.riserva", sostituibile = false))

/**
 * Se con [prima] non si riesce a cifrare nemmeno riprovando, si usa [riserva]: così una chiave guasta non
 * impedisce di aggiungere altri file, e non si elimina, perché può servire ancora a leggere quelli di prima.
 */
class CifraConRiserva(private val prima: Cifra, private val riserva: Cifra) : Cifra {
    override fun cifra(testo: String): ByteArray = try {
        prima.cifra(testo)
    } catch (_: Exception) {
        Thread.sleep(PAUSA)
        try {
            prima.cifra(testo)
        } catch (_: Exception) {
            riserva.cifra(testo)
        }
    }

    /** Lancia [AEADBadTagException] solo se nessuna delle due la aprirà mai: un guasto può passare. */
    override fun decifra(dati: ByteArray): String = try {
        prima.decifra(dati)
    } catch (e: Exception) {
        try {
            riserva.decifra(dati)
        } catch (altra: Exception) {
            throw if (altra is AEADBadTagException) e else altra
        }
    }

    override fun eliminaChiave() {
        prima.eliminaChiave()
        riserva.eliminaChiave()
    }
}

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

    /**
     * Un guasto passeggero del Keystore non fa perdere nulla: si riprova. Fallisce al secondo, con
     * [AEADBadTagException] se i dati sono rovinati o la chiave non c'è più.
     */
    override fun decifra(dati: ByteArray): String = try {
        // Android direbbe IllegalBlockSizeException, che usa anche per i guasti passeggeri.
        if (dati.size < BYTE_VETTORE + BIT_ETICHETTA / 8) throw AEADBadTagException("Troppo corti")
        leggi(dati)
    } catch (e: Exception) { // Il tipo cambia da un telefono all'altro: ProviderException, KeyStoreException…
        if (e is AEADBadTagException) throw e
        Thread.sleep(PAUSA)
        leggi(dati)
    }

    private fun leggi(dati: ByteArray): String {
        val chiave = esistente() ?: throw AEADBadTagException("Chiave persa")
        val cifrario = Cipher.getInstance(TRASFORMAZIONE)
        cifrario.init(Cipher.DECRYPT_MODE, chiave, GCMParameterSpec(BIT_ETICHETTA, dati, 0, BYTE_VETTORE))
        return cifrario.doFinal(dati, BYTE_VETTORE, dati.size - BYTE_VETTORE).decodeToString()
    }

    private fun archivio() = KeyStore.getInstance(ARCHIVIO).apply { load(null) }

    override fun eliminaChiave() {
        try {
            archivio().deleteEntry(alias)
        } catch (_: Exception) {
            // Non c'è altro da tentare: chi scrive prova comunque a crearne una nuova.
        }
    }

    private fun esistente() = archivio().getKey(alias, null) as? SecretKey

    private fun chiave(): SecretKey {
        esistente()?.let { return it }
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
    }
}

private const val PAUSA = 100L
