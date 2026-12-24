package app.foresta.dati

import app.foresta.contratto.models.Categoria
import app.foresta.contratto.models.ModificaContenuto
import app.foresta.contratto.models.NuovaNota
import app.foresta.contratto.models.NuovoContenuto
import app.foresta.contratto.models.Origine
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
}
