package app.foresta.dati

import app.foresta.contratto.models.CodiceErrore
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okio.BufferedSink
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private const val CONVERSAZIONE = "01JFRX0000000000000000000C"
private const val DOMANDA = "01JFRX0000000000000000000D"
private const val RISPOSTA = "01JFRX0000000000000000000R"

class ConversazioniTest {
    private val server = MockWebServer()
    private val richieste = CopyOnWriteArrayList<RecordedRequest>()
    private val pause = CopyOnWriteArrayList<Long>()

    /** Le risposte a una domanda, una per tentativo; poi vale l'ultima. */
    private val invii = ArrayDeque<MockResponse>()
    private val letture = ArrayDeque<MockResponse>()
    private lateinit var foresta: Foresta

    private val domanda = Domanda(CONVERSAZIONE, "chiave-inventata-1", "Quando è la festa?")

    private fun json(corpo: String, stato: Int = 200) =
        MockResponse.Builder().code(stato).addHeader("Content-Type", "application/json").body(corpo).build()

    private fun problema(stato: Int, codice: String) = MockResponse.Builder().code(stato)
        .addHeader("Content-Type", "application/problem+json").body("""{"title":"x","status":$stato,"codice":"$codice"}""").build()

    private fun flusso(vararg eventi: String) = MockResponse.Builder()
        .addHeader("Content-Type", "text/event-stream; charset=utf-8").chunkedBody(eventi.joinToString(""), 3).build()

    private val inizio = "event: inizio\ndata: {\"domandaId\":\"$DOMANDA\",\"rispostaId\":\"$RISPOSTA\"}\n\n"
    private fun pezzo(testo: String) = "event: testo\ndata: {\"testo\":\"$testo\"}\n\n"
    private fun messaggio(stato: String, testo: String = "Il 12 giugno.", codice: String = "null") =
        """{"id":"$RISPOSTA","autore":"foresta","stato":"$stato","testo":"$testo","evidenza":"12 giugno",
            "fonti":[{"contenutoId":"01JFRX0000000000000000000F","titolo":"Circolare","pagina":2,"disponibile":true}],
            "codiceErrore":$codice,"creatoIl":"2026-12-24T09:00:00Z"}"""
    private val fine = "event: fine\ndata: {\"messaggio\":${messaggio("completo").replace("\n", "")}}\n\n"
    private fun conversazione(vararg messaggi: String) = json(
        """{"conversazione":{"id":"$CONVERSAZIONE","titolo":"Quando","creataIl":"2026-12-24T09:00:00Z","aggiornataIl":"2026-12-24T09:00:00Z"},
            "messaggi":[${messaggi.joinToString()}],"cursore":null}""",
    )
    private val caduta = MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()

    private fun ArrayDeque<MockResponse>.prossima() = synchronized(this) { if (size > 1) removeFirst() else first() }

