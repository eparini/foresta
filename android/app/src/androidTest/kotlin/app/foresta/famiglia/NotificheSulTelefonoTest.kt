package app.foresta.famiglia

import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import app.foresta.contratto.models.Autore
import app.foresta.famiglia.BackendFinto.Companion.ulid
import app.foresta.famiglia.caricamento.PERMESSO_NOTIFICHE
import app.foresta.famiglia.notifiche.Messaggio
import app.foresta.famiglia.notifiche.TipoAvviso
import app.foresta.famiglia.notifiche.pianificaNotifica
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Come `NotificheTest`, con WorkManager e notifiche veri. Il messaggio di Firebase resta finto. */
@RunWith(AndroidJUnit4::class)
class NotificheSulTelefonoTest {
    private val strumenti = InstrumentationRegistry.getInstrumentation()
    private val app = strumenti.targetContext.applicationContext as AppSulTelefono
    private val gestore = app.getSystemService(NotificationManager::class.java)

    @Before
    fun prepara() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            strumenti.uiAutomation.grantRuntimePermission(app.packageName, PERMESSO_NOTIFICHE)
        }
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
        WorkManager.getInstance(app).pruneWork().result.get() // Se no la corsa dopo troverebbe gli stessi messaggi già arrivati.
        app.dipendenze.operazioni.ambito.coroutineContext.job.cancel()
        app.finto.close()
        gestore.cancelAll()
    }

    private fun finche(motivo: String, condizione: () -> Boolean) {
        val limite = System.nanoTime() + LIMITE * 1_000_000
        while (!condizione()) {
            check(System.nanoTime() < limite) { "Non è successo: $motivo" }
            Thread.sleep(50)
        }
    }

    private fun titolo(notifica: Notification) = notifica.extras.getCharSequence(Notification.EXTRA_TITLE).toString()

    @Test
    fun unLavoroUrgenteLeggeIDettagliEMostraUnaNotificaSola() { // F-NOT-02, F-NOT-04
        val autore = Autore(ulid('S'), "Sara")
        val gruppo = app.finto.giornata.avvisa(autore, app.finto.contenuti.aggiungi("Uno"), app.finto.contenuti.aggiungi("Due"))
        repeat(2) { pianificaNotifica(app, Messaggio(TipoAvviso.NUOVI_CONTENUTI, gruppo, ulid('E')), urgente = true) }
        finche("la notifica") { gestore.activeNotifications.count { it.tag == gruppo } == 1 }
        val notifica = gestore.activeNotifications.single { it.tag == gruppo }.notification
        assertEquals("Sara ha aggiunto 2 contenuti", titolo(notifica))
        // Chi esce non lascia le notifiche a chi entra.
        runBlocking { app.dipendenze.foresta.esci(app.dipendenze.foresta.turno) }
        finche("la notifica tolta") { gestore.activeNotifications.none { it.tag == gruppo } }
    }

    @Test
    fun ilToccoApreUnaVoceELasciaLeAltre() { // F-NOT-03
        val schermo = Schermo(strumenti.uiAutomation)
        val finto = app.finto
        fun arriva(tipo: TipoAvviso, id: String) = runBlocking { app.dipendenze.ricezione.ricevi(Messaggio(tipo, id, ulid('E'))) }
        fun presenti() = gestore.activeNotifications.map { it.tag }.toSet()
        val sara = finto.giornata.avvisa(Autore(ulid('S'), "Sara"), finto.contenuti.aggiungi("Pagella inventata"))
        val giulia = finto.giornata.avvisa(Autore(ulid('G'), "Giulia"), finto.contenuti.aggiungi("Referto inventato"))
        val bolletta = finto.giornata.ricorda(finto.voci.aggiungiPagamento("Bolletta inventata", 100, oggiInventato()))
        arriva(TipoAvviso.NUOVI_CONTENUTI, sara)
        arriva(TipoAvviso.NUOVI_CONTENUTI, giulia)
        arriva(TipoAvviso.PROMEMORIA, bolletta)
        finche("le notifiche") { presenti().containsAll(setOf(sara, giulia, bolletta)) }
        assertEquals(emptyList<String>(), gestore.raggruppate())
        // Lo stesso messaggio, di nuovo.
        val suoni = schermo.suoni(app.packageName)
        arriva(TipoAvviso.NUOVI_CONTENUTI, giulia)
        assertEquals(emptyList<String>(), gestore.raggruppate())
        assertEquals(suoni, schermo.suoni(app.packageName))
        assertEquals(setOf(sara, giulia, bolletta), presenti())
        schermo.comando("cmd statusbar expand-notifications")
        schermo.finche("la notifica") { schermo.quante("Giulia ha aggiunto 1 contenuto") == 1 }
        schermo.tocca("Giulia ha aggiunto 1 contenuto")
        schermo.finche("il suo contenuto") { schermo.leggibile().let { l -> "Referto inventato" in l && l.any { "Cosa ho letto" in it } } }
        finche("solo quella tolta") { presenti() != setOf(sara, giulia, bolletta) }
        assertEquals(emptyList<String>(), gestore.raggruppate())
        assertEquals(setOf(sara, bolletta), presenti())
    }
}
