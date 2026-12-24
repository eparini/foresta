package app.foresta.famiglia

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import android.os.Bundle
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult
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
import app.foresta.dati.FormatoFile
import app.foresta.dati.StatoCaricamento
import app.foresta.famiglia.caricamento.EsitoScansione
import app.foresta.famiglia.caricamento.FabbricaLavori
import app.foresta.famiglia.caricamento.Preparazione
import app.foresta.famiglia.caricamento.ScannerGoogle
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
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
    private fun copie() = File(app.noBackupFilesDir, "caricamenti").walk().filter { it.isFile }.toList()
    private fun scansioni() = scanner.cartella.list().orEmpty().toList()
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

    /** Il PDF dello scanner si elimina per ultimo: allora la coda ha già tutto quello che avrà. */
    private fun AggiungiModello.finisce(risultato: ActivityResult) {
        scansionato(risultato)
        finche("pulizia") { scansioni().isEmpty() }
    }

    private fun SavedStateHandle.dopoLaMorte() = SavedStateHandle(keys().associateWith { get<Any>(it) })

    @Test
    fun `le pagine diventano un PDF nella coda, e la copia dello scanner non resta`() {
        val modello = AggiungiModello(app.dipendenze, SavedStateHandle()).aperto()
        assertTrue(modello.scansionato(ScannerFinto.riuscito(scanner.pdf())))
        finche("coda") { scansioni().isEmpty() }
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

    @Test
    fun `senza spazio si dice, e non resta nulla`() {
        File(app.noBackupFilesDir, "caricamenti").apply { deleteRecursively() }.writeText("al posto della cartella")
        val modello = AggiungiModello(app.dipendenze, SavedStateHandle()).aperto()
        modello.finisce(ScannerFinto.riuscito(scanner.pdf()))
        modello.rifiuta(R.string.rifiutato_spazio)
    }

    @Test
    fun `la scansione e di chi ha toccato, non di chi entra dopo`() {
        for (famiglia in listOf(false, true)) {
            val modello = AggiungiModello(app.dipendenze, SavedStateHandle()).aperto()
            entraUnAltro(famiglia)
            shadowOf(app.mainLooper).idle()
            modello.finisce(ScannerFinto.riuscito(scanner.pdf()))
            assertEquals(0, coda().size + copie().size)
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
            AggiungiModello(app.dipendenze, salvato.dopoLaMorte()).finisce(ScannerFinto.riuscito(scanner.pdf()))
            assertEquals(0, coda().size)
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
    fun `dal rientro dopo che Android ha chiuso l'app`() {
        avvisato()
        apriAggiungi()
        tocca("Scansiona un documento")
        val codice = scannerAperto()
        val stato = Bundle()
        schermo!!.pause().stop().saveInstanceState(stato).destroy()
        app.riavvia()
        schermo = Robolectric.buildActivity(MainActivity::class.java).create(stato).start().restoreInstanceState(stato)
        torna(codice, ScannerFinto.riuscito(scanner.pdf()))
        schermo!!.postCreate(stato).resume().visible()
        aspetta("Scansione 2026-12-24.pdf")
        assertEquals(1, coda().size)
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
}
