package app.foresta.dati

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** SPEC 11. Con il Keystore vero, come [BozzeCifrateTest]. */
@RunWith(AndroidJUnit4::class)
class CifraCaricamentiTest {
    @Test
    fun cifraEDecifra() {
        val scritto = cifraCaricamenti().cifra("Nome inventato.pdf")
        assertFalse(scritto.decodeToString().contains("inventato"))
        assertEquals("Nome inventato.pdf", cifraCaricamenti().decifra(scritto))
        scritto[scritto.lastIndex] = (scritto.last() + 1).toByte()
        val errore = runCatching { cifraCaricamenti().decifra(scritto) }.exceptionOrNull()
        assertTrue("$errore", errore is AEADBadTagException) // Così la coda sa che è rovinata, e non un guasto passeggero.
        for (byte in listOf(0, 2, 12, 20, 27, 28)) {
            val corta = runCatching { cifraCaricamenti().decifra(ByteArray(byte)) }.exceptionOrNull()
            assertTrue("$byte $corta", corta is AEADBadTagException)
        }
    }

    /** Le chiavi delle prove, non quelle dell'app. */
    private val prima = Cifrario("prova.prima", sostituibile = false)
    private val riserva = Cifrario("prova.riserva", sostituibile = false)

    @After
    fun pulisci() {
        prima.eliminaChiave()
        riserva.eliminaChiave()
    }

    @Test
    fun unaChiavePersaNonSembraUnGuasto() {
        val cifra = CifraConRiserva(prima, riserva)
        val scritto = cifra.cifra("uno")
        assertEquals("uno", cifra.decifra(scritto))
        prima.eliminaChiave()
        repeat(2) { // Leggere non ne crea un'altra.
            assertTrue(runCatching { cifra.decifra(scritto) }.exceptionOrNull() is AEADBadTagException)
        }
        cifra.cifra("due") // Scrivere sì.
        assertTrue(runCatching { cifra.decifra(scritto) }.exceptionOrNull() is AEADBadTagException)
    }

    /** Una chiave che c'è ma non sa cifrare così: la stessa forma di una rovinata. */
    @Test
    fun conUnaChiaveGuastaSiUsaLaRiserva() {
        val generatore = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generatore.init(
            KeyGenParameterSpec.Builder("prova.prima", KeyProperties.PURPOSE_ENCRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_CBC).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_PKCS7).build(),
        )
        generatore.generateKey()
        assertTrue(runCatching { prima.cifra("uno") }.isFailure)
        val cifra = CifraConRiserva(prima, riserva)
        val scritto = cifra.cifra("uno")
        assertEquals("uno", cifra.decifra(scritto))
        // Ciò che solo la chiave guasta aprirebbe non è perso.
        val altro = runCatching { cifra.decifra(ByteArray(40)) }.exceptionOrNull()
        assertTrue("$altro", altro != null && altro !is AEADBadTagException)
    }
}
