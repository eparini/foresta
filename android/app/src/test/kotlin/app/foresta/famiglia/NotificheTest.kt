package app.foresta.famiglia

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import app.foresta.contratto.models.Autore
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.Evento
import app.foresta.contratto.models.Ruolo
import app.foresta.contratto.models.StatoPagamento
import app.foresta.contratto.models.TipoVoce
import app.foresta.dati.Foresta
import app.foresta.dati.StatoSessione
import app.foresta.famiglia.BackendFinto.Companion.membro
import app.foresta.famiglia.BackendFinto.Companion.ulid
import app.foresta.famiglia.caricamento.FabbricaLavori
import app.foresta.famiglia.notifiche.LavoroNotifica
import app.foresta.famiglia.notifiche.Messaggio
import app.foresta.famiglia.notifiche.Meta
import app.foresta.famiglia.notifiche.NotificheFamiglia
import app.foresta.famiglia.notifiche.Ricezione
import app.foresta.famiglia.notifiche.TipoAvviso
import app.foresta.famiglia.notifiche.pianificaNotifica
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** F-NOT-01…05: dal messaggio di Firebase, qui finto, alla notifica e al tocco. */
@RunWith(RobolectricTestRunner::class)
class NotificheTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val gestore = app.getSystemService(NotificationManager::class.java)
    private val sara = membro('S', "Sara", Colore.sole, Ruolo.membro)
    private val backend = BackendFinto().conFamiglia(sara)
    private val deposito = DepositoFinto("refresh")
    private val copia = BozzeFinte()
    private val postino = PostinoFinto()
    private val autrice = Autore(sara.id, sara.nome)
    private lateinit var foresta: Foresta
    private lateinit var dipendenze: Dipendenze

    @Before
    fun prepara() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        avvia()
        val configurazione = Configuration.Builder().setExecutor(SynchronousExecutor()).setWorkerFactory(FabbricaLavori { dipendenze }).build()
        WorkManagerTestInitHelper.initializeTestWorkManager(app, configurazione)
    }

    @After
    fun chiudi() = backend.close()

    /** Un processo nuovo, con ciò che è rimasto sul telefono. */
    private fun avvia(con: DepositoFinto = deposito) {
        foresta = backend.foresta(con, copia)
        dipendenze = backend.segui(Dipendenze(foresta, GoogleFinto(), BozzeFinte(), app, postino = postino))
        // Come MessaggiFirebase: la risposta arriva dopo, su un altro filo.
        postino.allaIscrizione = { dipendenze.operazioni.ambito.launch { dipendenze.ricezione.registra("fid-inventato") } }
    }

    private fun entra() = runBlocking {
        foresta.avvia()
        foresta.aggiorna()
        dipendenze.notifiche.appDavanti()
    }

    private fun finche(motivo: String, condizione: () -> Boolean) {
        val limite = System.nanoTime() + LIMITE * 1_000_000
        while (!condizione()) {
            shadowOf(app.mainLooper).idle()
            check(System.nanoTime() < limite) { "Non è successo: $motivo" }
            Thread.sleep(5)
        }
    }

    private fun ricevi(tipo: TipoAvviso, id: String, membroId: String = ulid('E')) =
        runBlocking { dipendenze.ricezione.ricevi(Messaggio(tipo, id, membroId)) }

    private fun mostrate() = gestore.activeNotifications.map { it.notification }
    private val Notification.titolo get() = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
    private val Notification.testo get() = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
    private fun meta(notifica: Notification) = Verso.Notifica.da(shadowOf(notifica.contentIntent).savedIntent)!!.also { assertEquals(ulid('E'), it.membroId) }.meta

    @Test
    fun `F-NOT-02 un contenuto apre quello, più contenuti il gruppo`() {
        entra()
        val pagella = backend.contenuti.aggiungi("Pagella segreta", autore = sara)
        val altro = backend.contenuti.aggiungi("Referto segreto", autore = sara)
        val uno = backend.giornata.avvisa(autrice, pagella)
        ricevi(TipoAvviso.NUOVI_CONTENUTI, uno)
        mostrate().single().run {
            assertEquals("Sara ha aggiunto 1 contenuto", titolo)
            assertEquals("nuovi_contenuti", channelId)
            assertEquals(Meta.Contenuto(pagella.id), meta(this))
        }
        gestore.cancelAll()
        val due = backend.giornata.avvisa(autrice, pagella, altro)
        ricevi(TipoAvviso.NUOVI_CONTENUTI, due)
        assertEquals("Sara ha aggiunto 2 contenuti", mostrate().single().titolo)
        assertEquals(Meta.Gruppo(due), meta(mostrate().single()))
    }

    @Test
    fun `F-NOT-04 a telefono bloccato niente titoli, importi o nomi`() {
        entra()
        val bolletta = backend.voci.aggiungiPagamento("Visita inventata", 8_430, oggiInventato().plusDays(1))
        ricevi(TipoAvviso.PROMEMORIA, backend.giornata.ricorda(bolletta))
        val notifica = mostrate().single()
        assertEquals("promemoria", notifica.channelId)
        assertEquals("Visita inventata", notifica.titolo)
        assertEquals("Scade domani", notifica.testo)
        // Che cosa si vede davvero da bloccato lo prova NotificheBloccateTest, sull'emulatore.
        assertEquals(Notification.VISIBILITY_SECRET, notifica.visibility)
        assertNull(notifica.publicVersion)
        // Solo i testi: gli altri valori contengono numeri a caso, come il codice di un oggetto.
        @Suppress("DEPRECATION")
        val testi = notifica.extras.keySet().map { notifica.extras.get(it) }.filterIsInstance<CharSequence>()
        assertTrue("$testi", "Visita inventata" in testi.map { it.toString() } && testi.none { "84" in it })
        assertEquals(bolletta.id, (meta(notifica) as Meta.Voce).id)
    }

    @Test
    fun `F-CAL-05 il promemoria di un evento dice giorno e ora`() {
        entra()
        val evento: Evento = backend.voci.aggiungiEvento("Dentista", oggiInventato().plusDays(1), "16:30")
        ricevi(TipoAvviso.PROMEMORIA, backend.giornata.ricorda(evento))
        assertEquals("Domani alle 16.30", mostrate().single().testo)
        assertEquals(Meta.Voce(TipoVoce.evento, evento.id, oggiInventato().plusDays(1)), meta(mostrate().single()))
    }

    @Test
    fun `ciò che intanto è sparito non si dice`() {
        entra()
        val pagella = backend.contenuti.aggiungi("Pagella", autore = sara)
        val gruppo = backend.giornata.avvisa(autrice, pagella)
        backend.contenuti.cambiaAltrove(pagella.id) { copy(eliminatoIl = OffsetDateTime.now(ZoneOffset.UTC)) }
        ricevi(TipoAvviso.NUOVI_CONTENUTI, gruppo)
        val bolletta = backend.voci.aggiungiPagamento("Bolletta", 100, oggiInventato())
        val promemoria = backend.giornata.ricorda(bolletta)
        backend.voci.cambiaPagamento(bolletta.id) { copy(stato = StatoPagamento.pagato) }
        ricevi(TipoAvviso.PROMEMORIA, promemoria)
        ricevi(TipoAvviso.NUOVI_CONTENUTI, ulid('Z')) // 404
        val dentista = backend.voci.aggiungiEvento("Dentista", oggiInventato().plusDays(1))
        val spostato = backend.giornata.ricorda(dentista)
        backend.voci.cambiaEvento(dentista.id) { copy(giorno = giorno.plusDays(7)) }
        ricevi(TipoAvviso.PROMEMORIA, spostato)
        assertEquals(0, mostrate().size)
    }

    @Test
    fun `se il server non risponde resta un testo generico, che si apre lo stesso`() {
        entra()
        val gruppo = backend.giornata.avvisa(autrice, backend.contenuti.aggiungi("Pagella", autore = sara))
        backend.offline = true
        avvia() // Il processo era morto: chi è dentro lo dice la copia sul telefono.
        ricevi(TipoAvviso.NUOVI_CONTENUTI, gruppo)
        mostrate().single().run {
            assertEquals("Nuovi contenuti", titolo)
            assertEquals(Meta.Gruppo(gruppo), meta(this))
        }
    }

    @Test
    fun `se non è per chi è dentro non si mostra e non si chiede nulla`() {
        entra()
        val gruppo = backend.giornata.avvisa(autrice, backend.contenuti.aggiungi("Pagella", autore = sara))
        backend.richieste.clear()
        ricevi(TipoAvviso.NUOVI_CONTENUTI, gruppo, membroId = sara.id)
        assertEquals(0, mostrate().size)
        assertTrue(backend.richieste.none { "notifiche" in it.url.encodedPath })
        avvia(DepositoFinto())
        ricevi(TipoAvviso.NUOVI_CONTENUTI, gruppo)
        assertEquals(0, mostrate().size)
    }

    @Test
    fun `chi esce mentre si leggono i dettagli non lascia notifiche`() {
        entra()
        val gruppo = backend.giornata.avvisa(autrice, backend.contenuti.aggiungi("Pagella", autore = sara))
        backend.primaDiRispondere = { if ("notifiche" in it.url.encodedPath) runBlocking { foresta.esci(foresta.turno) } }
        ricevi(TipoAvviso.NUOVI_CONTENUTI, gruppo)
        assertEquals(0, mostrate().size)
    }

    @Test
    fun `se il server non risponde e intanto entra un altro, niente nemmeno di generico`() {
        entra()
        val gruppo = backend.giornata.avvisa(autrice, backend.contenuti.aggiungi("Pagella", autore = sara))
        val fine = CountDownLatch(1)
        var cambiato = false
        backend.primaDiRispondere = {
            if ("notifiche" in it.url.encodedPath) {
                runBlocking {
                    foresta.esci(foresta.turno)
                    foresta.accedi("token-inventato")
                }
                cambiato = true
                fine.await() // La risposta non arriva più: scade l'attesa.
            }
        }
        val ricezione = Ricezione(app, foresta, postino, NotificheFamiglia(app), attesa = 3_000)
        runBlocking { ricezione.ricevi(Messaggio(TipoAvviso.NUOVI_CONTENUTI, gruppo, ulid('E'))) }
        fine.countDown()
        assertTrue(cambiato)
        assertEquals(0, mostrate().size)
    }

    @Test
    fun `lo stesso messaggio due volte è una notifica sola`() {
        registrato() // Se no la registrazione può arrivare fra le richieste contate sotto.
        val gruppo = backend.giornata.avvisa(autrice, backend.contenuti.aggiungi("Pagella", autore = sara))
        val messaggio = Messaggio(TipoAvviso.NUOVI_CONTENUTI, gruppo, ulid('E'))
        pianificaNotifica(app, messaggio, urgente = true)
        finche("la notifica") { mostrate().size == 1 }
        fun lavori() = WorkManager.getInstance(app).getWorkInfosForUniqueWork("notifica-$gruppo").get()
        finche("la fine del lavoro") { lavori().single().state.isFinished }
        gestore.cancelAll() // Vista e scartata.
        backend.richieste.clear()
        pianificaNotifica(app, messaggio, urgente = true)
        shadowOf(app.mainLooper).idle()
        assertEquals(1, lavori().size)
        Thread.sleep(200)
        assertEquals(0, mostrate().size)
        assertTrue(backend.richieste.isEmpty())
        // Anche se WorkManager se n'è dimenticato, la notifica resta una.
        ricevi(TipoAvviso.NUOVI_CONTENUTI, gruppo)
        ricevi(TipoAvviso.NUOVI_CONTENUTI, gruppo)
        assertEquals(1, mostrate().size)
    }

    @Test
    fun `nei dati del lavoro solo identificativi`() {
        assertEquals(LavoroNotifica::class.java.name, "app.foresta.famiglia.notifiche.LavoroNotifica")
        val buono = mapOf("tipo" to "promemoria", "notificaId" to ulid('N'), "membroId" to ulid('E'))
        assertEquals(TipoAvviso.PROMEMORIA, Messaggio.da(buono)?.tipo)
        listOf("tipo" to "pubblicita", "tipo" to null, "notificaId" to "../io", "membroId" to null).forEach {
            assertNull("$it", Messaggio.da(buono + it))
        }
    }

    @Test
    fun `F-NOT-01 il telefono si registra quando si apre l'app, e una volta sola`() {
        entra()
        finche("la registrazione") { backend.giornata.dispositivi.values.toList() == listOf("fid-inventato") }
        val id = backend.giornata.dispositivi.keys.single()
        dipendenze.notifiche.appDavanti()
        runBlocking { foresta.aggiorna() }
        shadowOf(app.mainLooper).idle()
        Thread.sleep(200)
        assertEquals(listOf("iscrivi"), postino.chiamate.toList())
        // Firebase ha cambiato identificativo.
        runBlocking { dipendenze.ricezione.registra("fid-nuovo") }
        assertEquals(mapOf(id to "fid-nuovo"), backend.giornata.dispositivi.toMap())
        // Al prossimo avvio si registra di nuovo, con lo stesso id.
        avvia()
        entra()
        finche("la seconda registrazione") { backend.giornata.dispositivi[id] == "fid-inventato" }
        assertEquals(1, backend.giornata.dispositivi.size)
    }

    private fun registrato() {
        entra()
        finche("la registrazione") { backend.giornata.dispositivi.isNotEmpty() }
    }

    private fun arriva() = backend.giornata.avvisa(autrice, backend.contenuti.aggiungi("Pagella", autore = sara))
        .also { ricevi(TipoAvviso.NUOVI_CONTENUTI, it) }

    @Test
    fun `F-NOT-01 chi esce senza rete non lascia notifiche, e la disiscrizione si riprova finché riesce`() {
        registrato()
        val gruppo = arriva()
        assertEquals(1, mostrate().size)
        fun disiscrizioni() = postino.chiamate.count { it == "disiscrivi" }
        backend.offline = true
        postino.rete = false
        runBlocking { foresta.esci(foresta.turno) }
        finche("la disiscrizione") { disiscrizioni() == 1 }
        assertEquals(0, mostrate().size)
        assertEquals(StatoSessione.Assente(false), foresta.statoSessione.value)
        assertTrue(copia.scritte.isEmpty())
        dipendenze.notifiche.appDavanti()
        finche("il secondo tentativo, riaprendo l'app") { disiscrizioni() == 2 }
        // Un messaggio che arriva lo stesso non si mostra, e serve a riprovare.
        ricevi(TipoAvviso.NUOVI_CONTENUTI, gruppo)
        assertEquals(3, disiscrizioni())
        avvia(DepositoFinto()) // Anche dopo che il processo è morto.
        postino.rete = true
        ricevi(TipoAvviso.NUOVI_CONTENUTI, gruppo)
        finche("il quarto") { disiscrizioni() == 4 }
        ricevi(TipoAvviso.NUOVI_CONTENUTI, gruppo)
        dipendenze.notifiche.appDavanti()
        ozia()
        assertEquals("riuscita, non si riprova più", 4, disiscrizioni())
        assertEquals(0, mostrate().size)
    }

    private fun ozia() = repeat(40) {
        shadowOf(app.mainLooper).idle()
        Thread.sleep(5)
    }

    @Test
    fun `F-NOT-01 chi entra mentre si riprova non viene disiscritto`() {
        registrato()
        val gruppo = arriva()
        val risposta = CompletableDeferred<Unit>()
        postino.rete = false
        postino.primaDiDisiscrivere = { risposta.await() }
        runBlocking { foresta.esci(foresta.turno) }
        finche("il primo tentativo") { postino.chiamate.last() == "disiscrivi" }
        // Il secondo aspetta il primo, e intanto qualcuno entra.
        val secondo = CoroutineScope(Dispatchers.Default).launch { dipendenze.ricezione.ricevi(Messaggio(TipoAvviso.NUOVI_CONTENUTI, gruppo, ulid('E'))) }
        Thread.sleep(200)
        runBlocking {
            foresta.accedi("token-inventato")
            foresta.aggiorna()
        }
        backend.giornata.dispositivi.clear()
        risposta.complete(Unit)
        finche("la registrazione di chi è entrato") { secondo.isCompleted && backend.giornata.dispositivi.isNotEmpty() }
        dipendenze.notifiche.appDavanti()
        ozia()
        assertEquals(listOf("iscrivi", "disiscrivi", "iscrivi"), postino.chiamate.toList())
    }

    @Test
    fun `F-NOT-01 all'uscita le notifiche non aspettano una registrazione in corso, e chi rientra si registra`() {
        registrato()
        arriva()
        val risposta = CountDownLatch(1)
        backend.primaDiRispondere = { if ("dispositivi" in it.url.encodedPath) risposta.await() }
        val inCorso = CoroutineScope(Dispatchers.Default).launch { dipendenze.ricezione.registra("fid-nuovo") }
        try {
            finche("la richiesta") { backend.richieste.count { "dispositivi" in it.url.encodedPath } == 2 }
            runBlocking { foresta.esci(foresta.turno) }
            finche("le notifiche tolte") { mostrate().isEmpty() }
            assertTrue(inCorso.isActive)
            // Rientra prima che quella registrazione finisca.
            runBlocking {
                foresta.accedi("token-inventato")
                foresta.aggiorna()
            }
            ozia()
            assertEquals(1, postino.chiamate.size)
        } finally {
            risposta.countDown()
        }
        finche("la nuova registrazione") { postino.chiamate.toList() == listOf("iscrivi", "iscrivi") }
    }

    @Test
    fun `F-NOT-01 chi esce e rientra prima che l'uscita si veda si registra di nuovo`() {
        registrato()
        runBlocking {
            foresta.esci(foresta.turno)
            foresta.accedi("token-inventato")
            foresta.aggiorna()
        }
        finche("la nuova registrazione") { postino.chiamate.toList() == listOf("iscrivi", "iscrivi") }
    }

    @Test
    fun `F-NOT-01 un identificativo cambiato ad app chiusa arriva al server`() {
        registrato()
        val id = backend.giornata.dispositivi.keys.single()
        avvia() // Il processo era morto, e l'ha svegliato Firebase.
        runBlocking { dipendenze.ricezione.registra("fid-nuovo") }
        assertEquals(mapOf(id to "fid-nuovo"), backend.giornata.dispositivi.toMap())
        copia.scritte.clear()
        avvia()
        runBlocking { dipendenze.ricezione.registra("fid-nuovissimo") }
        assertEquals(mapOf(id to "fid-nuovissimo"), backend.giornata.dispositivi.toMap())
        avvia(DepositoFinto())
        runBlocking { dipendenze.ricezione.registra("fid-di-nessuno") }
        assertEquals(mapOf(id to "fid-nuovissimo"), backend.giornata.dispositivi.toMap())
    }

    @Test
    fun `se le notifiche sono spente il telefono si toglie`() {
        entra()
        finche("la registrazione") { backend.giornata.dispositivi.isNotEmpty() }
        shadowOf(gestore).setNotificationsEnabled(false)
        backend.offline = true
        dipendenze.notifiche.appDavanti()
        shadowOf(app.mainLooper).idle()
        Thread.sleep(200)
        assertFalse("senza rete si riprova dopo", "disiscrivi" in postino.chiamate)
        backend.offline = false
        dipendenze.notifiche.appDavanti()
        finche("la disiscrizione") { "disiscrivi" in postino.chiamate }
        assertTrue(backend.giornata.dispositivi.isEmpty())
        shadowOf(gestore).setNotificationsEnabled(true)
        dipendenze.notifiche.appDavanti()
        finche("la nuova registrazione") { backend.giornata.dispositivi.isNotEmpty() }
    }

    @Test
    fun `F-NOT-01 senza permesso, o se l'app l'ha svegliata Android, il telefono non si registra`() {
        shadowOf(gestore).setNotificationsEnabled(false)
        entra()
        runBlocking { dipendenze.ricezione.registra("fid-inventato") } // Firebase può averlo dato prima.
        ozia()
        assertTrue(postino.chiamate.isEmpty() && backend.giornata.dispositivi.isEmpty())
        shadowOf(gestore).setNotificationsEnabled(true)
        avvia()
        arriva()
        ozia()
        assertEquals(1, mostrate().size)
        assertEquals(emptyList<String>(), postino.chiamate.toList())
        dipendenze.notifiche.appDavanti()
        finche("la registrazione, all'apertura") { postino.chiamate.toList() == listOf("iscrivi") }
    }

    @Test
    fun `due notifiche insieme portano ognuna al suo posto, e suonano una volta sola`() {
        entra()
        val uno = arriva()
        val due = arriva()
        val bolletta = backend.voci.aggiungiPagamento("Bolletta", 100, oggiInventato())
        val tre = backend.giornata.ricorda(bolletta)
        ricevi(TipoAvviso.PROMEMORIA, tre)
        val mete = gestore.activeNotifications.associate { it.tag to meta(it.notification) }
        val contenuti = backend.contenuti.tutti.map { it.id }
        assertEquals(setOf(uno, due, tre), mete.keys)
        assertEquals(contenuti.toSet(), setOf(mete[uno], mete[due]).map { (it as Meta.Contenuto).id }.toSet())
        assertEquals(bolletta.id, (mete[tre] as Meta.Voce).id)
        mostrate().forEach { assertTrue(it.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0) }
    }

    @Test
    fun `F-NOT-05 due canali, con i nomi del contratto`() {
        val canali = gestore.notificationChannels.associate { it.id to it.name.toString() }
        assertEquals("Nuovi contenuti", canali["nuovi_contenuti"])
        assertEquals("Promemoria", canali["promemoria"])
    }

    @Test
    fun `un intento malfatto non porta da nessuna parte`() {
        val vuoto = Intent(Verso.Notifica.AZIONE_NOTIFICA)
        assertNull(Verso.Notifica.da(vuoto))
        assertNull(Verso.Notifica.da(vuoto.putExtra("membroId", ulid('E')).putExtra("dove", "altrove").putExtra("id", ulid('A'))))
        assertNull(Verso.Notifica.da(vuoto.putExtra("dove", "evento").putExtra("giorno", "ieri")))
    }
}
