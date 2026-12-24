package app.foresta.famiglia

import android.content.Intent
import android.os.Build
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.foresta.famiglia.caricamento.PERMESSO_NOTIFICHE
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** F-ACQ-07. Ciò che Robolectric non simula: il risultato che torna a un'activity ricreata. */
@RunWith(AndroidJUnit4::class)
class ScannerSulTelefonoTest {
    @get:Rule
    val compose = createEmptyComposeRule()
    private val strumenti = InstrumentationRegistry.getInstrumentation()
    private val app = strumenti.targetContext.applicationContext as AppSulTelefono

    @Before
    fun prepara() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            strumenti.uiAutomation.grantRuntimePermission(app.packageName, PERMESSO_NOTIFICHE)
        }
        premi("KEYCODE_WAKEUP")
        app.daCapo()
        runBlocking {
            app.dipendenze.foresta.avvia()
            app.dipendenze.foresta.aggiorna()
        }
        app.dipendenze.avvisoScanner.segnaLetto(app.dipendenze.foresta.utente.value!!.utenteId)
    }

    @After
    fun chiudi() {
        principale()?.let { strumenti.runOnMainSync { it.finishAndRemoveTask() } }
        app.dipendenze.operazioni.ambito.coroutineContext.job.cancel()
        app.finto.close()
    }

    private fun premi(tasto: String) = strumenti.uiAutomation.executeShellCommand("input keyevent $tasto").close()

    private fun finche(motivo: String, condizione: () -> Boolean) {
        val limite = System.nanoTime() + LIMITE * 1_000_000
        while (!condizione()) {
            check(System.nanoTime() < limite) { "Non è successo: $motivo" }
            compose.waitForIdle() // Gli effetti delle schermate avanzano solo da qui.
            Thread.sleep(50)
        }
    }

    private fun tocca(testo: String) {
        val pulsante = hasText(testo) and hasClickAction() and isEnabled()
        finche(testo) { compose.onAllNodes(pulsante).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
        compose.onNode(pulsante).performClick()
    }

    private fun principale(vararg fasi: Stage = Stage.entries.filter { it != Stage.DESTROYED }.toTypedArray()): MainActivity? {
        var trovata: MainActivity? = null
        strumenti.runOnMainSync {
            val registro = ActivityLifecycleMonitorRegistry.getInstance()
            trovata = fasi.flatMap { registro.getActivitiesInStage(it) }.filterIsInstance<MainActivity>().firstOrNull()
        }
        return trovata
    }

    private fun conLoScannerDavanti(): MainActivity {
        val risultato = ScannerFinto.riuscito(app.scanner.pdf()).data
        app.scanner.apre = Intent().setClassName("${app.packageName}.test", "com.example.altra.ScannerAltrove").putExtra("risultato", risultato)
        app.startActivity(
            Intent(app, MainActivity::class.java).setAction(Verso.AZIONE_AGGIUNGI).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        tocca("Scansiona un documento")
        finche("scanner davanti") { principale(Stage.STOPPED) != null }
        return principale(Stage.STOPPED)!!
    }

    private fun arriva() {
        app.sendBroadcast(Intent("com.example.altra.FINISCI").setPackage("${app.packageName}.test"))
        finche("in coda") { coda() == 1 }
        finche("PDF spostato") { File(app.cacheDir, "mlkit_docscan_ui_client").list().orEmpty().isEmpty() }
    }

    private fun coda() = runBlocking { app.dipendenze.caricamenti.file.first() }.size

    @Test
    fun ilRisultatoTorna() {
        conLoScannerDavanti()
        arriva()
    }

    /**
     * Il risultato ritrova la schermata dallo stato salvato: Robolectric qui lo perde. La morte vera del
     * processo si prova a mano, con `kill -9`; cosa resta a chi rientra lo prova `ScannerTest`.
     */
    @Test
    fun ilRisultatoTornaAUnActivityRicreata() {
        val prima = conLoScannerDavanti()
        strumenti.runOnMainSync { prima.recreate() }
        finche("ricreata") { principale().let { it != null && it !== prima } }
        arriva()
    }
}
