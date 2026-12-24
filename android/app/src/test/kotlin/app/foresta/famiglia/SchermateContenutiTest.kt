package app.foresta.famiglia

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.foresta.contratto.models.Categoria
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.Conteggi
import app.foresta.contratto.models.Contenuto
import app.foresta.contratto.models.ContenutoSintesi
import app.foresta.contratto.models.DatiEstratti
import app.foresta.contratto.models.Elaborazione
import app.foresta.contratto.models.ErroreElaborazione
import app.foresta.contratto.models.StatoContenuto
import app.foresta.contratto.models.TipoDocumento
import app.foresta.dati.Dati
import app.foresta.dati.ErroreForesta
import app.foresta.dati.FiltroContenuti
import app.foresta.dati.Lettura
import app.foresta.famiglia.BackendFinto.Companion.membro
import app.foresta.famiglia.BackendFinto.Companion.ulid
import app.foresta.famiglia.archivio.Archivio
import app.foresta.famiglia.archivio.ArchivioContenuto
import app.foresta.famiglia.archivio.FiltriRicerca
import app.foresta.famiglia.archivio.Raccolta
import app.foresta.famiglia.archivio.Ricerca
import app.foresta.famiglia.archivio.RicercaContenuto
import app.foresta.famiglia.archivio.Sezione
import app.foresta.famiglia.archivio.SezioneContenuto
import app.foresta.famiglia.archivio.VersoArchivio
import app.foresta.famiglia.comuni.Nota
import app.foresta.famiglia.comuni.Pillola
import app.foresta.famiglia.comuni.PilloleMultiple
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.contenuti.Cestino
import app.foresta.famiglia.contenuti.CestinoContenuto
import app.foresta.famiglia.contenuti.Correggi
import app.foresta.famiglia.contenuti.CorreggiCampi
import app.foresta.famiglia.contenuti.CorreggiModello
import app.foresta.famiglia.contenuti.Dettaglio
import app.foresta.famiglia.contenuti.DettaglioContenuto
import app.foresta.famiglia.contenuti.ErroriCorreggi
import app.foresta.famiglia.contenuti.ScriviNotaContenuto
import app.foresta.famiglia.contenuti.StatoElenco
import app.foresta.famiglia.contenuti.StatoNota
import app.foresta.famiglia.contenuti.causa
import app.foresta.famiglia.contenuti.moduloDi
import app.foresta.famiglia.contenuti.risposta
import app.foresta.famiglia.contenuti.sintesi
import app.foresta.famiglia.nucleo.Aggiungi
import app.foresta.famiglia.nucleo.AggiungiContenuto
import app.foresta.famiglia.nucleo.Home
import app.foresta.famiglia.nucleo.HomeContenuto
import app.foresta.famiglia.nucleo.VersoHome
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import app.foresta.famiglia.contenuti.PannelloVerifica
import androidx.compose.ui.semantics.SemanticsProperties
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Come [SchermateTest], per i contenuti. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(qualifiers = "w360dp-h4000dp-mdpi")
class SchermateContenutiTest(private val scala: Float) {
    @get:Rule
    val compose = createComposeRule()

