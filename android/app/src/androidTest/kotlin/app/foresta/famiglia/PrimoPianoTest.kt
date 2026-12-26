package app.foresta.famiglia

import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.core.app.NotificationCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import app.foresta.contratto.models.Origine
import app.foresta.dati.Sorgente
import app.foresta.dati.nuovoUlid
import app.foresta.famiglia.caricamento.CondividiActivity
import app.foresta.famiglia.caricamento.Notifiche
import app.foresta.famiglia.caricamento.PERMESSO_NOTIFICHE
import app.foresta.famiglia.caricamento.pianificaCaricamenti
import java.io.File
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** F-ACQ-08, F-ACQ-13. Con il servizio in primo piano vero, che toglie da sé la propria notifica. */
@RunWith(AndroidJUnit4::class)
class PrimoPianoTest {
    @get:Rule
    val compose = createEmptyComposeRule()
    private val strumenti = InstrumentationRegistry.getInstrumentation()
    private val app = strumenti.targetContext.applicationContext as AppSulTelefono
    private val finto get() = app.finto
    private val gestore = app.getSystemService(NotificationManager::class.java)

    @Before
    fun prepara() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            strumenti.uiAutomation.grantRuntimePermission(app.packageName, PERMESSO_NOTIFICHE)
        }
        comando("input keyevent KEYCODE_WAKEUP")
        comando("wm dismiss-keyguard")
        app.daCapo()
        gestore.cancelAll()
        runBlocking {
            app.dipendenze.foresta.avvia()
            app.dipendenze.foresta.aggiorna()
        }
    }

    @After
    fun chiudi() {
        WorkManager.getInstance(app).cancelAllWork().result.get()
        app.dipendenze.operazioni.ambito.coroutineContext.job.cancel()
        finto.close()
        gestore.cancelAll()
    }

    private fun finche(motivo: String, condizione: () -> Boolean) {
        val limite = System.nanoTime() + LIMITE * 1_000_000
        while (!condizione()) {
            check(System.nanoTime() < limite) { "Non è successo: $motivo. Notifiche: ${avvisi()}" }
            Thread.sleep(50)
        }
    }

    private fun comando(testo: String) = ParcelFileDescriptor.AutoCloseInputStream(strumenti.uiAutomation.executeShellCommand(testo))
        .use { it.readBytes().decodeToString() }

    private fun servizi() = comando("dumpsys activity services ${app.packageName}")
    private fun inPrimoPiano() = "SystemForegroundService" in servizi() && "isForeground=true" in servizi()
    private fun servizioFinito() = "SystemForegroundService" !in servizi()

    private fun avvisi() = gestore.activeNotifications.filter { it.id != SEGNALE }
        .associate { it.id to it.notification.extras.getString(Notification.EXTRA_TITLE) }

    /** Android tratta le notifiche in fila: quando questa è comparsa, ciò che era stato chiesto prima è fatto. */
    private fun notificheAPosto() {
        gestore.notify(SEGNALE, NotificationCompat.Builder(app, Notifiche.CANALE).setSmallIcon(R.drawable.ic_stat_foresta).build())
        finche("segnale") { gestore.activeNotifications.any { it.id == SEGNALE } }
        gestore.cancel(SEGNALE)
        finche("segnale tolto") { gestore.activeNotifications.none { it.id == SEGNALE } }
    }

    private fun aggiungi(testo: String = "testo") = runBlocking {
        val lotto = nuovoUlid()
        val turno = app.dipendenze.foresta.turno
        app.dipendenze.caricamenti.copia(turno, lotto, Origine.condivisione, Sorgente("Prova.txt", null) { testo.byteInputStream() })
        app.dipendenze.caricamenti.conferma(turno, lotto)
    }

    /** Con il lavoro che deve riprovare, l'avviso resta dopo che il servizio è finito. */
    private fun resta(titolo: String) {
        finche("avviso") { titolo in avvisi().values }
        finche("servizio finito") { servizioFinito() }
        notificheAPosto()
        assertEquals(mapOf(Notifiche.FERMO to titolo), avvisi())
    }

    private fun parte() {
        finche("servizio in primo piano") { inPrimoPiano() }
        finche("solo l'avanzamento") { avvisi().keys == setOf(Notifiche.AVANZAMENTO) }
        // Passata la pausa tra due avanzamenti, il prossimo avviso esce subito: cioè prima che il servizio
        // finisca, che è il caso difficile. L'esito della prova non dipende da questa attesa.
        Thread.sleep(1_000)
    }

    @Test
    fun ilServizioFinisceELAvvisoResta() { // F-ACQ-13
        finto.modifiche = CountDownLatch(1)
        aggiungi()
        parte()
        app.rete = false
        finto.offline = true
        finto.modifiche.countDown()
        resta("In attesa della rete")

        app.rete = true // La rete c'è, ma Foresta no.
        finto.modifiche = CountDownLatch(1)
        pianificaCaricamenti(app)
        parte()
        finto.modifiche.countDown()
        resta(app.getString(R.string.notifica_riprovo))

        finto.offline = false
        finto.modifiche = CountDownLatch(1)
        pianificaCaricamenti(app)
        parte()
        finto.modifiche.countDown()
        finche("servizio finito") { servizioFinito() }
        finche("arrivato") { finto.caricamenti.accettati.size == 1 }
        notificheAPosto()
        assertEquals(emptyMap<Int, String>(), avvisi())
    }

    /** Se Android li raggruppasse, scartarne uno li toglierebbe tutti. Non lo fa perché `setSilent` li mette già in un gruppo. */
    @Test
    fun gliAvvisiDeiCaricamentiRestanoSeparati() { // F-ACQ-13
        aggiungi()
        finche("arrivato") { finto.caricamenti.accettati.size == 1 }
        aggiungi()
        finche("doppione") { avvisi().keys == setOf(Notifiche.DOPPIONI) }
        app.rete = false
        finto.offline = true
        aggiungi("un altro testo")
        finche("fermo") { avvisi().keys == setOf(Notifiche.DOPPIONI, Notifiche.FERMO) }
        assertEquals(emptyList<String>(), gestore.raggruppate())
        assertEquals(setOf(Notifiche.DOPPIONI, Notifiche.FERMO), avvisi().keys)
    }

    private fun quanti(cerca: SemanticsMatcher) = compose.onAllNodes(cerca).fetchSemanticsNodes(atLeastOneRootRequired = false).size
    private fun tocca(testo: String) {
        val pulsante = hasText(testo) and hasClickAction() and isEnabled()
        finche(testo) { quanti(pulsante) > 0 }
        compose.onNode(pulsante).performClick()
    }
    private fun condividi(nome: String) = app.startActivity(
        Intent(Intent.ACTION_SEND).setClass(app, CondividiActivity::class.java).setType("*/*").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(Intent.EXTRA_STREAM, Uri.parse("content://com.example.altra/$nome")),
    )
    private fun copie() = File(app.noBackupFilesDir, "caricamenti").fileDentro().size
    private fun chiuso() = finche("pannello chiuso") { quanti(hasText("Aggiungi a Foresta")) == 0 }

    @Test
    fun chiusoIlPannelloContinuaDaSolo() { // F-ACQ-01, F-ACQ-08, F-ACQ-13
        finto.modifiche = CountDownLatch(1)
        condividi("Prova.txt")
        tocca("Aggiungi 1 file")
        finche("invio") { finto.inAttesa == 1 }
        assertEquals(emptyMap<Int, String>(), avvisi())
        tocca("Chiudi")
        parte()
        finto.modifiche.countDown()
        finche("servizio finito") { servizioFinito() }
        assertEquals(1, finto.caricamenti.accettati.size)
        assertEquals(0, copie())
    }

    /** L'altra app dà un flusso e poi non ci scrive mai: solo chiuderlo libera chi legge. */
    @Test
    fun annullaNonAspettaUnAppBloccata() { // F-ACQ-15
        repeat(6) { // Più dei thread che le altre app possono tenere occupati.
            condividi("Bloccato")
            finche("copia iniziata") { File(app.noBackupFilesDir, "caricamenti").fileDentro().any { it.name == "dati" } }
            tocca("Annulla")
            chiuso()
            finche("niente copie") { copie() == 0 }
        }
        condividi("Prova.txt")
        tocca("Aggiungi 1 file")
        finche("arrivato") { finto.caricamenti.accettati.size == 1 }
        tocca("Chiudi")
        chiuso()
    }

    private companion object {
        const val SEGNALE = 99
    }
}
