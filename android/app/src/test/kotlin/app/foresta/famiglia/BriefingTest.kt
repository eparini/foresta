package app.foresta.famiglia

import androidx.lifecycle.viewModelScope
import app.foresta.contratto.models.Autore
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.Ripetizione
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Foresta
import app.foresta.famiglia.BackendFinto.Companion.membro
import app.foresta.famiglia.BackendFinto.Companion.ulid
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.contenuti.VerificaModello
import app.foresta.famiglia.contenuti.sintesi
import app.foresta.famiglia.nucleo.BriefingModello
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** F-HOM-01, F-HOM-04: il briefing salvato sul telefono e quello del server. */
@RunWith(RobolectricTestRunner::class)
class BriefingTest {
    private val giulia = membro('G', "Giulia", Colore.petalo)
    private val backend = BackendFinto().conFamiglia(giulia)
    private val deposito = DepositoFinto("refresh")
    private val copia = BozzeFinte()
    private var foresta = nuova()
    private val modelli = mutableListOf<BriefingModello>()

    @After
    fun chiudi() {
        modelli.forEach { it.viewModelScope.cancel() }
        backend.close()
    }

    /** Un processo nuovo sullo stesso telefono. */
    private fun nuova(): Foresta = backend.foresta(deposito, copia)

    private fun entra() = runBlocking {
        foresta.avvia()
        foresta.aggiorna()
    }

    private fun modello() = BriefingModello(foresta).also { modelli += it }

    private fun finche(motivo: String, condizione: () -> Boolean) {
        val limite = System.nanoTime() + LIMITE * 1_000_000
        while (!condizione()) {
            shadowOf(RuntimeEnvironment.getApplication().mainLooper).idle()
            check(System.nanoTime() < limite) { "Non è successo: $motivo" }
            Thread.sleep(5)
        }
    }

    private val BriefingModello.agenda get() = lettore.stato.value.dati?.briefing?.agenda?.map { it.titolo }

    @Test
    fun `F-HOM-04 al riavvio senza rete c'è già quello di prima, e si aggiorna da solo`() {
        entra()
        backend.voci.aggiungiEvento("Recita", oggiInventato())
        modello().run {
            lettore.davanti(true)
            finche("la prima lettura") { agenda == listOf("Recita") }
        }
        backend.offline = true
        foresta = nuova()
        runBlocking { foresta.avvia() }
        assertEquals("anche il nucleo", listOf("Ema", "Giulia"), foresta.lettura.value.dati?.famiglia?.membri?.map { it.nome })
        val dopo = modello()
        finche("quello salvato") { dopo.agenda == listOf("Recita") }
        dopo.lettore.davanti(true)
        finche("l'errore") { dopo.lettore.stato.value.errore is ErroreForesta.ReteAssente }
        assertEquals(listOf("Recita"), dopo.agenda)
        backend.voci.aggiungiEvento("Cena", oggiInventato())
        backend.offline = false
        dopo.lettore.aggiorna()
        finche("quello nuovo") { dopo.agenda == listOf("Recita", "Cena") }
        assertNull(dopo.lettore.stato.value.errore)
    }

    @Test
    fun `F-HOM-04 chi esce non lascia il briefing a chi entra dopo`() {
        entra()
        backend.voci.aggiungiEvento("Segreto di Ema", oggiInventato())
        runBlocking { foresta.giornata.leggi(foresta.turno) }
        assertTrue(copia.scritte.keys.toString(), copia.scritte.keys.containsAll(listOf("casa", "briefing")))
        val rimasto = copia.scritte.toMap()
        runBlocking { foresta.esci(foresta.turno) }
        assertTrue(copia.scritte.isEmpty())
        // Anche se la cancellazione non fosse riuscita, un altro account non la legge.
        backend.io = backend.io.copy(utenteId = ulid('W'))
        runBlocking {
            foresta.accedi("token-inventato")
            foresta.aggiorna()
        }
        copia.scritte.putAll(rimasto)
        assertNull(runBlocking { foresta.giornata.salvato(foresta.turno) })
    }

    @Test
    fun `F-HOM-04 a chi resta senza famiglia non resta la copia`() {
        entra()
        runBlocking { foresta.giornata.leggi(foresta.turno) }
        assertTrue(copia.scritte.keys.toString(), copia.scritte.keys.containsAll(listOf("casa", "briefing")))
        backend.famiglia = null // Un amministratore l'ha rimosso.
        backend.io = backend.io.copy(membroId = null, ruolo = null)
        runBlocking { foresta.aggiorna() }
        assertTrue(copia.scritte.keys.toString(), copia.scritte.isEmpty())
    }

