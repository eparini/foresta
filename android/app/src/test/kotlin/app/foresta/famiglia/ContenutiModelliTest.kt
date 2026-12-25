package app.foresta.famiglia

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.lifecycle.ViewModelStore
import app.foresta.contratto.models.Categoria
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.FileContenuto
import app.foresta.contratto.models.Origine
import app.foresta.contratto.models.StatoContenuto
import app.foresta.contratto.models.TipoDocumento
import app.foresta.dati.ErroreForesta
import app.foresta.dati.FiltroContenuti
import app.foresta.dati.Foresta
import app.foresta.dati.documento
import app.foresta.famiglia.BackendFinto.Companion.membro
import app.foresta.famiglia.BackendFinto.Companion.ulid
import app.foresta.famiglia.archivio.FiltriRicerca
import app.foresta.famiglia.archivio.filtroRicerca
import app.foresta.famiglia.comuni.ModelloAzioni
import app.foresta.famiglia.comuni.centesimiDa
import app.foresta.famiglia.comuni.importo
import app.foresta.famiglia.comuni.importoLetto
import app.foresta.famiglia.contenuti.CampoInDubbio
import app.foresta.famiglia.contenuti.CestinoModello
import app.foresta.famiglia.contenuti.CorreggiModello
import app.foresta.famiglia.contenuti.DettaglioModello
import app.foresta.famiglia.contenuti.ElencoModello
import app.foresta.famiglia.contenuti.NotaModello
import app.foresta.famiglia.contenuti.Uso
import app.foresta.famiglia.contenuti.VerificaModello
import app.foresta.famiglia.contenuti.correzione
import app.foresta.famiglia.contenuti.deciso
import app.foresta.famiglia.contenuti.nomeSicuro
import app.foresta.famiglia.contenuti.risposta
import app.foresta.famiglia.contenuti.sintesi
import app.foresta.famiglia.contenuti.valore
import java.io.File
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.SocketEffect
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class ContenutiModelliTest {
    @get:Rule
    val cartelle = CartelleCondivise()
    private val backend = BackendFinto()
    private val deposito = BozzeFinte()
    private lateinit var foresta: Foresta
    private val dipendenze by lazy { backend.segui(Dipendenze(foresta, GoogleFinto(), deposito, contesto)) }
    private val operazioni get() = dipendenze.operazioni
    private val contesto get() = RuntimeEnvironment.getApplication()
    private val giulia = membro('G', "Giulia", Colore.petalo)

    @After
    fun chiudi() = backend.close()

    private fun entra() {
        backend.conFamiglia(giulia)
        foresta = backend.foresta(DepositoFinto("refresh"))
        runBlocking {
            foresta.avvia()
            foresta.aggiorna()
        }
        dipendenze
        gira()
        backend.richieste.clear()
    }

    private fun gira() = shadowOf(contesto.mainLooper).idle()

    private fun finche(motivo: String, condizione: () -> Boolean) {
        val limite = System.nanoTime() + 10_000_000_000
        while (!condizione()) {
            gira()
            check(System.nanoTime() < limite) { "Non è successo: $motivo" }
            Thread.sleep(5)
        }
    }

    private fun ModelloAzioni.fino() = finche("fine dell'azione") { !azione.value.inCorso }
    private fun ElencoModello.fino() = finche("fine della lettura") { !stato.value.inCorso && stato.value.filtro != null }
    private val ElencoModello.titoli get() = stato.value.voci?.map { it.titolo }
    private fun elenchi() = backend.richieste.count { it.method == "GET" && it.url.encodedPath == "/v1/contenuti" }
    private fun note() = backend.richieste.filter { it.method == "POST" && it.url.encodedPath == "/v1/contenuti" }
    private fun fa(minuti: Long): OffsetDateTime = OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(minuti)

    private fun elenco(filtro: FiltroContenuti = FiltroContenuti(), pagina: Int = 30) = ElencoModello(foresta, filtro, pagina).apply {
        davanti(true)
        fino()
    }

    @Test
    fun `F-SEZ-01 le pagine si sommano senza doppioni e si rileggono tutte`() {
        entra()
        (1..25).forEach { backend.contenuti.aggiungi("Voce $it", quando = fa(100L - it)) }
        val modello = elenco(pagina = 10)
        assertEquals("Voce 25", modello.titoli!!.first())
        // Intanto un altro membro aggiunge: le pagine scorrono di uno.
        backend.contenuti.aggiungi("Nuova", quando = fa(0))
        modello.altre()
        finche("seconda pagina") { modello.titoli!!.size == 20 }
        modello.altre()
        finche("terza pagina") { modello.titoli!!.size == 25 }
        assertNull(modello.stato.value.cursore)
        modello.aggiorna()
        modello.fino()
        assertEquals(26, modello.titoli!!.toSet().size)
        assertEquals("Nuova", modello.titoli!!.first())
    }

    @Test
    fun `F-SEZ-03 la risposta a un filtro vecchio non copre quella nuova`() {
        entra()
        backend.contenuti.aggiungi("Di Giulia", persone = setOf(giulia.id))
        backend.contenuti.aggiungi("Di casa", aree = setOf("area-casa"))
        val modello = ElencoModello(foresta, FiltroContenuti(membroId = giulia.id))
        val lente = CountDownLatch(1)
        backend.letture = lente
        modello.davanti(true)
        gira()
        Thread.sleep(100) // La prima richiesta è arrivata al server.
        modello.filtra(FiltroContenuti(areaId = "area-casa"))
        assertNull(modello.titoli)
        lente.countDown()
        modello.fino()
        assertEquals(listOf("Di casa"), modello.titoli)
        Thread.sleep(100)
        gira()
        assertEquals(listOf("Di casa"), modello.titoli)
    }

    @Test
    fun `F-SEZ-03 tolta la ricerca, la risposta in ritardo non riempie l'elenco`() {
        entra()
        backend.contenuti.aggiungi("Pagella")
        val modello = ElencoModello(foresta, FiltroContenuti(testo = "pagella"))
        val lente = CountDownLatch(1)
        backend.letture = lente
        modello.davanti(true)
        gira()
        Thread.sleep(100)
        modello.filtra(null)
        lente.countDown()
        Thread.sleep(200)
        gira()
        assertNull(modello.titoli)
        assertNull(modello.stato.value.filtro)
    }

    @Test
    fun `F-SEZ-03 anche una pagina vecchia arrivata dopo si scarta`() {
        entra()
        (1..15).forEach { backend.contenuti.aggiungi("Voce $it", quando = fa(100L - it)) }
        backend.contenuti.aggiungi("Di casa", aree = setOf("area-casa"))
        val modello = elenco(pagina = 10)
        val lente = CountDownLatch(1)
        backend.letture = lente
        modello.altre()
        gira()
        Thread.sleep(100)
        modello.filtra(FiltroContenuti(areaId = "area-casa"))
        lente.countDown()
        modello.fino()
        Thread.sleep(100)
        gira()
        assertEquals(listOf("Di casa"), modello.titoli)
    }

    @Test
    fun `F-ACQ-14 mentre il server legge l'elenco si aggiorna, ma solo se e davanti`() {
        entra()
        val id = backend.contenuti.aggiungi("Bolletta", stato = StatoContenuto.in_elaborazione).id
        val modello = elenco()
        assertEquals(1, elenchi())
        shadowOf(contesto.mainLooper).idleFor(Duration.ofSeconds(4))
        finche("seconda lettura") { elenchi() == 2 }
        modello.fino()
        modello.davanti(false)
        shadowOf(contesto.mainLooper).idleFor(Duration.ofMinutes(5))
        assertEquals(2, elenchi())
        backend.contenuti.cambiaAltrove(id) { copy(stato = StatoContenuto.pronto) }
        modello.davanti(true)
        shadowOf(contesto.mainLooper).idleFor(Duration.ofSeconds(31))
        finche("pronto") { modello.stato.value.voci!!.single().stato == StatoContenuto.pronto }
        modello.fino()
        val finora = elenchi()
        shadowOf(contesto.mainLooper).idleFor(Duration.ofMinutes(5))
        assertEquals("non c'è più nulla da aspettare", finora, elenchi())
    }

    @Test
    fun `F-ACQ-14 chi se ne va durante una lettura non ne fa partire altre`() {
        entra()
        backend.contenuti.aggiungi("Bolletta", stato = StatoContenuto.in_elaborazione)
        val modello = ElencoModello(foresta, FiltroContenuti())
        val lente = CountDownLatch(1)
        backend.letture = lente
        modello.davanti(true)
        modello.davanti(false)
        lente.countDown()
        modello.fino()
        shadowOf(contesto.mainLooper).idleFor(Duration.ofMinutes(5))
        Thread.sleep(100)
        assertEquals(1, elenchi())
    }

    @Test
    fun `F-ELI-03 un contenuto eliminato altrove nell'app sparisce subito dagli elenchi`() {
        entra()
        val id = backend.contenuti.aggiungi("Volantino").id
        val archivio = elenco()
        val cestino = elenco(FiltroContenuti(cestino = true))
        archivio.davanti(false)
        cestino.davanti(false)
        runBlocking { foresta.contenuti.elimina(foresta.turno, id) }
        finche("tolto") { archivio.titoli!!.isEmpty() }
        val prima = elenchi()
        cestino.davanti(true)
        cestino.fino()
        assertEquals(listOf("Volantino"), cestino.titoli)
        assertEquals("rilegge solo chi è davanti", prima + 1, elenchi())
        runBlocking { foresta.contenuti.ripristina(foresta.turno, id) }
        finche("ripristinato") { cestino.titoli!!.isEmpty() }
    }

    @Test
    fun `senza rete restano le voci di prima, poi si riprova da soli`() {
        entra()
        backend.contenuti.aggiungi("Pagella")
        val modello = elenco()
        backend.offline = true
        modello.aggiorna()
        modello.fino()
        assertTrue(modello.stato.value.errore is ErroreForesta.ReteAssente)
        assertEquals(listOf("Pagella"), modello.titoli)
        backend.offline = false
        shadowOf(contesto.mainLooper).idleFor(Duration.ofSeconds(4))
        finche("di nuovo in rete") { modello.stato.value.errore == null && !modello.stato.value.inCorso }
    }

    private fun nota() = NotaModello(foresta, operazioni, dipendenze.bozze, orologio).also { m -> finche("bozza letta") { m.stato.value.pronta } }

    @Test
    fun `F-ACQ-05 una nota di esito incerto si ripete uguale anche dopo un riavvio`() {
        entra()
        val modello = nota()
        modello.testo.setTextAndPlaceCursorAtEnd("Chiamare l'idraulico")
        modello.scegliAree(setOf("area-casa"))
        backend.rispostePerse = Int.MAX_VALUE
        modello.salva()
        modello.fino()
        assertEquals(R.string.errore_esito_incerto, modello.azione.value.avviso)
        assertEquals("Chiamare l'idraulico", modello.testo.text.toString())
        backend.rispostePerse = 0
        val riaperta = nota()
        assertEquals("Chiamare l'idraulico", riaperta.testo.text.toString())
        assertEquals(setOf("area-casa"), riaperta.stato.value.aree)
        riaperta.salva()
        riaperta.fino()
        assertEquals(1, riaperta.stato.value.salvate)
        assertEquals("", riaperta.testo.text.toString())
        assertEquals(1, backend.contenuti.tutti.size)
        assertEquals(1, note().map { it.headers["Idempotency-Key"] to it.body?.utf8() }.toSet().size)
        finche("bozza cancellata") { deposito.scritte.isEmpty() }
    }

    @Test
    fun `F-ACQ-05 una nota cambiata dopo un tentativo e un'altra nota`() {
        entra()
        val modello = nota()
        modello.testo.setTextAndPlaceCursorAtEnd("Uno")
        backend.rispostePerse = Int.MAX_VALUE // È arrivata, ma qui non si sa.
        modello.salva()
        modello.fino()
        backend.rispostePerse = 0
        modello.testo.setTextAndPlaceCursorAtEnd("Due")
        modello.salva()
        modello.fino()
        assertNull(modello.azione.value.avviso)
        assertEquals(listOf("Uno", "Due"), backend.contenuti.tutti.map { it.testo })
    }

    @Test
    fun `F-ACQ-05 cio che si scrive mentre la nota parte non si perde`() {
        entra()
        val modello = nota()
        modello.testo.setTextAndPlaceCursorAtEnd("Prima")
        val lente = CountDownLatch(1)
        backend.modifiche = lente
        modello.salva()
        finche("partita") { backend.inAttesa == 1 }
        modello.testo.setTextAndPlaceCursorAtEnd("Prima e dopo")
        lente.countDown()
        modello.fino()
        assertEquals("Prima e dopo", modello.testo.text.toString())
        assertEquals(0, modello.stato.value.salvate)
        finche("nuova bozza") { "Prima e dopo" in deposito.scritte.values.single() }
        modello.salva()
        modello.fino()
        assertEquals(listOf("Prima", "Prima e dopo"), backend.contenuti.tutti.map { it.testo })
    }

    @Test
    fun `F-ACQ-04 gli appunti si aggiungono alla bozza, e vuoti si dice`() {
        entra()
        val modello = nota()
        modello.incolla("  ")
        assertEquals(R.string.appunti_vuoti, modello.azione.value.avviso)
        modello.incolla("Codice inventato")
        assertNull(modello.azione.value.avviso)
        modello.incolla("Altro")
        assertEquals("Codice inventato\n\nAltro", modello.testo.text.toString())
        modello.salva()
        modello.fino()
        assertEquals(Origine.incolla, backend.contenuti.tutti.single().origine)
        modello.testo.setTextAndPlaceCursorAtEnd("Scritta")
        modello.salva()
        modello.fino()
        assertEquals(Origine.scritta, backend.contenuti.tutti.last().origine)
    }

    @Test
    fun `F-IMP-08 una bozza non si mostra a chi entra dopo`() {
        entra()
        val modello = nota()
        modello.testo.setTextAndPlaceCursorAtEnd("Cosa mia")
        modello.conserva()
        finche("scritta") { deposito.scritte.size == 1 }
        val primo = backend.io
        runBlocking {
            foresta.esci(foresta.turno)
            backend.io = primo.copy(utenteId = BackendFinto.ulid('Z'), membroId = giulia.id)
            foresta.accedi("token-inventato")
            foresta.aggiorna()
        }
        assertEquals("", nota().testo.text.toString())
        runBlocking {
            foresta.esci(foresta.turno)
            backend.io = primo
            foresta.accedi("token-inventato")
            foresta.aggiorna()
        }
        assertEquals("Cosa mia", nota().testo.text.toString())
    }

    @Test
    fun `F-ACQ-05 una persona rimossa intanto non blocca la nota`() {
        entra()
        val modello = nota()
        modello.testo.setTextAndPlaceCursorAtEnd("Per Giulia")
        modello.scegliPersone(setOf(giulia.id))
        runBlocking { foresta.rimuoviMembro(foresta.turno, giulia.id) }
        modello.salva()
        modello.fino()
        assertNull(modello.azione.value.avviso)
        assertTrue(backend.contenuti.tutti.single().personeIds.isEmpty())
    }

    @Test
    fun `F-ACQ-05 le etichette restano nella bozza anche se la sessione finisce, e la nota e una sola`() {
        entra()
        val modello = nota()
        modello.testo.setTextAndPlaceCursorAtEnd("Visita")
        modello.scegliPersone(setOf(giulia.id))
        modello.scegliAree(setOf("area-casa"))
        backend.rispostePerse = Int.MAX_VALUE
        modello.salva()
        modello.fino()
        backend.rispostePerse = 0
        runBlocking { foresta.esci(foresta.turno) }
        gira()
        modello.conserva()
        // Le bozze passano in ordine: quando arriva questa lettura l'altra è scritta.
        val scritta = operazioni.ambito.async { dipendenze.bozze.leggi("nessuna") }
        finche("bozza scritta") { scritta.isCompleted }
        runBlocking {
            foresta.accedi("token-inventato")
            foresta.aggiorna()
        }
        nota().run {
            assertEquals(setOf(giulia.id), stato.value.persone)
            assertEquals(setOf("area-casa"), stato.value.aree)
            salva()
            fino()
        }
        val unica = backend.contenuti.tutti.single()
        assertEquals(setOf(giulia.id) to setOf("area-casa"), unica.personeIds to unica.areeIds)
    }

    private val orologio = object : Clock() {
        var adesso: Instant = Instant.now()
        override fun instant() = adesso
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?) = this
    }

    @Test
    fun `F-ACQ-05 se non e partito nulla non c'e niente da controllare, nemmeno domani`() {
        entra()
        val modello = nota()
        modello.testo.setTextAndPlaceCursorAtEnd("Visita")
        backend.spegni()
        runBlocking { foresta.aggiorna() } // Consuma la connessione rimasta aperta: da qui nessuna richiesta parte.
        repeat(2) {
            modello.salva()
            modello.fino()
            assertEquals(R.string.errore_rete, modello.azione.value.avviso)
            orologio.adesso += Duration.ofHours(25)
        }
    }

    @Test
    fun `F-ACQ-05 dopo un giorno di incertezza si avvisa prima di inviare di nuovo`() {
        entra()
        val prima = nota()
        prima.testo.setTextAndPlaceCursorAtEnd("Visita")
        backend.rispostePerse = Int.MAX_VALUE
        prima.salva()
        prima.fino()
        assertEquals(R.string.errore_esito_incerto, prima.azione.value.avviso)
        backend.rispostePerse = 0
        orologio.adesso += Duration.ofHours(25)
        backend.dimenticaChiavi()
        val dopo = nota()
        val partite = note().size
        dopo.salva()
        assertEquals(R.string.nota_forse_arrivata, dopo.azione.value.avviso)
        assertFalse(dopo.azione.value.inCorso)
        assertEquals(partite, note().size)
        dopo.salva()
        dopo.fino()
        assertEquals(1, dopo.stato.value.salvate)
        assertEquals(2, backend.contenuti.tutti.size)
    }

    private fun correggi(id: String) =
        CorreggiModello(foresta, operazioni, dipendenze.bozze, id).also { m -> finche("letto") { m.stato.value.modulo != null } }

    @Test
    fun `F-CAT-05 su un conflitto resta cio che si e scritto e si aggiorna il resto`() {
        entra()
        val id = backend.contenuti.aggiungi("Bolletta").id
        val modello = correggi(id)
        modello.titolo.setTextAndPlaceCursorAtEnd("Bolletta della luce")
        backend.contenuti.cambiaAltrove(id) { copy(riassunto = "Scritto da Sara", areeIds = setOf("area-casa")) }
        modello.salva()
        modello.fino()
        assertEquals(R.string.errore_versione, modello.azione.value.avviso)
        assertEquals("Bolletta della luce", modello.titolo.text.toString())
        assertEquals("Scritto da Sara", modello.riassunto.text.toString())
        assertEquals(setOf("area-casa"), modello.stato.value.modulo!!.aree)
        modello.salva()
        modello.fino()
        assertTrue(modello.stato.value.concluso)
        val dopo = backend.contenuti.di(id)
        assertEquals("Bolletta della luce", dopo.titolo)
        assertEquals("Scritto da Sara", dopo.riassunto)
        assertEquals(listOf("titolo"), dopo.campiCorretti)
    }

    @Test
    fun `F-CAT-05 correggere il titolo non conferma il campo in dubbio`() {
        entra()
        val id = backend.contenuti.aggiungi("scan0001", domande = listOf(DomandaFinta("scadenza", "Quando scade?"))).id
        correggi(id).run {
            salva() // Senza cambiare nulla.
            assertTrue(stato.value.concluso)
        }
        assertTrue(backend.richieste.none { it.method == "PATCH" })
        correggi(id).run {
            titolo.setTextAndPlaceCursorAtEnd("Bolletta")
            salva()
            fino()
            assertTrue(stato.value.concluso)
        }
        assertEquals(listOf("titolo"), backend.contenuti.di(id).campiCorretti)
        assertEquals("Quando scade?", backend.contenuti.di(id).domandaVerifica?.domanda)
    }

    @Test
    fun `F-CAT-03 confermare un valore com'e, anche vuoto, chiude la domanda`() {
        entra()
        val id = backend.contenuti.aggiungi(
            "Fattura",
            domande = listOf(DomandaFinta("scadenza", "Quando scade?"), DomandaFinta("importoCentesimi", "84 euro?")),
        ) { copy(datiEstratti = datiEstratti.copy(importoCentesimi = 8_400, valuta = "EUR")) }.id
        correggi(id).run {
            cambia { deciso(CampoInDubbio.SCADENZA, CampoInDubbio.SCADENZA) }
            conserva()
            finche("conservata") { deposito.scritte.size == 1 }
        }
        correggi(id).run {
            salva()
            fino()
            assertTrue(stato.value.concluso)
        }
        assertEquals(listOf("scadenza"), backend.contenuti.di(id).campiCorretti)
        assertEquals("84 euro?", backend.contenuti.di(id).domandaVerifica?.domanda)
        correggi(id).run {
            cambia { copy(confermato = valore(CampoInDubbio.IMPORTO)) }
            salva()
            fino()
        }
        assertEquals(StatoContenuto.pronto, backend.contenuti.di(id).stato)
        assertEquals(8_400L, backend.contenuti.di(id).datiEstratti.importoCentesimi)
    }

    private fun dubbioSulImporto(id: String, centesimi: Long) =
        backend.contenuti.cambiaAltrove(id, listOf(DomandaFinta("importoCentesimi", "84 o 48 euro?"))) {
            copy(stato = StatoContenuto.da_verificare, datiEstratti = datiEstratti.copy(importoCentesimi = centesimi, valuta = "EUR"))
        }

    @Test
    fun `F-CAT-05 una domanda arrivata dopo l'apertura resta aperta`() {
        entra()
        val id = backend.contenuti.aggiungi("scan0001", stato = StatoContenuto.in_elaborazione).id
        val modello = correggi(id)
        modello.titolo.setTextAndPlaceCursorAtEnd("Bolletta")
        dubbioSulImporto(id, 4_800)
        modello.salva()
        modello.fino()
        assertEquals("84 o 48 euro?", modello.stato.value.base?.domandaVerifica?.domanda)
        assertEquals("48,00", modello.importo.text.toString())
        modello.salva()
        modello.fino()
        assertEquals(listOf("titolo"), backend.contenuti.di(id).campiCorretti)
        assertEquals(StatoContenuto.da_verificare, backend.contenuti.di(id).stato)
    }

    @Test
    fun `F-CAT-05 chi aveva gia scritto il valore in dubbio lo ha deciso`() {
        entra()
        val id = backend.contenuti.aggiungi("scan0001", stato = StatoContenuto.in_elaborazione).id
        val modello = correggi(id)
        modello.importo.setTextAndPlaceCursorAtEnd("48")
        dubbioSulImporto(id, 4_800)
        repeat(2) {
            modello.salva()
            modello.fino()
        }
        assertEquals(listOf("importoCentesimi"), backend.contenuti.di(id).campiCorretti)
        assertEquals(StatoContenuto.pronto, backend.contenuti.di(id).stato)
    }

    @Test
    fun `F-CAT-03 una conferma non vale per il valore arrivato dopo`() {
        entra()
        val id = backend.contenuti.aggiungi("scan0001").id
        dubbioSulImporto(id, 8_400)
        val modello = correggi(id)
        modello.cambia { deciso(CampoInDubbio.IMPORTO, CampoInDubbio.IMPORTO) }
        dubbioSulImporto(id, 4_800)
        repeat(2) {
            modello.salva()
            modello.fino()
        }
        assertTrue(backend.contenuti.di(id).campiCorretti.isEmpty())
    }

    @Test
    fun `F-CAT-05 la correzione in corso si ritrova se Android chiude l'app, non se si torna indietro`() {
        entra()
        val id = backend.contenuti.aggiungi("Nota lunga", Categoria.nota).id
        val negozio = ViewModelStore()
        val modello = correggi(id)
        negozio.put("correggi", modello)
        modello.testo.setTextAndPlaceCursorAtEnd("Nota lunga, corretta")
        modello.cambia { copy(scadenza = LocalDate.of(2027, 1, 15)) }
        modello.conserva()
        finche("conservata") { deposito.scritte.size == 1 }
        val ripreso = correggi(id)
        assertEquals("Nota lunga, corretta", ripreso.testo.text.toString())
        assertEquals(LocalDate.of(2027, 1, 15), ripreso.stato.value.modulo!!.scadenza)
        // Rimesso com'era: la bozza di prima non deve tornare.
        ripreso.testo.setTextAndPlaceCursorAtEnd("Nota lunga")
        ripreso.cambia { copy(scadenza = null) }
        ripreso.conserva()
        finche("tolta") { deposito.scritte.isEmpty() }
        modello.conserva()
        finche("conservata di nuovo") { deposito.scritte.size == 1 }
        negozio.clear()
        finche("dimenticata") { deposito.scritte.isEmpty() }
        assertEquals("Nota lunga", correggi(id).testo.text.toString())
    }

    @Test
    fun `F-CAT-05 un campo svuotato si azzera e quelli sbagliati si dicono`() {
        entra()
        val id = backend.contenuti.aggiungi("Bolletta") {
            copy(datiEstratti = datiEstratti.copy(fornitore = "Energia", importoCentesimi = 8_430, valuta = "EUR"))
        }.id
        val modello = correggi(id)
        assertEquals("84,30", modello.importo.text.toString())
        modello.importo.setTextAndPlaceCursorAtEnd("tanto")
        modello.titolo.setTextAndPlaceCursorAtEnd(" ")
        modello.salva()
        assertEquals(R.string.errore_importo, modello.stato.value.errori.importo)
        assertEquals(R.string.errore_titolo_vuoto, modello.stato.value.errori.titolo)
        modello.importo.setTextAndPlaceCursorAtEnd("")
        modello.fornitore.setTextAndPlaceCursorAtEnd("")
        modello.titolo.setTextAndPlaceCursorAtEnd("Bolletta")
        modello.salva()
        modello.fino()
        assertNull(backend.contenuti.di(id).datiEstratti.importoCentesimi)
        assertNull(backend.contenuti.di(id).datiEstratti.fornitore)
        assertEquals(setOf("importoCentesimi", "fornitore"), backend.contenuti.di(id).campiCorretti.toSet())
    }

    private fun dettaglio(id: String) = DettaglioModello(foresta, operazioni, dipendenze.file, id).also { m ->
        m.visibile(true)
        finche("letto") { m.stato.value.contenuto != null || m.stato.value.errore != null }
    }

    @Test
    fun `F-ELI-02 dopo un'eliminazione si puo annullare, tranne per un invio in corso`() {
        entra()
        val id = backend.contenuti.aggiungi("Volantino").id
        val invio = backend.contenuti.aggiungi("In arrivo", stato = StatoContenuto.in_caricamento).id
        dettaglio(id).run {
            elimina()
            fino()
            assertTrue(stato.value.concluso)
        }
        assertEquals(id, operazioni.eliminato.value?.id)
        CestinoModello(foresta, operazioni).run {
            ripristina(id)
            fino()
        }
        assertNull(operazioni.eliminato.value)
        assertNull(backend.contenuti.di(id).eliminatoIl)
        dettaglio(invio).run {
            elimina()
            fino()
        }
        assertNull(operazioni.eliminato.value)
        assertEquals(listOf("Volantino"), backend.contenuti.tutti.map { it.titolo })
    }

    @Test
    fun `F-ELI-01 chi entra a meta di un'eliminazione non se la vede proporre`() {
        entra()
        val id = backend.contenuti.aggiungi("Volantino").id
        val modello = dettaglio(id)
        val lente = CountDownLatch(1)
        backend.modifiche = lente
        modello.elimina()
        finche("partita") { backend.inAttesa == 1 }
        runBlocking {
            foresta.esci(foresta.turno)
            foresta.accedi("token-inventato")
        }
        lente.countDown()
        modello.fino()
        assertNull(operazioni.eliminato.value)
        assertFalse(modello.stato.value.concluso)
    }

    @Test
    fun `F-SEZ-04 il file si copia per un'altra app e sparisce con la sessione`() {
        entra()
        val id = backend.contenuti.aggiungi("Bolletta") { copy(file = FileContenuto("../bolletta.pdf", "application/pdf", 12, 1, null, false, true)) }.id
        val modello = dettaglio(id)
        modello.prepara(Uso.APRI)
        modello.fino()
        if (CartelleCondivise.funzionano) {
            assertNull(modello.azione.value.avviso)
            val pronto = modello.stato.value.pronto!!
            assertEquals("application/pdf", pronto.mime)
            assertEquals("content", pronto.indirizzo.scheme)
            assertFalse(pronto.indirizzo.toString().contains("firma"))
        }
        val cartella = File(contesto.cacheDir, "aperti")
        val copia = cartella.fileDentro().single()
        assertEquals("_bolletta.pdf", copia.name)
        assertEquals("contenuto inventato", copia.readText())
        modello.passato(false)
        assertEquals(R.string.nessuna_app, modello.azione.value.avviso)
        assertNull(modello.stato.value.pronto)
        runBlocking { foresta.esci(foresta.turno) }
        finche("cartella svuotata") { !cartella.exists() }
    }

    /** Esce Ema ed entra Sara. */
    private fun passaAB() {
        runBlocking { foresta.esci(foresta.turno) }
        gira()
        backend.io = backend.io.copy(utenteId = BackendFinto.ulid('W'), email = "sara@example.com")
        runBlocking { foresta.accedi("token-inventato") }
        gira()
        backend.richieste.clear()
    }

    @Test
    fun `F-ACQ-05 la nota ferma sulla bozza non parte per chi e entrato dopo`() {
        entra()
        val modello = NotaModello(foresta, operazioni, dipendenze.bozze)
        finche("bozza letta") { modello.stato.value.pronta }
        modello.testo.setTextAndPlaceCursorAtEnd("Segreto di Ema")
        val lente = CountDownLatch(1)
        deposito.lente = lente
        modello.salva()
        finche("scrittura iniziata") { deposito.iniziate.get() == 1 }
        passaAB()
        lente.countDown()
        modello.fino()
        finche("bozza riscritta") { deposito.iniziate.get() == 2 && deposito.scritte.isNotEmpty() }
        assertEquals(emptyList<Any>(), note())
        assertEquals(setOf("nota-${BackendFinto.ulid('U')}-${BackendFinto.ulid('F')}"), deposito.scritte.keys)
        assertTrue(deposito.scritte.values.single().contains("Segreto di Ema"))
        assertTrue(operazioni.avvisi.value.isEmpty())
    }

    @Test
    fun `F-SEZ-04 il file di chi e uscito non resta sul telefono`() {
        entra()
        val id = backend.contenuti.aggiungi("Bolletta") { copy(file = FileContenuto("bolletta.pdf", "application/pdf", 12, 1, null, false, true)) }.id
        val lente = CountDownLatch(1)
        backend.archivio = lente
        val lavoro = operazioni.ambito.async {
            runCatching { dipendenze.file.copia(foresta, foresta.turno, id, backend.contenuti.di(id).documento!!) }.exceptionOrNull()
        }
        finche("file chiesto") { backend.fileChiesti == 1 }
        passaAB()
        lente.countDown()
        finche("copia finita") { lavoro.isCompleted }
        assertTrue(runBlocking { lavoro.await() } is ErroreForesta.SessioneFinita)
        assertTrue(File(contesto.cacheDir, "aperti").fileDentro().isEmpty())
    }

    @Test
    fun `F-SEZ-04 un file che non arriva intero non resta a meta`() {
        entra()
        val id = backend.contenuti.aggiungi("Bolletta").id
        backend.file = { MockResponse.Builder().body("contenuto inventato").onResponseBody(SocketEffect.CloseSocket()).build() }
        val modello = dettaglio(id)
        modello.prepara(Uso.CONDIVIDI)
        modello.fino()
        assertEquals(R.string.errore_rete, modello.azione.value.avviso)
        assertNull(modello.stato.value.pronto)
        assertTrue(File(contesto.cacheDir, "aperti").fileDentro().isEmpty())
    }

    @Test
    fun `F-SEZ-04 se il telefono non riesce a scrivere non si da la colpa alla rete`() {
        entra()
        val id = backend.contenuti.aggiungi("Bolletta").id
        val modello = dettaglio(id)
        File(contesto.cacheDir, "aperti").run {
            deleteRecursively()
            writeText("al posto della cartella")
        }
        modello.prepara(Uso.APRI)
        modello.fino()
        assertEquals(R.string.errore_copia, modello.azione.value.avviso)
    }

    @Test
    fun `F-SEZ-04 all'avvio con la sessione aperta i file di prima spariscono`() {
        val vecchio = File(contesto.cacheDir, "aperti/vecchio.pdf").apply { parentFile!!.mkdirs() }.apply { writeText("inventato") }
        entra()
        finche("svuotata") { !vecchio.exists() }
    }

    @Test
    fun `F-ELI-02 eliminare cio che e gia cancellato per sempre non e un errore`() {
        entra()
        val id = backend.contenuti.aggiungi("Volantino").id
        val modello = dettaglio(id)
        backend.contenuti.elimina(id)
        backend.contenuti.svuota()
        modello.elimina()
        modello.fino()
        assertNull(modello.azione.value.avviso)
        assertTrue(modello.stato.value.concluso)
    }

    @Test
    fun `F-SEZ-04 un contenuto cancellato per sempre non c'e piu`() {
        entra()
        val modello = dettaglio(BackendFinto.ulid('X'))
        assertTrue(modello.stato.value.sparito)
    }

    @Test
    fun `F-CAT-03 una risposta chiude la domanda, e se e tardi si dice`() {
        entra()
        val domanda = DomandaFinta("personeIds", "Per chi è?", OpzioneFinta("Giulia", listOf(giulia.id)))
        val voce = backend.contenuti.aggiungi("Circolare", domande = listOf(domanda)).sintesi()
        val incerti = elenco(FiltroContenuti(stati = listOf(StatoContenuto.da_verificare)))
        val modello = VerificaModello(foresta, operazioni)
        modello.rispondi(voce, "0")
        modello.fino()
        assertEquals("Circolare", modello.risposto.value?.titolo)
        finche("tolta") { incerti.titoli!!.isEmpty() }
        modello.rispondi(voce, "0")
        modello.fino()
        assertEquals(R.string.errore_versione, modello.azione.value.avviso)
        assertNull(modello.risposto.value)
    }

    @Test
    fun `gli importi si leggono come si scrivono`() {
        mapOf("84,30" to 8_430L, "84.30" to 8_430L, "84,3" to 8_430L, "1.234,50 €" to 123_450L, "1.234" to 123_400L, "84" to 8_400L, "0" to 0L)
            .forEach { (testo, centesimi) -> assertEquals(testo, centesimi, centesimiDa(testo)) }
        listOf("", "-5", "84,300", "1.23.4", "ottanta", "9999999999999").forEach { assertNull(it, centesimiDa(it)) }
        assertEquals("1.234,05\u00A0€", importo(123_405, "EUR"))
        assertEquals("84 euro e 30", importoLetto(8_430, null))
    }

    @Test
    fun `F-SEZ-03 la ricerca rispetta i limiti del server`() {
        assertNull(filtroRicerca(" a ", FiltriRicerca()))
        assertEquals("ab", filtroRicerca(" ab ", FiltriRicerca())?.testo)
        assertEquals(10, filtroRicerca((1..12).joinToString(" ") { "parola$it" }, FiltriRicerca())!!.testo!!.split(' ').size)
        assertEquals(200, filtroRicerca("x".repeat(300), FiltriRicerca())!!.testo!!.length)
        val note = filtroRicerca("", FiltriRicerca(tipo = TipoDocumento.nota))!!
        assertEquals(Categoria.nota to null, note.categoria to note.tipoDocumento)
        assertNull(filtroRicerca("casa", FiltriRicerca(dal = LocalDate.of(2026, 2, 1), al = LocalDate.of(2026, 1, 1))))
    }

    @Test
    fun `F-SEZ-04 il nome di un file non esce dalla cartella`() {
        assertEquals("_etc_passwd", nomeSicuro("../etc/passwd").trimStart('.'))
        assertEquals("documento", nomeSicuro(" .. "))
        assertEquals("a_b.pdf", nomeSicuro("a\u202Eb.pdf"))
        // Il file system conta i byte: 255 al massimo.
        listOf("x", "字", "🌲").forEach { c ->
            val nome = nomeSicuro(c.repeat(300) + ".pdf")
            assertTrue(nome, nome.encodeToByteArray().size in 190..200 && nome.endsWith(".pdf"))
            assertEquals(nome, nome.encodeToByteArray().decodeToString())
        }
    }
}
