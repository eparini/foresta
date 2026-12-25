package app.foresta.famiglia

import androidx.lifecycle.ViewModelStore
import app.foresta.contratto.models.Battuta
import app.foresta.contratto.models.Contenuto
import app.foresta.dati.documento
import app.foresta.famiglia.audio.Ascolto
import app.foresta.famiglia.audio.AscoltoModello
import app.foresta.famiglia.audio.StatoAscolto
import app.foresta.famiglia.audio.inCorso
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** F-SEZ-04, F-ACQ-06: ascoltare un audio. */
@RunWith(RobolectricTestRunner::class)
class AscoltoTest {
    @get:Rule
    val banco = Banco()
    private val audio = AudioFinto()
    private val magazzino = ViewModelStore()
    private lateinit var nota: Contenuto
    private val documento get() = nota.documento!!

    @Before
    fun prepara() {
        banco.entra()
        nota = banco.backend.contenuti.aggiungiAudio("Nota vocale", ByteArray(600_000) { it.toByte() }, listOf(Battuta(0, "Ciao")))
    }

    @After
    fun chiudi() = magazzino.clear()

    private fun modello(secondo: Int? = null) = AscoltoModello(banco.foresta, audio, nota.id, secondo).also { magazzino.put("ascolto", it) }
    private val AscoltoModello.ora get() = stato.value

    @Test
    fun `si apre solo quando lo si chiede, suona e si ferma dove era`() {
        val m = modello()
        assertTrue(audio.aperti.isEmpty())
        m.suona(documento)
        m.suona(documento)
        assertEquals(Ascolto.PREPARO to 1, m.ora.ascolto to audio.aperti.size)
        audio.ultimo.ascolta.pronto(60_000)
        assertEquals(StatoAscolto(Ascolto.SUONA, 0, 60_000), m.ora)
        assertTrue(audio.ultimo.suona)
        audio.ultimo.posizione = 7_300
        m.pausa()
        assertFalse(audio.ultimo.suona)
        assertEquals(StatoAscolto(Ascolto.FERMO, 7_300, 60_000), m.ora)
        m.suona(documento)
        assertEquals("lo stesso lettore", 1, audio.aperti.size)
        assertEquals(7_300, audio.ultimo.posizione)
    }

    @Test
    fun `avanti e indietro di 10 secondi non escono dall'audio`() {
        val m = modello()
        m.sposta(10_000)
        m.suona(documento)
        audio.ultimo.ascolta.pronto(25_000)
        assertEquals("ciò che si è scelto prima vale", 10_000, audio.ultimo.posizione)
        audio.ultimo.posizione = 12_000
        m.sposta(10_000)
        assertEquals(22_000, audio.ultimo.posizione)
        m.sposta(10_000)
        assertEquals(25_000, m.ora.posizione)
        m.vai(4_000)
        m.sposta(-10_000)
        assertEquals(0 to 0, m.ora.posizione to audio.ultimo.posizione)
    }

    @Test
    fun `F-CHA-02 da una fonte si parte dal suo minuto, ma non da solo`() {
        val m = modello(secondo = 42)
        banco.gira()
        assertEquals(StatoAscolto(Ascolto.FERMO, 42_000), m.ora)
        assertTrue(audio.aperti.isEmpty())
        m.suona(documento)
        audio.ultimo.ascolta.pronto(60_000)
        assertEquals(42_000, audio.ultimo.posizione)
    }

    @Test
    fun `se suona un'altra app si ferma e non riparte da solo`() {
        val m = modello()
        m.suona(documento)
        audio.ultimo.ascolta.pronto(60_000)
        audio.ultimo.posizione = 5_000
        audio.ultimo.ascolta.interrotto()
        banco.gira()
        assertEquals(StatoAscolto(Ascolto.FERMO, 5_000, 60_000), m.ora)
        audio.occupato = true
        m.suona(documento)
        assertEquals(StatoAscolto(Ascolto.FERMO, 5_000, 60_000, R.string.audio_occupato), m.ora)
        audio.occupato = false
        m.suona(documento)
        assertEquals(StatoAscolto(Ascolto.SUONA, 5_000, 60_000), m.ora)
    }

    @Test
    fun `chi lascia la schermata mentre si prepara non lo sente partire`() {
        val m = modello()
        m.suona(documento)
        m.pausa()
        audio.ultimo.ascolta.pronto(60_000)
        assertFalse(audio.ultimo.suona)
        assertEquals(Ascolto.FERMO, m.ora.ascolto)
        magazzino.clear()
        assertTrue(audio.ultimo.chiuso)
    }

    @Test
    fun `finito, si riascolta dall'inizio`() {
        val m = modello()
        m.suona(documento)
        audio.ultimo.ascolta.pronto(60_000)
        audio.ultimo.posizione = 59_900
        audio.ultimo.ascolta.finito()
        assertEquals(StatoAscolto(Ascolto.FERMO, 60_000, 60_000), m.ora)
        m.suona(documento)
        assertEquals(0, audio.ultimo.posizione)
    }

    @Test
    fun `se la rete cade non è finito, e si riprende da lì`() {
        val m = modello()
        m.suona(documento)
        val primo = audio.ultimo
        primo.ascolta.pronto(60_000)
        primo.posizione = 20_000
        banco.backend.offline = true
        val _ = runCatching { primo.file.leggi(300_000, ByteArray(10), 0, 10) }
        primo.ascolta.finito()
        assertEquals(StatoAscolto(Ascolto.FERMO, 20_000, 60_000, R.string.errore_rete), m.ora)
        assertTrue(primo.chiuso)
        banco.backend.offline = false
        m.suona(documento)
        assertEquals(2, audio.aperti.size)
        audio.ultimo.ascolta.pronto(60_000)
        assertEquals(20_000 to null, audio.ultimo.posizione to m.ora.avviso)
        // Il primo è chiuso: ciò che dice tardi non conta.
        primo.ascolta.guasto()
        assertEquals(Ascolto.SUONA, m.ora.ascolto)
        audio.ultimo.ascolta.guasto()
        assertEquals("rovinato, non la rete", R.string.audio_non_riuscito, m.ora.avviso)
    }

    @Test
    fun `l'indirizzo scaduto si rinnova mentre suona`() {
        val m = modello()
        m.suona(documento)
        val file = audio.ultimo.file
        file.leggi(0, ByteArray(10), 0, 10)
        banco.backend.scaduti = banco.backend.indirizzi
        assertEquals(10, file.leggi(500_000, ByteArray(10), 0, 10))
        assertEquals(2, banco.backend.indirizzi)
        assertNull(file.guasto)
        assertEquals(Ascolto.PREPARO, m.ora.ascolto)
    }

    @Test
    fun `F-ACQ-06 la battuta in corso è l'ultima cominciata`() {
        val battute = listOf(Battuta(2, "a"), Battuta(5, "b"), Battuta(9, "c"))
        fun a(posizione: Int, ascolto: Ascolto = Ascolto.SUONA) = inCorso(battute, StatoAscolto(ascolto, posizione))
        assertEquals(listOf(-1, 0, 0, 1, 2), listOf(1_999, 2_000, 4_999, 5_000, 60_000).map(::a))
        assertEquals(-1, inCorso(listOf(Battuta(0, "a")), StatoAscolto()))
        assertEquals(1, a(6_000, Ascolto.FERMO))
    }
}
