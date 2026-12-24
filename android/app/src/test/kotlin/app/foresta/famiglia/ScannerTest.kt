package app.foresta.famiglia

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import app.foresta.contratto.models.Origine
import app.foresta.dati.Caricamenti
import app.foresta.dati.CausaCaricamento
import app.foresta.dati.Cifra
import app.foresta.dati.EsitoCopia
import app.foresta.dati.FormatoFile
import app.foresta.dati.Sorgente
import app.foresta.dati.StatoCaricamento
import app.foresta.dati.nuovoUlid
import app.foresta.famiglia.caricamento.EsitoScansione
import app.foresta.famiglia.caricamento.FabbricaLavori
import app.foresta.famiglia.caricamento.Preparazione
import app.foresta.famiglia.caricamento.ScannerGoogle
import app.foresta.famiglia.caricamento.MotivoFerma
import app.foresta.famiglia.caricamento.ScansioneFerma
import app.foresta.famiglia.caricamento.StatoScanner
import app.foresta.famiglia.caricamento.accettabili
import app.foresta.famiglia.caricamento.preparazioneDa
import app.foresta.famiglia.nucleo.AggiungiModello
import com.google.mlkit.common.MlKitException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import app.foresta.contratto.models.Famiglia
import app.foresta.contratto.models.Io
import app.foresta.dati.chiediAltraApp
import java.time.Duration
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.Dispatchers
import java.io.FilterInputStream
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivity

/** F-ACQ-07. */
@RunWith(RobolectricTestRunner::class)
@Config(application = AppDiProva::class)
class ScannerTest {
    @get:Rule
    val compose = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as AppDiProva
    private val finto get() = app.finto
    private val scanner get() = app.scanner
    private var schermo: ActivityController<MainActivity>? = null
    private val attivita by lazy { Robolectric.buildActivity(Activity::class.java).create().get() }

