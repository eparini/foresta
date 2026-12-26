package app.foresta.dati

import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.ModificaMembro
import app.foresta.contratto.models.NuovoMembro
import java.security.ProviderException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

private class DepositoInMemoria(@Volatile var token: String? = null) : DepositoToken {
    override fun leggi() = token
    override fun leggiUtente(): String? = null
    override fun scriviUtente(utente: String?) = Unit
    override fun scrivi(token: String) {
        this.token = token
    }
    override fun cancella() {
        token = null
    }
}

private const val MEMBRO = "01JFRX0000000000000000000B"
private const val IO =
    """{"utenteId":"01JFRX0000000000000000000A","email":"ema@example.com","membroId":"$MEMBRO","ruolo":"amministratore","invitiRicevuti":[],"puoCreareFamiglia":false}"""

private fun membro(nome: String, etag: Int) =
    """{"id":"$MEMBRO","nome":"$nome","soprannomi":[],"colore":"bosco","haAccount":true,"ruolo":"amministratore","fotoVersione":null,"etag":"\"$etag\""}"""

private fun famiglia(nome: String = "Ema", etag: Int = 1) =
    """{"id":"01JFRX0000000000000000000F","nome":"Casa nostra","membri":[${membro(nome, etag)}],"inviti":[],"aree":[]}"""

private fun json(corpo: String, stato: Int = 200) =
    MockResponse.Builder().code(stato).addHeader("Content-Type", "application/json").body(corpo).build()

private fun problema(stato: Int, codice: String) = MockResponse.Builder().code(stato)
    .addHeader("Content-Type", "application/problem+json")
    .body("""{"title":"x","status":$stato,"codice":"$codice"}""").build()

private val caduta = MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()

/** Server con la rotazione vera: ogni token vale una volta sola. */
class ForestaTest {
    private val server = MockWebServer()
    private val richieste = CopyOnWriteArrayList<RecordedRequest>()
    private val deposito = DepositoInMemoria("refresh-1")

    @Volatile
    private var generazione = 1

    /** Risposte al posto di quelle normali, per percorso. */
    private val altre = mutableMapOf<String, (RecordedRequest) -> MockResponse>()
    private lateinit var foresta: Foresta

    private fun sessione() =
        """{"tokenAccesso":"accesso-$generazione","scadeIl":"2026-12-24T10:30:00.1234567+00:00","refreshToken":"refresh-$generazione","refreshScadeIl":"2027-02-22T10:00:00+00:00"}"""

