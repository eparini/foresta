package app.foresta.famiglia

import android.content.ContentProvider
import android.content.ContentValues
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import androidx.lifecycle.SavedStateHandle
import app.foresta.contratto.models.StatoEsportazione
import app.foresta.famiglia.contenuti.Uso
import app.foresta.famiglia.nucleo.EsportaModello
import java.io.File
import java.time.Duration
import java.time.OffsetDateTime
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.SocketEffect
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Dove si salva lo ZIP: il documento c'è già, vuoto, quando l'app lo riceve. */
class CartellaScelta : ContentProvider() {
    override fun onCreate() = true
    private val documento get() = documento(context!!)
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (piena) throw java.io.FileNotFoundException("inventato")
        return ParcelFileDescriptor.open(documento, ParcelFileDescriptor.parseMode(mode))
    }
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method == "android:deleteDocument") documento.delete()
        return Bundle.EMPTY
    }
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?) = null
    override fun getType(uri: Uri) = "application/zip"
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        var piena = false
        fun documento(contesto: android.content.Context) = File(contesto.filesDir, "scelto.zip")
        val INDIRIZZO: Uri = Uri.parse("content://prova.cartella/document/scelto")
    }
}

/** F-ESP-01. */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [35])
class EsportaTest {
    @get:Rule
    val cartelle = CartelleCondivise()

    private val backend = BackendFinto().conFamiglia()
    private val app get() = RuntimeEnvironment.getApplication()
    private val deposito = DepositoFinto("refresh")
    private val copia = BozzeFinte()
    private lateinit var dipendenze: Dipendenze
    private lateinit var modello: EsportaModello
    private val stato get() = modello.stato.value
    private val documento get() = CartellaScelta.documento(app)
    private val zip = ByteArray(700_000) { (it % 251).toByte() }

    @Before
    fun prepara() {
        CartellaScelta.piena = false
        Robolectric.setupContentProvider(CartellaScelta::class.java, "prova.cartella")
        backend.file = { MockResponse.Builder().body(Buffer().write(zip)).build() }
        nuove()
        apri()
    }

    @After
    fun chiudi() = backend.close()

    private fun nuove() {
        dipendenze = backend.segui(
            Dipendenze(backend.foresta(deposito, copia), GoogleFinto(), BozzeFinte(), app, pianifica = {}, postino = PostinoFinto(), pianificaListe = {}),
        )
        runBlocking {
            dipendenze.foresta.avvia()
            dipendenze.foresta.aggiorna()
        }
        gira()
    }

    private fun apri() {
        modello = EsportaModello(dipendenze.foresta, dipendenze.operazioni, dipendenze.file, SavedStateHandle())
        modello.visibile(true)
        finche("letta") { stato.lettaAlle != null && !stato.inCorso }
    }

    private fun gira() = shadowOf(app.mainLooper).idle()

    private fun finche(motivo: String, condizione: () -> Boolean) {
        val limite = System.nanoTime() + LIMITE * 1_000_000
        while (!condizione()) {
            gira()
            check(System.nanoTime() < limite) { "Non è successo: $motivo" }
            Thread.sleep(5)
        }
    }

    private fun fino() = finche("fine dell'azione") { !modello.azione.value.inCorso }
    private fun chiesta(metodo: String) = backend.richieste.count { it.method == metodo && "/v1/esportazioni" in it.url.encodedPath }

    /** Il server ha finito. */
    private fun pronta(mancanti: Int = 0) {
        val creata = backend.esportazione!!
        backend.esportazione = creata.copy(
            stato = StatoEsportazione.pronta, scadeIl = OffsetDateTime.now().plusDays(2), dimensioneByte = zip.size.toLong(), fileMancanti = mancanti,
        )
    }

    private fun preparata() {
        modello.prepara()
        fino()
        pronta()
        modello.aggiorna()
        finche("pronta") { stato.esportazione?.stato == StatoEsportazione.pronta && !stato.inCorso }
        documento.createNewFile()
    }

    @Test
    fun `F-ESP-01 si chiede, si aspetta e arriva da sola`() {
        assertNull(stato.esportazione)
        assertEquals("senza un'esportazione non si chiede nulla al server", 0, chiesta("GET"))
        modello.prepara()
        fino()
        finche("riletta") { chiesta("GET") == 1 && !stato.inCorso }
        assertEquals(StatoEsportazione.in_preparazione, stato.esportazione!!.stato)
        pronta(mancanti = 2)
        shadowOf(app.mainLooper).idleFor(Duration.ofSeconds(4))
        finche("pronta") { stato.esportazione?.stato == StatoEsportazione.pronta && !stato.inCorso }
        assertEquals(2, stato.esportazione!!.fileMancanti)
        val lette = chiesta("GET")
        shadowOf(app.mainLooper).idleFor(Duration.ofSeconds(60))
        assertEquals("pronta non si rilegge più da sola", lette, chiesta("GET"))
    }

    @Test
    fun `F-ESP-01 dietro non si rilegge`() {
        modello.prepara()
        fino()
        finche("riletta") { chiesta("GET") == 1 && !stato.inCorso }
        modello.visibile(false)
        shadowOf(app.mainLooper).idleFor(Duration.ofSeconds(60))
        assertEquals(1, chiesta("GET"))
    }

