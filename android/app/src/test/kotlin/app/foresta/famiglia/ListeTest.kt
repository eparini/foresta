package app.foresta.famiglia

import app.foresta.contratto.models.Autore
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.ModificaVoce
import app.foresta.contratto.models.ModificheVoci
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Foresta
import app.foresta.dati.FormatoJson
import app.foresta.dati.ListaVista
import app.foresta.dati.Scarto
import app.foresta.famiglia.BackendFinto.Companion.membro
import app.foresta.famiglia.ListeFinte.Companion.FARMACIA
import app.foresta.famiglia.ListeFinte.Companion.SPESA
import java.util.concurrent.CountDownLatch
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
import org.junit.Test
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
    private lateinit var foresta: Foresta
    private val mio get() = foresta.turno

    @Before
    fun entra() = processoNuovo()

    @After
    fun chiudi() = backend.close()

    /** L'app si chiude e si riapre: resta solo ciò che è sul telefono. */
    private fun processoNuovo() = runBlocking {
        foresta = backend.foresta(deposito, copia)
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
        assertFalse(copia.scritte.values.any { "Regalo" in it })
    }
}