    private val fermo = StatoAzione()
    private val giulia = membro('G', "Giulia", Colore.petalo)
    private val finto = BackendFinto().also { it.close() }.conFamiglia(giulia)
    private val dati = Dati(
        finto.io,
        finto.famiglia,
        Conteggi(mapOf("area-casa" to 1), mapOf(giulia.id to 1), 2, 1, 1),
        Instant.parse("2026-12-24T09:00:00Z"),
    )
    private val lettura = Lettura(dati)
    private val domanda = DomandaFinta(
        "personeIds",
        "Per chi è questa circolare?",
        OpzioneFinta("Giulia", listOf(giulia.id)),
        OpzioneFinta("Per tutta la famiglia", emptyList()),
    )
    private val incerto = finto.contenuti.aggiungi("Circolare della scuola", domande = listOf(domanda))
    private val pronto = finto.contenuti.aggiungi("Bolletta della luce di dicembre", persone = setOf(giulia.id, ulid('X')), aree = setOf("area-casa")) {
        copy(
            tipoDocumento = TipoDocumento.bolletta,
            riassunto = "Consumi di novembre e dicembre.",
            dataDocumento = LocalDate.of(2026, 12, 1),
            datiEstratti = DatiEstratti("Energia inventata", 8_430, "EUR", LocalDate.of(2027, 1, 15), LocalDate.of(2026, 11, 1), LocalDate.of(2026, 12, 31)),
        )
    }
    private val nota = finto.contenuti.aggiungi("Chiamare l'idraulico", Categoria.nota)
    private val inLettura = finto.contenuti.aggiungi("Pagella", stato = StatoContenuto.in_elaborazione)
    private val inArrivo = finto.contenuti.aggiungi("Contratto", stato = StatoContenuto.in_caricamento)
    private val fallito = finto.contenuti.aggiungi("Foto mossa", stato = StatoContenuto.errore) {
        copy(elaborazione = Elaborazione(null, null, ErroreElaborazione.file_illeggibile))
    }
    private val eliminato = finto.contenuti.aggiungi("Volantino") {
        copy(
            eliminatoDa = creatoDa,
            eliminatoIl = OffsetDateTime.now(ZoneOffset.UTC),
            cancellazioneIl = OffsetDateTime.now(ZoneOffset.UTC).plusDays(30),
        )
    }
    private val rete = ErroreForesta.ReteAssente(IOException())
    private val vuoto = StatoElenco(FiltroContenuti(), emptyList())
    private val pieno = StatoElenco(FiltroContenuti(), listOf(incerto, pronto, nota, inLettura, inArrivo, fallito).map { it.sintesi() }, "altre")

    private fun verifica(schermata: @Composable () -> Unit) = compose.verifica(scala, schermata)
    private fun c(testo: String) = compose.onNodeWithText(testo, substring = true).assertExists()
    private fun nonC(testo: String) = compose.onNodeWithText(testo, substring = true).assertDoesNotExist()

    @Composable
    private fun CasaCon(incerti: StatoElenco, arrivi: StatoElenco, risposto: ContenutoSintesi? = null, azione: StatoAzione = fermo) =
        HomeContenuto(lettura, incerti, arrivi, risposto, azione, VersoHome({}, {}, {}, {}, {}, {}, {}), { _, _ -> }, {})

    @Test
    fun `F-CAT-03 Home con la domanda e gli ultimi arrivi`() {
        verifica { CasaCon(StatoElenco(FiltroContenuti(), listOf(incerto.sintesi())), pieno) }
        c("Per chi è questa circolare?")
        c("Per tutta la famiglia")
        c("Pagella")
    }

    @Test
    fun `Home dopo una risposta, con un avviso`() =
        verifica { CasaCon(vuoto, pieno, incerto.sintesi(), StatoAzione(avviso = R.string.errore_versione)) }

    @Test
    fun `Home senza rete dice la causa e si riprova`() {
        verifica { CasaCon(StatoElenco(FiltroContenuti(), errore = rete), StatoElenco(FiltroContenuti(), errore = rete)) }
        compose.onNodeWithText("Riprova").assert(hasClickAction())
    }

    @Test
    fun `Home senza rete tiene le voci di prima`() {
        verifica { CasaCon(vuoto, pieno.copy(errore = rete, lettiAlle = Instant.parse("2026-12-24T09:00:00Z"))) }
        c("Pagella")
    }

    private fun archivio(elenco: StatoElenco): @Composable () -> Unit =
        { ArchivioContenuto(lettura, elenco, VersoArchivio({}, {}, {}, {}, {}, {}, {}), {}, {}) }

    @Test
    fun `F-SEZ-01 Archivio`() {
        verifica(archivio(pieno))
        listOf("Giulia", "Casa", "Note", "Pagella").forEach { assertTrue(it, compose.onAllNodes(hasText(it, substring = true)).fetchSemanticsNodes().isNotEmpty()) }
    }

    @Test
    fun `Archivio vuoto`() = verifica(archivio(vuoto))

    @Test
    fun `Archivio, la pagina dopo non arriva`() = verifica(archivio(pieno.copy(erroreAltre = rete)))

    private fun sezione(raccolta: Raccolta, elenco: StatoElenco): @Composable () -> Unit =
        { SezioneContenuto(raccolta, lettura, elenco, "", { _, _ -> }, {}, {}, {}, {}, {}, {}) }

