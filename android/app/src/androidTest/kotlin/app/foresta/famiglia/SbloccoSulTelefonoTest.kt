package app.foresta.famiglia

import android.Manifest
import android.app.KeyguardManager
import android.content.Intent
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.foresta.contratto.models.Origine
import app.foresta.dati.Sorgente
import app.foresta.dati.nuovoUlid
import app.foresta.famiglia.blocco.Blocco
import app.foresta.famiglia.caricamento.PERMESSO_NOTIFICHE
import app.foresta.famiglia.registrazione.Fase
import java.io.File
import java.security.KeyStore
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** F-SIC-01…03 e F-ESP-02 con la finestra di sblocco, il PIN e il Keystore di Android. */
@RunWith(AndroidJUnit4::class)
class SbloccoSulTelefonoTest {
    private val strumenti = InstrumentationRegistry.getInstrumentation()
    private val app = strumenti.targetContext.applicationContext as AppSulTelefono
    private val schermo = Schermo(strumenti.uiAutomation)
    private val titolo get() = app.getString(R.string.sblocca_titolo)

    @Before
    fun prepara() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) strumenti.uiAutomation.grantRuntimePermission(app.packageName, PERMESSO_NOTIFICHE)
        strumenti.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.RECORD_AUDIO)
        schermo.comando("input keyevent KEYCODE_WAKEUP")
        schermo.comando("wm dismiss-keyguard")
        schermo.comando("locksettings set-pin $PIN")
        schermo.finche("il telefono ha un PIN") { app.getSystemService(KeyguardManager::class.java).isDeviceSecure }
        app.daCapo()
        app.trascorso = 0
    }

    @After
    fun chiudi() {
        strumenti.runOnMainSync {
            app.dipendenze.noteVocali.butta()
            Stage.entries.filter { it != Stage.DESTROYED }.flatMap(ActivityLifecycleMonitorRegistry.getInstance()::getActivitiesInStage)
                .forEach { it.finishAndRemoveTask() }
        }
        app.dipendenze.operazioni.ambito.coroutineContext.job.cancel()
        app.finto.close()
        schermo.comando("locksettings clear --old $PIN")
    }

    private fun apri() = app.startActivity(
        Intent(app, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )

    private fun siLegge(testo: String) = schermo.leggibile().any { testo in it }
    private fun chiede() = schermo.finche("la finestra di sblocco") { siLegge(titolo) }

    private fun scriviPin(pin: String = PIN) {
        chiede()
        Thread.sleep(1_500) // La finestra entra con un'animazione, e prima non prende la tastiera.
        schermo.comando("input text $pin")
        schermo.comando("input keyevent KEYCODE_ENTER")
    }

    private fun tocca(testo: String) {
        schermo.finche(testo) { schermo.quante(testo) > 0 }
        schermo.tocca(testo)
    }

    private fun casa(minuti: Long) {
        schermo.comando("input keyevent KEYCODE_HOME")
        schermo.finche("dietro") {
            var dietro = false
            strumenti.runOnMainSync { dietro = ActivityLifecycleMonitorRegistry.getInstance().run { (getActivitiesInStage(Stage.RESUMED) + getActivitiesInStage(Stage.PAUSED)).isEmpty() } }
            dietro
        }
        app.trascorso += minuti * 60_000
    }

    private fun nullaSiVede() = listOf("Ciao, Ema", "Casa nostra").forEach { assertFalse(it, siLegge(it)) }

    @Test
    fun conIlPinDelTelefonoSiEntraESiRientraDopoCinqueMinuti() {
        apri()
        chiede()
        nullaSiVede()
        scriviPin("9999")
        Thread.sleep(2_000)
        nullaSiVede()
        assertTrue("sbagliato, si può riscrivere", app.dipendenze.blocco.chiuso.value)
        scriviPin()
        schermo.finche("dentro") { siLegge("Ciao, Ema") }

        casa(Blocco.MINUTI - 1L)
        apri()
        schermo.finche("dentro senza chiedere") { siLegge("Ciao, Ema") }
        assertFalse(siLegge(titolo))

        casa(Blocco.MINUTI + 1L)
        apri()
        chiede()
        nullaSiVede()
        schermo.comando("input keyevent KEYCODE_BACK") // Chiude la tastiera del PIN, o la finestra.
        Thread.sleep(1_000)
        if (siLegge(titolo)) schermo.comando("input keyevent KEYCODE_BACK")
        schermo.finche("rinunciato") { !siLegge(titolo) }
        nullaSiVede()
        tocca(app.getString(R.string.sblocca))
        scriviPin()
        schermo.finche("dentro") { siLegge("Ciao, Ema") }
    }

    @Test
    fun laNotaVocaleContinuaDaBloccata() {
        apri()
        scriviPin()
        schermo.finche("dentro") { siLegge("Ciao, Ema") }
        val note = app.dipendenze.noteVocali
        strumenti.runOnMainSync { note.inizia() }
        schermo.finche("ascolta") { note.nota.value?.fase == Fase.ASCOLTA && note.nota.value!!.durata > 1_000 }
        casa(Blocco.MINUTI + 1L)
        apri()
        chiede()
        nullaSiVede()
        val prima = note.nota.value!!.durata
        schermo.finche("continua") { note.nota.value!!.durata > prima + 2_000 }
        assertEquals(Fase.ASCOLTA, note.nota.value!!.fase)
        scriviPin()
        schermo.finche("dentro") { siLegge("Ciao, Ema") }
        assertEquals(Fase.ASCOLTA, note.nota.value!!.fase)
    }

    /** L'immagine si guarda a mano: quella che Android conserva non passa dall'app. */
    @Test
    fun traLeRecentiNonSiVedeNulla() {
        apri()
        scriviPin()
        schermo.finche("dentro") { siLegge("Ciao, Ema") }
        casa(0)
        schermo.comando("input keyevent KEYCODE_APP_SWITCH")
        Thread.sleep(3_000)
        val immagine = strumenti.uiAutomation.takeScreenshot()
        File(cartellaSchermate(app), "Recenti.png").outputStream().use { immagine.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        assertFalse(siLegge("Ciao, Ema"))
        schermo.comando("input keyevent KEYCODE_HOME")
    }

    @Test
    fun conLaFamigliaEliminataSparisceAncheLaChiave() {
        val foresta = app.dipendenze.foresta
        fun chiavi() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.aliases().toList().filter { "caricamenti" in it }
        runBlocking {
            foresta.avvia()
            foresta.aggiorna()
            val lotto = nuovoUlid()
            app.dipendenze.caricamenti.copia(foresta.turno, lotto, Origine.condivisione, Sorgente("Prova.pdf", "application/pdf") { "inventato".byteInputStream() })
            assertTrue(chiavi().isNotEmpty())
            app.finto.eliminaAltrove()
            foresta.aggiorna()
        }
        schermo.finche("cancellato") { foresta.daCancellare.value.isEmpty() }
        assertEquals(emptyList<File>(), File(app.noBackupFilesDir, "caricamenti").fileDentro())
        assertEquals(emptyList<String>(), chiavi())
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        schermo.finche("lo dice prima di accedere, senza sblocco") { siLegge("La famiglia è stata eliminata") }
        assertFalse(siLegge(titolo))
    }

    private companion object {
        const val PIN = "1357"
    }
}
