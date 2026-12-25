package app.foresta.famiglia

import app.foresta.contratto.models.Autore
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.ModificaVoce
import app.foresta.contratto.models.ModificheVoci
import app.foresta.dati.ArchivioListe
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Foresta
import app.foresta.dati.FormatoJson
import app.foresta.dati.ListaVista
import app.foresta.dati.Mancanti
import app.foresta.dati.Scarto
import app.foresta.famiglia.BackendFinto.Companion.membro
import app.foresta.famiglia.ListeFinte.Companion.FARMACIA
import app.foresta.famiglia.ListeFinte.Companion.SPESA
import java.io.File
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** F-LIS-01…08: i dati, senza schermate. */
@RunWith(RobolectricTestRunner::class)
class ListeTest {
    private val sara = membro('S', "Sara", Colore.sole)
    private val lei = Autore(sara.id, "Sara")
    private val backend = BackendFinto().conFamiglia(sara)
    private val deposito = DepositoFinto("refresh")
    private val copia = BozzeFinte()

    @get:Rule
    val temporanea = TemporaryFolder()
    private val cartella get() = File(temporanea.root, "liste")
    private val cifra = CifraFinta()

    /** Ciò che resta sul telefono delle modifiche in attesa, in chiaro. */
    private val conservate get() = File(cartella, "code").takeIf { it.exists() }?.let { cifra.decifra(it.readBytes()) }.orEmpty()
    private lateinit var foresta: Foresta
    private var adesso = Instant.parse("2026-12-25T10:00:00Z")
    private val orologio = object : Clock() {
        override fun instant() = adesso
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: ZoneId) = this
    }
    private val mio get() = foresta.turno

    @Before
    fun entra() = processoNuovo()

    @After
    fun chiudi() = backend.close()

    /** L'app si chiude e si riapre: resta solo ciò che è sul telefono. */
    private fun processoNuovo() = runBlocking {
        foresta = backend.foresta(deposito, copia, orologio, ArchivioListe(cartella, cifra))
        foresta.avvia()
        if (foresta.lettura.value.dati == null) foresta.aggiorna()
        foresta.liste.apri(mio)
    }

    private fun senzaRete(che: suspend () -> Unit) {
        backend.offline = true
        runBlocking {
            che()
            assertThrows(ErroreForesta.ReteAssente::class.java) { runBlocking { foresta.liste.invia(mio) } }
        }
        backend.offline = false
    }

    private fun allinea(aperta: String? = SPESA) = runBlocking { foresta.liste.allinea(mio, aperta) }
    private fun invia() = runBlocking { foresta.liste.invia(mio) }
    private fun lista(id: String = SPESA): ListaVista = foresta.liste.stato.value.liste!!.single { it.id == id }
    private fun viste(id: String = SPESA) =
        lista(id).voci.map { v -> (v.testo + v.quantita?.let { " ×$it" }.orEmpty()).let { if (v.spuntata) "[$it]" else it } }
    private fun voce(testo: String, id: String = SPESA) = lista(id).voci.single { it.testo == testo }
    private val inAttesa get() = foresta.liste.stato.value.inAttesa
    private val scarti get() = foresta.liste.stato.value.scarti
    private suspend fun aggiungi(vararg testi: String, id: String = SPESA) = foresta.liste.aggiungi(mio, id, testi.toList())
    private suspend fun spunta(testo: String, si: Boolean = true) = foresta.liste.modifica(mio, SPESA, voce(testo).id, spuntata = si)
    private fun gruppi() = backend.richieste.filter { it.url.encodedPath.endsWith("/modifiche") }
        .map { FormatoJson.decodeFromString(ModificheVoci.serializer(), it.body!!.utf8()).modifiche }

    private fun uguali() {
        assertEquals(0, inAttesa)
        assertEquals(backend.liste.tutte.map { it.nome }, foresta.liste.stato.value.liste!!.map { it.nome })
        backend.liste.tutte.forEach { assertEquals(backend.liste.voci(it.id), viste(it.id)) }
    }

    @Test
    fun `F-LIS-05 senza rete funziona tutto, sopravvive alla chiusura e parte in ordine`() {
        backend.liste.aggiungi(SPESA, lei, "Latte", "Pane")
        allinea()
        var nuova = ""
        senzaRete {
            aggiungi("Mele", "Uova")
            spunta("Latte")
            foresta.liste.modifica(mio, SPESA, voce("Pane").id, testo = "Pane integrale", quantita = "1 kg")
            foresta.liste.togli(mio, SPESA, listOf(voce("Uova")))
            nuova = foresta.liste.crea(mio, "Ferramenta")
            aggiungi("Viti", id = nuova)
            foresta.liste.rinomina(mio, FARMACIA, "Farmacia di Sara")
        }
        val prima = foresta.liste.stato.value
        assertEquals(listOf("Pane integrale ×1 kg", "Mele", "[Latte]"), viste())
        processoNuovo()
        assertEquals(prima.copy(lettoAlle = null), foresta.liste.stato.value.copy(lettoAlle = null))
        backend.richieste.clear()
        allinea()
        val fatte = backend.richieste.filter { it.method != "GET" && "auth" !in it.url.encodedPath }.map { "${it.method} ${it.url.encodedPath.removePrefix("/v1/liste/")}" }
        assertEquals(listOf("POST $SPESA/modifiche", "PUT $nuova", "POST $nuova/modifiche", "PUT $FARMACIA"), fatte)
        assertEquals(listOf("Pane integrale ×1 kg", "Mele", "[Latte]"), backend.liste.voci())
        assertEquals(listOf("Viti"), backend.liste.voci(nuova))
        uguali()
        processoNuovo()
        assertEquals("ciò che è arrivato non riparte", 0, inAttesa)
    }

    @Test
    fun `F-LIS-07 due telefoni cambiano campi diversi della stessa voce`() {
        val (latte) = backend.liste.aggiungi(SPESA, lei, "Latte")
        allinea()
        senzaRete { spunta("Latte") }
        backend.liste.altrove(SPESA, lei, ModificaVoce(latte, testo = "Latte intero", quantita = "2 litri"))
        allinea()
        assertEquals(listOf("[Latte intero ×2 litri]"), backend.liste.voci())
        uguali()
    }

    @Test
    fun `F-LIS-07 spunta e correzione della stessa voce partono insieme`() {
        backend.liste.aggiungi(SPESA, lei, "Latte")
        allinea()
        senzaRete {
            spunta("Latte")
            foresta.liste.modifica(mio, SPESA, voce("Latte").id, testo = "Latte fresco")
            foresta.liste.modifica(mio, SPESA, voce("Latte fresco").id, quantita = "1 litro")
            foresta.liste.modifica(mio, SPESA, voce("Latte fresco").id, quantita = "")
        }
        assertEquals(1, inAttesa)
        invia()
        assertEquals("Latte fresco" to true, gruppi().single().single().run { testo to spuntata })
        assertEquals(listOf("[Latte fresco]"), backend.liste.voci())
    }

    @Test
    fun `F-LIS-07 una voce eliminata da un altro resta eliminata, finché non si annulla`() {
        val (latte, pane) = backend.liste.aggiungi(SPESA, lei, "Latte", "Pane")
        allinea()
        senzaRete { foresta.liste.modifica(mio, SPESA, latte, testo = "Latte intero") }
        backend.liste.altrove(SPESA, lei, ModificaVoce(latte, eliminata = true))
        allinea()
        assertEquals(listOf("Pane"), viste())
        uguali()
        // Non rinasce nemmeno finché la modifica aspetta.
        backend.liste.altrove(SPESA, lei, ModificaVoce(pane, quantita = "2"))
        allinea()
        val tolto = voce("Pane")
        runBlocking { foresta.liste.togli(mio, SPESA, listOf(tolto)) }
        allinea()
        assertEquals(emptyList<String>(), backend.liste.voci())
        backend.offline = true
        runBlocking { foresta.liste.rimetti(mio, SPESA, listOf(tolto)) }
        assertEquals("si rivede subito, con i suoi dati", listOf("Pane ×2"), viste())
        backend.offline = false
        allinea()
        assertEquals(listOf("Pane ×2"), backend.liste.voci())
        uguali()
    }

    @Test
    fun `F-LIS-07 mentre la modifica aspetta, una voce eliminata da un altro non si rivede`() {
        val (latte) = backend.liste.aggiungi(SPESA, lei, "Latte")
        allinea()
        backend.liste.altrove(SPESA, lei, ModificaVoce(latte, eliminata = true))
        backend.primaDiRispondere = { if (it.method == "GET") runBlocking { foresta.liste.modifica(mio, SPESA, latte, testo = "Latte intero") } }
        allinea()
        backend.primaDiRispondere = {}
        assertEquals(1, inAttesa)
        assertEquals(emptyList<String>(), viste())
    }

    @Test
    fun `F-LIS-05 una risposta persa si ripete senza doppioni`() {
        allinea()
        runBlocking { aggiungi("Latte", "Pane") }
        backend.rispostePerse = 9
        assertThrows(ErroreForesta.ReteAssente::class.java) { invia() }
        backend.rispostePerse = 0
        assertEquals("il server le ha", listOf("Latte", "Pane"), backend.liste.voci())
        assertEquals("ma l'app non lo sa", 2, inAttesa)
        processoNuovo()
        allinea()
        assertEquals(listOf("Latte", "Pane"), backend.liste.voci())
        uguali()
    }

    @Test
    fun `F-LIS-05 ciò che si cambia durante un invio parte dopo, da solo`() {
        val (latte) = backend.liste.aggiungi(SPESA, lei, "Latte")
        allinea()
        backend.modifiche = CountDownLatch(1)
        val prima = backend.inAttesa
        runBlocking {
            foresta.liste.modifica(mio, SPESA, latte, testo = "Latte intero")
            val invio = async(Dispatchers.IO) { foresta.liste.invia(mio) }
            while (backend.inAttesa == prima) Thread.sleep(5)
            spunta("Latte intero")
            assertEquals(2, inAttesa)
            // Sara corregge tra il primo invio e il secondo: se il secondo ripetesse il testo, la sua correzione sparirebbe.
            backend.primaDiRispondere = {
                backend.primaDiRispondere = {}
                backend.liste.altrove(SPESA, lei, ModificaVoce(latte, testo = "Latte di capra"))
            }
            backend.modifiche.countDown()
            invio.await()
        }
        assertEquals(listOf("[Latte di capra]"), backend.liste.voci())
        assertEquals(2, gruppi().size)
        uguali()
    }

    @Test
    fun `F-LIS-05 l'app si chiude a metà dell'invio`() {
        allinea()
        senzaRete { aggiungi("Latte"); aggiungi("Cerotti", id = FARMACIA) }
        backend.modifiche = CountDownLatch(1)
        val prima = backend.inAttesa
        runBlocking {
            val invio = launch(Dispatchers.IO) { foresta.liste.invia(mio) }
            while (backend.inAttesa == prima) Thread.sleep(5)
            invio.cancelAndJoin()
        }
        processoNuovo()
        assertEquals(2, inAttesa)
        backend.modifiche.countDown()
        allinea()
        assertEquals(listOf("Latte"), backend.liste.voci())
        assertEquals(listOf("Cerotti"), backend.liste.voci(FARMACIA))
        uguali()
    }

    @Test
    fun `F-LIS-05 una rilettura non nasconde ciò che è stato fatto nel frattempo`() {
        backend.liste.aggiungi(SPESA, lei, "Latte")
        allinea()
        backend.liste.aggiungi(SPESA, lei, "Pane")
        backend.primaDiRispondere = { if (it.method == "GET") runBlocking { spunta("Latte") } }
        allinea()
        assertEquals(listOf("Pane", "[Latte]"), viste())
        assertEquals(1, inAttesa)
    }

    @Test
    fun `F-LIS-05 l'ordine delle spunte resta quello in cui sono state fatte`() {
        backend.liste.aggiungi(SPESA, lei, "Latte", "Pane", "Mele")
        allinea()
        senzaRete {
            spunta("Latte")
            spunta("Pane")
            spunta("Latte", si = false)
            spunta("Latte")
        }
        assertEquals(listOf("Mele", "[Latte]", "[Pane]"), viste())
        allinea()
        assertEquals(listOf("Mele", "[Latte]", "[Pane]"), backend.liste.voci())
        uguali()
    }

    @Test
    fun `F-LIS-04 la lista aperta si rilegge ogni volta, e se non è cambiata non pesa`() {
        allinea()
        backend.richieste.clear()
        allinea()
        val sola = backend.richieste.single()
        assertEquals("/v1/liste/$SPESA", sola.url.encodedPath)
        assertEquals(backend.liste.lista().etag, sola.headers["If-None-Match"])
        backend.liste.aggiungi(SPESA, lei, "Latte")
        allinea()
        assertEquals(listOf("Latte"), viste())
    }

    @Test
    fun `una lista eliminata da un altro si dice, con ciò che va perso`() {
        allinea()
        senzaRete { aggiungi("Latte", "Pane"); aggiungi("Cerotti", id = FARMACIA) }
        backend.liste.eliminaAltrove(SPESA)
        allinea()
        assertEquals(listOf(Scarto(Scarto.Motivo.LISTA_ELIMINATA, "Spesa", listOf("Latte", "Pane"))), scarti)
        assertEquals("il resto arriva", listOf("Cerotti"), backend.liste.voci(FARMACIA))
        uguali()
        processoNuovo()
        assertEquals("si dice anche se intanto l'app si è chiusa", 1, scarti.size)
        runBlocking { foresta.liste.letto(mio, scarti.single()) }
        assertEquals(emptyList<Scarto>(), scarti)
        // Senza niente in attesa lo si dice solo a chi la sta guardando.
        backend.liste.eliminaAltrove(FARMACIA)
        allinea(FARMACIA)
        assertEquals("Farmacia", scarti.single().lista)
    }

    @Test
    fun `una lista rinominata qui ed eliminata altrove non si riprova all'infinito`() {
        allinea()
        senzaRete { foresta.liste.rinomina(mio, SPESA, "Spesa grande") }
        backend.liste.eliminaAltrove(SPESA)
        allinea()
        assertEquals("Spesa grande", scarti.single().lista)
        uguali()
    }

    @Test
    fun `F-ELI-01 una lista eliminata torna con le sue voci`() {
        backend.liste.aggiungi(SPESA, lei, "Latte")
        allinea()
        val spesa = lista()
        senzaRete {
            foresta.liste.elimina(mio, SPESA)
            assertEquals(listOf("Farmacia"), foresta.liste.stato.value.liste!!.map { it.nome })
            foresta.liste.ripristina(mio, spesa)
            assertEquals(listOf("Latte"), viste())
        }
        allinea()
        uguali()
        runBlocking { foresta.liste.elimina(mio, SPESA) }
        allinea()
        assertEquals(1, backend.liste.tutte.size)
        runBlocking { foresta.liste.ripristina(mio, spesa) }
        allinea()
        assertEquals(listOf("Latte"), backend.liste.voci())
        uguali()
        assertEquals(emptyList<Scarto>(), scarti)
    }

    @Test
    fun `ciò che si aggiunge dopo aver ripristinato una lista non parte prima`() {
        allinea()
        val spesa = lista()
        senzaRete {
            aggiungi("Latte")
            foresta.liste.elimina(mio, SPESA)
            foresta.liste.ripristina(mio, spesa)
            aggiungi("Pane")
        }
        backend.richieste.clear()
        invia()
        assertEquals(listOf("modifiche", SPESA, "ripristina", "modifiche"), backend.richieste.map { it.url.pathSegments.last() })
        assertEquals(listOf("Latte", "Pane"), backend.liste.voci())
    }

    @Test
    fun `F-LIS-08 trecento voci in un gruppo, e ciò che non ci sta si dice`() {
        allinea()
        senzaRete { aggiungi(*Array(300) { "Cosa $it" }) }
        backend.liste.aggiungi(SPESA, lei, "Latte", "Pane")
        allinea()
        assertEquals(300, backend.liste.voci().size)
        assertEquals(Scarto(Scarto.Motivo.LISTA_PIENA, "Spesa", listOf("Cosa 298", "Cosa 299")), scarti.single())
        uguali()
        // Ciò che non aggiunge passa lo stesso.
        backend.richieste.clear()
        senzaRete { spunta("Latte"); aggiungi("Mele") }
        allinea()
        assertTrue("[Latte]" in backend.liste.voci())
        assertEquals(listOf("Cosa 298", "Cosa 299", "Mele"), scarti.single().voci)
        uguali()
    }

    @Test
    fun `oltre trecento modifiche partono in più gruppi`() {
        backend.liste.aggiungi(SPESA, lei, *Array(200) { "Cosa $it" })
        allinea()
        senzaRete { foresta.liste.togli(mio, SPESA, lista().voci); aggiungi(*Array(150) { "Altra $it" }) }
        backend.richieste.clear()
        allinea()
        assertEquals(listOf(300, 50), gruppi().map { it.size })
        uguali()
    }

    @Test
    fun `F-LIS-08 la trentunesima lista non nasce`() {
        repeat(27) { backend.liste.creaAltrove("Lista $it") }
        allinea()
        senzaRete { aggiungi("Viti", id = foresta.liste.crea(mio, "Ferramenta")); aggiungi("Tè", id = foresta.liste.crea(mio, "Bar")) }
        allinea()
        assertEquals(listOf(Scarto(Scarto.Motivo.TROPPE_LISTE, "Bar", listOf("Tè"))), scarti)
        assertEquals(30, backend.liste.tutte.size)
        uguali()
    }

    @Test
    fun `una modifica non accettata non ferma le altre`() {
        allinea()
        val id = ModificaVoce("non valida", testo = "")
        senzaRete { aggiungi("Latte", "Pane"); foresta.liste.modifica(mio, SPESA, id.voceId, testo = " "); aggiungi("Mele") }
        allinea()
        assertEquals(listOf("Latte", "Pane", "Mele"), backend.liste.voci())
        assertEquals(Scarto.Motivo.NON_ACCETTATA, scarti.single().motivo)
        uguali()
    }

    @Test
    fun `una pagina di errore di chi sta davanti al server non fa perdere nulla`() {
        allinea()
        runBlocking { aggiungi("Latte") }
        listOf(404, 409, 400, 503).forEach {
            backend.davanti = it
            assertThrows(ErroreForesta.Rifiutato::class.java) { allinea() }
            assertEquals(1, inAttesa)
            assertEquals(listOf("Latte"), viste())
        }
        assertEquals(emptyList<Scarto>(), scarti)
        passano(Duration.ofSeconds(5))
        backend.davanti = null
        allinea()
        uguali()
    }

    @Test
    fun `chi entra dopo non trova né liste né modifiche di chi c'era`() {
        backend.liste.aggiungi(SPESA, lei, "Latte")
        allinea()
        senzaRete { aggiungi("Regalo per Marco") }
        val vecchio = mio
        backend.modifiche = CountDownLatch(1)
        val prima = backend.inAttesa
        runBlocking {
            val invio = async(Dispatchers.IO) { runCatching { foresta.liste.invia(vecchio) } }
            while (backend.inAttesa == prima) Thread.sleep(5)
            foresta.esci(vecchio)
            invio.cancelAndJoin()
        }
        assertNull(foresta.liste.stato.value.liste)
        assertEquals(0, inAttesa)
        assertTrue(copia.scritte.keys.none { "liste" in it })
        assertEquals("", conservate)
        val eseguita = CountDownLatch(1)
        backend.primaDiRispondere = { if (it.url.encodedPath.endsWith("/modifiche")) eseguita.countDown() }
        backend.modifiche.countDown()
        eseguita.await()
        // Un'altra famiglia, sullo stesso telefono.
        backend.io = backend.io.copy(utenteId = BackendFinto.ulid('Z'), membroId = BackendFinto.ulid('Y'))
        backend.famiglia = backend.famiglia!!.copy(id = BackendFinto.ulid('X'), membri = listOf(membro('Y', "Ada", Colore.sole)))
        runBlocking {
            foresta.accedi("token-inventato")
            foresta.aggiorna()
        }
        backend.liste.daCapo()
        assertThrows(ErroreForesta.SessioneFinita::class.java) { runBlocking { foresta.liste.aggiungi(vecchio, SPESA, listOf("Pane")) } }
        assertThrows(ErroreForesta.SessioneFinita::class.java) { runBlocking { foresta.liste.invia(vecchio) } }
        allinea()
        processoNuovo()
        allinea()
        assertEquals(emptyList<String>(), backend.liste.voci())
        assertEquals(emptyList<String>(), viste())
        assertFalse("Regalo" in conservate)
    }

    private fun passano(quanto: Duration) {
        adesso += quanto
    }

    private fun scritture() = backend.richieste.filter { it.method != "GET" && "/liste/" in it.url.encodedPath }
        .map { "${it.method} ${it.url.encodedPath.removePrefix("/v1/liste/")} ${it.body?.utf8().orEmpty()}" }

    @Test
    fun `F-LIS-05 se il server chiede di aspettare tutto resta in coda e si ripete uguale, anche ad app chiusa`() {
        allinea()
        runBlocking { aggiungi("Latte"); aggiungi("Cerotti", id = FARMACIA) }
        backend.richieste.clear()
        backend.liste.respingi(2, 503, "scritture_in_corso", riprovaDopo = 40)
        assertFalse(allinea())
        assertEquals(1, scritture().size)
        passano(Duration.ofSeconds(39))
        backend.liste.aggiungi(SPESA, lei, "Pane")
        assertFalse("non è ancora ora", allinea())
        assertEquals("ma si vede ciò che fanno gli altri", listOf("Pane", "Latte"), viste())
        processoNuovo()
        assertFalse("nemmeno dopo aver riaperto l'app", invia())
        assertEquals(1, scritture().size)
        passano(Duration.ofSeconds(1))
        assertFalse("il secondo no", invia())
        processoNuovo()
        passano(Duration.ofSeconds(40))
        assertTrue(invia())
        val fatte = scritture()
        assertEquals(4, fatte.size)
        assertEquals("sempre la stessa", 1, fatte.take(3).toSet().size)
        assertTrue(fatte.last().startsWith("POST $FARMACIA"))
        assertEquals(emptyList<Scarto>(), scarti)
        assertEquals(listOf("Pane", "Latte"), backend.liste.voci())
        allinea()
        uguali()
    }

    @Test
    fun `F-LIS-05 un 503 qualunque, su ogni scrittura, non fa perdere nulla`() {
        allinea()
        var nuova = ""
        listOf<suspend () -> Unit>(
            { nuova = foresta.liste.crea(mio, "Ferramenta") },
            { foresta.liste.elimina(mio, FARMACIA) },
            { foresta.liste.ripristina(mio, ListaVista(FARMACIA, "Farmacia", emptyList())) },
        ).forEach { fai ->
            runBlocking { fai() }
            // Tante volte: qui non c'è un limite.
            repeat(8) {
                backend.liste.respingi(1, 503, "errore_interno")
                assertFalse(invia())
                assertFalse("senza Retry-After si aspetta lo stesso", invia())
                assertEquals(1, inAttesa)
                passano(Duration.ofSeconds(5))
            }
            assertTrue(invia())
        }
        assertEquals(emptyList<Scarto>(), scarti)
        assertEquals(setOf("Spesa", "Farmacia", "Ferramenta"), backend.liste.tutte.map { it.nome }.toSet())
        assertTrue(nuova.isNotEmpty())
    }

    @Test
    fun `F-LIS-05 un'attesa di zero secondi non fa insistere senza sosta`() {
        allinea()
        runBlocking { aggiungi("Latte") }
        backend.liste.respingi(20, 503, "scritture_in_corso", riprovaDopo = 0)
        assertFalse(invia())
        // OkHttp ripete da solo una volta.
        val rimaste = backend.liste.respinte.size
        assertTrue("$rimaste", rimaste >= 18)
        assertFalse(invia())
        assertEquals(rimaste, backend.liste.respinte.size)
        backend.liste.respinte.clear()
        passano(Duration.ofSeconds(1))
        assertTrue(invia())
        assertEquals(listOf("Latte"), backend.liste.voci())
    }

    @Test
    fun `F-LIS-05 un'ora spostata non ferma le liste`() {
        allinea()
        runBlocking { aggiungi("Latte") }
        backend.liste.respingi(1, 503, "scritture_in_corso", riprovaDopo = 5)
        assertFalse(invia())
        passano(Duration.ofDays(-2))
        assertTrue(invia())
    }

    @Test
    fun `una lista data per eliminata, ma che c'è, non fa scartare nulla`() {
        listOf(409 to "stato_non_compatibile", 404 to "non_trovato").forEach { (stato, codice) ->
            backend.liste.daCapo()
            allinea()
            runBlocking { aggiungi("Latte") }
            backend.liste.respingi(4, stato, codice)
            repeat(4) { volta ->
                assertFalse(invia())
                assertEquals(3 - volta, backend.liste.respinte.size)
                assertEquals(listOf("Latte"), viste())
                processoNuovo()
                passano(Duration.ofSeconds(5L * (volta + 1) - 1))
                assertFalse(invia())
                assertEquals("si aspetta un po' di più ogni volta", 3 - volta, backend.liste.respinte.size)
                passano(Duration.ofSeconds(1))
            }
            assertTrue(invia())
            assertEquals(emptyList<Scarto>(), scarti)
            assertEquals(listOf("Latte"), backend.liste.voci())
        }
    }

    @Test
    fun `se il server insiste su una lista che c'è, dopo cinque volte si dice e si va avanti`() {
        allinea()
        runBlocking { aggiungi("Latte"); aggiungi("Cerotti", id = FARMACIA) }
        backend.liste.respingi(5, 409, "stato_non_compatibile", lista = SPESA)
        repeat(4) {
            assertFalse(invia())
            passano(Duration.ofMinutes(1))
        }
        assertTrue(invia())
        assertEquals(listOf(Scarto(Scarto.Motivo.NON_ACCETTATA, "Spesa", listOf("Latte"))), scarti)
        assertEquals(listOf("Cerotti"), backend.liste.voci(FARMACIA))
        assertTrue("la lista resta", foresta.liste.stato.value.liste!!.any { it.id == SPESA })
    }

    @Test
    fun `se non si riesce a rileggere la lista non si scarta nulla`() {
        allinea()
        runBlocking { aggiungi("Latte") }
        backend.liste.respingi(1, 409, "stato_non_compatibile")
        backend.primaDiRispondere = { if (it.method == "POST") backend.offline = true }
        assertThrows(ErroreForesta.ReteAssente::class.java) { invia() }
        assertEquals(1, inAttesa)
        backend.primaDiRispondere = {}
        backend.offline = false
        assertTrue(invia())
        assertEquals(listOf("Latte"), backend.liste.voci())
    }

    /** Il server non riconosce più la sessione: nessuno ha scelto di uscire. */
    private fun scade() {
        backend.revocaSessione()
        assertThrows(ErroreForesta.SessioneFinita::class.java) { allinea() }
        assertNull(foresta.liste.stato.value.liste)
        assertEquals(0, inAttesa)
    }

    private val io = backend.io
    private val casa = backend.famiglia!!

    private fun rientra(utente: Char = 'U', famiglia: Char? = null) = runBlocking {
        backend.io = io.copy(utenteId = if (utente == 'U') io.utenteId else BackendFinto.ulid(utente))
        backend.famiglia = if (famiglia == null) casa else casa.copy(id = BackendFinto.ulid(famiglia))
        foresta.accedi("token-inventato")
        foresta.aggiorna()
        foresta.lettura.value.errore?.let { throw it }
        foresta.liste.apri(mio)
    }

    private fun lascia(vararg testi: String) {
        allinea()
        senzaRete { aggiungi(*testi) }
    }

    @Test
    fun `F-LIS-05 se la sessione scade le modifiche ripartono quando la stessa persona rientra`() {
        lascia("Latte", "Pane")
        scade()
        processoNuovo()
        assertEquals("fuori non si vede nulla", 0, inAttesa)
        passano(Duration.ofDays(30))
        rientra()
        assertEquals(2, inAttesa)
        // È rientrato: i trenta giorni ricominciano, anche se non le ha ancora mandate.
        processoNuovo()
        scade()
        passano(Duration.ofDays(29))
        rientra()
        assertTrue(allinea())
        assertEquals(listOf("Latte", "Pane"), backend.liste.voci())
        uguali()
        scade()
        rientra()
        assertEquals("non ripartono due volte", 0, inAttesa)
    }

    @Test
    fun `F-LIS-05 chi entra dopo non vede, non invia e non cancella le modifiche di un altro`() {
        lascia("Regalo per Marco")
        scade()
        rientra(utente = 'Z')
        assertEquals(0, inAttesa)
        assertTrue(allinea())
        assertEquals(emptyList<String>(), viste())
        senzaRete { aggiungi("Pane") }
        processoNuovo()
        assertEquals("le sue", 1, inAttesa)
        assertTrue(allinea())
        assertEquals(listOf("Pane"), backend.liste.voci())
        assertEquals(listOf("Pane"), viste())
        assertEquals(emptyList<Scarto>(), scarti)
        // Nemmeno uscendo.
        senzaRete { aggiungi("Uova") }
        runBlocking { foresta.esci(mio) }
        rientra()
        assertEquals(1, inAttesa)
        assertTrue(allinea())
        assertEquals(listOf("Pane", "Regalo per Marco"), backend.liste.voci())
    }

    @Test
    fun `F-LIS-05 la stessa persona in un'altra famiglia non le ritrova, tornando sì`() {
        lascia("Latte")
        scade()
        rientra(famiglia = 'X')
        assertTrue(allinea())
        assertEquals(emptyList<String>(), backend.liste.voci())
        senzaRete { aggiungi("Pane") }
        // Cambia famiglia senza che la sessione finisca.
        backend.famiglia = casa
        runBlocking { foresta.aggiorna(); foresta.liste.apri(mio) }
        assertEquals(listOf("Latte"), runBlocking { foresta.liste.invia(mio); backend.liste.voci() })
        backend.famiglia = casa.copy(id = BackendFinto.ulid('X'))
        runBlocking { foresta.aggiorna(); foresta.liste.apri(mio) }
        assertEquals("quelle dell'altra aspettavano", 1, inAttesa)
    }

    @Test
    fun `F-LIS-05 dopo trenta giorni si eliminano, chiunque entri o nessuno`() {
        lascia("Regalo per Marco")
        scade()
        passano(Duration.ofDays(30) + Duration.ofSeconds(1))
        assertTrue("Regalo" in conservate)
        processoNuovo()
        assertFalse("basta aprire l'app", "Regalo" in conservate)
        rientra()
        assertEquals(0, inAttesa)
        lascia("Regalo per Sara")
        scade()
        passano(Duration.ofDays(31))
        rientra()
        assertEquals("nemmeno per chi rientra", 0, inAttesa)
        assertFalse("Regalo" in conservate)
    }

    @Test
    fun `F-LIS-05 chi è rientrato non le perde, anche se poi non apre l'app per mesi`() {
        lascia("Latte")
        scade()
        rientra()
        repeat(2) {
            passano(Duration.ofDays(31))
            processoNuovo()
            assertEquals(1, inAttesa)
        }
        assertTrue(allinea())
        assertEquals(listOf("Latte"), backend.liste.voci())
    }

    @Test
    fun `la lista eliminata mentre si era fuori si dice per nome`() {
        lascia("Latte")
        scade()
        backend.liste.eliminaAltrove(SPESA)
        rientra()
        assertTrue(invia())
        assertEquals(listOf(Scarto(Scarto.Motivo.LISTA_ELIMINATA, "Spesa", listOf("Latte"))), scarti)
        // Anche ciò che c'è da dire aspetta chi l'ha fatto.
        scade()
        rientra(utente = 'Z')
        assertEquals(emptyList<Scarto>(), scarti)
        scade()
        rientra()
        assertEquals("Spesa", scarti.single().lista)
    }

    private fun modificaRifiutata() = assertThrows(ErroreForesta.CopiaNonScritta::class.java) { runBlocking { aggiungi("Pane") } }
    private fun modificaBloccata() = assertThrows(ErroreForesta.ListeBloccate::class.java) { runBlocking { aggiungi("Pane") } }
    private val bloccate get() = foresta.liste.stato.value.bloccate
    private val mancanti get() = foresta.liste.stato.value.mancanti

    @Test
    fun `F-LIS-05 se il telefono non apre le modifiche in attesa non le copre, e riprova`() {
        lascia("Latte")
        cifra.guasta = true
        processoNuovo()
        assertTrue(bloccate)
        assertEquals("al primo guasto non si propone di rinunciare", Mancanti(), mancanti)
        modificaBloccata()
        assertEquals("le liste si leggono lo stesso", false, allinea())
        assertEquals(emptyList<String>(), backend.liste.voci())
        assertFalse("il lavoro in background deve riprovare", invia())
        cifra.guasta = false
        assertTrue(allinea())
        assertEquals(listOf("Latte"), backend.liste.voci())
        assertFalse(bloccate)
        uguali()
    }

    @Test
    fun `F-LIS-05 un guasto non fa perdere nemmeno le modifiche di chi deve rientrare`() {
        lascia("Regalo per Marco")
        scade()
        cifra.guasta = true
        processoNuovo()
        rientra(utente = 'Z')
        modificaBloccata()
        runBlocking { foresta.esci(mio) }
        cifra.guasta = false
        processoNuovo()
        rientra()
        assertEquals(1, inAttesa)
    }

    @Test
    fun `F-LIS-05 una perdita definitiva si dice finché qualcuno non l'ha vista, e poi si riparte`() {
        listOf<() -> Unit>(
            { cifra.chiave++ },
            { File(cartella, "code").writeBytes(cifra.cifra("""{"versione":99,"altro":[]}""")) },
            { File(cartella, "code").writeBytes(cifra.cifra("non è JSON")) },
        ).forEach { rovina ->
            lascia("Latte")
            rovina()
            repeat(2) {
                processoNuovo()
                assertTrue(mancanti.persi)
                assertFalse(bloccate)
            }
            runBlocking { foresta.liste.dimenticaPerse() }
            assertFalse(mancanti.persi)
            runBlocking { aggiungi("Pane") }
            processoNuovo()
            assertFalse(mancanti.persi)
            assertEquals(1, inAttesa)
            assertTrue(allinea())
        }
    }

    @Test
    fun `a ciò che non si apre si può rinunciare, ma solo se non si apre davvero`() {
        lascia("Latte")
        cifra.guasta = true
        processoNuovo()
        cifra.guasta = false
        runBlocking { foresta.liste.eliminaIlleggibili() }
        assertEquals("nel frattempo si apre", 1, inAttesa)
        cifra.guasta = true
        processoNuovo()
        runBlocking { foresta.liste.eliminaIlleggibili() }
        assertFalse(bloccate)
        cifra.guasta = false
        processoNuovo()
        assertEquals(0, inAttesa)
        assertFalse(mancanti.persi)
    }

    @Test
    fun `F-LIS-05 ciò che non si riesce a salvare non sembra salvato`() {
        allinea()
        runBlocking { aggiungi("Latte") }
        cifra.guasta = true
        modificaRifiutata()
        assertThrows(ErroreForesta.CopiaNonScritta::class.java) { runBlocking { spunta("Latte") } }
        assertEquals(listOf("Latte"), viste())
        assertEquals(1, inAttesa)
        cifra.guasta = false
        // Memoria piena: al posto del file da scrivere c'è una cartella.
        val ingombro = File(cartella, "code.nuova")
        assertTrue(ingombro.mkdirs())
        modificaRifiutata()
        assertTrue(ingombro.delete())
        processoNuovo()
        assertEquals(listOf("Latte"), viste())
        assertTrue(allinea())
        uguali()
    }

    @Test
    fun `F-LIS-05 una lista che fallisce sempre non ferma le altre, e non perde nulla`() {
        listOf(500 to "errore_interno", 409 to "stato_non_compatibile", 200 to "fuori contratto").forEach { (stato, codice) ->
            backend.liste.daCapo()
            allinea()
            backend.liste.respinte.clear()
            backend.liste.respingi(3, stato, codice, lista = SPESA)
            runBlocking {
                aggiungi("Latte")
                aggiungi("Cerotti", id = FARMACIA)
                foresta.liste.rinomina(mio, SPESA, "Spesa grande")
            }
            assertFalse("non è un errore da mostrare", allinea())
            assertEquals(listOf("Cerotti"), backend.liste.voci(FARMACIA))
            assertEquals("nella stessa lista l'ordine resta", 2, inAttesa)
            assertEquals(2, backend.liste.respinte.size)
            processoNuovo()
            assertFalse(invia())
            assertEquals("la pausa vale anche dopo un riavvio", 2, backend.liste.respinte.size)
            repeat(2) {
                passano(Duration.ofSeconds(30))
                assertFalse(invia())
            }
            passano(Duration.ofSeconds(30))
            assertTrue(allinea())
            assertEquals(emptyList<Scarto>(), scarti)
            assertEquals(listOf("Latte"), backend.liste.voci())
            assertEquals("Spesa grande", backend.liste.lista().nome)
        }
    }

    @Test
    fun `F-LIS-05 un errore 500 non fa mai scartare, per quante volte si ripeta`() {
        allinea()
        runBlocking { aggiungi("Latte") }
        repeat(20) {
            backend.liste.respingi(1, 500, "errore_interno")
            assertFalse(invia())
            passano(Duration.ofSeconds(30))
        }
        assertTrue(invia())
        assertEquals(listOf("Latte"), backend.liste.voci())
    }

    @Test
    fun `F-LIS-08 una lista nuova aspetta quella che le deve fare posto`() {
        repeat(28) { backend.liste.creaAltrove("Lista $it") }
        allinea()
        backend.liste.respingi(1, 500, "errore_interno", lista = FARMACIA)
        runBlocking {
            foresta.liste.elimina(mio, FARMACIA)
            foresta.liste.crea(mio, "Ferramenta")
        }
        assertFalse(invia())
        assertEquals(emptyList<Scarto>(), scarti)
        passano(Duration.ofSeconds(30))
        assertTrue(invia())
        assertTrue(backend.liste.tutte.any { it.nome == "Ferramenta" })
    }

    @Test
    fun `F-LIS-05 se dopo un riavvio non si sa di chi è la sessione si chiede, e senza rete non è tutto fatto`() {
        lascia("Latte")
        deposito.scriviUtente(null)
        foresta = backend.foresta(deposito, copia, orologio, ArchivioListe(cartella, cifra))
        runBlocking { foresta.avvia() }
        backend.offline = true
        assertThrows(ErroreForesta.ReteAssente::class.java) { invia() }
        backend.offline = false
        assertTrue(invia())
        assertEquals(listOf("Latte"), backend.liste.voci())
    }

    @Test
    fun `F-LIS-05 un guasto che passa a metà di un giro non copre le modifiche in attesa`() {
        repeat(8) { quanti ->
            backend.liste.daCapo()
            lascia("Latte")
            var restano = quanti
            cifra.capriccio = { restano-- > 0 }
            processoNuovo()
            repeat(3) { allinea() }
            cifra.capriccio = { false }
            assertTrue(allinea())
            assertEquals("dopo $quanti guasti", listOf("Latte"), backend.liste.voci())
        }
    }

    @Test
    fun `F-LIS-05 passato il guasto, cambiare famiglia senza uscire non copre le modifiche in attesa`() {
        lascia("Latte")
        cifra.guasta = true
        processoNuovo()
        cifra.guasta = false
        listOf(casa.copy(id = BackendFinto.ulid('X')) to 0, casa to 1).forEach { (famiglia, attese) ->
            backend.famiglia = famiglia
            runBlocking { foresta.aggiorna(); foresta.liste.apri(mio) }
            assertEquals(attese, inAttesa)
        }
    }

    @Test
    fun `F-LIS-05 passato il guasto, la sessione che scade altrove non copre le modifiche in attesa`() {
        lascia("Latte")
        cifra.guasta = true
        processoNuovo()
        cifra.guasta = false
        backend.revocaSessione()
        runBlocking { foresta.aggiorna() }
        assertNull("è uscito", foresta.liste.stato.value.liste)
        rientra()
        assertEquals(1, inAttesa)
    }

    @Test
    fun `F-LIS-05 si può rinunciare solo dopo cinque tentativi in almeno due minuti`() {
        lascia("Latte")
        cifra.guasta = true
        processoNuovo()
        repeat(10) { allinea() }
        assertFalse("tanti, ma in fretta", mancanti.illeggibili)
        passano(Duration.ofSeconds(119))
        allinea()
        assertFalse(mancanti.illeggibili)
        passano(Duration.ofSeconds(1))
        allinea()
        assertTrue(mancanti.illeggibili)
        cifra.guasta = false
        allinea()
        assertEquals(Mancanti(), mancanti)
        // Pochi, anche se in tanto tempo.
        lascia("Pane")
        cifra.guasta = true
        processoNuovo()
        passano(Duration.ofHours(1))
        runBlocking { foresta.liste.apri(mio) }
        var tentativi = 0
        cifra.capriccio = { tentativi++; true }
        cifra.guasta = false
        while (!mancanti.illeggibili && tentativi < 20) invia()
        assertTrue("$tentativi", tentativi in 3..4)
        assertTrue(bloccate)
    }

    @Test
    fun `chi esce mentre le modifiche non si aprono le perde davvero, e solo le sue`() {
        lascia("Regalo per Marco")
        scade()
        rientra(utente = 'Z')
        senzaRete { aggiungi("Latte") }
        cifra.guasta = true
        processoNuovo()
        runBlocking { foresta.esci(mio) }
        cifra.guasta = false
        processoNuovo()
        rientra(utente = 'Z')
        assertEquals(0, inAttesa)
        assertFalse("Latte" in conservate)
        // Ciò che fa dopo il rientro è suo.
        senzaRete { aggiungi("Pane") }
        processoNuovo()
        assertEquals(1, inAttesa)
        scade()
        rientra()
        assertEquals("quelle dell'altra persona aspettavano", 1, inAttesa)
    }

    @Test
    fun `chi esce, e poi la chiave si perde, al rientro non perde le modifiche nuove`() {
        lascia("Latte")
        cifra.guasta = true
        processoNuovo()
        runBlocking { foresta.esci(mio) }
        cifra.guasta = false
        cifra.chiave++
        rientra()
        senzaRete { aggiungi("Pane") }
        processoNuovo()
        assertEquals(1, inAttesa)
    }

    @Test
    fun `chi esce quando il telefono non scrive non ritrova ciò a cui ha rinunciato`() {
        lascia("Regalo per Marco")
        scade()
        rientra(utente = 'Z')
        cifra.guasta = true
        processoNuovo()
        repeat(5) { allinea() }
        passano(Duration.ofMinutes(3))
        allinea()
        assertTrue(mancanti.illeggibili)
        cifra.guasta = false
        senzaRete { aggiungi("Latte") }
        val ingombro = File(cartella, "code.nuova")
        assertTrue(ingombro.mkdirs())
        runBlocking { foresta.esci(mio) }
        assertTrue(ingombro.delete())
        cifra.guasta = true
        rientra(utente = 'Z')
        assertTrue(bloccate)
        assertFalse("un guasto nuovo si conta da capo", mancanti.illeggibili)
        cifra.guasta = false
        allinea()
        assertEquals(0, inAttesa)
        assertEquals(emptyList<String>(), backend.liste.voci())
        senzaRete { aggiungi("Pane") }
        processoNuovo()
        assertEquals(1, inAttesa)
    }

    /** Ciò che è stato accettato arriva, una volta sola, qualunque cosa succeda al telefono. */
    @Test
    fun `F-LIS-05 a sequenze casuali di guasti, riavvii, scadenze e cambi di persona non si perde nulla`() {
        repeat(60) { seme ->
            val caso = Random(seme)
            backend.liste.daCapo()
            backend.offline = false
            cifra.capriccio = { false }
            rientra()
            val accettate = mutableListOf<String>()
            val passi = mutableListOf<String>()
            var guasti = 0.0
            cifra.capriccio = { caso.nextDouble() < guasti }
            val ingombro = File(cartella, "code.nuova")
            fun prova(che: suspend () -> Unit) = try {
                runBlocking { che() }
                true
            } catch (_: ErroreForesta) {
                false
            }
            fun entra(utente: Char, famiglia: Char?) = rientra(utente, famiglia)
            repeat(25) { passo ->
                val azione = caso.nextInt(9)
                passi += "$azione"
                when (azione) {
                    0, 1, 2 -> "Cosa $passo".let { cosa -> if (prova { aggiungi(cosa) }) accettate += cosa }
                    3 -> processoNuovo()
                    4 -> guasti = listOf(0.0, 0.5, 1.0).random(caso)
                    5 -> if (!ingombro.delete()) ingombro.mkdirs()
                    6 -> prova { foresta.liste.allinea(mio, SPESA) }
                    7 -> {
                        backend.revocaSessione()
                        runBlocking { foresta.aggiorna() }
                        entra("UZ".random(caso), listOf(null, 'X').random(caso))
                    }
                    8 -> {
                        backend.famiglia = if (backend.famiglia == casa) casa.copy(id = BackendFinto.ulid('X')) else casa
                        runBlocking { foresta.aggiorna(); foresta.liste.apri(mio) }
                    }
                }
            }
            guasti = 0.0
            ingombro.delete()
            for (utente in "UZ") for (famiglia in listOf(null, 'X')) {
                backend.revocaSessione()
                runBlocking { foresta.aggiorna() }
                entra(utente, famiglia)
                assertTrue(allinea())
            }
            assertEquals("seme $seme: $passi", accettate.sorted(), backend.liste.voci().sorted())
            assertFalse(mancanti.persi)
        }
    }
}