    @Test
    fun `senza rete si riprova da soli, ma non in secondo piano`() {
        entra()
        backend.offline = true
        runBlocking { foresta.aggiorna() }
        val radice = RadiceModello(foresta, Operazioni(foresta), GoogleFinto())
        fun chieste() = backend.cadute
        fun passa() = repeat(20) {
            shadowOf(RuntimeEnvironment.getApplication().mainLooper).idleFor(Duration.ofSeconds(5))
            Thread.sleep(10)
        }
        try {
            radice.davanti(true)
            val prima = chieste()
            finche("due riprove") {
                shadowOf(RuntimeEnvironment.getApplication().mainLooper).idleFor(Duration.ofSeconds(5))
                chieste() >= prima + 2
            }
            radice.davanti(false)
            passa() // Quella in corso arriva in fondo.
            val ferme = chieste()
            passa()
            assertEquals(ferme, chieste())
            backend.offline = false
            radice.davanti(true)
            finche("i dati di nuovo buoni") {
                shadowOf(RuntimeEnvironment.getApplication().mainLooper).idleFor(Duration.ofSeconds(5))
                foresta.lettura.value.errore == null
            }
        } finally {
            radice.viewModelScope.cancel()
        }
    }

    @Test
    fun `F-HOM-04 quando la rete torna non si resta offline fino alla prossima riprova`() {
        entra()
        backend.offline = true
        runBlocking { foresta.aggiorna() }
        val cadute = backend.cadute
        val radice = RadiceModello(foresta, Operazioni(foresta), GoogleFinto())
        // Legge già quando nasce: se quella lettura arrivasse a rete tornata, basterebbe lei.
        finche("la lettura di avvio caduta") { backend.cadute > cadute && !foresta.lettura.value.inCorso }
        val prima = foresta.lettura.value.dati?.lettiAlle
        try {
            radice.davanti(true)
            shadowOf(RuntimeEnvironment.getApplication().mainLooper).idle()
            backend.offline = false
            foresta.reteTornata()
            finche("i dati di nuovo buoni, senza che passi il tempo") { foresta.lettura.value.run { errore == null && dati?.lettiAlle != prima } }
        } finally {
            radice.viewModelScope.cancel()
        }
    }

    @Test
    fun `F-HOM-04 una risposta arrivata dopo l'uscita non si salva`() {
        entra()
        val lente = CountDownLatch(1)
        backend.letture = lente
        runBlocking {
            val mio = foresta.turno
            val lettura = async(kotlinx.coroutines.Dispatchers.IO) { runCatching { foresta.giornata.leggi(mio) } }
            foresta.esci(mio)
            lente.countDown()
            assertTrue(lettura.await().exceptionOrNull() is ErroreForesta.SessioneFinita)
        }
        assertTrue(copia.scritte.isEmpty())
    }

    @Test
    fun `F-HOM-04 chi esce fra la risposta e la scrittura non lascia il briefing`() {
        entra()
        var alProssimo: (() -> Unit)? = null
        // L'ora si chiede quando la risposta è già stata accettata, e prima di scriverla.
        val orologio = object : Clock() {
            override fun getZone(): ZoneId = ZoneOffset.UTC
            override fun withZone(zona: ZoneId): Clock = this
            override fun instant(): Instant = Instant.now().also {
                val fai = alProssimo
                alProssimo = null
                fai?.invoke()
            }
        }
        foresta = backend.foresta(deposito, copia, orologio)
        entra()
        copia.scritte.remove("briefing")
        alProssimo = {
            runBlocking {
                foresta.esci(foresta.turno)
                foresta.accedi("token-inventato")
            }
        }
        runBlocking { foresta.giornata.leggi(foresta.turno) }
        assertNull("l'uscita non è avvenuta", alProssimo)
        assertNull(copia.scritte["briefing"])
    }

    /** Il server finto risponde come `ServizioBriefing` e `ServizioNotifiche`: se no le altre prove non provano nulla. */
    @Test
    fun `F-HOM-03 il server finto ordina e sceglie come quello vero`() {
        entra()
        val oggi = oggiInventato()
        val io = ulid('E')
        val voci = backend.voci
        val senzaData = backend.contenuti.aggiungi("Senza data", domande = listOf(DomandaFinta("areeIds", "Di quale area?")))
        voci.aggiungiEvento("Passato", oggi.minusDays(3), da = senzaData)
        voci.aggiungiEvento("Lontano", oggi.plusDays(9), da = senzaData)
        voci.aggiungiPagamento("Vicino", 100, oggi.plusDays(2), da = senzaData)
        voci.aggiungiEvento("Mio", oggi.plusDays(20), da = senzaData, persone = setOf(io))
        voci.aggiungiEvento("Vacanza", oggi.minusDays(2)) { copy(giornoFine = oggi.plusDays(2)) }
        voci.aggiungiEvento("Nuoto", oggi.minusDays(14)) { copy(ripetizione = Ripetizione(Ripetizione.Ogni.settimana, null)) }
        voci.aggiungiEvento("Visita", oggi.plusDays(1), persone = setOf(io))
        voci.aggiungiEvento("Dopodomani", oggi.plusDays(2))
        voci.aggiungiPagamento("Fra otto giorni", 100, oggi.plusDays(8))
        voci.aggiungiPagamento("Fra sette giorni", 100, oggi.plusDays(7))
        voci.aggiungiPagamento("In ritardo", 100, oggi.minusDays(1))
        val briefing = runBlocking { foresta.giornata.leggi(foresta.turno) }.briefing
        assertEquals(
            listOf("Mio", "Vicino", "Lontano", "Senza data", "Passato"),
            briefing.decisioni.map { it.evento?.titolo ?: it.pagamento?.causale ?: it.contenuto!!.titolo },
        )
        assertEquals(listOf("Visita" to oggi.plusDays(1), "Vacanza" to oggi.minusDays(2), "Nuoto" to oggi), briefing.agenda.map { it.titolo to it.giorno })
        assertEquals(listOf("In ritardo" to true, "Fra sette giorni" to false), briefing.pagamenti.map { it.titolo to it.inRitardo })
    }

