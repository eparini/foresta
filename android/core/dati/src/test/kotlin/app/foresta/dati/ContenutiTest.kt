package app.foresta.dati

import app.foresta.contratto.models.Azione
import app.foresta.contratto.models.Categoria
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.FileContenuto
import app.foresta.contratto.models.ModificaContenuto
import app.foresta.contratto.models.NuovaNota
import app.foresta.contratto.models.NuovoContenuto
import app.foresta.contratto.models.Origine
import app.foresta.contratto.models.StatoAzione
import app.foresta.contratto.models.StatoContenuto
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

internal const val NOTA = "01JFRX0000000000000000000N"

internal fun nota(titolo: String = "Idraulico", etag: Int = 1) =
    """{"id":"$NOTA","categoria":"nota","origine":"scritta","stato":"pronto","file":null,"titolo":"$titolo","tipoDocumento":null,
        "personeIds":[],"areeIds":[],"dataDocumento":null,"haAnteprima":false,"domandaVerifica":null,
        "elaborazione":{"incompleta":false,"passo":null,"rinviataAl":null,"errore":null},"lottoId":null,
        "creatoDa":{"membroId":"01JFRX0000000000000000000B","nome":"Ema"},"creatoIl":"2026-12-24T09:00:00.1234567+00:00",
        "eliminatoDa":null,"eliminatoIl":null,"cancellazioneIl":null,"riassunto":null,"dataRiferimento":"2026-12-24T09:00:00+00:00",
        "datiEstratti":{"fornitore":null,"importoCentesimi":null,"valuta":null,"scadenza":null,"periodoDa":null,"periodoA":null},
        "campiCorretti":[],"collegati":{"eventi":[],"pagamenti":[]},"testo":"$titolo","aggiornatoIl":"2026-12-24T09:00:00+00:00","etag":"\"$etag\""}"""

class ContenutiTest {
    private val server = MockWebServer()
    private val richieste = CopyOnWriteArrayList<RecordedRequest>()
    private val altre = mutableMapOf<String, (RecordedRequest) -> MockResponse>()
    private val cambiamenti = CopyOnWriteArrayList<Cambiamento>()
    private lateinit var foresta: Foresta

    private fun json(corpo: String, stato: Int = 200) =
        MockResponse.Builder().code(stato).addHeader("Content-Type", "application/json").body(corpo).build()

    private fun problema(stato: Int, codice: String) = MockResponse.Builder().code(stato)
        .addHeader("Content-Type", "application/problem+json")
        .body("""{"title":"x","status":$stato,"codice":"$codice"}""").build()

