package app.foresta.famiglia

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.foresta.contratto.models.Categoria
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.DatiEstratti
import app.foresta.contratto.models.Elaborazione
import app.foresta.contratto.models.ErroreElaborazione
import app.foresta.contratto.models.Origine
import app.foresta.contratto.models.Ruolo
import app.foresta.contratto.models.StatoContenuto
import app.foresta.contratto.models.TipoDocumento
import app.foresta.dati.Turno
import app.foresta.design.TemaForesta
import app.foresta.famiglia.BackendFinto.Companion.membro
import app.foresta.famiglia.BackendFinto.Companion.ulid
import java.io.File
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Come [PercorsoCompletoTest], per consultare e correggere i contenuti. */
@RunWith(AndroidJUnit4::class)
class PercorsoArchivioTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()
    private val backend = BackendFinto()
    private val bozze = BozzeFinte()
    private val sara = membro('S', "Sara", Colore.sole, Ruolo.membro)
    private val giulia = membro('G', "Giulia", Colore.petalo)
    private val marco = membro('M', "Marco", Colore.germoglio)

    @After
    fun chiudi() = backend.close()

    private fun adesso() = OffsetDateTime.now(ZoneOffset.UTC)

    /** Come le anteprime di design: tutto inventato. */
    private fun archivio() {
        backend.conFamiglia(sara, giulia, marco)
        val c = backend.contenuti
        c.aggiungi("Certificato sportivo", aree = setOf("area-salute"), persone = setOf(giulia.id), quando = adesso().minusDays(22))
        c.aggiungi("Pagella primo periodo", aree = setOf("area-scuola"), persone = setOf(giulia.id), quando = adesso().minusDays(6))
        c.aggiungi("Dentista, da ricordare", Categoria.nota, persone = setOf(giulia.id), autore = sara, quando = adesso().minusDays(1))
        c.aggiungi("Bolletta della luce", aree = setOf("area-bollette", "area-casa"), autore = sara, quando = adesso().minusHours(9)) {
            copy(
                tipoDocumento = TipoDocumento.bolletta,
                riassunto = "Energia elettrica di novembre, consumo in linea con il mese prima.",
                dataDocumento = LocalDate.of(2026, 12, 10),
                datiEstratti = DatiEstratti(
                    "Fornitore Energia", 8_430, "EUR", LocalDate.of(2026, 12, 28), LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30),
                ),
            )
        }
        c.aggiungi("Ricetta del pediatra", stato = StatoContenuto.in_elaborazione, aree = setOf("area-salute"), quando = adesso().minusHours(8))
        c.aggiungi("Foto scontrino", Categoria.immagine, StatoContenuto.errore, quando = adesso().minusHours(7)) {
            copy(elaborazione = Elaborazione(false, null, null, ErroreElaborazione.file_illeggibile))
        }
        c.aggiungi(
            "Circolare gita scolastica",
            aree = setOf("area-scuola"),
            quando = adesso().minusHours(6),
            domande = listOf(
                DomandaFinta(
                    "personeIds",
                    "Per chi è?",
                    OpzioneFinta("Giulia", listOf(giulia.id)),
                    OpzioneFinta("Marco", listOf(marco.id)),
                    OpzioneFinta("Tutta la famiglia", emptyList()),
                ),
            ),
        )
    }

    private fun apri(scala: Float = 1f): Dipendenze {
        val dipendenze = Dipendenze(backend.foresta(DepositoFinto("refresh")), GoogleFinto(), bozze, compose.activity.application)
        compose.activity.mostraSempre {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scala)) {
                TemaForesta { Radice(dipendenze) }
            }
        }
        aspetta("Ciao, Ema")
        return dipendenze
    }

    private fun quanti(cerca: SemanticsMatcher) = compose.onAllNodes(cerca).fetchSemanticsNodes().size
    private fun aspetta(cerca: SemanticsMatcher) = compose.waitUntil(LIMITE) { quanti(cerca) > 0 }
    private fun aspetta(testo: String) = aspetta(hasText(testo))
    private fun sparisce(testo: String) = compose.waitUntil(LIMITE) { quanti(hasText(testo)) == 0 }

    /** Porta in vista, anche dentro un elenco che compone solo ciò che si vede. */
    private fun cerca(testo: String) {
        aspetta(hasScrollToNodeAction() or hasText(testo))
        compose.waitUntil(LIMITE) {
            if (quanti(hasText(testo)) == 0 && quanti(hasScrollToNodeAction()) > 0) {
                // Finché l'elenco non è arrivato non c'è nulla da raggiungere.
                val _ = runCatching { compose.onAllNodes(hasScrollToNodeAction())[0].performScrollToNode(hasText(testo)) }
            }
            quanti(hasText(testo)) > 0
        }
    }

    private fun tocca(testo: String) {
        cerca(testo)
        val nodo = compose.onAllNodes(hasText(testo) and hasClickAction() and isEnabled())
        compose.waitUntil(LIMITE) { nodo.fetchSemanticsNodes().isNotEmpty() }
        val _ = runCatching { nodo[0].performScrollTo() } // Fallisce se non c'è nulla da scorrere.
        nodo[0].performClick()
    }

    private fun premi(descrizione: String) {
        aspetta(hasContentDescription(descrizione) and hasClickAction())
        compose.onNode(hasContentDescription(descrizione) and hasClickAction()).performClick()
    }

    private fun conferma(testo: String) {
        val pulsante = hasText(testo) and hasAnyAncestor(isDialog()) and isEnabled()
        aspetta(pulsante)
        compose.onNode(pulsante).performClick()
    }

    private fun scrivi(etichetta: String, testo: String) {
        aspetta(hasText(etichetta) and hasSetTextAction())
        val campo = compose.onNode(hasText(etichetta) and hasSetTextAction())
        campo.performTextClearance()
        campo.performTextInput(testo)
    }

    private fun fotografa(nome: String) {
        compose.waitForIdle()
        val cartella = cartellaSchermate(compose.activity)
        val immagine = compose.onRoot().captureToImage().asAndroidBitmap()
        File(cartella, "$nome.png").outputStream().use { immagine.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun daHomeAlDettaglioECorrezione() { // F-CAT-03, F-CAT-05, F-SEZ-01, F-SEZ-04
        archivio()
        apri()
        aspetta("Per chi è?")
        fotografa("A-Home")
        tocca("Giulia")
        aspetta("Risposta salvata")
        sparisce("Per chi è?")
        assertEquals(setOf(giulia.id), backend.contenuti.tutti.single { it.titolo == "Circolare gita scolastica" }.personeIds)

        tocca("Archivio")
        aspetta("Persone")
        aspetta("Aree")
        fotografa("A-Archivio")
        tocca("Giulia")
        aspetta("Tutto 4")
        fotografa("A-Sezione")
        tocca("Scuola")
        sparisce("Certificato sportivo")
        aspetta("Pagella primo periodo")

        tocca("Archivio")
        tocca("Bolletta della luce")
        aspetta("Cosa ho letto")
        compose.onNode(hasContentDescription("Importo, 84 euro e 30")).assertExists()
        fotografa("A-Dettaglio")
        tocca("Correggi")
        scrivi("Importo", "1.084,5")
        fotografa("A-Correggi")
        tocca("Salva")
        cerca("Cosa ho letto")
        aspetta(hasContentDescription("Importo, 1084 euro e 50"))
        val corretta = backend.contenuti.tutti.single { it.titolo == "Bolletta della luce" }
        assertEquals(108_450L, corretta.datiEstratti.importoCentesimi)
        assertEquals("solo il campo cambiato vale come corretto", listOf("importoCentesimi"), corretta.campiCorretti)
    }

    @Test
    fun daFuoriSiApreSoloCioCheHaChiestoChiEDentro() { // F-ACQ-10, F-SIC-01
        archivio()
        val dipendenze = apri()
        val id = backend.contenuti.tutti.single { it.titolo == "Bolletta della luce" }.id
        fun verso(mio: Turno) {
            dipendenze.verso.value = Verso.Contenuto(mio, id)
            compose.waitUntil(LIMITE) { dipendenze.verso.value == null }
            compose.waitForIdle()
        }
        verso(backend.foresta(DepositoFinto(null)).turno) // Di chi c'era prima.
        compose.onNodeWithText("Ciao, Ema").assertExists()
        verso(dipendenze.foresta.turno)
        aspetta("Cosa ho letto")
    }

    @Test
    fun unaNotaScrittaEUnaIncollata() { // F-ACQ-04, F-ACQ-05, F-ACQ-14
        archivio()
        apri()
        premi("Aggiungi")
        aspetta("Scrivi nota")
        fotografa("A-Aggiungi")
        tocca("Scrivi nota")
        scrivi("Testo", "Il dentista ha spostato Giulia\nPortare la lastra vecchia.")
        tocca("Giulia")
        fotografa("A-Nota")
        tocca("Salva la nota")
        aspetta("Appena aggiunti")
        aspetta("Il dentista ha spostato Giulia")
        aspetta("In attesa di lettura")
        val creata = backend.contenuti.tutti.last()
        assertEquals(Origine.scritta, creata.origine)
        assertEquals(setOf(giulia.id), creata.personeIds)

        // Android dà gli appunti solo alla finestra attiva, e una sua finestra può passarci davanti per un momento.
        val appunti = compose.activity.getSystemService(ClipboardManager::class.java)
        compose.waitUntil(LIMITE) {
            compose.runOnUiThread {
                appunti.setPrimaryClip(ClipData.newPlainText("", "Codice del cancello: inventato"))
                compose.activity.hasWindowFocus() && appunti.primaryClip != null
            }
        }
        tocca("Incolla")
        aspetta(hasText("Codice del cancello: inventato", substring = true))
        tocca("Salva la nota")
        sparisce("Salva la nota")
        assertEquals("Codice del cancello: inventato", backend.contenuti.tutti.last().testo)
        assertEquals(Origine.incolla, backend.contenuti.tutti.last().origine)
        compose.waitUntil(LIMITE) { bozze.scritte.isEmpty() }
    }

    @Test
    fun laNotaDiChiEsceNonPassaAChiEntra() { // F-ACQ-05, F-NUC-08
        archivio()
        val dipendenze = apri()
        premi("Aggiungi")
        tocca("Scrivi nota")
        scrivi("Testo", "Segreto di Ema")
        compose.waitUntil(LIMITE) { bozze.scritte.isNotEmpty() }
        val lente = CountDownLatch(1)
        bozze.lente = lente
        val iniziate = bozze.iniziate.get()
        tocca("Salva la nota")
        compose.waitUntil(LIMITE) { bozze.iniziate.get() > iniziate }

        dipendenze.operazioni.ambito.launch { dipendenze.foresta.esci(dipendenze.foresta.turno) }
        aspetta("Accedi con Google")
        backend.io = backend.io.copy(utenteId = ulid('W'), email = "sara@example.com")
        conferma("Chiudi") // "Modifica interrotta": a chi esce si dice subito.
        tocca("Accedi con Google")
        aspetta("Ciao, Ema")
        lente.countDown()
        // Le bozze si leggono e si scrivono in ordine: qui si scrive solo dopo che quella di prima è passata.
        premi("Aggiungi")
        tocca("Scrivi nota")
        aspetta("Salva la nota")
        compose.onNodeWithText("Segreto di Ema").assertDoesNotExist()
        scrivi("Testo", "Nota di Sara")
        tocca("Salva la nota")
        sparisce("Salva la nota")
        assertEquals(listOf("Nota di Sara"), backend.contenuti.tutti.mapNotNull { it.testo }.filter { "Segreto" in it || "Sara" in it })
        assertEquals(listOf("nota-" + ulid('U')), bozze.scritte.keys.toList())
        assertTrue(bozze.scritte.values.single().contains("Segreto di Ema"))
    }

    @Test
    fun unImportoInDubbioSiConfermaDaCorreggi() { // F-CAT-03, F-CAT-05
        archivio()
        val id = backend.contenuti.aggiungi(
            "Ricevuta della palestra",
            persone = setOf(marco.id),
            domande = listOf(DomandaFinta("importoCentesimi", "Sono 45 euro?")),
        ) { copy(datiEstratti = datiEstratti.copy(importoCentesimi = 4_500, valuta = "EUR")) }.id
        apri()
        tocca("Archivio")
        tocca("Ricevuta della palestra")
        aspetta("Cosa ho letto")
        tocca("Correggi")
        tocca("Va bene così")
        aspetta(hasText("Va bene così") and isOn())
        fotografa("A-CorreggiConferma")
        val lente = CountDownLatch(1)
        backend.modifiche = lente
        tocca("Salva")
        // Mentre parte non si cambia nulla: ciò che si vede è ciò che arriva.
        compose.waitUntil(LIMITE) { backend.inAttesa > 0 && quanti(hasSetTextAction()) == 0 }
        compose.onNodeWithText("Va bene così").assertIsNotEnabled()
        fotografa("A-CorreggiBloccata")
        lente.countDown()
        sparisce("Va bene così")
        assertEquals(listOf("importoCentesimi"), backend.contenuti.di(id).campiCorretti)
    }

    @Test
    fun unaDataNonPropostaSiScriveDaCorreggi() { // F-CAT-03, F-CAT-05
        archivio()
        val id = backend.contenuti.aggiungi(
            "Verbale di assemblea",
            domande = listOf(
                DomandaFinta(
                    "dataDocumento",
                    "Di quando è?",
                    OpzioneFinta("3 dicembre", listOf("2026-12-03")),
                    OpzioneFinta("12 marzo", listOf("2026-03-12")),
                ),
            ),
        ) { copy(dataDocumento = LocalDate.of(2026, 12, 3)) }.id
        apri()
        aspetta("Di quando è?")
        fotografa("A-HomeAltraData")
        tocca("Un’altra data")
        aspetta("Titolo")
        // Il campo della domanda è il primo.
        val campi = listOf("Data del documento", "Titolo").map { compose.onNodeWithText(it).fetchSemanticsNode().boundsInRoot.top }
        assertTrue("$campi", campi[0] < campi[1])
        tocca("Data del documento")
        val giorno = hasText("15 dicembre 2026", substring = true) and hasAnyAncestor(isDialog()) and hasClickAction()
        aspetta(giorno)
        compose.onNode(giorno).performClick()
        conferma("Scegli")
        tocca("Salva")
        aspetta("Ciao, Ema")
        sparisce("Di quando è?")
        val corretto = backend.contenuti.di(id)
        assertEquals(LocalDate.of(2026, 12, 15), corretto.dataDocumento)
        assertEquals(StatoContenuto.pronto, corretto.stato)
    }

    @Test
    fun eliminareAnnullareESvuotare() { // F-ELI-01, F-ELI-02, F-ELI-03, F-ELI-05
        archivio()
        apri()
        tocca("Archivio")
        tocca("Bolletta della luce")
        tocca("Sposta nel cestino")
        conferma("Sposta nel cestino")
        aspetta("Spostato nel cestino")
        sparisce("Bolletta della luce")
        fotografa("A-Eliminato")
        tocca("Annulla")
        cerca("Bolletta della luce")
        assertTrue(backend.contenuti.tutti.none { it.eliminatoIl != null })

        tocca("Bolletta della luce")
        tocca("Sposta nel cestino")
        conferma("Sposta nel cestino")
        aspetta("Spostato nel cestino")
        tocca("Home")
        premi("Impostazioni")
        tocca("Cestino")
        aspetta("Eliminato da te, 30 giorni rimasti")
        fotografa("A-Cestino")
        tocca("Bolletta della luce")
        aspetta("È nel cestino")
        compose.onNodeWithText("Correggi").assertDoesNotExist()
        fotografa("A-DettaglioCestino")
        premi("Indietro")
        premi("Ripristina Bolletta della luce")
        aspetta("Il cestino è vuoto")
        backend.contenuti.elimina(backend.contenuti.tutti.first().id)
        premi("Indietro")
        tocca("Cestino")
        tocca("Svuota adesso")
        conferma("Svuota adesso")
        aspetta("Il cestino è vuoto")
        assertEquals(6, backend.contenuti.tutti.size)
    }

    @Test
    fun cercareConTestoEFiltri() { // F-SEZ-03
        archivio()
        apri()
        tocca("Archivio")
        tocca("Cerca documenti e note")
        aspetta("Scrivi almeno due lettere, oppure scegli un filtro.")
        scrivi("Che cosa cerchi?", "energia novembre")
        aspetta("Bolletta della luce")
        fotografa("A-Ricerca")
        scrivi("Che cosa cerchi?", "assicurazione")
        aspetta("Non trovo nulla")
        scrivi("Che cosa cerchi?", "")
        tocca("Filtri")
        aspetta("Dal")
        fotografa("A-Filtri")
        tocca("Sara")
        cerca("Non trovo nulla")
        tocca("Giulia")
        cerca("Dentista, da ricordare")
        tocca("Togli i filtri")
        tocca("Chiudi i filtri")
        cerca("Scrivi almeno due lettere, oppure scegli un filtro.")
    }

    @Test
    fun ilTestoDiUnFileIllegibileSiRiprova() { // F-CAT-06
        archivio()
        apri()
        tocca("Archivio")
        tocca("Foto scontrino")
        aspetta("Non l’ho letto")
        fotografa("A-Errore")
        tocca("Riprova")
        aspetta("In attesa di lettura")
        assertEquals(StatoContenuto.in_elaborazione, backend.contenuti.tutti.single { it.titolo == "Foto scontrino" }.stato)
    }

    /** Un emulatore appena acceso cambia configurazione, e Android ricrea l'activity di prova. */
    @Test
    fun seLActivityVieneRicreataSiRestaDovEravamo() {
        archivio()
        apri()
        tocca("Archivio")
        aspetta("Persone")
        compose.activityRule.scenario.recreate()
        tocca("Bolletta della luce")
        aspetta("Sposta nel cestino")
    }

    @Test
    fun conIlTestoRaddoppiatoSiArrivaOvunque() {
        archivio()
        apri(scala = 2f)
        aspetta("Per chi è?")
        fotografa("A-Home-200")
        tocca("Archivio")
        aspetta("Persone")
        fotografa("A-Archivio-200")
        tocca("Bolletta della luce")
        aspetta("Sposta nel cestino")
        fotografa("A-Dettaglio-200")
        tocca("Correggi")
        aspetta("Salva")
        fotografa("A-Correggi-200")
        premi("Indietro")
        premi("Indietro")
        premi("Aggiungi")
        tocca("Scrivi nota")
        aspetta("Salva la nota")
        fotografa("A-Nota-200")
    }
}
