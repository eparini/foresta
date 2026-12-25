package app.foresta.famiglia

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.SemanticsMatcher
import androidx.core.content.ContextCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.foresta.famiglia.caricamento.PERMESSO_NOTIFICHE
import app.foresta.famiglia.caricamento.notificheDaChiedereRegistrando
import app.foresta.famiglia.registrazione.Fase
import app.foresta.famiglia.registrazione.Interruzione
import app.foresta.famiglia.registrazione.ServizioRegistrazione
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName
import org.junit.runner.RunWith

/** F-ACQ-06 con il microfono, il servizio e il file veri. */
@RunWith(AndroidJUnit4::class)
class RegistrazioneSulTelefonoTest {
    @get:Rule
    val prova = TestName()

    @get:Rule
    val compose = createEmptyComposeRule()
    private val strumenti = InstrumentationRegistry.getInstrumentation()
    private val app = strumenti.targetContext.applicationContext as AppSulTelefono
    private val schermo = Schermo(strumenti.uiAutomation)
    private val note get() = app.dipendenze.noteVocali
    private val scansioni get() = File(app.noBackupFilesDir, "scansioni")

    private var cominciata = false

    @Before
    fun prepara() {
        if (prova.methodName.startsWith("senza")) {
            assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && ContextCompat.checkSelfPermission(app, PERMESSO_NOTIFICHE) != PackageManager.PERMISSION_GRANTED)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            strumenti.uiAutomation.grantRuntimePermission(app.packageName, PERMESSO_NOTIFICHE)
        }
        strumenti.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.RECORD_AUDIO)
        schermo.comando("input keyevent KEYCODE_WAKEUP")
        schermo.comando("wm dismiss-keyguard")
        cominciata = true
        app.daCapo()
        app.rete = false // La nota deve restare in coda, per guardarla.
        runBlocking {
            app.dipendenze.foresta.avvia()
            app.dipendenze.foresta.aggiorna()
        }
        app.startActivity(Intent(app, MainActivity::class.java).setAction(Verso.AZIONE_AGGIUNGI).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val spiega = app.notificheDaChiedereRegistrando()
        tocca(hasText("Registra"))
        if (spiega) tocca(hasText("Non ora"))
        finche("ascolta") {
            compose.waitForIdle() // Gli effetti delle schermate avanzano solo da qui.
            note.nota.value?.fase == Fase.ASCOLTA
        }
    }

    @After
    fun chiudi() {
        if (!cominciata) return
        schermo.comando("cmd sensor_privacy disable 0 microphone")
        schermo.comando("input keyevent KEYCODE_WAKEUP")
        strumenti.runOnMainSync {
            note.butta()
            val registro = ActivityLifecycleMonitorRegistry.getInstance()
            Stage.entries.filter { it != Stage.DESTROYED }.flatMap(registro::getActivitiesInStage).filterIsInstance<MainActivity>().forEach { it.finishAndRemoveTask() }
        }
        app.dipendenze.operazioni.ambito.coroutineContext.job.cancel()
        app.finto.close()
    }

    private fun finche(motivo: String, condizione: () -> Boolean) {
        val limite = System.nanoTime() + LIMITE * 1_000_000
        while (!condizione()) {
            check(System.nanoTime() < limite) { "Non è successo: $motivo. Nota: ${note.nota.value}" }
            Thread.sleep(50)
        }
    }

    private fun tocca(cerca: SemanticsMatcher) {
        val pulsante = cerca and hasClickAction() and isEnabled()
        finche(cerca.description) {
            compose.waitForIdle()
            compose.onAllNodes(pulsante).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        compose.onAllNodes(pulsante)[0].performClick()
    }

    private fun aspetta(cosa: SemanticsMatcher) = finche(cosa.description) {
        compose.waitForIdle()
        compose.onAllNodes(cosa).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }

    private fun durata() = note.nota.value?.durata ?: 0
    private fun servizio() = schermo.comando("dumpsys activity services ${app.packageName}").lines()
        .run { any { "ServizioRegistrazione" in it } && any { "isForeground=true" in it && "types=0x00000080" in it } }

    /** Millisecondi di suono che si possono davvero ascoltare. */
    private fun ascoltabili(file: File): Long {
        val lettore = MediaExtractor()
        try {
            lettore.setDataSource(file.path)
            val formato = lettore.getTrackFormat(0)
            assertEquals(MediaFormat.MIMETYPE_AUDIO_OPUS, formato.getString(MediaFormat.KEY_MIME))
            assertEquals(1, formato.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
            lettore.selectTrack(0)
            var ultimo = 0L
            while (lettore.sampleTime >= 0) {
                ultimo = lettore.sampleTime
                if (!lettore.advance()) break
            }
            return ultimo / 1_000
        } finally {
            lettore.release()
        }
    }

    @Test
    fun aSchermoSpentoContinuaELaPausaNonSiSente() {
        finche("servizio in primo piano") { servizio() }
        schermo.comando("input keyevent KEYCODE_SLEEP")
        finche("schermo spento") { "mWakefulness=Awake" !in schermo.comando("dumpsys power") }
        val prima = durata()
        finche("continua") { durata() > prima + 6_000 }
        assertEquals(Fase.ASCOLTA, note.nota.value!!.fase)
        assertTrue(servizio())
        // Se Android chiudesse l'app adesso, sul telefono ci sarebbe questo.
        val rimasto = File(app.cacheDir, "rimasto.ogg")
        scansioni.fileDentro().single().copyTo(rimasto, overwrite = true)
        assertTrue("${ascoltabili(rimasto)} di ${durata()}", ascoltabili(rimasto) > durata() - 3_000)
        rimasto.delete()

        schermo.comando("input keyevent KEYCODE_WAKEUP")
        schermo.comando("wm dismiss-keyguard")
        tocca(hasContentDescription("Pausa"))
        finche("pausa") { note.nota.value?.fase == Fase.PAUSA }
        Thread.sleep(4_000) // Non deve finire nel file.
        tocca(hasContentDescription("Riprendi"))
        val ripresa = durata()
        finche("riprende") { durata() > ripresa + 2_000 }
        val totale = durata()
        tocca(hasText("Salva"))
        finche("in coda") { runBlocking { app.dipendenze.caricamenti.file.first() }.size == 1 && scansioni.fileDentro().isEmpty() }
        finche("servizio finito") { "ServizioRegistrazione" !in schermo.comando("dumpsys activity services ${app.packageName}") }
        val salvato = File(app.noBackupFilesDir, "caricamenti").walk().filter { it.isFile }.first { file ->
            file.inputStream().use { flusso -> ByteArray(4).also { val _ = flusso.read(it) } }.decodeToString() == "OggS"
        }
        val sentiti = ascoltabili(salvato)
        assertTrue("$sentiti di $totale", sentiti in totale - 1_000..totale + 2_500)
    }

    private fun spegni() {
        schermo.comando("input keyevent KEYCODE_SLEEP")
        finche("schermo spento") { "mWakefulness=Awake" !in schermo.comando("dumpsys power") }
    }

    private fun davanti() = ActivityLifecycleMonitorRegistry.getInstance().let { registro ->
        var si = false
        strumenti.runOnMainSync { si = registro.getActivitiesInStage(Stage.RESUMED).isNotEmpty() }
        si
    }

    private fun riaccendi() {
        schermo.comando("input keyevent KEYCODE_WAKEUP")
        schermo.comando("wm dismiss-keyguard")
    }

    /** Il permesso si può solo dare: toglierlo chiude l'app. Quindi va provata per prima, su un'installazione nuova. */
    @Test
    fun senzaNotificaInUnAltraAppSiMetteInPausaEAlRientroLoDice() {
        finche("servizio in primo piano") { servizio() }
        spegni()
        val prima = durata()
        finche("a schermo spento continua") { durata() > prima + 5_000 }
        riaccendi()
        finche("di nuovo davanti") { davanti() }
        val riacceso = durata()
        finche("continua") { durata() > riacceso + 3_000 }
        assertEquals(Fase.ASCOLTA, note.nota.value!!.fase)

        schermo.comando("input keyevent KEYCODE_HOME")
        finche("in pausa") { note.nota.value?.interruzione == Interruzione.NASCOSTA }
        fun rientra() {
            app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            aspetta(hasText("eri in un’altra app", substring = true))
            tocca(hasContentDescription("Riprendi"))
            val ripresa = durata()
            finche("riprende") { durata() > ripresa + 1_500 }
        }
        rientra()

        // Si spegne lo schermo appena usciti, e poi lo si riaccende su un'altra app.
        schermo.comando("input keyevent KEYCODE_HOME KEYCODE_SLEEP")
        finche("schermo spento") { "mWakefulness=Awake" !in schermo.comando("dumpsys power") && !davanti() }
        val spento = durata()
        finche("a schermo spento continua") { durata() > spento + 5_000 }
        assertEquals(Fase.ASCOLTA, note.nota.value!!.fase)
        riaccendi()
        finche("in pausa") { note.nota.value?.interruzione == Interruzione.NASCOSTA }
        rientra()
    }

    @Test
    fun conLaNotificaInUnAltraAppContinua() {
        finche("servizio in primo piano") { servizio() }
        schermo.comando("input keyevent KEYCODE_HOME")
        finche("nascosta") { !davanti() }
        val prima = durata()
        finche("continua") { durata() > prima + 6_000 }
        assertEquals(Fase.ASCOLTA, note.nota.value!!.fase)
        assertEquals(1, app.getSystemService(NotificationManager::class.java).activeNotifications.count { it.id == ServizioRegistrazione.NOTIFICA })
    }

    @Test
    fun toltaDalleRecentiIlMicrofonoSiSpegneELaNotaAspetta() {
        finche("servizio in primo piano") { servizio() }
        finche("un po'") { durata() > 2_000 }
        val compito = app.getSystemService(ActivityManager::class.java).appTasks.single().taskInfo!!.taskId
        schermo.comando("input keyevent KEYCODE_HOME")
        schermo.comando("am stack remove $compito")
        finche("microfono spento") { note.nota.value == null }
        finche("servizio finito") { "ServizioRegistrazione" !in schermo.comando("dumpsys activity services ${app.packageName}") }
        val ferma = runBlocking { app.dipendenze.scansioniFerme.mie.first() }.single()
        assertTrue(ascoltabili(ferma.pdf) > 1_000)
    }

    @Test
    fun seAndroidToglieIlMicrofonoSiMetteInPausa() {
        finche("un po'") { durata() > 1_000 }
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
        schermo.comando("cmd sensor_privacy enable 0 microphone")
        finche("in pausa") { note.nota.value?.interruzione == Interruzione.MICROFONO_OCCUPATO }
        schermo.comando("cmd sensor_privacy disable 0 microphone")
        tocca(hasContentDescription("Riprendi"))
        val ripresa = durata()
        finche("riprende") { durata() > ripresa + 1_500 }
        assertEquals(Fase.ASCOLTA, note.nota.value!!.fase)
    }
}