    @Before
    fun prepara() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                richieste += request
                val chiave = "${request.method} ${request.url.encodedPath.removePrefix("/v1/")}"
                altre[chiave]?.let { return it(request) }
                if (chiave == "POST auth/google") return json(sessione())
                if (chiave == "POST auth/rinnova") {
                    Thread.sleep(100) // Lascia arrivare le altre richieste mentre il rinnovo è in corso.
                    synchronized(this@ForestaTest) {
                        if (request.body?.utf8()?.contains("refresh-$generazione\"") != true) return problema(401, "sessione_non_valida")
                        generazione++
                        return json(sessione())
                    }
                }
                if (request.headers["Authorization"] != "Bearer accesso-$generazione") return problema(401, "sessione_non_valida")
                return when (chiave) {
                    "GET io" -> json(IO)
                    "GET famiglia" -> json(famiglia())
                    "POST auth/esci" -> MockResponse.Builder().code(204).build()
                    else -> problema(404, "non_trovato")
                }
            }
        }
        server.start()
        foresta = Foresta(server.url("/v1/").toString(), deposito)
    }

    @After
    fun chiudi() = server.close()

    private fun quante(percorso: String) = richieste.count { it.url.encodedPath == "/v1/$percorso" }

    private suspend fun errore(blocco: suspend () -> Unit): ErroreForesta {
        try {
            blocco()
        } catch (e: ErroreForesta) {
            return e
        }
        throw AssertionError("nessun errore")
    }

    @Test
    fun `F-NUC-01 l'accesso apre la sessione e conserva solo il refresh token`() = runBlocking {
        deposito.token = null
        foresta.avvia()
        assertEquals(StatoSessione.Assente(scaduta = false), foresta.statoSessione.value)
        foresta.accedi("token-google")
        assertEquals(StatoSessione.Aperta, foresta.statoSessione.value)
        assertEquals("refresh-1", deposito.token)
        assertNull(richieste.single().headers["Authorization"])
        foresta.aggiorna()
        assertEquals("Casa nostra", foresta.lettura.value.dati?.famiglia?.nome)
        assertEquals(0, quante("auth/rinnova"))
    }

    @Test
    fun `dopo un riavvio si rinnova prima della prima richiesta`() = runBlocking {
        foresta.avvia()
        foresta.aggiorna()
        assertEquals("auth/rinnova", richieste.first().url.encodedPath.removePrefix("/v1/"))
        assertEquals("refresh-2", deposito.token)
        assertNotNull(foresta.lettura.value.dati)
        assertTrue(richieste.none { it.headers["Authorization"] == "Bearer accesso-1" })
    }

    @Test
    fun `molte richieste con il token scaduto fanno un solo rinnovo`() = runBlocking {
        val gestore = GestoreSessione(OkHttpClient(), { client ->
            Retrofit.Builder().baseUrl(server.url("/v1/")).callFactory(client)
                .addConverterFactory(FormatoJson.asConverterFactory("application/json".toMediaType())).build()
        }, deposito, NucleiEliminati(null)) {}
        gestore.leggiDeposito()
        suspend fun leggi() = gestore.corrente.chiama { accesso.leggiIo() }
        leggi()
        assertEquals("refresh-2", deposito.token)
        richieste.clear()
        // Il token di accesso 2 scade: da qui serve il 3.
        altre["GET io"] = { r ->
            if (r.headers["Authorization"] == "Bearer accesso-3") json(IO) else problema(401, "sessione_non_valida")
        }
        assertEquals(12, (1..12).map { async(Dispatchers.IO) { leggi() } }.awaitAll().size)
        assertEquals(1, quante("auth/rinnova"))
        assertEquals("refresh-3", deposito.token)
    }

    @Test
    fun `se il rinnovo e rifiutato si torna all'accesso`() = runBlocking {
        foresta.avvia()
        altre["POST auth/rinnova"] = { problema(401, "sessione_non_valida") }
        foresta.aggiorna()
        assertEquals(StatoSessione.Assente(scaduta = true), foresta.statoSessione.value)
        assertNull(deposito.token)
        assertEquals(Lettura(), foresta.lettura.value)
    }

    @Test
    fun `se il server non risponde al rinnovo la sessione resta`() = runBlocking {
        foresta.avvia()
        altre["POST auth/rinnova"] = { MockResponse.Builder().code(503).body("<html>").build() }
        foresta.aggiorna()
        assertTrue(foresta.lettura.value.errore is ErroreForesta.Rifiutato)
        assertEquals(StatoSessione.Aperta, foresta.statoSessione.value)
        assertEquals("refresh-1", deposito.token)
        altre.clear()
        foresta.aggiorna()
        assertNotNull(foresta.lettura.value.dati)
    }

    @Test
    fun `F-NUC-08 un token rifiutato anche appena rinnovato chiude la sessione senza insistere`() = runBlocking {
        foresta.avvia()
        foresta.aggiorna()
        richieste.clear()
        altre["GET io"] = { problema(401, "sessione_non_valida") }
        foresta.aggiorna()
        assertEquals(StatoSessione.Assente(scaduta = true), foresta.statoSessione.value)
        assertEquals(1, quante("auth/rinnova"))
        assertEquals(2, quante("io"))
    }

    @Test
    fun `senza rete restano i dati letti prima`() = runBlocking {
        foresta.avvia()
        foresta.aggiorna()
        val letti = foresta.lettura.value.dati
        server.close()
        foresta.aggiorna()
        assertTrue(foresta.lettura.value.errore is ErroreForesta.ReteAssente)
        assertEquals(letti, foresta.lettura.value.dati)
        assertFalse(foresta.lettura.value.inCorso)
    }

    @Test
    fun `si esce anche senza rete`() = runBlocking {
        foresta.avvia()
        foresta.aggiorna()
        server.close()
        foresta.esci(foresta.turno)
        assertEquals(StatoSessione.Assente(scaduta = false), foresta.statoSessione.value)
        assertNull(deposito.token)
        assertNull(foresta.lettura.value.dati)
    }

    @Test
    fun `una risposta arrivata dopo l'uscita non riporta i dati`() = runBlocking {
        foresta.avvia()
        foresta.aggiorna()
        val arrivata = CountDownLatch(1)
        val libera = CountDownLatch(1)
        altre["GET famiglia"] = {
            arrivata.countDown()
            libera.await(5, TimeUnit.SECONDS)
            json(famiglia())
        }
        val lettura = launch(Dispatchers.IO) { foresta.aggiorna() }
        assertTrue(arrivata.await(5, TimeUnit.SECONDS))
        foresta.esci(foresta.turno)
        libera.countDown()
        lettura.join()
        assertEquals(Lettura(), foresta.lettura.value)
    }

    @Test
    fun `una modifica porta If-Match e aggiorna l'etag`() = runBlocking {
        foresta.avvia()
        foresta.aggiorna()
        altre["PATCH famiglia/membri/$MEMBRO"] = { json(membro("Emanuela", 2)) }
        altre["GET famiglia"] = { problema(500, "errore_interno") } // Anche se la rilettura fallisce.
        foresta.modificaMembro(foresta.turno, MEMBRO, "\"1\"", ModificaMembro(nome = "Emanuela"))
        val richiesta = richieste.single { it.method == "PATCH" }
        assertEquals("\"1\"", richiesta.headers["If-Match"])
        assertEquals("""{"nome":"Emanuela"}""", richiesta.body?.utf8())
        assertEquals("\"2\"", foresta.lettura.value.dati?.mioMembro?.etag)
    }

    @Test
    fun `un 412 fa rileggere e poi avvisa`() = runBlocking {
        foresta.avvia()
        foresta.aggiorna()
        altre["PATCH famiglia/membri/$MEMBRO"] = { problema(412, "versione_superata") }
        altre["GET famiglia"] = { json(famiglia("Emma", 5)) }
        val errore = errore { foresta.modificaMembro(foresta.turno, MEMBRO, "\"1\"", ModificaMembro(nome = "Emanuela")) }
        assertEquals(CodiceErrore.versione_superata, errore.codice)
        assertEquals("Emma", foresta.lettura.value.dati?.mioMembro?.nome)
        assertEquals("\"5\"", foresta.lettura.value.dati?.mioMembro?.etag)
    }

    @Test
    fun `una creazione porta la chiave ricevuta`() = runBlocking {
        foresta.avvia()
        altre["POST famiglia/membri"] = { json(membro("Giulia", 1), 201) }
        foresta.creaMembro(foresta.turno, "chiave-di-prova-0001", NuovoMembro("Giulia", Colore.petalo))
        assertEquals("chiave-di-prova-0001", richieste.single { it.url.encodedPath.endsWith("membri") }.headers["Idempotency-Key"])
    }

    @Test
    fun `una pagina di errore che non e un problema diventa un errore del server`() = runBlocking {
        foresta.avvia()
        altre["PATCH famiglia/membri/$MEMBRO"] = { MockResponse.Builder().code(502).body("<html>").build() }
        val errore = errore { foresta.modificaMembro(foresta.turno, MEMBRO, "\"1\"", ModificaMembro(nome = "Emanuela")) }
        assertEquals(CodiceErrore.errore_interno, errore.codice)
        assertEquals(502, (errore as ErroreForesta.Rifiutato).stato)
    }

    @Test
    fun `senza conteggi il resto si legge lo stesso`() = runBlocking {
        foresta.avvia()
        foresta.aggiorna()
        val dati = foresta.lettura.first { !it.inCorso }.dati!!
        assertNull(dati.conteggi)
        assertTrue(dati.unicoAmministratore(MEMBRO))
    }

    /** Un'eccezione sfuggita a un intercettore non arriva a chi chiama: chiude l'app. */
    private fun senzaEccezioniSfuggite(blocco: suspend () -> Unit) {
        val sfuggite = CopyOnWriteArrayList<Throwable>()
        val prima = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> sfuggite += e }
        try {
            runBlocking { withTimeout(10_000) { blocco() } }
            // OkHttp rilancia dal suo thread subito dopo aver avvisato chi chiama.
            Thread.sleep(200)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(prima)
        }
        assertEquals(emptyList<Throwable>(), sfuggite)
    }

    @Test
    fun `un rinnovo illeggibile e un errore, e la sessione resta`() {
        listOf(
            "<html>Accedi al Wi-Fi</html>",
            sessione().replace("2026-12-24T10:30:00.1234567+00:00", "boh"),
            "{}",
        ).forEach { corpo ->
            foresta = Foresta(server.url("/v1/").toString(), deposito)
            altre["POST auth/rinnova"] = { json(corpo) }
            senzaEccezioniSfuggite {
                foresta.avvia()
                foresta.aggiorna()
                assertTrue(corpo, foresta.lettura.value.errore is ErroreForesta.Imprevisto)
                assertEquals(StatoSessione.Aperta, foresta.statoSessione.value)
                altre.clear()
                foresta.aggiorna()
                assertNotNull(foresta.lettura.value.dati)
            }
        }
    }

    @Test
    fun `anche l'accesso tratta una risposta illeggibile`() = senzaEccezioniSfuggite {
        deposito.token = null
        foresta.avvia()
        altre["POST auth/google"] = { json(sessione().replace("2026-12-24T10:30:00.1234567+00:00", "boh")) }
        assertTrue(errore { foresta.accedi("token-google") } is ErroreForesta.Imprevisto)
        assertEquals(StatoSessione.Assente(scaduta = false), foresta.statoSessione.value)
    }

    @Test
    fun `con il Keystore guasto si lavora fino alla chiusura dell'app`() {
        val guasto = object : DepositoToken {
            var cancellato = false
            override fun leggi() = "refresh-$generazione"
            override fun leggiUtente(): String? = null
            override fun scriviUtente(utente: String?) = Unit
            override fun scrivi(token: String) = throw ProviderException("inventato")
            override fun cancella() {
                cancellato = true
            }
        }
        foresta = Foresta(server.url("/v1/").toString(), guasto)
        senzaEccezioniSfuggite {
            foresta.avvia()
            foresta.aggiorna()
            assertNotNull(foresta.lettura.value.dati)
            assertTrue("il token gia ruotato non deve restare", guasto.cancellato)
            foresta.accedi("token-google")
            assertEquals(StatoSessione.Aperta, foresta.statoSessione.value)
        }
    }

    @Test
    fun `un deposito che non si legge vale come vuoto`() = runBlocking {
        foresta = Foresta(
            server.url("/v1/").toString(),
            object : DepositoToken {
                override fun leggi() = throw ProviderException("inventato")
                override fun leggiUtente(): String? = null
                override fun scriviUtente(utente: String?) = Unit
                override fun scrivi(token: String) = Unit
                override fun cancella() = throw ProviderException("inventato")
            },
        )
        foresta.avvia()
        assertEquals(StatoSessione.Assente(scaduta = false), foresta.statoSessione.value)
        foresta.accedi("token-google")
        foresta.esci(foresta.turno)
        assertEquals(StatoSessione.Assente(scaduta = false), foresta.statoSessione.value)
    }

    @Test
    fun `F-IMP-08 si esce subito anche con un rinnovo fermo, e il server revoca il token nuovo`() = runBlocking {
        foresta.avvia()
        val arrivato = CountDownLatch(1)
        val libera = CountDownLatch(1)
        altre["POST auth/rinnova"] = {
            arrivato.countDown()
            libera.await(10, TimeUnit.SECONDS)
            generazione++
            json(sessione())
        }
        val lettura = launch(Dispatchers.IO) { foresta.aggiorna() }
        assertTrue(arrivato.await(5, TimeUnit.SECONDS))
        // Il rinnovo e ancora fermo: se l'uscita lo aspettasse, scadrebbe il tempo.
        withTimeout(5_000) { foresta.esci(foresta.turno) }
        assertEquals(StatoSessione.Assente(scaduta = false), foresta.statoSessione.value)
        assertNull(deposito.token)
        assertEquals(1L, libera.count)
        // Chi entra dopo non aspetta quello che e rimasto in corso.
        withTimeout(5_000) {
            foresta.accedi("token-google")
            foresta.aggiorna()
        }
        assertNotNull(foresta.lettura.value.dati)
        val scritto = deposito.token
        libera.countDown()
        lettura.join()
        withTimeout(5_000) { while (quante("auth/esci") == 0) delay(10) }
        assertEquals("""{"refreshToken":"refresh-2"}""", richieste.single { it.url.encodedPath.endsWith("esci") }.body?.utf8())
        assertEquals("la sessione vecchia non tocca il deposito della nuova", scritto, deposito.token)
        assertEquals(StatoSessione.Aperta, foresta.statoSessione.value)
    }

    /** Una modifica ferma sul server, che poi riesce. */
    private inner class ModificaFerma {
        private val arrivata = CountDownLatch(1)
        private val libera = CountDownLatch(1)

        init {
            altre["PATCH famiglia/membri/$MEMBRO"] = {
                arrivata.countDown()
                libera.await(10, TimeUnit.SECONDS)
                json(membro("Emanuela", 2))
            }
        }

        fun aspetta() = assertTrue(arrivata.await(5, TimeUnit.SECONDS))
        fun lascia() = libera.countDown()
    }

    private suspend fun modifica(nome: String) = foresta.modificaMembro(foresta.turno, MEMBRO, "\"1\"", ModificaMembro(nome = nome))

    /** Esce chi c'era ed entra un altro, con un token diverso. */
    private suspend fun cambiaUtente() {
        altre["POST auth/google"] = {
            generazione++
            json(sessione())
        }
        foresta.esci(foresta.turno)
        foresta.accedi("token-google")
    }

    private fun modifiche() = richieste.filter { it.method == "PATCH" }

    @Test
    fun `una modifica in coda non passa alla sessione di chi entra dopo`() = runBlocking {
        foresta.avvia()
        foresta.aggiorna()
        val ferma = ModificaFerma()
        val prima = launch(Dispatchers.IO) { modifica("Emanuela") }
        ferma.aspetta()
        val inCoda = async(start = CoroutineStart.UNDISPATCHED) { errore { modifica("Ema") } }
        cambiaUtente()
        ferma.lascia()
        prima.join()
        assertTrue(inCoda.await() is ErroreForesta.SessioneFinita)
        assertEquals("""{"nome":"Emanuela"}""", modifiche().single().body?.utf8())
    }

    @Test
    fun `una modifica gia partita resta di chi l'ha chiesta`() = runBlocking {
        foresta.avvia()
        foresta.aggiorna()
        val ferma = ModificaFerma()
        val partita = launch(Dispatchers.IO) { modifica("Emanuela") }
        ferma.aspetta()
        cambiaUtente()
        ferma.lascia()
        partita.join()
        assertEquals("Bearer accesso-2", modifiche().single().headers["Authorization"])
        assertNull("i dati di prima non tornano", foresta.lettura.value.dati)
    }

    @Test
    fun `una modifica chiesta e non ancora partita non prende il token di chi entra dopo`() = runBlocking {
        val chiesta = CountDownLatch(1)
        val libera = CountDownLatch(1)
        // Il client impiega un po' a farla partire: succede con il telefono sotto carico.
        val lento = OkHttpClient.Builder().addInterceptor {
            if (it.request().method == "PATCH") {
                chiesta.countDown()
                libera.await(10, TimeUnit.SECONDS)
            }
            it.proceed(it.request())
        }.build()
        foresta = Foresta(server.url("/v1/").toString(), deposito, client = lento)
        foresta.avvia()
        foresta.aggiorna()
        val esito = async(Dispatchers.IO) { errore { modifica("Emanuela") } }
        assertTrue(chiesta.await(5, TimeUnit.SECONDS))
        cambiaUtente()
        libera.countDown()
        assertTrue(esito.await() is ErroreForesta.SessioneFinita)
        assertTrue(modifiche().isEmpty())
        assertEquals(StatoSessione.Aperta, foresta.statoSessione.value)
    }

    @Test
    fun `F-IMP-05 chi rimuove se stesso esce senza che la sessione risulti scaduta`() = runBlocking {
        foresta.avvia()
        foresta.aggiorna()
        altre["DELETE famiglia/membri/$MEMBRO"] = {
            generazione += 10 // Il server ha revocato tutto.
            MockResponse.Builder().code(204).build()
        }
        foresta.rimuoviMembro(foresta.turno, MEMBRO)
        assertEquals(StatoSessione.Assente(scaduta = false), foresta.statoSessione.value)
        assertNull(deposito.token)
    }

    /** Le risposte, nell'ordine, a ogni tentativo della stessa creazione; l'ultima si ripete. */
    private fun creando(vararg risposte: MockResponse): ErroreForesta? = runBlocking {
        val restanti = ArrayDeque(risposte.toList())
        altre["POST famiglia/membri"] = { synchronized(restanti) { if (restanti.size > 1) restanti.removeFirst() else restanti.first() } }
        try {
            foresta.creaMembro(foresta.turno, "chiave-di-prova-0001", NuovoMembro("Giulia", Colore.petalo))
            null
        } catch (e: ErroreForesta) {
            e
        }
    }

    @Test
    fun `F-NUC-07 di una creazione si dice che non e riuscita solo se e sicuro`() {
        runBlocking { foresta.avvia() }
        val html = MockResponse.Builder().code(504).body("<html>").build()
        val troppe = problema(429, "troppe_richieste")
        assertNull(creando(html, json(membro("Giulia", 1), 201)))
        assertTrue(creando(html) is ErroreForesta.EsitoIncerto)
        assertTrue("un 429 non toglie il dubbio", creando(html, troppe) is ErroreForesta.EsitoIncerto)
        assertEquals(CodiceErrore.troppe_richieste, creando(troppe)?.codice)
        // Non ha salvato nulla e va ripetuta uguale: si ripete da sola una volta.
        val occupato = problema(503, "scritture_in_corso")
        assertNull(creando(occupato, json(membro("Giulia", 1), 201)))
        assertEquals(CodiceErrore.scritture_in_corso, creando(occupato)?.codice)
        assertTrue("del primo tentativo non dice nulla", creando(html, occupato) is ErroreForesta.EsitoIncerto)
        assertEquals(CodiceErrore.gia_presente, creando(html, problema(409, "gia_presente"))?.codice)
    }

    @Test
    fun `F-NUC-07 se la rete sparisce dopo l'invio il dubbio resta`() {
        runBlocking {
            foresta.avvia()
            foresta.aggiorna()
        }
        // OkHttp ripete da solo, e il suo ultimo errore dice soltanto che non si e collegato.
        altre["POST famiglia/membri"] = {
            Thread { server.close() }.start()
            Thread.sleep(300)
            caduta
        }
        assertTrue(errore() is ErroreForesta.EsitoIncerto)
    }

    private fun errore() = runBlocking { errore { foresta.creaMembro(foresta.turno, "chiave-di-prova-0001", NuovoMembro("Giulia", Colore.petalo)) } }

    @Test
    fun `senza rete la creazione non e partita`() {
        // Nessuna connessione resta aperta: su una gia aperta la richiesta potrebbe essere partita.
        altre["POST auth/google"] = { json(sessione()).newBuilder().addHeader("Connection", "close").build() }
        runBlocking { foresta.accedi("token-google") }
        server.close()
        assertTrue(errore() is ErroreForesta.ReteAssente)
    }

    @Test
    fun `F-IMP-05 un 401 dopo una rimozione mai partita e una sessione scaduta`() = runBlocking {
        foresta.avvia()
        foresta.aggiorna()
        generazione++ // Il server ha ruotato, ma l'app non lo sapra.
        altre["POST auth/rinnova"] = { caduta }
        assertTrue(errore { foresta.rimuoviMembro(foresta.turno, MEMBRO) } is ErroreForesta.ReteAssente)
        altre.clear()
        assertTrue(errore { foresta.rimuoviMembro(foresta.turno, MEMBRO) } is ErroreForesta.SessioneFinita)
        assertEquals(StatoSessione.Assente(scaduta = true), foresta.statoSessione.value)
    }

    @Test
    fun `F-IMP-05 la risposta a chi si e rimosso non chiude la sessione di chi entra dopo`() = runBlocking {
        foresta.avvia()
        foresta.aggiorna()
        val arrivata = CountDownLatch(1)
        val libera = CountDownLatch(1)
        altre["DELETE famiglia/membri/$MEMBRO"] = {
            arrivata.countDown()
            libera.await(10, TimeUnit.SECONDS)
            MockResponse.Builder().code(204).build()
        }
        val rimozione = async(Dispatchers.IO) { errore { foresta.rimuoviMembro(foresta.turno, MEMBRO) } }
        assertTrue(arrivata.await(5, TimeUnit.SECONDS))
        foresta.esci(foresta.turno)
        foresta.accedi("token-google")
        val scritto = deposito.token
        libera.countDown()
        assertTrue(rimozione.await() is ErroreForesta.SessioneFinita)
        assertEquals(StatoSessione.Aperta, foresta.statoSessione.value)
        assertEquals(scritto, deposito.token)
    }
}
