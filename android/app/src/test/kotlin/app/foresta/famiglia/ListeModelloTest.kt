package app.foresta.famiglia

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.work.ListenableWorker.Result
import androidx.work.testing.TestListenableWorkerBuilder
import app.foresta.contratto.models.Autore
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.ModificaVoce
import app.foresta.contratto.models.ModificheVoci
import app.foresta.contratto.models.NuovoEvento
import app.foresta.dati.ArchivioListe
import app.foresta.dati.Domanda
import app.foresta.dati.FormatoJson
import app.foresta.famiglia.BackendFinto.Companion.membro
import app.foresta.famiglia.ListeFinte.Companion.FARMACIA
import app.foresta.famiglia.ListeFinte.Companion.SPESA
import app.foresta.famiglia.caricamento.FabbricaLavori
import app.foresta.famiglia.chat.EsitoVoce
import app.foresta.famiglia.liste.Dettate
import app.foresta.famiglia.liste.LavoroListe
import app.foresta.famiglia.liste.ListeModello
import app.foresta.famiglia.liste.coseDette
import app.foresta.famiglia.nucleo.InSospeso
import app.foresta.famiglia.nucleo.inSospeso
import java.io.File
import java.nio.file.Files
import java.time.Duration
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class ListeModelloTest {
    @get:Rule
    val banco = Banco()
    private val sara = membro('S', "Sara", Colore.sole)
    private val lei = Autore(sara.id, "Sara")
    private val backend get() = banco.backend
    private lateinit var modello: ListeModello
    private val stato get() = modello.stato.value
    private var chiuse = 0
    private val viste get() = stato.aperta?.voci.orEmpty().map { if (it.spuntata) "[${it.testo}]" else it.testo }

    @Before
    fun entra() {
        banco.entra(sara)
        modello = nuovo()
    }

    @After
    fun chiudi() = modello.viewModelScope.cancel()

    private fun nuovo(iniziale: String? = null, salvato: SavedStateHandle = SavedStateHandle()) =
        ListeModello(banco.foresta, banco.operazioni, salvato, iniziale)

    /** Come un tocco su una scheda della chat, o sulla barra. */
    private fun daScheda(id: String?, salvato: SavedStateHandle = SavedStateHandle()) {
        modello.davanti(false)
        modello.viewModelScope.cancel()
        modello = nuovo(id, salvato)
        modello.davanti(true)
    }
    private fun nonCePiu() = banco.finche("non c'è più") { stato.run { cercata && !inCorso && errore == null } }
    private fun apri() {
        modello.davanti(true)
        banco.finche("prima lettura") { stato.aperta != null }
    }
    private fun passa(millis: Long) = shadowOf(RuntimeEnvironment.getApplication().mainLooper).idleFor(Duration.ofMillis(millis))
    private fun letture() = backend.richieste.count { it.method == "GET" && "/liste" in it.url.encodedPath }
    private fun scrivi(testo: String) {
        modello.testo.setTextAndPlaceCursorAtEnd(testo)
        assertTrue(modello.aggiungi(stato.aperta!!))
    }
    private fun voce(testo: String) = stato.aperta!!.voci.single { it.testo == testo }

    @Test
    fun `F-LIS-04 con la lista aperta si rilegge ogni quattro secondi, in secondo piano mai`() {
        apri()
        backend.liste.aggiungi(SPESA, lei, "Latte")
        val prima = letture()
        passa(3_900)
        assertEquals(prima, letture())
        passa(200)
        banco.finche("la voce di Sara") { viste == listOf("Latte") }
        repeat(3) {
            // Anche "non è cambiata" aggiorna l'ora: solo allora comincia l'attesa.
            val fatte = letture()
            val alle = stato.dati.lettoAlle
            passa(4_000)
            banco.finche("un altro giro") { stato.dati.lettoAlle != alle }
            assertEquals(fatte + 1, letture())
        }
        modello.davanti(false)
        val ferme = letture()
        repeat(5) {
            passa(10_000)
            Thread.sleep(100)
        }
        assertEquals(ferme, letture())
    }

    @Test
    fun `F-LIS-05 lasciando la schermata ciò che aspetta parte subito`() {
        apri()
        backend.offline = true
        scrivi("Latte")
        banco.finche("non riesce") { stato.errore != null }
        backend.offline = false
        modello.davanti(false)
        banco.finche("arrivata") { backend.liste.voci() == listOf("Latte") }
    }

    @Test
    fun `F-LIS-05 senza rete l'attesa cresce, e al ritorno si riallinea`() {
        apri()
        backend.offline = true
        val attese = mutableListOf<Long>()
        passa(4_000)
        banco.finche("errore") { stato.errore != null }
        repeat(4) {
            Thread.sleep(150)
            banco.gira()
            val prima = backend.cadute
            var secondi = 0L
            while (backend.cadute == prima) {
                passa(1_000)
                secondi++
                Thread.sleep(60)
            }
            attese += secondi
        }
        assertTrue("$attese", attese.zipWithNext().all { (a, b) -> b > a || b >= 29 } && attese.last() in 29..33)
        backend.offline = false
        passa(31_000)
        banco.finche("riallineata") { stato.errore == null }
    }

    @Test
    fun `F-LIS-04 F-LIS-05 quando la rete torna la lista aperta si rilegge subito, e una volta sola`() {
        apri()
        banco.rete.value = false
        backend.offline = true
        passa(4_000)
        banco.finche("errore") { stato.errore != null }
        repeat(3) { // L'attesa arriva a mezzo minuto.
            passa(30_000)
            Thread.sleep(150)
            banco.gira()
        }
        backend.liste.aggiungi(SPESA, lei, "Latte")
        backend.offline = false
        val prima = letture()
        var ritorni = 0 // Le richieste arrivano al server più tardi: contarle subito non direbbe nulla.
        modello.viewModelScope.launch { banco.foresta.ritorni.collect { ritorni++ } }
        banco.gira()
        repeat(5) { // Va e viene.
            banco.rete.value = true
            passa(200)
            banco.rete.value = false
            passa(200)
        }
        assertEquals("finché non è stabile", 0, ritorni)
        banco.rete.value = true
        passa(1_000)
        assertEquals(1, ritorni)
        banco.finche("la voce di Sara") { viste == listOf("Latte") && stato.errore == null }
        assertEquals(prima + 1, letture())
    }

    @Test
    fun `F-LIS-03 più voci di seguito partono subito, nell'ordine in cui sono scritte`() {
        apri()
        backend.offline = true
        val cose = List(20) { "Cosa $it" }
        cose.forEach(::scrivi)
        banco.finche("si vedono senza aspettare il server") { viste.size == cose.size }
        assertEquals(cose, viste)
        backend.offline = false
        modello.rileggi()
        assertEquals("", modello.testo.text.toString())
        banco.finche("arrivate") { stato.dati.inAttesa == 0 }
        assertEquals(cose, backend.liste.voci())
        modello.testo.setTextAndPlaceCursorAtEnd("   ")
        assertEquals(false, modello.aggiungi(stato.aperta!!))
    }

    @Test
    fun `F-LIS-07 si manda solo ciò che si è cambiato`() {
        backend.liste.aggiungi(SPESA, lei, "Latte")
        apri()
        val prima = voce("Latte")
        backend.liste.altrove(SPESA, lei, ModificaVoce(prima.id, testo = "Latte intero"))
        modello.correggi(stato.aperta!!, prima, "Latte", " 2 litri ") { chiuse++ }
        banco.finche("arrivata") { backend.liste.voci() == listOf("Latte intero ×2 litri") && stato.dati.inAttesa == 0 }
        val mandata = backend.richieste.last { it.url.encodedPath.endsWith("/modifiche") }.body!!.utf8()
        assertEquals(ModificaVoce(prima.id, quantita = "2 litri"), FormatoJson.decodeFromString(ModificheVoci.serializer(), mandata).modifiche.single())
        assertEquals(listOf("Latte intero ×2 litri"), backend.liste.voci())
        val dopo = backend.richieste.count { it.method == "POST" }
        modello.correggi(stato.aperta!!, prima, "Latte", "") { chiuse++ }
        banco.gira()
        assertEquals("la finestra si chiude", 2, chiuse)
        assertEquals("senza cambiamenti non parte niente", dopo, backend.richieste.count { it.method == "POST" })
    }

    @Test
    fun `F-ELI-01 togli le spuntate si annulla anche dopo aver cambiato schermata`() {
        val (latte, pane) = backend.liste.aggiungi(SPESA, lei, "Latte", "Pane", "Uova")
        backend.liste.altrove(SPESA, lei, ModificaVoce(latte, spuntata = true), ModificaVoce(pane, spuntata = true))
        apri()
        modello.togliSpuntate(stato.aperta!!)
        banco.finche("sparite") { viste == listOf("Uova") }
        banco.finche("tolte") { backend.liste.voci() == listOf("Uova") }
        modello.davanti(false)
        banco.operazioni.eliminato.value!!.annulla!!()
        banco.finche("tornate") { backend.liste.voci() == listOf("Uova", "[Pane]", "[Latte]") }
        assertEquals(listOf("Uova", "[Pane]", "[Latte]"), viste)
    }

    @Test
    fun `una lista nuova si apre, si rinomina, si elimina e si annulla`() {
        apri()
        modello.crea("Ferramenta") { chiuse++ }
        banco.finche("aperta") { stato.aperta?.nome == "Ferramenta" }
        scrivi("Viti")
        val lista = stato.aperta!!
        modello.rinomina(lista, "Fai da te") { chiuse++ }
        banco.finche("rinominata") { backend.liste.tutte.any { it.nome == "Fai da te" } && stato.dati.inAttesa == 0 }
        val eliminata = stato.aperta!!
        modello.eliminaLista(eliminata)
        banco.finche("un'altra") { stato.aperta?.id == SPESA }
        banco.operazioni.eliminato.value!!.annulla!!()
        banco.finche("di nuovo aperta") { stato.aperta?.nome == "Fai da te" && stato.dati.inAttesa == 0 }
        assertEquals(listOf("Viti"), backend.liste.voci(lista.id))
    }

    @Test
    fun `la lista che si guarda eliminata da un altro si dice, e se ne mostra un'altra`() {
        modello = nuovo(iniziale = FARMACIA)
        apri()
        assertEquals("Farmacia", stato.aperta?.nome)
        backend.liste.eliminaAltrove(FARMACIA)
        passa(4_000)
        banco.finche("detto") { stato.dati.scarti.singleOrNull()?.lista == "Farmacia" }
        assertEquals("Spesa", stato.aperta?.nome)
        modello.letto(stato.dati.scarti.single())
        banco.finche("letto") { stato.dati.scarti.isEmpty() }
    }

    @Test
    fun `F-LIS-08 oltre i limiti si dice subito, e ciò che è scritto resta`() {
        backend.liste.aggiungi(SPESA, lei, *Array(300) { "Cosa $it" })
        repeat(28) { backend.liste.creaAltrove("Lista $it") }
        apri()
        modello.testo.setTextAndPlaceCursorAtEnd("Latte")
        assertEquals(false, modello.aggiungi(stato.aperta!!))
        assertEquals("Latte", modello.testo.text.toString())
        banco.gira()
        assertEquals(R.string.lista_piena, stato.avviso)
        modello.crea("Un'altra") { chiuse++ }
        banco.gira()
        assertEquals(R.string.troppe_liste, stato.avviso)
        assertEquals("la finestra resta", 0, chiuse)
        assertEquals(0, stato.dati.inAttesa)
    }

    @Test
    fun `F-LIS-03 ciò che si detta si rivede prima di aggiungerlo`() {
        apri()
        modello.ascolta(stato.aperta!!)
        modello.sentito(EsitoVoce.Sentito("latte, pane e uova"))
        banco.gira()
        assertEquals(Dettate(SPESA, "Spesa", listOf("Latte", "Pane", "Uova")), stato.dettate)
        assertEquals(emptyList<String>(), viste)
        modello.dettate(listOf("Latte intero", "", "Uova"))
        banco.finche("arrivate") { backend.liste.voci() == listOf("Latte intero", "Uova") }
        assertNull(stato.dettate)
        modello.sentito(EsitoVoce.SenzaRete)
        banco.gira()
        assertEquals(R.string.liste_voce_senza_rete, stato.avviso)
    }

    @Test
    fun `le cose dette si separano, i numeri con la virgola no`() {
        assertEquals(listOf("Latte", "Pane", "Uova"), coseDette("latte, pane e uova"))
        assertEquals(listOf("Latte", "Pane", "Uova"), coseDette("Latte, pane, e uova."))
        assertEquals(listOf("Acqua 1,5 litri", "Erba cipollina"), coseDette("acqua 1,5 litri ed erba cipollina"))
        assertEquals(listOf("Pere", "Mele"), coseDette("pere\nmele"))
        assertEquals(emptyList<String>(), coseDette(" , "))
    }

    @Test
    fun `F-LIS-05 il lavoro in background manda ciò che aspetta, e riprova se non riesce`() {
        val lavoro = {
            runBlocking {
                TestListenableWorkerBuilder<LavoroListe>(RuntimeEnvironment.getApplication())
                    .setWorkerFactory(FabbricaLavori { banco.dipendenze }).build().doWork()
            }
        }
        backend.offline = true
        runBlocking { banco.foresta.liste.crea(banco.foresta.turno, "Ferramenta") }
        assertEquals(Result.retry(), lavoro())
        backend.offline = false
        assertEquals(Result.success(), lavoro())
        assertTrue(backend.liste.tutte.any { it.nome == "Ferramenta" })
        runBlocking { banco.foresta.esci(banco.foresta.turno) }
        assertEquals("non c'è più nessuno", Result.success(), lavoro())
    }

    @Test
    fun `F-LIS-05 finché il server chiede di aspettare non è un errore, poi parte da sola`() {
        apri()
        backend.liste.respingi(1, 503, "scritture_in_corso", riprovaDopo = 1)
        scrivi("Latte")
        banco.finche("rimandata") { stato.rimandate }
        assertNull(stato.errore)
        assertEquals(1, stato.dati.inAttesa)
        assertEquals(listOf("Latte"), viste)
        Thread.sleep(1_000)
        passa(4_000)
        banco.finche("arrivata") { !stato.rimandate && backend.liste.voci() == listOf("Latte") }
        assertNull(stato.errore)
    }

    /** La chat propone una scheda per la lista: resta da confermare. @return il suo id. */
    private fun proposta(azione: ChatFinta.() -> AzioneFinta): String = runBlocking {
        val mio = banco.foresta.turno
        val finta = backend.chat.azione()
        backend.chat.risponde = { RispostaFinta(listOf("Ecco."), azioni = listOf(finta)) }
        val chat = banco.foresta.conversazioni
        chat.chiedi(mio, Domanda(chat.crea(mio, "chiave-inventata-${chiuse++}").id, "chiave-inventata-${chiuse++}", "Aggiungi")).collect()
        finta.scheda.id
    }

    @Test
    fun `F-CHA-05 ciò che la chat cambia si vede subito nella lista aperta, e ciò che aspetta resta`() {
        apri()
        val scheda = proposta { modificaLista("Pane", daConfermare = true) }
        backend.liste.respingi(9, 503, "scritture_in_corso", riprovaDopo = 600)
        scrivi("Latte")
        banco.finche("rimandata") { stato.rimandate }
        val chat = banco.foresta.conversazioni
        // Il tempo della schermata è fermo: il giro dei quattro secondi non c'entra.
        runBlocking { chat.conferma(banco.foresta.turno, scheda) }
        banco.finche("confermata") { viste.toSet() == setOf("Pane", "Latte") }
        runBlocking { chat.annulla(banco.foresta.turno, scheda) }
        banco.finche("annullata") { viste == listOf("Latte") }
        runBlocking { chat.conferma(banco.foresta.turno, scheda) }
        banco.finche("ripristinata") { viste.toSet() == setOf("Pane", "Latte") }
        assertEquals("aspetta ancora", 1, stato.dati.inAttesa)
        assertEquals(listOf("Pane"), backend.liste.voci())
    }

    @Test
    fun `F-CHA-05 una lista nata nella chat si vede subito tra le altre, e annullando sparisce`() {
        apri()
        val scheda = proposta { modificaLista("Martello", nuova = "Ferramenta", daConfermare = true) }
        fun nomi() = stato.dati.liste.orEmpty().map { it.nome }
        runBlocking { banco.foresta.conversazioni.conferma(banco.foresta.turno, scheda) }
        banco.finche("nata") { "Ferramenta" in nomi() }
        runBlocking { banco.foresta.conversazioni.annulla(banco.foresta.turno, scheda) }
        banco.finche("tolta") { "Ferramenta" !in nomi() }
    }

    @Test
    fun `F-CHA-05 ciò che la chat fa senza chiedere si vede subito, anche se il collegamento cade`() {
        apri()
        backend.chat.cancello = CountDownLatch(1)
        val risposta = thread { val _ = proposta { modificaLista("Pane") } }
        banco.finche("eseguita") { viste == listOf("Pane") }
        assertTrue("la risposta non è ancora finita", risposta.isAlive)
        backend.chat.cancello.countDown()
        risposta.join()
        backend.chat.cadeDopo = 2 // Cade prima della scheda, che si ritrova nel messaggio finito.
        val _ = proposta { modificaLista("Uova") }
        banco.finche("ritrovata") { viste == listOf("Pane", "Uova") }
    }

    @Test
    fun `F-CHA-05 con le liste chiuse si rileggono lo stesso, e se non riesce lo fa chi le apre`() {
        apri()
        modello.davanti(false)
        val _ = proposta { modificaLista("Pane") }
        banco.finche("riletta in disparte") { viste == listOf("Pane") }
        val scheda = proposta { modificaLista("Uova", daConfermare = true) }
        var provate = false
        backend.primaDiRispondere = {
            if ("/azioni/" in it.url.encodedPath) backend.offline = true
            if (it.url.encodedPath.endsWith("/liste")) provate = true
        }
        runBlocking { banco.foresta.conversazioni.conferma(banco.foresta.turno, scheda) }
        banco.finche("non riesce") { provate }
        backend.offline = false
        // Un'altra lista, letta da poco: senza sapere che è cambiata si rileggerebbe solo quella.
        modello.apri(FARMACIA)
        modello.davanti(true)
        banco.finche("riletta aprendo") { stato.dati.liste!!.single { it.id == SPESA }.voci.map { it.testo } == listOf("Pane", "Uova") }
    }

    @Test
    fun `F-CHA-05 una lista già vista e poi sparita non ne apre un'altra, nemmeno al secondo tocco`() {
        apri()
        modello.davanti(false)
        backend.liste.eliminaAltrove(FARMACIA)
        repeat(2) {
            daScheda(FARMACIA)
            nonCePiu()
            assertNull(stato.aperta)
            assertEquals("una volta sola, nella pagina", 0, stato.dati.scarti.size)
        }
        modello.vediLeAltre()
        banco.finche("le altre") { stato.aperta?.id == SPESA && !stato.cercata }
    }

    @Test
    fun `F-CHA-05 una lista mai vista e già sparita non ne apre un'altra`() {
        apri()
        val id = backend.liste.creaAltrove("Ferramenta")
        backend.liste.eliminaAltrove(id)
        backend.letture = CountDownLatch(1)
        daScheda(id)
        banco.gira()
        assertTrue("la cerca", stato.cercata && stato.inCorso && stato.aperta == null)
        backend.letture.countDown()
        nonCePiu()
        repeat(2) {
            val alle = stato.dati.lettoAlle
            passa(4_000)
            banco.finche("un altro giro") { stato.dati.lettoAlle != alle }
            assertNull(stato.aperta)
        }
    }

    @Test
    fun `F-CHA-05 una lista nuova si trova appena torna la rete, e ciò che si scrive va lì`() {
        apri()
        val id = backend.liste.creaAltrove("Ferramenta")
        backend.offline = true
        daScheda(id)
        banco.finche("senza rete") { stato.errore != null }
        assertTrue(stato.cercata && stato.aperta == null)
        backend.offline = false
        modello.rileggi()
        banco.finche("trovata") { stato.aperta?.nome == "Ferramenta" }
        scrivi("Viti")
        banco.finche("arrivata") { backend.liste.voci(id) == listOf("Viti") }
        assertEquals(emptyList<String>(), backend.liste.voci())
    }

    @Test
    fun `F-CHA-05 la lista cercata resta quella anche se l'app viene ricreata`() {
        apri()
        val id = backend.liste.creaAltrove("Ferramenta")
        backend.offline = true
        val salvato = SavedStateHandle()
        daScheda(id, salvato)
        banco.finche("senza rete") { stato.errore != null }
        // Ruotando il modello resta; se il processo è ricreato resta solo ciò che è salvato.
        modello.davanti(false)
        modello.davanti(true)
        assertTrue(stato.cercata)
        daScheda(id, SavedStateHandle.createHandle(salvato.savedStateProvider().saveState(), null))
        banco.finche("ancora senza rete") { stato.errore != null }
        assertTrue(stato.cercata && stato.aperta == null)
        backend.liste.eliminaAltrove(id)
        backend.offline = false
        modello.rileggi()
        nonCePiu()
        // Chi ha scelto le altre le ritrova, anche ricreando.
        modello.vediLeAltre()
        banco.finche("le altre") { stato.aperta?.id == SPESA }
    }

    @Test
    fun `F-CHA-05 F-LIS-05 anche se le modifiche rimaste non si aprono la lista chiesta non si scambia`() {
        val cifra = CifraFinta()
        val cartella = Files.createTempDirectory("liste").toFile()
        File(cartella, "code").writeBytes(cifra.cifra("""{"code":[]}"""))
        cifra.guasta = true
        banco.entra(sara, modificheListe = ArchivioListe(cartella, cifra))
        val sparita = backend.liste.creaAltrove("Giochi")
        backend.liste.eliminaAltrove(sparita)
        daScheda(sparita)
        nonCePiu()
        assertTrue("la nota resta", stato.dati.bloccate && stato.aperta == null)
        val id = backend.liste.creaAltrove("Ferramenta")
        backend.offline = true
        daScheda(id)
        banco.finche("senza rete") { stato.errore != null }
        assertTrue(stato.dati.bloccate && stato.cercata && stato.aperta == null)
        backend.offline = false
        modello.rileggi()
        banco.finche("si guarda") { stato.aperta?.id == id }
        assertTrue(stato.dati.bloccate)
    }

    @Test
    fun `F-CHA-05 se il server non riesce a rispondere la lista chiesta si continua a cercare`() {
        apri()
        val id = backend.liste.creaAltrove("Ferramenta")
        backend.liste.respingi(1, 503, "servizio_non_disponibile", letture = true)
        daScheda(id)
        banco.finche("non riesce") { stato.errore != null && !stato.inCorso }
        assertTrue("non si dice che non c'è più, e non se ne apre un'altra", stato.cercata && stato.aperta == null)
        passa(8_000)
        banco.finche("trovata da sola") { stato.aperta?.id == id && !stato.cercata }
    }

    @Test
    fun `F-LIS-05 la lista che ho eliminato senza rete non si cerca tornando`() = eliminaSenzaRete(giaTornato = false)

    @Test
    fun `F-LIS-05 nemmeno se l'ho eliminata dopo essere tornato`() = eliminaSenzaRete(giaTornato = true)

    private fun eliminaSenzaRete(giaTornato: Boolean) {
        fun torna() {
            modello.davanti(false)
            modello.davanti(true)
            banco.gira()
        }
        fun laPrima() {
            banco.gira()
            assertEquals(SPESA to false, stato.run { aperta?.id to cercata })
        }
        apri()
        modello.apri(FARMACIA)
        banco.finche("aperta") { stato.aperta?.id == FARMACIA }
        backend.offline = true
        if (giaTornato) torna()
        modello.eliminaLista(stato.aperta!!)
        banco.finche("un'altra") { banco.operazioni.eliminato.value != null && stato.dati.liste!!.none { it.id == FARMACIA } }
        laPrima()
        torna()
        banco.finche("senza rete") { stato.errore != null }
        laPrima()
        backend.offline = false
        modello.rileggi()
        banco.finche("eliminata") { backend.liste.tutte.none { it.id == FARMACIA } && stato.dati.inAttesa == 0 && !stato.inCorso }
        laPrima()
        torna()
        laPrima()
        banco.operazioni.eliminato.value!!.annulla!!()
        banco.finche("riaperta") { stato.aperta?.id == FARMACIA && stato.dati.inAttesa == 0 }
    }

    @Test
    fun `F-LIS-01 ciò che è scritto a metà non passa a un'altra lista se l'app viene ricreata`() = scrittoAMeta(offline = false)

    @Test
    fun `F-LIS-01 nemmeno se dalla barra la si era aperta senza rete`() = scrittoAMeta(offline = true)

    private fun scrittoAMeta(offline: Boolean) {
        apri() // Da qui le liste sono anche sul telefono.
        backend.offline = offline
        val salvato = SavedStateHandle()
        daScheda(null, salvato)
        banco.finche("aperta") { stato.aperta?.id == SPESA && !stato.inCorso }
        modello.testo.setTextAndPlaceCursorAtEnd("Regalo per")
        modello.davanti(false)
        val resta = salvato.savedStateProvider().saveState()
        backend.liste.eliminaAltrove(SPESA)
        backend.offline = false
        daScheda(null, SavedStateHandle.createHandle(resta, null))
        nonCePiu()
        assertNull(stato.aperta)
        assertEquals("Regalo per", modello.testo.text.toString())
        modello.vediLeAltre()
        banco.finche("le altre") { stato.aperta?.id == FARMACIA }
    }

    @Test
    fun `una lista sparita mentre si era altrove non lascia il posto a un'altra`() {
        apri()
        modello.apri(FARMACIA)
        banco.finche("aperta") { stato.aperta?.id == FARMACIA }
        modello.testo.setTextAndPlaceCursorAtEnd("Garze")
        modello.davanti(false)
        backend.liste.eliminaAltrove(FARMACIA)
        val _ = proposta { modificaLista("Pane") } // Rilegge in disparte.
        banco.finche("riletta") { stato.dati.liste!!.none { it.id == FARMACIA } }
        modello.davanti(true)
        nonCePiu()
        assertEquals("Garze", modello.testo.text.toString())
    }

    @Test
    fun `F-CHA-05 un'azione che non riguarda le liste non le rilegge`() {
        apri()
        val scheda = proposta { creaEvento(NuovoEvento("Cena inventata", LocalDate.of(2027, 1, 9)), daConfermare = true) }
        val prima = letture()
        runBlocking { banco.foresta.conversazioni.conferma(banco.foresta.turno, scheda) }
        repeat(30) {
            banco.gira()
            Thread.sleep(10)
        }
        assertEquals(prima, letture())
    }

    @Test
    fun `F-LIS-05 anche il lavoro in background riprova se il server chiede di aspettare`() {
        backend.liste.respingi(1, 503, "scritture_in_corso", riprovaDopo = 1)
        runBlocking { banco.foresta.liste.crea(banco.foresta.turno, "Ferramenta") }
        val lavoro = TestListenableWorkerBuilder<LavoroListe>(RuntimeEnvironment.getApplication()).setWorkerFactory(FabbricaLavori { banco.dipendenze })
        assertEquals(Result.retry(), runBlocking { lavoro.build().doWork() })
        Thread.sleep(1_000)
        assertEquals(Result.success(), runBlocking { lavoro.build().doWork() })
        assertTrue(backend.liste.tutte.any { it.nome == "Ferramenta" })
    }

    @Test
    fun `F-LIS-05 scaduta la sessione, al rientro le modifiche si ritrovano senza aprire le liste`() {
        val foresta = banco.foresta
        backend.offline = true
        runBlocking { foresta.liste.crea(foresta.turno, "Ferramenta") }
        backend.offline = false
        backend.revocaSessione()
        runBlocking { foresta.aggiorna() }
        assertEquals(0, foresta.liste.stato.value.inAttesa)
        banco.gira()
        runBlocking { foresta.accedi("token-inventato"); foresta.aggiorna() }
        banco.finche("ritrovata") { foresta.liste.stato.value.inAttesa == 1 }
    }

    /** Sara elimina la lista che si sta guardando, e un'altra ne prende il posto. */
    private fun sparisce(id: String) {
        backend.liste.eliminaAltrove(id)
        passa(4_000)
        banco.finche("sparita") { stato.aperta?.id != id }
    }

    @Test
    fun `nessun comando passa alla lista che prende il posto di quella eliminata`() {
        val (cerotti) = backend.liste.aggiungi(FARMACIA, lei, "Cerotti", "Garze")
        backend.liste.altrove(FARMACIA, lei, ModificaVoce(cerotti, spuntata = true))
        backend.liste.aggiungi(SPESA, lei, "Latte")
        modello = nuovo(iniziale = FARMACIA)
        apri()
        val farmacia = stato.aperta!!
        val garze = voce("Garze")
        sparisce(FARMACIA)
        assertEquals("Spesa", stato.aperta?.nome)
        val prima = backend.liste.lista()
        modello.testo.setTextAndPlaceCursorAtEnd("Aspirina")
        assertEquals(false, modello.aggiungi(farmacia))
        assertEquals("Aspirina", modello.testo.text.toString())
        modello.eliminaLista(farmacia)
        modello.rinomina(farmacia, "Medicine") { chiuse++ }
        modello.correggi(farmacia, garze, "Garze sterili", "2") { chiuse++ }
        modello.aggiungiComeNuova(farmacia, "Garze sterili", "2") { chiuse++ }
        modello.spunta(farmacia, garze, true)
        modello.elimina(farmacia, garze)
        modello.togliSpuntate(farmacia)
        banco.finche("tutto mandato") { stato.dati.inAttesa == 0 }
        passa(4_000)
        banco.finche("letto") { stato.dati.inAttesa == 0 }
        assertEquals(prima.etag to prima.voci, backend.liste.lista().let { it.etag to it.voci })
        assertEquals(listOf("Spesa"), backend.liste.tutte.map { it.nome })
        assertEquals(0, chiuse)
    }

    @Test
    fun `F-LIS-03 ciò che si è dettato resta per la sua lista, e se sparisce si chiede dove`() {
        modello = nuovo(iniziale = FARMACIA)
        apri()
        modello.ascolta(stato.aperta!!)
        sparisce(FARMACIA)
        modello.sentito(EsitoVoce.Sentito("cerotti e garze"))
        banco.gira()
        assertEquals("Farmacia", stato.dettate?.nome)
        modello.dettate(listOf("Cerotti", "Garze")) { chiuse++ }
        banco.gira()
        assertEquals(Dettate(SPESA, "Spesa", listOf("Cerotti", "Garze")), stato.dettate)
        assertEquals(R.string.dettate_altra_lista, stato.avviso)
        assertEquals(emptyList<String>(), backend.liste.voci())
        modello.dettate(listOf("Cerotti", "Garze")) { chiuse++ }
        banco.finche("aggiunte") { backend.liste.voci() == listOf("Cerotti", "Garze") }
        assertEquals(1, chiuse)
        assertNull(stato.dettate)
    }

    @Test
    fun `F-LIS-08 con la lista piena le voci dettate restano`() {
        val cose = backend.liste.aggiungi(SPESA, lei, *Array(299) { "Cosa $it" })
        apri()
        modello.ascolta(stato.aperta!!)
        modello.sentito(EsitoVoce.Sentito("latte e pane"))
        modello.dettate(listOf("Latte", "Pane")) { chiuse++ }
        banco.gira()
        assertEquals(listOf("Latte", "Pane"), stato.dettate?.voci)
        assertEquals(R.string.lista_piena, stato.avviso)
        assertEquals(0, chiuse)
        backend.liste.altrove(SPESA, lei, ModificaVoce(cose.first(), eliminata = true))
        passa(4_000)
        banco.finche("c'è posto") { stato.aperta!!.voci.size == 298 }
        modello.dettate(listOf("Latte", "Pane")) { chiuse++ }
        banco.finche("aggiunte") { stato.dettate == null }
        assertEquals(1, chiuse)
    }

    @Test
    fun `F-LIS-07 una voce eliminata mentre la si corregge può diventare una voce nuova`() {
        val (latte) = backend.liste.aggiungi(SPESA, lei, "Latte")
        apri()
        val prima = voce("Latte")
        backend.liste.altrove(SPESA, lei, ModificaVoce(latte, eliminata = true))
        passa(4_000)
        banco.finche("eliminata") { viste.isEmpty() }
        modello.correggi(stato.aperta!!, prima, "Latte intero", "2 litri") { chiuse++ }
        banco.gira()
        assertEquals("la finestra resta", 0, chiuse)
        modello.aggiungiComeNuova(stato.aperta!!, "Latte intero", "2 litri") { chiuse++ }
        modello.aggiungiComeNuova(stato.aperta!!, "Latte intero", "2 litri") { chiuse++ }
        banco.finche("nuova") { backend.liste.voci() == listOf("Latte intero ×2 litri") && stato.dati.inAttesa == 0 }
        assertEquals("due tocchi, una voce", 1, chiuse)
    }

    @Test
    fun `F-LIS-05 ciò che il telefono non riesce a salvare si dice subito, e resta scritto`() {
        val cifra = CifraFinta()
        banco.entra(sara, modificheListe = ArchivioListe(Files.createTempDirectory("liste").toFile(), cifra))
        modello = nuovo()
        apri()
        cifra.guasta = true
        modello.testo.setTextAndPlaceCursorAtEnd("Latte")
        assertTrue(modello.aggiungi(stato.aperta!!))
        banco.finche("detto") { stato.avviso == R.string.lista_non_salvata }
        assertEquals("Latte", modello.testo.text.toString())
        assertEquals(emptyList<String>(), viste)
        modello.crea("Ferramenta") { chiuse++ }
        banco.finche("detto di nuovo") { stato.avviso == R.string.lista_non_salvata }
        assertEquals("la finestra resta", 0, chiuse)
        cifra.guasta = false
        modello.crea("Ferramenta") { chiuse++ }
        banco.finche("creata") { chiuse == 1 }
    }

    @Test
    fun `F-LIS-05 finché le modifiche rimaste non si aprono si dice perché, e poi non più`() {
        val cifra = CifraFinta()
        val cartella = Files.createTempDirectory("liste").toFile()
        File(cartella, "code").writeBytes(cifra.cifra("""{"code":[]}"""))
        cifra.guasta = true
        banco.entra(sara, modificheListe = ArchivioListe(cartella, cifra))
        var pianificate = 0
        Dipendenze(banco.foresta, GoogleFinto(), BozzeFinte(), RuntimeEnvironment.getApplication(), pianificaListe = { pianificate++ })
        banco.finche("ci riprova anche ad app chiusa") { pianificate == 1 }
        modello = nuovo()
        apri()
        assertTrue(stato.dati.bloccate)
        fun uscendo() = runBlocking { inSospeso(banco.dipendenze.caricamenti, banco.foresta, flowOf(0)).first() }
        assertEquals("chi esce lo sa", InSospeso(forseListe = true), uscendo())
        modello.testo.setTextAndPlaceCursorAtEnd("Latte")
        assertTrue(modello.aggiungi(stato.aperta!!))
        banco.finche("detto") { stato.avviso == R.string.liste_bloccate_modifica }
        assertEquals("Latte", modello.testo.text.toString())
        cifra.guasta = false
        passa(4_000)
        banco.finche("passato") { !stato.dati.bloccate }
        assertNull(stato.avviso)
        assertEquals(InSospeso(), uscendo())
        assertTrue(modello.aggiungi(stato.aperta!!))
        banco.finche("arrivata") { backend.liste.voci() == listOf("Latte") }
    }
}