    @Before
    fun prepara() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                richieste += request
                val chiave = "${request.method} ${request.url.encodedPath.removePrefix("/v1/")}"
                return altre[chiave]?.invoke(request) ?: when (chiave) {
                    "POST auth/google" -> json(
                        """{"tokenAccesso":"accesso","scadeIl":"2026-12-24T10:30:00Z","refreshToken":"refresh","refreshScadeIl":"2027-02-22T10:00:00Z"}""",
                    )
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
        )
        runBlocking { foresta.accedi("token-google") }
    }

    @After
    fun chiudi() = server.close()

    /** Raccoglie i cambiamenti annunciati durante [blocco]. */
    private fun prova(blocco: suspend () -> Unit) = runBlocking {
        val raccolta = launch(Dispatchers.Unconfined) { foresta.contenuti.cambiamenti.collect { cambiamenti += it } }
        blocco()
        raccolta.cancel()
    }

    private suspend fun errore(blocco: suspend () -> Unit): ErroreForesta {
        try {
            blocco()
        } catch (e: ErroreForesta) {
            return e
        }
        throw AssertionError("nessun errore")
    }

    private val bozza = NuovoContenuto(
        origine = Origine.incolla,
        dataRiferimento = OffsetDateTime.of(2026, 12, 24, 9, 0, 0, 0, ZoneOffset.UTC),
        nota = NuovaNota(testo = "Idraulico"),
    )

    @Test
    fun `F-SEZ-03 i filtri si sommano e si spediscono come vuole il contratto`() = prova {
        altre["GET contenuti"] = { json("""{"voci":[${nota()}],"cursoreSuccessivo":"dopo"}""") }
        val pagina = foresta.contenuti.elenca(foresta.turno,
            FiltroContenuti(
                testo = "caldaia & gas",
                categoria = Categoria.nota,
                stati = listOf(StatoContenuto.da_verificare, StatoContenuto.errore),
                dal = LocalDate.of(2026, 1, 31),
            ),
            cursore = "a+b",
        )
        assertEquals("dopo", pagina.cursoreSuccessivo)
        val url = richieste.last().url
        assertEquals("caldaia & gas", url.queryParameter("testo"))
        assertEquals(listOf("da_verificare", "errore"), url.queryParameterValues("stato"))
        assertEquals("2026-01-31", url.queryParameter("dal"))
        assertEquals("a+b", url.queryParameter("cursore"))
        assertNull(url.queryParameter("areaId"))
    }

    @Test
    fun `F-ACQ-04 una risposta persa si ripete con la stessa chiave e lo stesso corpo`() = prova {
        var tentativi = 0
        altre["POST contenuti"] = {
            if (tentativi++ == 0) problema(500, "errore_interno") else json("""{"contenuto":${nota()}}""", 201)
        }
        val creata = foresta.contenuti.creaNota(foresta.turno, "chiave-1", bozza)
        val inviate = richieste.filter { it.method == "POST" && it.url.encodedPath == "/v1/contenuti" }
        assertEquals(listOf("chiave-1", "chiave-1"), inviate.map { it.headers["Idempotency-Key"] })
        assertEquals(1, inviate.map { it.body?.utf8() }.toSet().size)
        assertTrue(inviate[0].body!!.utf8().contains("\"dataRiferimento\":\"2026-12-24T09:00"))
        assertEquals(listOf(creata), cambiamenti.map { it.dopo })
    }

    @Test
    fun `F-CAT-05 una correzione porta If-Match e annuncia il contenuto nuovo`() = prova {
        altre["PATCH contenuti/$NOTA"] = { json(nota("Elettricista", etag = 2)) }
        foresta.contenuti.modifica(foresta.turno, NOTA, "\"1\"", ModificaContenuto(titolo = "Elettricista"))
        val inviata = richieste.single { it.method == "PATCH" }
        assertEquals("\"1\"", inviata.headers["If-Match"])
        assertEquals("""{"titolo":"Elettricista"}""", inviata.body?.utf8())
        assertEquals("Elettricista", cambiamenti.single().dopo?.titolo)
    }

    @Test
    fun `un rifiuto annuncia che cio che si vede puo essere vecchio`() = prova {
        altre["DELETE contenuti/$NOTA"] = { problema(404, "non_trovato") }
        assertEquals(404, (errore { foresta.contenuti.elimina(foresta.turno, NOTA) } as ErroreForesta.Rifiutato).stato)
        assertNull(cambiamenti.single().id)
    }

    @Test
    fun `F-ELI-01 una risposta arrivata dopo l'uscita non e di chi entra dopo`() {
        val arrivata = CountDownLatch(2)
        val rispondi = CountDownLatch(1)
        val attesa = { risposta: MockResponse ->
            arrivata.countDown()
            rispondi.await(10, TimeUnit.SECONDS)
            risposta
        }
        altre["GET contenuti/$NOTA"] = { attesa(json(nota("Segreto"))) }
        altre["DELETE contenuti/$NOTA"] = { attesa(MockResponse.Builder().code(204).build()) }
        prova {
            coroutineScope {
                val lettura = async(Dispatchers.IO) { errore { foresta.contenuti.leggi(foresta.turno, NOTA) } }
                val eliminazione = async(Dispatchers.IO) { errore { foresta.contenuti.elimina(foresta.turno, NOTA) } }
                arrivata.await(10, TimeUnit.SECONDS)
                foresta.esci(foresta.turno)
                foresta.accedi("token-google")
                rispondi.countDown()
                assertTrue(lettura.await() is ErroreForesta.SessioneFinita)
                assertTrue(eliminazione.await() is ErroreForesta.SessioneFinita)
            }
            assertEquals(emptyList<Cambiamento>(), cambiamenti)
        }
    }

    @Test
    fun `F-SEZ-04 il file si chiede al suo indirizzo, senza il token`() = prova {
        val indirizzo = server.url("/archivio/bolletta.pdf?firma=inventata")
        altre["GET contenuti/$NOTA/file"] = { json("""{"url":"$indirizzo","scadeIl":"2026-12-24T10:05:00Z"}""") }
        altre["GET /archivio/bolletta.pdf"] = { MockResponse.Builder().body("contenuto").build() }
        assertEquals("contenuto", foresta.contenuti.scarica(foresta.turno, NOTA) { it.readBytes().decodeToString() })
        assertEquals("inventata", richieste.last().url.queryParameter("firma"))
        assertNull(richieste.last().headers["Authorization"])
        assertEquals("originale", richieste[richieste.size - 2].url.queryParameter("variante"))
    }

    @Test
    fun `F-SEZ-04 un indirizzo scaduto e un errore, e il messaggio non lo contiene`() = prova {
        altre["GET contenuti/$NOTA/file"] =
            { json("""{"url":"${server.url("/scaduto?firma=inventata")}","scadeIl":"2026-12-24T10:05:00Z"}""") }
        altre["GET /scaduto"] = { MockResponse.Builder().code(403).build() }
        val errore = errore { foresta.contenuti.scarica(foresta.turno, NOTA) { } }
        assertTrue(errore is ErroreForesta.Rifiutato)
        assertTrue("inventata" !in errore.stackTraceToString())
    }

    // F-SEZ-04: un audio si ascolta a pezzi

    private val suono = ByteArray(700_000) { (it % 251).toByte() }
    private var firma = 0
    private var scadute = emptySet<Int>()
    private val chiesti = CopyOnWriteArrayList<String>()

    /** @param intervalli falso per un server che manda sempre tutto. */
    private fun conSuono(intervalli: Boolean = true) {
        altre["GET contenuti/$NOTA/file"] = { json("""{"url":"${server.url("/deposito?firma=${++firma}")}","scadeIl":"2026-12-24T10:05:00Z"}""") }
        altre["GET /deposito"] = { r ->
            chiesti += r.headers["Range"].orEmpty()
            val (da, a) = Regex("bytes=(\\d+)-(\\d+)").matchEntire(r.headers["Range"].orEmpty())!!.destructured
            when {
                r.headers["Authorization"] != null -> problema(400, "dati_non_validi")
                r.url.queryParameter("firma")!!.toInt() in scadute -> MockResponse.Builder().code(403).build()
                intervalli -> MockResponse.Builder().code(206).body(Buffer().write(suono, da.toInt(), a.toInt() - da.toInt() + 1)).build()
                else -> MockResponse.Builder().body(Buffer().write(suono)).build()
            }
        }
    }

    private fun aperto() =
        foresta.contenuti.aPezzi(foresta.turno, NOTA, FileContenuto("nota.ogg", "audio/ogg", suono.size.toLong(), null, 60, false, true))

    private fun FileRemoto.tutto(): ByteArray {
        val letto = Buffer()
        val pezzo = ByteArray(100_000)
        while (true) {
            val quanti = leggi(letto.size, pezzo, 10, 90_000)
            if (quanti < 0) return letto.readByteArray()
            letto.write(pezzo, 10, quanti)
        }
    }

    private fun FileRemoto.guasta(posizione: Long): ErroreForesta = try {
        leggi(posizione, ByteArray(10), 0, 10)
        throw AssertionError("letto")
    } catch (e: ErroreForesta) {
        e
    }

    @Test
    fun `F-SEZ-04 un audio si legge a pezzi, e ciò che si ha già non si richiede`() {
        conSuono()
        aperto().use { file ->
            assertArrayEquals(suono, file.tutto())
            assertEquals(listOf("bytes=0-262143", "bytes=262144-524287", "bytes=524288-699999"), chiesti.toList())
            assertEquals(1, file.leggi(699_999, ByteArray(10), 0, 10))
            assertEquals(-1, file.leggi(700_000, ByteArray(10), 0, 10))
            assertEquals(3 to 1, chiesti.size to firma)
        }
    }

    @Test
    fun `F-SEZ-04 un server senza intervalli va bene lo stesso`() {
        conSuono(intervalli = false)
        aperto().use { assertArrayEquals(suono, it.tutto()) }
    }

    @Test
    fun `F-SEZ-04 un indirizzo scaduto si rinnova da solo, una volta`() {
        conSuono()
        aperto().use { file ->
            file.leggi(0, ByteArray(10), 0, 10)
            scadute = setOf(1)
            file.leggi(600_000, ByteArray(10), 0, 10)
            assertEquals(2, firma)
            assertNull(file.guasto)
            // Se anche quello appena dato non va, non è scaduto.
            scadute = (1..100).toSet()
            assertEquals(403, (file.guasta(300_000) as ErroreForesta.Rifiutato).stato)
            assertEquals(3, firma)
            assertTrue(file.guasto is ErroreForesta.Rifiutato)
            scadute = emptySet()
            file.leggi(300_000, ByteArray(10), 0, 10)
            assertNull("si riprende", file.guasto)
        }
    }

    @Test
    fun `F-SEZ-04 chi chiude non legge più`() {
        conSuono()
        val file = aperto()
        file.close()
        assertTrue(file.guasta(0) is ErroreForesta.ReteAssente)
        assertEquals(emptyList<String>(), chiesti.toList())
    }

    // F-CHA-05, F-CHA-06

    private fun azione(tipo: String, stato: String, campo: String) =
        """{"id":"$NOTA","tipo":"$tipo","stato":"$stato","risultatoId":null,$campo}"""

    @Test
    fun `F-CHA-05 un'azione decisa dice a calendario e archivio di rileggere, anche se la risposta e un rifiuto`() = runBlocking {
        var voci = 0
        val archivio = CopyOnWriteArrayList<Cambiamento>()
        val ascolti = launch(Dispatchers.Unconfined) {
            launch { foresta.voci.cambiamenti.collect { voci++ } }
            launch { foresta.contenuti.cambiamenti.collect { archivio += it } }
        }
        altre["POST azioni/$NOTA/conferma"] = { json(azione("crea_nota", "eseguita", """"nota":{"testo":"Latte"}""")) }
        val fatta = foresta.conversazioni.conferma(foresta.turno, NOTA)
        assertEquals(StatoAzione.eseguita to true, fatta.stato to fatta.conosciuta)
        assertEquals(1, voci)
        assertEquals(listOf(null), archivio.map { it.id })
        altre["POST azioni/$NOTA/annulla"] = { problema(409, "azione_superata") }
        assertEquals(CodiceErrore.azione_superata, errore { foresta.conversazioni.annulla(foresta.turno, NOTA) }.codice)
        assertEquals(2 to 2, voci to archivio.size)
        ascolti.cancel()
    }

    @Test
    fun `F-CHA-05 un'azione di un tipo nuovo si legge ma non si conosce`() {
        val nuova = FormatoJson.decodeFromString(Azione.serializer(), azione("prenota_volo", "in_viaggio", """"volo":{"da":"Roma"}"""))
        assertEquals(false, nuova.conosciuta)
        val senzaDati = FormatoJson.decodeFromString(Azione.serializer(), azione("crea_evento", "proposta", """"nota":{"testo":"x"}"""))
        assertEquals(false, senzaDati.conosciuta)
    }

    @Test
    fun `F-CHA-04 la scheda arriva dal flusso`() {
        val evento = eventoDi(EventoSse("azione", """{"azione":${azione("crea_nota", "da_confermare", """"nota":{"testo":"Latte"}""")}}"""))
        assertEquals("Latte", (evento as EventoRisposta.Agito).azione.nota?.testo)
    }
}