    @Test
    fun `F-ESP-01 chiusa l'app la ritrova, e dopo l'uscita no`() {
        modello.prepara()
        fino()
        pronta()
        dipendenze.operazioni.ambito.cancel()
        nuove()
        apri()
        assertEquals(StatoEsportazione.pronta, stato.esportazione?.stato)
        assertEquals(1, backend.esportazioni)
        runBlocking {
            dipendenze.foresta.esci(dipendenze.foresta.turno)
            dipendenze.foresta.accedi("token-inventato")
            dipendenze.foresta.aggiorna()
        }
        gira()
        apri()
        assertNull(stato.esportazione)
    }

    @Test
    fun `F-ESP-01 anche se il telefono non riesce a ricordarla, finché è aperta non sparisce`() {
        copia.primaDiLeggere = { throw java.io.IOException("inventato") }
        modello.prepara()
        fino()
        finche("riletta") { chiesta("GET") >= 1 && !stato.inCorso }
        assertEquals(StatoEsportazione.in_preparazione, stato.esportazione?.stato)
    }

    @Test
    fun `F-ESP-01 si salva dove si è scelto, tutta`() {
        preparata()
        modello.salva(CartellaScelta.INDIRIZZO)
        assertTrue(modello.azione.value.inCorso)
        fino()
        assertNull(modello.azione.value.avviso)
        assertTrue(stato.salvata)
        assertNull(stato.scaricati)
        assertArrayEquals(zip, documento.readBytes())
        assertEquals("non occupa altro spazio", emptyList<File>(), File(app.cacheDir, "aperti").fileDentro())
    }

    @Test
    fun `F-ESP-01 se la rete cade a metà non resta uno ZIP rotto`() {
        preparata()
        backend.file = { MockResponse.Builder().body(Buffer().write(zip)).onResponseBody(SocketEffect.CloseSocket()).build() }
        modello.salva(CartellaScelta.INDIRIZZO)
        fino()
        assertEquals(R.string.errore_rete, modello.azione.value.avviso)
        assertFalse(documento.exists())
        assertFalse(stato.salvata)
    }

    @Test
    fun `F-ESP-01 se non si può scrivere lo dice`() {
        preparata()
        CartellaScelta.piena = true
        modello.salva(CartellaScelta.INDIRIZZO)
        fino()
        assertEquals(R.string.errore_copia, modello.azione.value.avviso)
        assertFalse(documento.exists())
    }

    @Test
    fun `F-ESP-02 se la famiglia sparisce mentre si scarica non resta nulla`() {
        preparata()
        backend.archivio = CountDownLatch(1)
        modello.salva(CartellaScelta.INDIRIZZO)
        finche("chiesto") { backend.fileChiesti == 1 }
        backend.eliminaAltrove()
        runBlocking { dipendenze.foresta.aggiorna() }
        backend.archivio.countDown()
        fino()
        assertFalse(documento.exists())
        assertFalse(stato.salvata)
    }

    @Test
    fun `F-ESP-01 si condivide con il suo nome e il permesso di leggerla`() {
        preparata()
        modello.condividi()
        fino()
        val copiata = File(app.cacheDir, "aperti").fileDentro().single()
        assertTrue(Regex("Foresta \\d{4}-\\d\\d-\\d\\d\\.zip").matches(copiata.name))
        assertArrayEquals(zip, copiata.readBytes())
        if (!CartelleCondivise.funzionano) return
        val pronto = stato.pronto!!
        assertEquals(Uso.CONDIVIDI, pronto.uso)
        assertEquals("application/zip", pronto.mime)
        assertArrayEquals(zip, app.contentResolver.openInputStream(pronto.indirizzo)!!.use { it.readBytes() })
        modello.passato(false)
        assertEquals(R.string.nessuna_app, modello.azione.value.avviso)
        assertNull(stato.pronto)
    }

    @Test
    fun `F-ESP-01 scaduta mentre la si guarda`() {
        preparata()
        backend.esportazione = backend.esportazione!!.copy(stato = StatoEsportazione.scaduta)
        modello.salva(CartellaScelta.INDIRIZZO)
        fino()
        assertEquals(R.string.esporta_non_ce_piu, modello.azione.value.avviso)
        finche("riletta") { stato.esportazione?.stato == StatoEsportazione.scaduta }
        modello.prepara()
        fino()
        assertNull(modello.azione.value.avviso)
        assertEquals(StatoEsportazione.in_preparazione, stato.esportazione?.stato)
        assertEquals(2, backend.esportazioni)
    }

    @Test
    fun `F-ESP-01 troppe richieste, poi la chiave è la stessa finché non riesce`() {
        backend.guasti += listOf(429)
        modello.prepara()
        fino()
        assertEquals(R.string.errore_troppe_richieste, modello.azione.value.avviso)
        modello.prepara()
        fino()
        backend.esportazione = backend.esportazione!!.copy(stato = StatoEsportazione.errore)
        modello.prepara()
        fino()
        val chiavi = backend.richieste.filter { it.method == "POST" && it.url.encodedPath == "/v1/esportazioni" }.map { it.headers["Idempotency-Key"] }
        assertEquals(3, chiavi.size)
        assertEquals(chiavi[0], chiavi[1])
        assertNotEquals(chiavi[1], chiavi[2])
    }
}