    @Test
    fun `F-NOT-01 il server finto risponde sulle notifiche come quello vero`() {
        entra()
        val oggi = oggiInventato()
        fun leggi(id: String) = runBlocking { foresta.avvisi.leggi(foresta.turno, id) }
        fun nonTrovata(id: String) = assertEquals(
            CodiceErrore.non_trovato,
            assertThrows(ErroreForesta::class.java) { leggi(id) }.codice,
        )
        val circolare = backend.contenuti.aggiungi("Circolare")
        val autore = Autore(giulia.id, giulia.nome)
        nonTrovata(backend.giornata.avvisa(autore, circolare, destinatari = setOf(giulia.id)))
        nonTrovata(ulid('Z'))
        val nuoto = backend.voci.aggiungiEvento("Nuoto", oggi) { copy(ripetizione = Ripetizione(Ripetizione.Ogni.settimana, null)) }
        val fraUnaSettimana = backend.giornata.ricorda(nuoto, oggi.plusDays(7))
        assertEquals(1 to oggi.plusDays(7), leggi(fraUnaSettimana).let { it.quanti to it.voce?.giorno })
        val bolletta = backend.voci.aggiungiPagamento("Bolletta", 100, oggi)
        val scadenza = backend.giornata.ricorda(bolletta)
        val vacanza = backend.voci.aggiungiEvento("Vacanza", oggi) { copy(giornoFine = oggi.plusDays(3)) }
        val partenza = backend.giornata.ricorda(vacanza)
        assertEquals(1, leggi(partenza).quanti)
        backend.voci.cambiaEvento(vacanza.id) { copy(giorno = oggi.minusDays(1)) } // Quel giorno c'è ancora, ma è cominciata prima.
        assertEquals(1, leggi(scadenza).quanti)
        backend.voci.cambiaEvento(nuoto.id) { copy(giorno = oggi.plusDays(1)) }
        backend.voci.cambiaPagamento(bolletta.id) { copy(scadenza = oggi.plusDays(1)) }
        listOf(fraUnaSettimana, scadenza, partenza).forEach { id -> assertEquals(0 to null, leggi(id).let { it.quanti to it.voce }) }
    }

    @Test
    fun `una copia illeggibile è come se non ci fosse`() {
        entra()
        copia.scritte["briefing"] = "{"
        assertNull(runBlocking { foresta.giornata.salvato(foresta.turno) })
        runBlocking { foresta.giornata.leggi(foresta.turno) }
        assertNotNull(runBlocking { foresta.giornata.salvato(foresta.turno) })
    }

    @Test
    fun `F-HOM-05 ciò che si decide sparisce e il briefing si rilegge`() {
        entra()
        val domanda = DomandaFinta("personeIds", "Per chi è?", OpzioneFinta("Giulia", listOf(giulia.id)))
        val circolare = backend.contenuti.aggiungi("Circolare", domande = listOf(domanda))
        val recita = backend.voci.aggiungiEvento("Recita", oggiInventato(), da = circolare)
        val modello = modello()
        fun decisioni() = modello.lettore.stato.value.dati?.briefing?.decisioni?.size
        modello.lettore.davanti(true)
        finche("le decisioni") { decisioni() == 2 }
        // Senza più rete per le letture: la domanda sparisce lo stesso.
        val lente = CountDownLatch(1)
        backend.letture = lente
        val verifica = VerificaModello(foresta, Operazioni(foresta))
        verifica.rispondi(backend.contenuti.di(circolare.id).sintesi(), "0")
        finche("la domanda sparita") { decisioni() == 1 }
        lente.countDown()
        runBlocking { foresta.voci.confermaEvento(foresta.turno, recita.id, backend.voci.evento(recita.id).etag) }
        finche("la proposta diventata un impegno") { decisioni() == 0 && modello.agenda == listOf("Recita") }
    }
}
