package app.foresta.dati

import androidx.test.ext.junit.runners.AndroidJUnit4
import javax.crypto.AEADBadTagException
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
        assertTrue(runCatching { cifraCaricamenti().decifra(byteArrayOf(1, 2)) }.exceptionOrNull() is IllegalArgumentException)
    }
}