    @Test
    fun `F-SEZ-02 Sezione di una persona`() = verifica(sezione(Raccolta.Persona(giulia.id), pieno))

    @Test
    fun `F-SEZ-02 Sezione di un'area vuota`() = verifica(sezione(Raccolta.DiArea("area-casa"), vuoto))

    @Test
    fun `F-SEZ-05 Sezione delle note`() = verifica(sezione(Raccolta.Note, pieno))

    @Test
    fun `F-SEZ-03 Ricerca con filtri`() {
        val filtri = FiltriRicerca(TipoDocumento.bolletta, giulia.id, "area-casa", LocalDate.of(2027, 1, 1), LocalDate.of(2026, 1, 1))
        verifica { RicercaContenuto(TextFieldState("luce"), filtri, lettura, vuoto, {}, {}, {}, {}, {}) }
        compose.onNodeWithText("Filtri", substring = true).performClick()
        c("Chiudi i filtri")
    }

    @Test
    fun `F-SEZ-03 Ricerca con risultati`() =
        verifica { RicercaContenuto(TextFieldState("luce"), FiltriRicerca(), lettura, pieno, {}, {}, {}, {}, {}) }

    private fun dettaglio(contenuto: Contenuto, anteprima: Boolean = false, azione: StatoAzione = fermo): @Composable () -> Unit = {
        val immagine = if (anteprima) Bitmap.createBitmap(10, 14, Bitmap.Config.ARGB_8888).asImageBitmap() else null
        DettaglioContenuto(contenuto, immagine, dati.famiglia!!, azione, {}, {}, {}, {}, {}, {}, {})
    }

    @Test
    fun `F-SEZ-04 Dettaglio pronto`() {
        verifica(dettaglio(pronto, anteprima = true, StatoAzione(avviso = R.string.nessuna_app)))
        listOf("Energia inventata", "Persona rimossa", "Correggi").forEach { c(it) }
        compose.onNodeWithContentDescription("84 euro e 30", substring = true).assertExists()
        compose.onNodeWithContentDescription("Anteprima", substring = true).assertExists()
    }

    @Test
    fun `F-CAT-03 Dettaglio da verificare`() {
        verifica(dettaglio(incerto))
        c("Per chi è questa circolare?")
    }

    @Test
    fun `F-CAT-03 una domanda senza risposte pronte si corregge`() {
        val aperta = finto.contenuti.aggiungi("Ricevuta", domande = listOf(DomandaFinta("scadenza", "Quando scade?")))
        verifica(dettaglio(aperta))
        assertEquals(2, compose.onAllNodes(hasText("Correggi")).fetchSemanticsNodes().size)
    }

    @Test
    fun `F-ACQ-14 Dettaglio in elaborazione`() {
        verifica(dettaglio(inLettura))
        c("Sposta nel cestino")
    }

    @Test
    fun `F-ACQ-14 Dettaglio di una lettura rinviata`() = verifica(
        dettaglio(inLettura.copy(elaborazione = Elaborazione(null, OffsetDateTime.now(ZoneOffset.UTC).plusHours(9), null))),
    )

    @Test
    fun `F-ACQ-14 Dettaglio in caricamento si puo solo annullare`() {
        verifica(dettaglio(inArrivo))
        listOf("Correggi", "Condividi", "Sposta nel cestino").forEach { nonC(it) }
        c("Annulla l")
    }

    @Test
    fun `F-ACQ-14 Dettaglio in errore`() {
        verifica(dettaglio(fallito))
        compose.onNodeWithText("Riprova").assert(hasClickAction())
    }

    @Test
    fun `F-ELI-02 Dettaglio dal cestino`() {
        verifica(dettaglio(eliminato))
        c("Ripristina")
        listOf("Correggi", "Sposta nel cestino").forEach { nonC(it) }
    }

    @Test
    fun `F-ACQ-05 Dettaglio di una nota`() = verifica(dettaglio(nota))