    @Before
    fun prepara() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                richieste += request
                val percorso = request.url.encodedPath.removePrefix("/v1/")
                return when {
                    percorso.startsWith("auth/") -> json(
                        """{"tokenAccesso":"accesso-${richieste.size}","scadeIl":"2026-12-24T10:30:00Z","refreshToken":"refresh","refreshScadeIl":"2027-02-22T10:00:00Z"}""",
                    ).newBuilder().addHeader("Connection", "close").build() // Una connessione rimasta aperta conterebbe come domanda partita.
                    percorso.endsWith("/messaggi") -> invii.prossima()
                    percorso == "conversazioni/$CONVERSAZIONE" -> letture.prossima()
                    else -> problema(404, "non_trovato")
                }
            }
        }
        server.start()
        foresta = Foresta(
            server.url("/v1/").toString(),
            object : DepositoToken {
                override fun leggi(): String? = null
                override fun leggiUtente(): String? = null
                override fun scriviUtente(utente: String?) = Unit
                override fun scrivi(token: String) = Unit
                override fun cancella() = Unit
            },
            pausa = { pause += it },
        )
        runBlocking { foresta.accedi("token-google") }
    }

    @After
    fun chiudi() = server.close()

    private fun inviate() = richieste.filter { it.url.encodedPath.endsWith("/messaggi") }
    private fun rilette() = richieste.count { it.method == "GET" }

    private suspend fun chiedi(domanda: Domanda = this.domanda): Pair<List<EventoRisposta>, ErroreForesta?> {
        val eventi = mutableListOf<EventoRisposta>()
        val errore = try {
            foresta.conversazioni.chiedi(foresta.turno, domanda).collect { eventi += it }
            null
        } catch (e: ErroreForesta) {
            e
        }
        return eventi to errore
    }

    @Test
    fun `F-CHA-02 la risposta arriva a pezzi e finisce con il messaggio completo`() = runBlocking {
        invii += flusso(inizio, ": vivo\n\n", "event: umore\ndata: ?\n\n", pezzo("Il 12 "), pezzo("giugno 🌲"), fine)
        val (eventi, errore) = chiedi()
        assertEquals(null, errore)
        assertEquals(EventoRisposta.Inizio(DOMANDA, RISPOSTA), eventi[0])
        assertEquals("Il 12 giugno 🌲", eventi.filterIsInstance<EventoRisposta.Pezzo>().joinToString("") { it.testo })
        assertEquals("12 giugno", (eventi.last() as EventoRisposta.Fine).messaggio.evidenza)
        assertEquals("chiave-inventata-1", inviate().single().headers["Idempotency-Key"])
        assertEquals("""{"testo":"Quando è la festa?"}""", inviate().single().body!!.utf8())
        assertEquals("nessuna attesa", emptyList<Long>(), pause)
    }

    @Test
    fun `F-CHA-02 un pezzo arriva prima che la risposta sia finita`() = runBlocking {
        val via = CountDownLatch(1)
        invii += MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(object : MockResponseBody {
            override val contentLength = -1L
            override fun writeTo(sink: BufferedSink) {
                sink.writeUtf8(inizio + pezzo("Il")).flush()
                via.await()
                sink.writeUtf8(fine).flush()
            }
        }).build()
        val primo = CompletableDeferred<String>()
        val tutti = async(Dispatchers.Default) {
            val visti = mutableListOf<EventoRisposta>()
            foresta.conversazioni.chiedi(foresta.turno, domanda).collect {
                visti += it
                if (it is EventoRisposta.Pezzo) primo.complete(it.testo)
            }
            visti
        }
        assertEquals("Il", primo.await())
        via.countDown()
        assertTrue(tutti.await().last() is EventoRisposta.Fine)
    }

    @Test
    fun `F-CHA-02 se cade a meta rilegge la conversazione e non rifa la domanda`() = runBlocking {
        invii += flusso(inizio, pezzo("Il 12"))
        letture += conversazione(messaggio("in_corso", ""))
        letture += caduta
        letture += problema(503, "errore_interno")
        letture += conversazione(messaggio("completo"))
        val (eventi, errore) = chiedi()
        assertEquals(null, errore)
        assertTrue(eventi.last() is EventoRisposta.Fine)
        assertTrue(EventoRisposta.Riprendo in eventi)
        assertEquals(1, inviate().size)
        assertEquals("attese crescenti", pause.sorted().distinct(), pause)
    }

    @Test
    fun `F-CHA-02 se cade prima dell'inizio ripete con la stessa chiave`() = runBlocking {
        repeat(2) { invii += caduta }
        invii += problema(409, "risposta_in_corso")
        invii += flusso(inizio, fine)
        letture += conversazione() // Intanto il server ha finito.
        val (eventi, errore) = chiedi()
        assertEquals(null, errore)
        assertTrue(eventi.last() is EventoRisposta.Fine)
        assertTrue(inviate().size >= 3)
        assertEquals(setOf("chiave-inventata-1"), inviate().map { it.headers["Idempotency-Key"] }.toSet())
        assertEquals(1, inviate().map { it.body!!.utf8() }.toSet().size)
        assertEquals(1, rilette())
    }

    @Test
    fun `F-CHA-02 dopo un limite smette e dice che non si sa`() = runBlocking {
        invii += flusso(inizio)
        letture += conversazione(messaggio("in_corso", ""))
        val (_, errore) = chiedi()
        assertTrue(errore is ErroreForesta.EsitoIncerto)
        assertEquals(1, inviate().size)
        assertEquals(pause.size, rilette())
        assertTrue("oltre i 3 minuti dopo i quali il server si arrende", pause.sum() > 190_000L)
    }

    private fun chiesta(testo: String) = messaggio("completo", testo).replace(RISPOSTA, DOMANDA).replace("\"foresta\"", "\"persona\"")

    @Test
    fun `F-CHA-02 se in corso c'e questa domanda ne aspetta la risposta`() = runBlocking {
        invii += problema(409, "risposta_in_corso")
        letture += conversazione(messaggio("in_corso", ""), chiesta(domanda.testo))
        letture += conversazione(messaggio("completo"), chiesta(domanda.testo))
        val (eventi, errore) = chiedi()
        assertEquals(null, errore)
        assertEquals(EventoRisposta.Inizio(DOMANDA, RISPOSTA), eventi.first())
        assertTrue(eventi.last() is EventoRisposta.Fine)
        assertEquals(1, inviate().size)
    }

    @Test
    fun `F-CHA-02 se in corso c'e un'altra domanda questa non e stata presa`() = runBlocking {
        invii += problema(409, "risposta_in_corso")
        letture += conversazione(messaggio("in_corso", ""), chiesta("Un'altra?"))
        val (eventi, errore) = chiedi()
        assertEquals(CodiceErrore.risposta_in_corso, errore?.codice)
        assertEquals(emptyList<EventoRisposta>(), eventi)
        assertEquals(1, inviate().size)
    }

    @Test
    fun `F-CHA-02 se dopo il 409 non riesce a leggere ripete con la stessa chiave`() = runBlocking {
        invii += problema(409, "risposta_in_corso")
        invii += flusso(inizio, fine)
        letture += problema(503, "errore_interno")
        val (eventi, errore) = chiedi()
        assertEquals(null, errore)
        assertTrue(eventi.last() is EventoRisposta.Fine)
        assertEquals(1, inviate().map { it.headers["Idempotency-Key"] }.toSet().size)
    }

    @Test
    fun `F-CHA-02 la stessa chiave dopo un errore ridice l'errore`() = runBlocking {
        invii += flusso(inizio, "event: errore\ndata: {\"codice\":\"tetto_ai_raggiunto\"}\n\n")
        val (eventi, errore) = chiedi()
        assertEquals(null, errore)
        assertEquals(listOf(EventoRisposta.Inizio(DOMANDA, RISPOSTA), EventoRisposta.Errore(CodiceErrore.tetto_ai_raggiunto)), eventi)
        assertEquals(1, inviate().size)
    }

    @Test
    fun `il tetto non si ripete da solo, nemmeno dopo una caduta`() = runBlocking {
        repeat(2) { invii += caduta }
        invii += problema(429, "tetto_ai_raggiunto")
        val (_, errore) = chiedi()
        assertTrue("una delle prime può essere arrivata", errore is ErroreForesta.EsitoIncerto)
        assertEquals(CodiceErrore.tetto_ai_raggiunto, errore?.radice?.codice)
        val quante = inviate().size
        assertEquals("dopo il rifiuto non si aspetta più", pause.size, quante - 1)
        assertTrue(quante in 2..3) // OkHttp può ripetere da solo dopo una caduta.
    }

    @Test
    fun `F-CHA-02 un errore non dice che una domanda gia mandata non e stata presa`() = runBlocking {
        invii += problema(429, "tetto_ai_raggiunto")
        assertTrue(chiedi(domanda.copy(incerta = true)).second is ErroreForesta.EsitoIncerto)
        assertTrue(chiedi().second is ErroreForesta.Rifiutato)
        letture += problema(429, "troppe_richieste")
        assertTrue(chiedi(domanda.copy(rispostaId = RISPOSTA)).second is ErroreForesta.EsitoIncerto)
        server.close()
        assertTrue(chiedi(domanda.copy(incerta = true)).second is ErroreForesta.EsitoIncerto)
        assertTrue(chiedi(domanda.copy(rispostaId = RISPOSTA)).second is ErroreForesta.EsitoIncerto)
        assertTrue(chiedi().second is ErroreForesta.ReteAssente)
    }

    @Test
    fun `F-CHA-02 riconosce la propria domanda anche se il server l'ha ripulita`() = runBlocking {
        invii += problema(409, "risposta_in_corso")
        letture += conversazione(messaggio("in_corso", ""), chiesta("Perché? 👩\u200D🚀"))
        letture += conversazione(messaggio("completo"), chiesta("Perché? 👩\u200D🚀"))
        val (eventi, _) = chiedi(domanda.copy(testo = "\u200BPerche\u0301? 👩\u200D🚀 \uFEFF"))
        assertTrue(eventi.last() is EventoRisposta.Fine)
    }

    @Test
    fun `il testo si ripulisce come fa il server`() {
        assertEquals("a\nb\nc\td e", ripulita(" a\r\nb\u000Bc\td\u0007e\u202E "))
        assertEquals("\u00E8", ripulita("e\u0300"))
        assertEquals("a?", ripulita("a\uD83D"))
        assertTrue(!stessaDomanda("Quando?", "quando?"))
    }

    @Test
    fun `F-CHA-02 se durante l'attesa la chiave scade non rimanda piu nulla`() = runBlocking {
        invii += caduta
        val prime = suspend {
            val eventi = mutableListOf<EventoRisposta>()
            try {
                foresta.conversazioni.chiedi(foresta.turno, domanda) { pause.isEmpty() }.collect { eventi += it }
                null
            } catch (e: ErroreForesta) {
                e
            } to eventi
        }
        val (errore, _) = prime()
        assertTrue(errore is ErroreForesta.EsitoIncerto)
        assertEquals("un'attesa, poi si ferma", 1, pause.size)
        // Se la risposta è già cominciata si rilegge soltanto: non serve la chiave.
        pause.clear()
        invii.clear()
        invii += flusso(inizio)
        letture += conversazione(messaggio("completo"))
        val (nessuno, eventi) = prime()
        assertEquals(null, nessuno)
        assertTrue(eventi.last() is EventoRisposta.Fine)
    }

    @Test
    fun `una risposta gia presa si aspetta senza rimandare la domanda`() = runBlocking {
        letture += conversazione(messaggio("errore", "", "\"tetto_ai_raggiunto\""))
        val (eventi, _) = chiedi(domanda.copy(rispostaId = RISPOSTA))
        assertEquals(CodiceErrore.tetto_ai_raggiunto, (eventi.single() as EventoRisposta.Errore).codice)
        assertEquals(0, inviate().size)
    }

    @Test
    fun `un rifiuto si dice subito`() = runBlocking {
        listOf(429 to "tetto_ai_raggiunto", 503 to "chat_non_disponibile", 429 to "troppe_richieste", 400 to "dati_non_validi", 500 to "errore_interno")
            .forEach { (stato, codice) ->
                invii.clear()
                invii += problema(stato, codice)
                val (eventi, errore) = chiedi()
                assertEquals(codice, errore?.radice?.codice?.value)
                // Con un 500 può averla salvata prima di rompersi.
                assertEquals(codice == "errore_interno", errore is ErroreForesta.EsitoIncerto)
                assertEquals(emptyList<EventoRisposta>(), eventi)
            }
        assertEquals(emptyList<Long>(), pause)
    }

    @Test
    fun `senza rete la domanda non parte, e lo si sa`() = runBlocking {
        server.close()
        val (eventi, errore) = chiedi()
        assertTrue(errore is ErroreForesta.ReteAssente)
        assertEquals(emptyList<EventoRisposta>(), eventi)
        assertEquals(emptyList<Long>(), pause)
    }

    @Test
    fun `una pagina al posto del flusso non e una risposta`() = runBlocking {
        invii += MockResponse.Builder().addHeader("Content-Type", "text/html").body("<html>event: fine").build()
        invii += flusso(inizio, fine)
        val (eventi, errore) = chiedi()
        assertEquals(null, errore)
        assertEquals(EventoRisposta.Riprendo, eventi.first())
    }

    @Test
    fun `con il token scaduto lo rinnova e manda la domanda una volta sola`() = runBlocking {
        invii += problema(401, "sessione_non_valida")
        invii += flusso(inizio, fine)
        val (eventi, _) = chiedi()
        assertTrue(eventi.last() is EventoRisposta.Fine)
        assertEquals(2, inviate().size)
        assertEquals(2, inviate().map { it.headers["Authorization"] }.toSet().size)
        assertEquals(1, richieste.count { it.url.encodedPath.endsWith("/auth/rinnova") })
        assertEquals(1, inviate().map { it.headers["Idempotency-Key"] }.toSet().size)
    }

    @Test
    fun `F-CHA-03 una risposta non arriva a chi e entrato dopo`() = runBlocking {
        invii += flusso(inizio, pezzo("Il 12"), fine)
        val mio = foresta.turno
        val visti = mutableListOf<EventoRisposta>()
        val errore = try {
            foresta.conversazioni.chiedi(mio, domanda).collect {
                visti += it
                if (it is EventoRisposta.Inizio) foresta.accedi("altra-persona")
            }
            null
        } catch (e: ErroreForesta) {
            e
        }
        assertTrue(errore is ErroreForesta.SessioneFinita)
        assertEquals(listOf<EventoRisposta>(EventoRisposta.Inizio(DOMANDA, RISPOSTA)), visti)
    }

    @Test
    fun `chi se ne va interrompe la lettura`() = runBlocking {
        val chiusa = CompletableDeferred<Unit>()
        val aspetta = CountDownLatch(1)
        invii += MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(object : MockResponseBody {
            override val contentLength = -1L
            override fun writeTo(sink: BufferedSink) {
                sink.writeUtf8(inizio).flush()
                aspetta.await()
            }
        }).build()
        val lavoro = launch(Dispatchers.Default) {
            foresta.conversazioni.chiedi(foresta.turno, domanda).collect { if (it is EventoRisposta.Inizio) chiusa.complete(Unit) }
        }
        chiusa.await()
        lavoro.cancel()
        // Senza l'interruzione aspetterebbe il server fino al limite di lettura, che è di 30 secondi.
        try {
            withTimeout(15_000) { lavoro.join() }
        } finally {
            aspetta.countDown()
        }
        assertEquals(emptyList<Long>(), pause)
    }

    @Test
    fun `eliminare una conversazione che non c'e piu va bene`() = runBlocking {
        val viste = mutableListOf<String>()
        val ascolto = launch(Dispatchers.Unconfined) { foresta.conversazioni.eliminate.collect { viste += it } }
        foresta.conversazioni.elimina(foresta.turno, "01JFRX0000000000000000000Z")
        ascolto.cancel()
        assertEquals(listOf("01JFRX0000000000000000000Z"), viste)
    }
}
