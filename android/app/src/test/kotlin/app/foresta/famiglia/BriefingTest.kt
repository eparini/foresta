package app.foresta.famiglia

import androidx.lifecycle.viewModelScope
import app.foresta.contratto.models.Colore
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Foresta
import app.foresta.famiglia.BackendFinto.Companion.membro
import app.foresta.famiglia.BackendFinto.Companion.ulid
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.contenuti.VerificaModello
import app.foresta.famiglia.contenuti.sintesi
import app.foresta.famiglia.nucleo.BriefingModello
import java.time.Clock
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