    @Test
    fun `F-ELI-01 eliminare chiede conferma`() {
        var eliminati = 0
        compose.mostra(scala) {
            DettaglioContenuto(pronto, null, dati.famiglia!!, fermo, {}, {}, {}, {}, {}, { eliminati++ }, {})
        }
        compose.onNodeWithText("Sposta nel cestino").performClick()
        assertEquals(0, eliminati)
        compose.onAllNodes(hasText("Sposta nel cestino") and hasClickAction()).onLast().performClick()
        assertEquals(1, eliminati)
    }

    @Test
    fun `F-CAT-05 Correggi`() {
        val foresta = finto.foresta(DepositoFinto(null))
        val contesto = RuntimeEnvironment.getApplication()
        val dipendenze = Dipendenze(foresta, GoogleFinto(), BozzeFinte(), contesto)
        val errori = ErroriCorreggi(R.string.errore_titolo_vuoto, null, R.string.errore_1000, R.string.errore_200, R.string.errore_importo, R.string.errore_periodo)
        val modello = CorreggiModello(foresta, dipendenze.operazioni, dipendenze.bozze, incerto.id)
        verifica { Column { CorreggiCampi(modello, pronto, moduloDi(pronto), errori, dati.famiglia!!) } }
    }

    @Test
    fun `F-ACQ-05 Nota`() = verifica {
        ScriviNotaContenuto(
            TextFieldState(), StatoNota(true, setOf(giulia.id)), dati.famiglia!!, StatoAzione(avviso = R.string.errore_nota_vuota),
            {}, {}, {}, {}, {},
        )
    }

    @Test
    fun `F-ACQ-05 mentre la nota parte non si cambia nulla`() {
        verifica {
            ScriviNotaContenuto(
                TextFieldState("Visita"), StatoNota(true, setOf(giulia.id)), dati.famiglia!!, StatoAzione(inCorso = true), {}, {}, {}, {}, {},
            )
        }
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        listOf("Giulia", "Casa").forEach { compose.onNodeWithText(it).assertIsNotEnabled() }
    }

    @Test
    fun `F-CAT-05 mentre la correzione parte non si cambia nulla`() {
        val foresta = finto.foresta(DepositoFinto(null))
        val dipendenze = Dipendenze(foresta, GoogleFinto(), BozzeFinte(), RuntimeEnvironment.getApplication())
        val modello = CorreggiModello(foresta, dipendenze.operazioni, dipendenze.bozze, incerto.id)
        val base = finto.contenuti.aggiungi("Ricevuta", domande = listOf(DomandaFinta("importoCentesimi", "È giusto?")))
        val modulo = moduloDi(base)
        verifica { Column { CorreggiCampi(modello, base, modulo, ErroriCorreggi(), dati.famiglia!!, bloccati = true) } }
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        compose.onAllNodes(isToggleable() and isEnabled()).assertCountEquals(0)
        compose.onNode(hasText("Bolletta") and isSelectable()).assertIsNotEnabled()
        compose.onAllNodes(isSelectable() and isEnabled()).assertCountEquals(0)
        listOf("Scadenza", "Inizio del periodo", "Fine del periodo", "Data del documento").forEach {
            compose.onNode(hasText(it) and hasClickAction()).assertIsNotEnabled()
        }
    }

    @Test
    fun `le pillole che vanno a capo non si toccano`() {
        val nomi = listOf("Per tutta la famiglia", "Solo per chi va a scuola")
        verifica { PilloleMultiple(nomi.map { Pillola(it, false) {} }, Modifier.width(100.dp * scala)) }
        val (sopra, sotto) = nomi.map { compose.onNodeWithText(it).fetchSemanticsNode().boundsInRoot }
        assertTrue("$sopra $sotto", sotto.top - sopra.bottom >= with(compose.density) { 8.dp.toPx() } - 1)
    }

    @Test
    fun `F-CAT-03 mentre la risposta parte le altre sono spente`() {
        verifica(dettaglio(incerto, azione = StatoAzione(inCorso = true)))
        listOf("Giulia", "Per tutta la famiglia").forEach { compose.onNodeWithText(it).assertIsNotEnabled() }
    }

