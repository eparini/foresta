package app.foresta.famiglia

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import app.foresta.famiglia.ListeFinte.Companion.SPESA
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** F-LIS-05 con WorkManager vero: nessuna schermata è aperta, le modifiche partono lo stesso. */
@RunWith(AndroidJUnit4::class)
class ListeSulTelefonoTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AppSulTelefono

    @Before
    fun prepara() = app.daCapo()

    @After
    fun chiudi() {
        WorkManager.getInstance(app).cancelAllWork().result.get()
        WorkManager.getInstance(app).pruneWork().result.get()
        app.dipendenze.operazioni.ambito.coroutineContext.job.cancel()
        app.finto.close()
    }

    @Test
    fun leModificheArrivanoSenzaSchermate() {
        val foresta = app.dipendenze.foresta
        runBlocking {
            foresta.avvia()
            foresta.aggiorna()
            foresta.liste.allinea(foresta.turno, null)
            foresta.liste.aggiungi(foresta.turno, SPESA, listOf("Latte", "Pane"))
        }
        val limite = System.nanoTime() + LIMITE * 1_000_000
        while (app.finto.liste.voci().size < 2 && System.nanoTime() < limite) Thread.sleep(100)
        assertEquals(listOf("Latte", "Pane"), app.finto.liste.voci())
    }
}