    @Before
    fun prepara() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val configurazione = Configuration.Builder().setExecutor(SynchronousExecutor()).setWorkerFactory(FabbricaLavori { app.dipendenze }).build()
        WorkManagerTestInitHelper.initializeTestWorkManager(app, configurazione)
        entra()
    }

    @After
    fun chiudi() {
        schermo?.pause()?.stop()?.destroy()
        app.ferma()
        finto.close()
    }

    private fun entra() = runBlocking {
        app.dipendenze.foresta.avvia()
        app.dipendenze.foresta.aggiorna()
    }

    /** Il limite serve solo a non restare appesi: nessuna prova misura il tempo. */
    private fun finche(motivo: String, condizione: () -> Boolean) {
        val limite = System.nanoTime() + 30_000_000_000
        while (!condizione()) {
            shadowOf(app.mainLooper).idle()
            check(System.nanoTime() < limite) { "Non è successo: $motivo" }
            Thread.sleep(5)
        }
    }

    private fun coda() = runBlocking { app.dipendenze.caricamenti.file.first() }
    private fun copie() = File(app.noBackupFilesDir, "caricamenti").fileDentro()
    private fun scansioni() = scanner.cartella.list().orEmpty().toList()
    private val tenuta get() = File(app.noBackupFilesDir, "scansioni")
    private fun tenute() = tenuta.list().orEmpty().map { it.split('.', limit = 4).last() }
    private fun avvisato() = app.dipendenze.avvisoScanner.segnaLetto(app.dipendenze.foresta.utente.value!!.utenteId)

    /** Lo stato passa anche dal disco: arriva un attimo dopo. */
    private fun AggiungiModello.mostra(atteso: StatoScanner) = finche("$atteso") { stato.value.scanner == atteso }
    private fun AggiungiModello.rifiuta(motivo: Int, mega: Long? = null) =
        finche("rifiuto") { stato.value.rifiutati.map { it.motivo to it.mega } == listOf(motivo to mega) }
    private fun AggiungiModello.apri(avvia: (IntentSender) -> Unit = {}) {
        val lavoro = app.dipendenze.operazioni.ambito.launch { apriScanner(attivita, avvia) }
        finche("apertura") { lavoro.isCompleted }
    }

    private fun AggiungiModello.aperto(): AggiungiModello {
        avvisato()
        scansiona()
        var aperto = 0
        apri { aperto++ }
        assertEquals(1, aperto)
        return this
    }

    /** Il PDF dello scanner si elimina per ultimo, anche se è già spostato: allora la coda ha già tutto quello che avrà. */
    private fun AggiungiModello.finisce(risultato: ActivityResult) {
        val prima = scanner.eliminate
        val aggiunge = scansionato(risultato)
        finche("pulizia") { if (aggiunge) scanner.eliminate > prima else scansioni().isEmpty() }
        assertEquals(emptyList<String>(), scansioni())
    }

    private fun SavedStateHandle.dopoLaMorte() = SavedStateHandle(keys().associateWith { get<Any>(it) })

    @Test
    fun `le pagine diventano un PDF nella coda, e la copia dello scanner non resta`() {
        val modello = AggiungiModello(app.dipendenze, SavedStateHandle()).aperto()
        assertTrue(modello.scansionato(ScannerFinto.riuscito(scanner.pdf())))
        finche("coda") { scanner.eliminate == 1 }
        assertEquals(emptyList<String>(), scansioni())
        assertEquals(StatoCaricamento.IN_ATTESA, coda().single().stato)
        finche("fine") { modello.stato.value.copio == 0 && modello.stato.value.file.size == 1 }
        assertEquals("Scansione 2026-12-24.pdf" to "application/pdf", coda().single().let { it.nome to it.mime })
        runBlocking { app.dipendenze.caricamenti.carica() }
        val contenuto = finto.contenuti.tutti.single()
        assertEquals(Origine.scanner, contenuto.origine)
        assertEquals("%PDF-1.7 tre pagine", String(finto.caricamenti.archivio.getValue(contenuto.id).byte))
        assertEquals(emptyList<File>(), copie())
    }

    @Test
    fun `la data nel nome e quella del telefono, non UTC`() {
        app.orologio = Clock.fixed(Instant.parse("2026-12-24T23:30:00Z"), ZoneId.of("Europe/Rome"))
        AggiungiModello(app.dipendenze, SavedStateHandle()).aperto().finisce(ScannerFinto.riuscito(scanner.pdf()))
        assertEquals("Scansione 2026-12-25.pdf", coda().single().nome)
    }

    @Test
    fun `l'avviso si vede finche non si preme Continua, una volta per persona`() {
        val modello = AggiungiModello(app.dipendenze, SavedStateHandle())
        modello.scansiona()
        modello.mostra(StatoScanner.AVVISO)
        modello.chiudiScanner()
        app.riavvia()
        entra()
        val secondo = AggiungiModello(app.dipendenze, SavedStateHandle())
        secondo.scansiona()
        secondo.mostra(StatoScanner.AVVISO)
        assertEquals(0, scanner.aperture)
        secondo.continuaScansione()
        secondo.mostra(StatoScanner.APRO)
        app.riavvia()
        entra()
        val terzo = AggiungiModello(app.dipendenze, SavedStateHandle())
        terzo.scansiona()
        terzo.mostra(StatoScanner.APRO)
        entraUnAltro()
        val altro = AggiungiModello(app.dipendenze, SavedStateHandle())
        altro.scansiona()
        altro.mostra(StatoScanner.AVVISO)
    }

    private fun entraUnAltro(famiglia: Boolean = false) {
        val foresta = app.dipendenze.foresta
        runBlocking { foresta.esci(foresta.turno) }
        if (famiglia) {
            finto.famiglia = finto.famiglia!!.copy(id = BackendFinto.ulid('W'))
        } else {
            finto.io = finto.io.copy(utenteId = BackendFinto.ulid('V'))
        }
        runBlocking {
            foresta.accedi("token-inventato")
            foresta.aggiorna()
        }
    }

    @Test
    fun `annullare non aggiunge e non spiega, e toglie i pezzi rimasti`() {
        val modello = AggiungiModello(app.dipendenze, SavedStateHandle()).aperto()
        scanner.pdf("a meta")
        assertFalse(modello.scansionato(ScannerFinto.annullato))
        finche("pulizia") { scansioni().isEmpty() }
        modello.mostra(StatoScanner.FERMO)
        assertEquals(0, coda().size)
    }

    @Test
    fun `se Play Services non riesce a scaricarlo si propone altro`() {
        val modello = AggiungiModello(app.dipendenze, SavedStateHandle()).aperto()
        scanner.pronto = false
        assertFalse(modello.scansionato(ScannerFinto.annullato))
        modello.mostra(StatoScanner.NON_PRONTO)
    }

    @Test
    fun `se lo scanner non c'e si dice perche`() {
        avvisato()
        val attesi = mapOf(
            Preparazione.NonSupportato to StatoScanner.NON_SUPPORTATO,
            Preparazione.NonPronto to StatoScanner.NON_PRONTO,
            Preparazione.NonRiuscita to StatoScanner.NON_RIUSCITO,
        )
        attesi.forEach { (guasto, stato) ->
            scanner.guasto = guasto
            val modello = AggiungiModello(app.dipendenze, SavedStateHandle())
            modello.scansiona()
            modello.apri { throw AssertionError("non si apre") }
            modello.mostra(stato)
            modello.chiudiScanner()
            modello.mostra(StatoScanner.FERMO)
        }
    }

    /** Con il tempo di [runTest], che salta le attese. */
    @Test
    fun `se Play Services non risponde si propone altro`() = runTest {
        avvisato()
        scanner.risposta = CompletableDeferred()
        val modello = AggiungiModello(app.dipendenze, SavedStateHandle())
        modello.scansiona()
        val lavoro = launch { modello.apriScanner(attivita) { throw AssertionError("non si apre") } }
        advanceTimeBy(14_999)
        assertTrue(lavoro.isActive)
        advanceTimeBy(2)
        assertFalse(lavoro.isActive)
        modello.mostra(StatoScanner.NON_PRONTO)
    }

    @Test
    fun `gli errori di ML Kit`() {
        fun da(codice: Int) = preparazioneDa(MlKitException("inventato", codice))
        assertEquals(Preparazione.NonSupportato, da(MlKitException.UNSUPPORTED))
        assertEquals(Preparazione.NonPronto, da(MlKitException.UNAVAILABLE))
        assertEquals(Preparazione.NonRiuscita, da(MlKitException.INTERNAL))
        assertEquals(Preparazione.NonRiuscita, preparazioneDa(IOException()))
    }

    @Test
    fun `senza PDF si dice, e un PDF vuoto o troppo grande si rifiuta`() {
        val modello = AggiungiModello(app.dipendenze, SavedStateHandle()).aperto()
        modello.finisce(ActivityResult(Activity.RESULT_OK, ScannerFinto.risultato(null)))
        modello.mostra(StatoScanner.NON_RIUSCITO)
        modello.chiudiScanner()
        modello.aperto().finisce(ScannerFinto.riuscito(scanner.pdf("")))
        modello.rifiuta(R.string.rifiutato_vuoto)
        val grande = scanner.pdf()
        RandomAccessFile(grande, "rw").use { it.setLength(FormatoFile.MASSIMO_DOCUMENTO + 1) }
        modello.aperto().finisce(ScannerFinto.riuscito(grande))
        modello.rifiuta(R.string.rifiutato_grande, 50)
        val sparito = scanner.pdf()
        modello.aperto()
        sparito.delete()
        modello.finisce(ScannerFinto.riuscito(sparito))
        modello.rifiuta(R.string.scansione_illeggibile)
        assertEquals(0, coda().size + copie().size)
    }

    private val cartella get() = File(app.noBackupFilesDir, "caricamenti")
    private fun senzaSpazio() = cartella.apply { deleteRecursively() }.writeText("al posto della cartella")

    /** Una scansione che non è entrata: il PDF c'è ancora. */
    private fun ferma(modello: AggiungiModello = AggiungiModello(app.dipendenze, SavedStateHandle())): ScansioneFerma {
        senzaSpazio()
        modello.aperto().scansionato(ScannerFinto.riuscito(scanner.pdf()))
        finche("ferma") { modello.stato.value.let { it.ferme.size == 1 && it.copio == 0 } }
        assertEquals(emptyList<String>() to listOf(SCANSIONE), scansioni() to tenute())
        return modello.stato.value.ferme.single()
    }

    @Test
    fun `senza spazio la scansione aspetta, e si riprova senza rifarla`() {
        val primo = AggiungiModello(app.dipendenze, SavedStateHandle())
        val ferma = ferma(primo)
        assertEquals(MotivoFerma.SPAZIO, ferma.motivo)
        assertEquals(emptyList<Any>(), primo.stato.value.rifiutati)
        // Ancora niente spazio: resta.
        primo.riprovaScansione(ferma)
        finche("di nuovo ferma") { primo.stato.value.let { it.ferme.size == 1 && it.copio == 0 } }
        runBlocking { scanner.svuota() } // Come quando se ne fa un'altra.
        assertEquals(listOf(SCANSIONE), tenute())
        // Uscire da Aggiungi per fare posto non la perde.
        cartella.delete()
        val dopo = AggiungiModello(app.dipendenze, SavedStateHandle())
        finche("ritrovata") { dopo.stato.value.ferme.size == 1 }
        val ultima = dopo.stato.value.ferme.single()
        dopo.riprovaScansione(ultima)
        dopo.riprovaScansione(ultima) // Un secondo tocco non fa nulla.
        finche("in coda") { dopo.stato.value.let { it.file.size == 1 && it.copio == 0 } }
        assertEquals(emptyList<Any>(), dopo.stato.value.rifiutati)
        assertEquals(SCANSIONE, coda().single().nome)
        assertEquals(0, tenute().size + dopo.stato.value.ferme.size)
        runBlocking { app.dipendenze.caricamenti.carica() }
        assertEquals("%PDF-1.7 tre pagine", String(finto.caricamenti.archivio.values.single().byte))
    }

    /** Con il telefono pieno non si potrebbe più creare. */
    @Test
    fun `F-ACQ-07 la cartella delle scansioni c'e dall'avvio`() = finche("cartella") { tenuta.isDirectory }

    @Test
    fun `F-ACQ-07 se la scansione non si puo mettere al sicuro non lo si promette`() {
        finche("cartella") { tenuta.isDirectory }
        tenuta.delete()
        tenuta.writeText("al posto della cartella")
        senzaSpazio()
        val modello = AggiungiModello(app.dipendenze, SavedStateHandle())
        modello.aperto().scansionato(ScannerFinto.riuscito(scanner.pdf()))
        finche("ferma") { modello.stato.value.let { it.ferme.size == 1 && it.copio == 0 } }
        val ferma = modello.stato.value.ferme.single()
        assertFalse(ferma.alSicuro)
        assertEquals(listOf("123.pdf"), scansioni())
        modello.togliScansione(ferma)
        finche("tolta") { scansioni().isEmpty() }
        tenuta.delete()
        assertTrue(ferma().alSicuro)
    }

    @Test
    fun `una scansione che aspetta si puo togliere`() {
        val modello = AggiungiModello(app.dipendenze, SavedStateHandle())
        modello.togliScansione(ferma(modello))
        finche("pulizia") { tenute().isEmpty() && modello.stato.value.ferme.isEmpty() }
    }

    /** Come [ScansioniFerme.mie], per chi è dentro adesso. */
    private fun ferme() = runBlocking { app.dipendenze.scansioniFerme.mie.first() }
    private fun rientra(io: Io, famiglia: Famiglia?) = runBlocking {
        val foresta = app.dipendenze.foresta
        foresta.esci(foresta.turno)
        finto.io = io
        finto.famiglia = famiglia
        foresta.accedi("token-inventato")
        foresta.aggiorna()
    }

    @Test
    fun `F-NUC-08 una scansione che aspetta non la vede chi entra dopo, e chi l'ha fatta la ritrova`() {
        val (io, nucleo) = finto.io to finto.famiglia
        for (famiglia in listOf(false, true)) {
            ferma()
            cartella.delete()
            entraUnAltro(famiglia)
            shadowOf(app.mainLooper).idle()
            assertEquals(0, ferme().size + coda().size + copie().size)
            assertEquals(listOf(SCANSIONE), tenute())
            rientra(io, nucleo)
            val modello = AggiungiModello(app.dipendenze, SavedStateHandle())
            finche("ritrovata") { modello.stato.value.ferme.size == 1 }
            modello.togliScansione(ferme().single())
            finche("tolta") { tenute().isEmpty() }
        }
    }

    @Test
    fun `F-ACQ-15 se Android chiude l'app mentre si fa posto la scansione si ritrova`() {
        ferma()
        app.riavvia()
        finche("letta") { app.dipendenze.scansioniFerme.let { runBlocking { it.controlla() }; true } }
        cartella.delete()
        entra()
        val modello = AggiungiModello(app.dipendenze, SavedStateHandle())
        finche("ritrovata") { modello.stato.value.ferme.size == 1 }
        val ritrovata = modello.stato.value.ferme.single()
        assertEquals(SCANSIONE to MotivoFerma.INTERROTTA, ritrovata.nome to ritrovata.motivo)
        modello.riprovaScansione(ritrovata)
        finche("in coda") { modello.stato.value.let { it.file.size == 1 && it.copio == 0 && it.ferme.isEmpty() } }
        assertEquals(emptyList<String>(), tenute())
        assertEquals(SCANSIONE, coda().single().nome)
    }

    @Test
    fun `F-ACQ-15 uccisa tra lo scanner e la coda la scansione si ritrova`() {
        val modello = AggiungiModello(app.dipendenze, SavedStateHandle()).aperto()
        app.ferma() // Da qui l'app non fa più nulla.
        modello.scansionato(ScannerFinto.riuscito(scanner.pdf()))
        assertEquals(emptyList<String>() to listOf(SCANSIONE), scansioni() to tenute())
        app.riavvia()
        entra()
        finche("ritrovata") { ferme().size == 1 }
    }

    @Test
    fun `le scansioni di chi non rientra si eliminano dopo 30 giorni`() {
        ferma()
        cartella.delete()
        fun passano(giorni: Long) {
            app.orologio = Clock.offset(app.orologio, Duration.ofDays(giorni))
            runBlocking { app.dipendenze.scansioniFerme.controlla() }
        }
        passano(60) // Sempre dentro.
        assertEquals(listOf(SCANSIONE), tenute())
        entraUnAltro()
        passano(29)
        assertEquals(listOf(SCANSIONE), tenute())
        passano(2)
        assertEquals(emptyList<String>(), tenute())
    }

    @Test
    fun `se la scansione non si legge ma c'e ancora, resta`() {
        val modello = AggiungiModello(app.dipendenze, SavedStateHandle()).aperto()
        val pdf = scanner.pdf()
        pdf.delete()
        pdf.mkdirs() // C'è, ma leggerla non riesce.
        modello.scansionato(ScannerFinto.riuscito(pdf))
        finche("ferma") { modello.stato.value.let { it.ferme.size == 1 && it.copio == 0 } }
        assertEquals(1, tenute().size)
    }

    /** Quattro app che non rispondono occupano tutti i thread riservati alle altre app. */
    @Test
    fun `F-ACQ-07 la scansione non aspetta le altre app`() {
        val libere = CountDownLatch(1)
        val bloccate = List(4) { app.dipendenze.operazioni.ambito.launch(Dispatchers.Default) { chiediAltraApp(Duration.ofMinutes(1)) { libere.await() } } }
        try {
            val pdf = scanner.pdf()
            val coda = Caricamenti(cartella, app.dipendenze.foresta, app.orologio, { true }, app.cifra, Duration.ofMillis(200)) {}
            // Una lettura più lenta della pazienza che si ha con le altre app.
            val lenta = Sorgente("a.pdf", null, pdf) {
                object : FilterInputStream(pdf.inputStream()) {
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        Thread.sleep(500)
                        return super.read(b, off, len)
                    }
                }
            }
            assertTrue(coda.prende(lenta) is EsitoCopia.Riuscita)
        } finally {
            libere.countDown()
            bloccate.forEach { it.cancel() }
        }
    }

    @Test
    fun `F-ACQ-13 una scansione nuova non conta insieme a quelle gia arrivate`() {
        val coda = codaCon()
        coda.prende(Sorgente("a.pdf", null) { "%PDF-a".byteInputStream() })
        runBlocking { coda.carica() }
        coda.prende(Sorgente("b.pdf", null) { "%PDF-b".byteInputStream() })
        assertEquals(listOf("b.pdf"), runBlocking { coda.file.first() }.map { it.nome })
    }

    /** Qualunque cosa impedisca di scrivere la voce: qui il Keystore. */
    @Test
    fun `se la voce non si scrive la scansione aspetta, e non tace`() {
        val modello = AggiungiModello(app.dipendenze, SavedStateHandle())
        app.cifra.guasta = true
        modello.aperto().scansionato(ScannerFinto.riuscito(scanner.pdf()))
        finche("ferma") { modello.stato.value.let { it.ferme.size == 1 && it.copio == 0 } }
        assertEquals(MotivoFerma.PROTEZIONE, modello.stato.value.ferme.single().motivo)
        assertEquals(listOf(SCANSIONE), tenute())
        assertEquals(0, coda().size + copie().size)
        app.cifra.guasta = false
        modello.riprovaScansione(modello.stato.value.ferme.single())
        finche("in coda") { modello.stato.value.let { it.file.size == 1 && it.copio == 0 } }
        assertEquals(0, tenute().size + modello.stato.value.ferme.size)
        runBlocking { app.dipendenze.caricamenti.carica() }
        assertEquals("%PDF-1.7 tre pagine", String(finto.caricamenti.archivio.values.single().byte))
    }

    private fun codaCon(orologio: Clock = Clock.systemUTC(), cifra: Cifra = app.cifra) =
        Caricamenti(cartella, app.dipendenze.foresta, orologio, { true }, cifra) {}
    private fun Caricamenti.prende(sorgente: Sorgente) =
        runBlocking { aggiungi(app.dipendenze.foresta.turno, nuovoUlid(), Origine.scanner, sorgente) }

    @Test
    fun `il PDF si sposta, e si copia solo se non si puo`() {
        val pdf = scanner.pdf()
        var letture = 0
        val spostato = codaCon().prende(Sorgente("a.pdf", null, pdf) { pdf.inputStream().also { letture++ } })
        assertTrue(spostato is EsitoCopia.Riuscita)
        assertEquals("solo per l'impronta", 1, letture)
        assertFalse(pdf.exists())
        assertEquals("%PDF-1.7 tre pagine", copie().single { it.name == "dati" }.readText())
        cartella.deleteRecursively()
        // Come tra due dischi: spostare non riesce, leggere sì.
        val altrove = File(scanner.cartella, "non-ce.pdf")
        assertTrue(codaCon().prende(Sorgente("b.pdf", null, altrove) { "%PDF-b".byteInputStream() }) is EsitoCopia.Riuscita)
        assertEquals("%PDF-b", copie().single { it.name == "dati" }.readText())
    }

    /** Leggere e spostare riesce anche con il telefono pieno; scrivere la voce no. */
    @Test
    fun `se lo spazio finisce prima di averlo in coda, il PDF resta al suo posto`() {
        val pdf = scanner.pdf()
        val pieno = object : Clock() {
            override fun getZone() = ZoneOffset.UTC
            override fun withZone(zona: ZoneId) = this
            override fun instant(): Instant {
                // La seconda volta che si chiede l'ora la cartella c'è, e la voce non ancora.
                cartella.listFiles().orEmpty().forEach { File(it, "voce.nuova").mkdir() }
                return app.orologio.instant()
            }
        }
        assertEquals(EsitoCopia.SenzaSpazio, codaCon(pieno).prende(Sorgente("a.pdf", null, pdf) { pdf.inputStream() }))
        assertEquals("%PDF-1.7 tre pagine", pdf.readText())
        assertEquals(emptyList<File>(), copie())
    }

    @Test
    fun `l'app uccisa mentre accoda la scansione non la perde in silenzio`() {
        val pdf = scanner.pdf()
        val scritte = mutableListOf<String>()
        val osserva = object : Cifra by app.cifra {
            override fun cifra(testo: String): ByteArray {
                // Uccisa fin qui: il PDF è ancora dov'era.
                assertTrue(pdf.exists())
                scritte += testo
                return app.cifra.cifra(testo)
            }
        }
        assertTrue(codaCon(cifra = osserva).prende(Sorgente("Scansione.pdf", null, pdf) { pdf.inputStream() }) is EsitoCopia.Riuscita)
        assertEquals(1, scritte.size) // Un passo solo: nessuna conferma da perdere.
        val dati = copie().single { it.name == "dati" }

        // Uccisa tra la voce e lo spostamento: si vede, e si può togliere.
        dati.renameTo(pdf)
        codaCon().let { dopo ->
            runBlocking { dopo.carica() }
            val rimasta = runBlocking { dopo.file.first() }.single()
            assertEquals(StatoCaricamento.FALLITO to CausaCaricamento.COPIA_ROVINATA, rimasta.stato to rimasta.causa)
        }

        // Uccisa dopo lo spostamento: parte da sola.
        cartella.deleteRecursively()
        codaCon().prende(Sorgente("Scansione.pdf", null, pdf) { pdf.inputStream() })
        codaCon().let { dopo ->
            assertEquals(StatoCaricamento.IN_ATTESA, runBlocking { dopo.file.first() }.single().stato)
            runBlocking { dopo.carica() }
        }
        assertEquals("%PDF-1.7 tre pagine", String(finto.caricamenti.archivio.values.single().byte))
    }

    @Test
    fun `la scansione e di chi ha toccato, non di chi entra dopo`() {
        for (famiglia in listOf(false, true)) {
            val modello = AggiungiModello(app.dipendenze, SavedStateHandle()).aperto()
            entraUnAltro(famiglia)
            shadowOf(app.mainLooper).idle()
            modello.scansionato(ScannerFinto.riuscito(scanner.pdf()))
            finche("fine") { modello.stato.value.copio == 0 }
            assertEquals(0, coda().size + copie().size + ferme().size)
            assertEquals("resta per chi l'ha fatta", listOf(SCANSIONE), tenute())
            tenuta.deleteRecursively()
        }
    }

    @Test
    fun `chi esce mentre lo scanner si prepara non lo vede aprirsi`() {
        avvisato()
        scanner.risposta = CompletableDeferred()
        val modello = AggiungiModello(app.dipendenze, SavedStateHandle())
        modello.scansiona()
        val lavoro = app.dipendenze.operazioni.ambito.launch { modello.apriScanner(attivita) { throw AssertionError("non si apre") } }
        entraUnAltro()
        scanner.risposta.complete(Unit)
        finche("fine") { lavoro.isCompleted }
        assertFalse(lavoro.isCancelled)
        modello.mostra(StatoScanner.FERMO)
    }

    @Test
    fun `l'app uccisa con lo scanner aperto lo tiene solo per la stessa persona nello stesso nucleo`() {
        val salvato = SavedStateHandle()
        AggiungiModello(app.dipendenze, salvato).aperto()
        val valori = salvato.keys().map { salvato.get<Any>(it).toString() }.toSet()
        val utente = app.dipendenze.foresta.utente.value!!
        assertEquals("solo identificativi", setOf(utente.utenteId, utente.famigliaId), valori)

        app.riavvia() // Nessuno ha ancora letto il deposito.
        AggiungiModello(app.dipendenze, salvato.dopoLaMorte()).finisce(ScannerFinto.riuscito(scanner.pdf()))
        assertEquals(1, coda().size)

        for (famiglia in listOf(true, false)) {
            app.riavvia()
            entra()
            entraUnAltro(famiglia)
            shadowOf(app.mainLooper).idle()
            val prima = copie().count { it.name == "dati" }
            val modello = AggiungiModello(app.dipendenze, salvato.dopoLaMorte())
            modello.scansionato(ScannerFinto.riuscito(scanner.pdf()))
            finche("fine") { modello.stato.value.copio == 0 }
            assertEquals(0, coda().size + ferme().size)
            assertEquals(prima, copie().count { it.name == "dati" })
        }
    }

    @Test
    fun `un risultato che nessuno ha chiesto non si aggiunge`() {
        AggiungiModello(app.dipendenze, SavedStateHandle()).finisce(ScannerFinto.riuscito(scanner.pdf()))
        assertEquals(0, coda().size)
    }

    @Test
    fun `si prende solo il PDF nella cartella dello scanner`() {
        val vero = ScannerGoogle(app)
        fun esito(indirizzo: String) = vero.esito(ActivityResult(Activity.RESULT_OK, ScannerFinto.risultato(Uri.parse(indirizzo))))
        val pdf = scanner.pdf()
        val buono = Uri.fromFile(pdf)
        assertEquals(pdf.canonicalFile, (esito("$buono") as EsitoScansione.Pdf).file)
        // Il menu Condividi continua a rifiutarlo.
        assertEquals(emptyList<Uri>(), app.accettabili(listOf(buono)))
        val privato = File(app.filesDir, "privato.pdf").apply { writeText("%PDF-") }
        listOf(
            Uri.fromFile(privato).toString(),
            "$buono".replace("123.pdf", "../../files/privato.pdf"),
            "$buono".replace("123.pdf", "123.jpg"),
            "content://com.example.altra/123.pdf",
            "https://example.com/123.pdf",
        ).forEach { assertEquals(it, EsitoScansione.NonRiuscita, esito(it)) }
        assertEquals(EsitoScansione.NonRiuscita, vero.esito(ActivityResult(Activity.RESULT_OK, null)))
        assertEquals(EsitoScansione.Annullata, vero.esito(ActivityResult(Activity.RESULT_CANCELED, null)))
        val nonAperto = Intent().putExtra(StartIntentSenderForResult.EXTRA_SEND_INTENT_EXCEPTION, IntentSender.SendIntentException())
        assertEquals(EsitoScansione.NonRiuscita, vero.esito(ActivityResult(Activity.RESULT_CANCELED, nonAperto)))
    }

    @Test
    fun `le copie dimenticate si eliminano, quella appena consegnata no`() = runBlocking {
        val vero = ScannerGoogle(app) { app.orologio }
        val adesso = app.orologio.millis()
        val ora = ScannerGoogle.ATTESA.toMillis()
        scanner.pdf(nome = "vecchia.pdf").setLastModified(adesso - ora - 1_000)
        scanner.pdf(nome = "nuova.pdf").setLastModified(adesso - ora + 1_000)
        vero.svuota(soloVecchie = true)
        assertEquals(listOf("nuova.pdf"), scansioni())
        val pdf = (vero.esito(ScannerFinto.riuscito(scanner.pdf())) as EsitoScansione.Pdf).file
        vero.svuota()
        assertEquals(listOf("123.pdf"), scansioni())
        vero.elimina(pdf)
        assertEquals(emptyList<String>(), scansioni())
    }

    @Test
    fun `l'app che riparte non tocca le scansioni recenti`() {
        app.ferma()
        val adesso = app.orologio.millis()
        scanner.pdf(nome = "vecchia.pdf").setLastModified(adesso - ScannerGoogle.ATTESA.toMillis() - 1_000)
        scanner.pdf(nome = "recente.pdf") // Può essere un risultato in arrivo.
        app.riavvia()
        finche("pulizia all'avvio") { scanner.pulizie > 0 }
        assertEquals(listOf("recente.pdf"), scansioni())
    }

    @Test
    fun `prima di aprire lo scanner si tolgono le copie rimaste`() {
        scanner.pdf()
        val vero = ScannerGoogle(app) { app.orologio }
        val lavoro = app.dipendenze.operazioni.ambito.launch { vero.prepara(attivita) }
        finche("pulizia") { scansioni().isEmpty() }
        lavoro.cancel()
    }

    @Test
    fun `ML Kit non parte da solo con l'app`() {
        val tutti = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PROVIDERS).providers.orEmpty().map { it.name }
        assertTrue(tutti.isNotEmpty())
        assertEquals(emptyList<String>(), tutti.filter { "mlkit" in it.lowercase() })
    }

    @Test
    fun `chi esce non lascia scansioni`() {
        scanner.pdf()
        val foresta = app.dipendenze.foresta
        shadowOf(app.mainLooper).idle()
        assertEquals(1, scansioni().size)
        runBlocking { foresta.esci(foresta.turno) }
        finche("pulizia") { scansioni().isEmpty() }
    }

    // Da qui, con le schermate vere.

    private fun aspetta(testo: String) = finche(testo) {
        compose.onAllNodes(hasText(testo, substring = true)).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }

    private fun tocca(testo: String) {
        val pulsante = (hasText(testo, substring = true) or hasContentDescription(testo)) and hasClickAction() and isEnabled()
        finche(testo) { compose.onAllNodes(pulsante).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
        compose.onNode(pulsante).performClick()
    }

    private fun quanti(cerca: SemanticsMatcher) = compose.onAllNodes(cerca).fetchSemanticsNodes(atLeastOneRootRequired = false).size

    /** Un fotogramma alla volta, con l'orologio di Compose fermo. */
    private fun ripeti(condizione: () -> Boolean) = finche("fotogramma") {
        compose.mainClock.advanceTimeByFrame()
        condizione()
    }

    private fun apriAggiungi() {
        app.dipendenze.verso.value = Verso.Aggiungi
        schermo = Robolectric.buildActivity(MainActivity::class.java).setup()
        aspetta("Scansiona un documento")
    }

    private var ultima: ShadowActivity.IntentSenderRequest? = null

    /** Il codice con cui Android restituirà il risultato. */
    private fun scannerAperto(): Int {
        val davanti = shadowOf(schermo!!.get())
        val prima = ultima
        finche("scanner") {
            compose.waitForIdle()
            davanti.lastIntentSenderRequest.let { it != null && it !== prima }
        }
        return davanti.lastIntentSenderRequest.also { ultima = it }.requestCode
    }

    private fun torna(codice: Int, risultato: ActivityResult) =
        schermo!!.get().activityResultRegistry.dispatchResult(codice, risultato.resultCode, risultato.data)

    @Test
    fun `dal tocco alla coda, con l'avviso`() {
        apriAggiungi()
        tocca("Scansiona un documento")
        aspetta("Lo scanner è di Google.")
        assertEquals(0, scanner.aperture)
        tocca("Continua")
        torna(scannerAperto(), ScannerFinto.riuscito(scanner.pdf()))
        aspetta("Scansione 2026-12-24.pdf")
        assertEquals(1, coda().size)
        tocca("Scansiona un documento") // Ora senza avviso.
        torna(scannerAperto(), ScannerFinto.annullato)
        assertEquals(1, coda().size)
    }

    @Test
    fun `chi torna indietro e riapre subito Aggiungi puo scansionare`() {
        avvisato()
        apriAggiungi()
        compose.mainClock.autoAdvance = false
        tocca("Indietro")
        ripeti { quanti(hasText("Scansiona un documento")) == 1 && quanti(hasContentDescription("Aggiungi")) == 1 }
        compose.onNode(hasContentDescription("Aggiungi") and hasClickAction()).performClick()
        // Per un attimo ci sono tutte e due: quella che se ne va e la nuova.
        ripeti { quanti(hasText("Scansiona un documento")) == 2 }
        compose.mainClock.autoAdvance = true
        finche("una sola") { quanti(hasText("Scansiona un documento")) == 1 }
        tocca("Scansiona un documento")
        torna(scannerAperto(), ScannerFinto.riuscito(scanner.pdf()))
        aspetta("Scansione 2026-12-24.pdf")
    }

    @Test
    fun `senza scanner Foto o file apre la scelta dei file`() {
        avvisato()
        scanner.guasto = Preparazione.NonSupportato
        apriAggiungi()
        tocca("Scansiona un documento")
        aspetta("Serve più memoria")
        val pulsanti = compose.onAllNodes(hasText("Foto o file") and hasClickAction())
        pulsanti[pulsanti.fetchSemanticsNodes().size - 1].performClick()
        val davanti = shadowOf(schermo!!.get())
        finche("scelta") {
            compose.waitForIdle()
            davanti.nextStartedActivityForResult?.intent?.action == Intent.ACTION_OPEN_DOCUMENT
        }
    }

    private companion object {
        const val SCANSIONE = "Scansione 2026-12-24.pdf"
    }
}