    @Test
    fun `F-CAT-03 dopo quattro proposte c'e sempre un'altra risposta`() {
        val altre = mapOf(
            "scadenza" to "Un’altra data", "dataDocumento" to "Un’altra data", "importoCentesimi" to "Un altro importo",
            "personeIds" to "Altro", "areeIds" to "Un’altra area",
        )
        val proposte = listOf("Giovedì 3 dicembre 2026", "12 marzo 2026", "Altro ancora", "Nessuna di queste persone")
        val voci = altre.mapValues { (campo, _) ->
            finto.contenuti.aggiungi("Verbale", domande = listOf(DomandaFinta(campo, "Qual è?", *proposte.map { OpzioneFinta(it, emptyList()) }.toTypedArray()))).sintesi()
        }
        var campo by mutableStateOf("scadenza")
        val risposte = mutableListOf<String>()
        var corretti = 0
        verifica { PannelloVerifica(voci.getValue(campo), fermo, { risposte += it }, { corretti++ }, {}) }
        compose.fotografa("Verifica-$scala")
        altre.forEach { (chiave, testo) ->
            campo = chiave
            val comandi = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().map { it.config[SemanticsProperties.Text].single().text }
            assertEquals(proposte + testo + "Apri", comandi) // Nell'ordine in cui li legge TalkBack.
            compose.onNodeWithText(testo).performClick()
        }
        assertEquals(altre.size, corretti)
        assertEquals(emptyList<String>(), risposte)
    }

    @Test
    fun `F-CAT-03 una domanda su un campo sconosciuto porta a Correggi`() {
        val nuova = finto.contenuti.aggiungi("Garanzia", domande = listOf(DomandaFinta("garanzia", "Quanto dura?", OpzioneFinta("Due anni", listOf("2")))))
        var corretti = 0
        verifica { DettaglioContenuto(nuova, null, dati.famiglia!!, fermo, {}, { corretti++ }, {}, {}, {}, {}, {}) }
        c("Quanto dura?")
        nonC("Due anni")
        compose.onAllNodes(hasText("Correggi")).onFirst().performClick()
        assertEquals(1, corretti)
    }

    @Test
    fun `F-CAT-05 si puo dire che un campo in dubbio e giusto vuoto`() {
        val foresta = finto.foresta(DepositoFinto(null))
        val dipendenze = Dipendenze(foresta, GoogleFinto(), BozzeFinte(), RuntimeEnvironment.getApplication())
        val modello = CorreggiModello(foresta, dipendenze.operazioni, dipendenze.bozze, incerto.id)
        val nomi = mapOf(
            "scadenza" to "Nessuna scadenza", "dataDocumento" to "Nessuna data", "importoCentesimi" to "Nessun importo",
            "personeIds" to "Per tutta la famiglia", "areeIds" to "Nessuna area",
        )
        val basi = nomi.mapValues { finto.contenuti.aggiungi("Ricevuta", domande = listOf(DomandaFinta(it.key, "È giusto?"))) }
        var campo by mutableStateOf("scadenza")
        verifica {
            val base = basi.getValue(campo)
            Column { CorreggiCampi(modello, base, moduloDi(base), ErroriCorreggi(), dati.famiglia!!) }
        }
        nomi.forEach { (chiave, nome) ->
            campo = chiave
            compose.onNode(hasText(nome) and isToggleable()).assertIsOff()
        }
    }

    @Test
    fun `F-ELI-03 Cestino`() {
        var svuotato = 0
        val voci = StatoElenco(FiltroContenuti(cestino = true), listOf(eliminato.sintesi()))
        verifica { CestinoContenuto(lettura, voci, fermo, {}, {}, {}, { svuotato++ }, {}, {}) }
        compose.onNodeWithText("Svuota adesso").performClick()
        assertEquals(0, svuotato)
        compose.onAllNodes(hasText("Svuota", substring = true) and hasClickAction()).onLast().performClick()
        assertEquals(1, svuotato)
    }

    @Test
    fun `Cestino vuoto`() {
        verifica { CestinoContenuto(lettura, vuoto, fermo, {}, {}, {}, {}, {}, {}) }
        nonC("Svuota")
    }

    @Test
    fun `F-ACQ-14 Aggiungi con gli ultimi miei`() {
        verifica { AggiungiContenuto(lettura, pieno, {}, {}, {}, {}) }
        c("Pagella")
        listOf("Scansiona", "Scegli un file").forEach { nonC(it) }
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "scala {0}")
        fun scale() = listOf(1f, 2f)
    }
}
