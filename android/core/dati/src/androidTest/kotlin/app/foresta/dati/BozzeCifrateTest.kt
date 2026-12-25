package app.foresta.dati

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** F-ACQ-04. Si prova su un dispositivo, come [DepositoCifratoTest]. */
@RunWith(AndroidJUnit4::class)
class BozzeCifrateTest {
    private val contesto = InstrumentationRegistry.getInstrumentation().targetContext
    private val bozze = BozzeCifrate(contesto)

    @Test
    fun conservaLaBozzaCifrataFuoriDaiBackup() {
        bozze.scrivi("prova", "testo inventato")
        val file = File(contesto.noBackupFilesDir, "bozze/prova")
        assertFalse(file.readBytes().decodeToString().contains("inventato"))
        assertEquals("testo inventato", BozzeCifrate(contesto).leggi("prova"))
        file.writeBytes(byteArrayOf(1, 2, 3))
        assertNull(bozze.leggi("prova"))
        // L'elenco conta anche ciò che non si legge, e ciò che resta di una scrittura interrotta.
        File(file.parentFile, "prova.new").writeBytes(ByteArray(7))
        val scritto = bozze.elenco().single { it.nome == "prova" }
        assertEquals(10L, scritto.byte)
        bozze.cancella("prova")
        assertFalse(file.exists())
    }
}
