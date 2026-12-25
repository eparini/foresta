package app.foresta.famiglia

import android.util.Size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.ViewModelStore
import app.foresta.contratto.models.FileContenuto
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Foresta
import app.foresta.dati.FormatoFile
import app.foresta.famiglia.visore.Guasto
import app.foresta.famiglia.visore.NonMostrabile
import app.foresta.famiglia.visore.VisoreModello
import app.foresta.famiglia.visore.Zoom
import app.foresta.famiglia.visore.misura
import java.io.File
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CompletableDeferred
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

/** F-CHA-02, F-SEZ-04. */
@RunWith(RobolectricTestRunner::class)
class VisoreTest {
    @get:Rule
    val cartelle = CartelleCondivise()
    private val backend = BackendFinto()
    private lateinit var foresta: Foresta
    private val contesto get() = RuntimeEnvironment.getApplication()
    private val pagine = PagineFinte(quante = 5)
    private val dipendenze by lazy { backend.segui(Dipendenze(foresta, GoogleFinto(), BozzeFinte(), contesto, pagine = pagine)) }
    private val schermata = ViewModelStore()
    private val visore get() = File(contesto.cacheDir, "visore")

    @After
    fun chiudi() {
        schermata.clear()
        backend.close()
    }

    private fun entra(mime: String = "application/pdf"): String {
        backend.conFamiglia()
        foresta = backend.foresta(DepositoFinto("refresh"))
        runBlocking {
            foresta.avvia()
            foresta.aggiorna()
        }
        dipendenze
        gira()
        return backend.contenuti.aggiungi("Bolletta") { copy(file = FileContenuto("bolletta.pdf", mime, 12, 5, null, false, true)) }.id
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

    private fun visore(id: String, pagina: Int? = null) =
        VisoreModello(foresta, dipendenze.operazioni, dipendenze.file, pagine, id, pagina).also { schermata.put("visore", it) }

    private fun aperto(id: String, pagina: Int? = null) = visore(id, pagina).also { m -> finche("aperto") { m.stato.value.scaricato } }

    @Test
    fun `parte dalla pagina della fonte, o dalla prima se non esiste`() {
        val id = entra()
        mapOf(null to 0, 1 to 0, 3 to 2, 5 to 4, 6 to 0, 0 to 0, -1 to 0, Int.MAX_VALUE to 0, Int.MIN_VALUE to 0).forEach { (pagina, prima) ->
            val stato = aperto(id, pagina).stato.value
            assertEquals("pagina $pagina", prima, stato.prima)
            assertEquals(5, stato.quante)
        }
    }

    @Test
    fun `il file c'e solo finche il visore e aperto`() {
        val modello = aperto(entra())
        assertEquals("contenuto inventato", pagine.file!!.readText())
        assertEquals(listOf(pagine.file), visore.fileDentro())
        assertEquals(1, pagine.aperti)
        assertTrue(runBlocking { modello.pagina(0, 100) } != null)
        schermata.clear()
        finche("chiuso") { pagine.aperti == 0 && visore.fileDentro().isEmpty() }
        assertNull(runBlocking { modello.pagina(0, 100) })
    }

    @Test
    fun `chi se ne va durante lo scaricamento o l'apertura non lascia niente`() {
        val id = entra()
        val lente = CountDownLatch(1)
        backend.archivio = lente
        visore(id)
        finche("file chiesto") { backend.fileChiesti == 1 }
        schermata.clear()
        lente.countDown()
        finche("cartella eliminata") { visore.listFiles().isNullOrEmpty() }

        pagine.aspetta = CompletableDeferred()
        visore(id)
        finche("in apertura") { pagine.file != null }
        schermata.clear()
        pagine.aspetta.complete(Unit)
        finche("cartella eliminata") { visore.listFiles().isNullOrEmpty() }
        assertEquals(0, pagine.aperti)
    }

    @Test
    fun `con la sessione finisce anche il file, e chi entra dopo non lo vede`() {
        val id = entra()
        pagine.aspetta = CompletableDeferred()
        val modello = visore(id)
        finche("in apertura") { pagine.file != null }
        runBlocking { foresta.esci(foresta.turno) }
        finche("file eliminato") { visore.fileDentro().isEmpty() }
        backend.io = backend.io.copy(utenteId = BackendFinto.ulid('W'), email = "sara@example.com")
        runBlocking { foresta.accedi("token-inventato") }
        gira()
        pagine.aspetta.completeExceptionally(NonMostrabile(Guasto.ROVINATO))
        finche("finito") { modello.stato.value.errore != null }
        assertTrue(modello.stato.value.errore is ErroreForesta.SessioneFinita)
        assertFalse(modello.stato.value.scaricato)
    }

    @Test
    fun `cio che era rimasto da un arresto sparisce all'avvio`() {
        val vecchio = File(visore, "vecchio/file").apply { parentFile!!.mkdirs() }.apply { writeText("inventato") }
        entra()
        finche("svuotata") { !vecchio.exists() }
    }

    @Test
    fun `protetto e rovinato si dicono, e si puo ancora aprire altrove`() {
        val id = entra()
        pagine.guasto = NonMostrabile(Guasto.PROTETTO)
        assertEquals(Guasto.PROTETTO, aperto(id).stato.value.guasto)
        pagine.guasto = NonMostrabile(Guasto.ROVINATO)
        val modello = aperto(id)
        assertEquals(Guasto.ROVINATO, modello.stato.value.guasto)
        backend.offline = true // Il file c'è già: non si scarica di nuovo.
        modello.apriAltrove()
        finche("copiato") { !modello.azione.value.inCorso }
        val copia = File(contesto.cacheDir, "aperti").fileDentro().single()
        assertEquals("bolletta.pdf" to "contenuto inventato", copia.name to copia.readText())
        if (CartelleCondivise.funzionano) {
            assertNull(modello.azione.value.avviso)
            assertEquals("application/pdf", modello.stato.value.pronto!!.mime)
        }
        schermata.clear()
        finche("visore svuotato") { visore.fileDentro().isEmpty() }
        assertTrue("l'altra app la sta leggendo", copia.exists())
        modello.passato(false)
        assertEquals(R.string.nessuna_app, modello.azione.value.avviso)
    }

    @Test
    fun `se il lettore si interrompe si riprova senza scaricare di nuovo`() {
        val id = entra()
        pagine.guasto = NonMostrabile(Guasto.INTERROTTO)
        val modello = aperto(id, pagina = 3)
        assertEquals(Guasto.INTERROTTO, modello.stato.value.guasto)
        backend.offline = true
        pagine.aspetta = CompletableDeferred()
        modello.riprova()
        finche("riprovato") { modello.stato.value.guasto == null }
        pagine.aspetta.complete(Unit)
        finche("ancora interrotto") { modello.stato.value.guasto == Guasto.INTERROTTO }
        pagine.guasto = null
        modello.riprova()
        finche("aperto") { modello.stato.value.quante == 5 }
        assertNull(modello.stato.value.guasto)
        assertEquals(2, modello.stato.value.prima)
        assertEquals(1, backend.fileChiesti)
    }

    @Test
    fun `se il file non arriva intero si riprova`() {
        val id = entra()
        val buono = backend.file
        backend.file = { MockResponse.Builder().body("contenuto inventato").onResponseBody(SocketEffect.CloseSocket()).build() }
        val modello = visore(id)
        finche("errore") { modello.stato.value.errore != null }
        assertTrue(modello.stato.value.errore is ErroreForesta.ReteAssente)
        finche("niente a metà") { visore.fileDentro().isEmpty() }
        backend.file = buono
        modello.apri()
        finche("aperto") { modello.stato.value.quante == 5 }
        assertNull(modello.stato.value.errore)
    }

    @Test
    fun `solo PDF e immagini si mostrano qui`() {
        assertTrue(listOf("application/pdf", "image/jpeg", "image/png", "image/webp", "image/heic").all(FormatoFile::mostrabile))
        assertFalse(listOf("image/svg+xml", "text/plain", "text/html", "audio/ogg", "application/octet-stream").any(FormatoFile::mostrabile))
        val modello = aperto(entra("image/svg+xml"))
        assertEquals(Guasto.ROVINATO, modello.stato.value.guasto)
        assertNull("non si prova nemmeno", pagine.file)
    }

    @Test
    fun `una pagina non chiede mai troppa memoria`() {
        assertEquals(Size(1080, 1528), misura(595, 842, 1080))
        listOf(14_400 to 14_400, 1 to 14_400, 14_400 to 1, 0 to 0, -5 to 10, Int.MAX_VALUE to Int.MAX_VALUE).forEach { (w, h) ->
            listOf(0, 1080, Int.MAX_VALUE).forEach { larghezza ->
                val m = misura(w, h, larghezza)
                assertTrue("$w x $h -> $m", m.width in 1..8_192 && m.height in 1..8_192 && m.width.toLong() * m.height <= 6_000_000)
            }
        }
    }

    @Test
    fun `ingrandendo il punto sotto le dita resta fermo`() {
        val elenco = LazyListState(4, 100)
        val zoom = Zoom(elenco).apply { disponi(IntSize(1_000, 2_000)) }
        zoom.muovi(2f, Offset(300f, 500f))
        assertEquals(2f to 300f, zoom.scala to zoom.x)
        assertEquals(4 to 700, elenco.firstVisibleItemIndex to elenco.firstVisibleItemScrollOffset) // (100 + 500) * 2 - 500
        zoom.muovi(1f, Offset(300f, 500f), Offset(-50f, -20f))
        assertEquals(350f to 720, zoom.x to elenco.firstVisibleItemScrollOffset)
        assertEquals("non oltre il bordo", -650f, zoom.scorri(-900f))
        assertEquals(1_000f, zoom.x)
        repeat(9) { zoom.ingrandisci() }
        assertFalse(zoom.puoIngrandire)
        repeat(9) { zoom.riduci() }
        assertFalse(zoom.puoRidurre)
        assertEquals(0f, zoom.x)
        zoom.doppioTocco(Offset.Zero)
        assertTrue(zoom.puoRidurre)
        zoom.doppioTocco(Offset.Zero)
        assertEquals(1f, zoom.scala)
    }

    @Test
    fun `girando il telefono si resta sullo stesso punto`() {
        val elenco = LazyListState(4, 100)
        val zoom = Zoom(elenco, scala = 2f, x = 300f, larga = 1_000)
        zoom.disponi(IntSize(2_000, 900))
        assertEquals(2f to 600f, zoom.scala to zoom.x)
        assertEquals(4 to 200, elenco.firstVisibleItemIndex to elenco.firstVisibleItemScrollOffset)
        zoom.disponi(IntSize(2_000, 700)) // Cambia solo l'altezza: non si muove niente.
        assertEquals(600f to 200, zoom.x to elenco.firstVisibleItemScrollOffset)
    }
}
