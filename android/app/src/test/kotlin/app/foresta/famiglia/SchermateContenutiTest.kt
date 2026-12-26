package app.foresta.famiglia

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import app.foresta.contratto.models.Autore
import app.foresta.contratto.models.Briefing
import app.foresta.contratto.models.Categoria
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.Conteggi
import app.foresta.contratto.models.Contenuto
import app.foresta.contratto.models.ContenutoSintesi
import app.foresta.contratto.models.DatiEstratti
import app.foresta.contratto.models.DecisioneDaPrendere
import app.foresta.contratto.models.Elaborazione
import app.foresta.contratto.models.ErroreElaborazione
import app.foresta.contratto.models.Novita
import app.foresta.contratto.models.StatoContenuto
import app.foresta.contratto.models.StatoPagamento
import app.foresta.contratto.models.TipoDocumento
import app.foresta.contratto.models.TipoVoce
import app.foresta.contratto.models.VoceCalendario
import app.foresta.dati.BriefingLetto
import app.foresta.dati.CausaCaricamento
import app.foresta.dati.Dati
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Fermo
import app.foresta.dati.FileInCarico
import app.foresta.dati.FiltroContenuti
import app.foresta.dati.Foresta
import app.foresta.dati.Lettura
import app.foresta.dati.Mancanti
import app.foresta.dati.StatoCaricamento
import app.foresta.dati.Utente
import app.foresta.famiglia.BackendFinto.Companion.membro
import app.foresta.famiglia.BackendFinto.Companion.ulid
import app.foresta.famiglia.archivio.Archivio
import app.foresta.famiglia.archivio.ArchivioContenuto
import app.foresta.famiglia.archivio.ArchivioNovitaContenuto
import app.foresta.famiglia.archivio.FiltriRicerca
import app.foresta.famiglia.archivio.Raccolta
import app.foresta.famiglia.archivio.Ricerca
import app.foresta.famiglia.archivio.RicercaContenuto
import app.foresta.famiglia.archivio.Sezione
import app.foresta.famiglia.archivio.SezioneContenuto
import app.foresta.famiglia.archivio.VersoArchivio
import app.foresta.famiglia.caricamento.AzioniCarico
import app.foresta.famiglia.caricamento.AzioniScanner
import app.foresta.famiglia.caricamento.FinestraScanner
import app.foresta.famiglia.caricamento.Impedimento
import app.foresta.famiglia.caricamento.MotivoFerma
import app.foresta.famiglia.caricamento.PannelloCondividi
import app.foresta.famiglia.caricamento.Rifiutato
import app.foresta.famiglia.caricamento.ScansioneFerma
import app.foresta.famiglia.caricamento.StatoCondividi
import app.foresta.famiglia.caricamento.StatoScanner
import app.foresta.famiglia.comuni.Letto
import app.foresta.famiglia.comuni.Nota
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.comuni.Pillola
import app.foresta.famiglia.comuni.PilloleMultiple
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.contenuti.Bozze
import app.foresta.famiglia.contenuti.Cestino
import app.foresta.famiglia.contenuti.CestinoContenuto
import app.foresta.famiglia.contenuti.Correggi
import app.foresta.famiglia.contenuti.CorreggiCampi
import app.foresta.famiglia.contenuti.CorreggiModello
import app.foresta.famiglia.contenuti.Dettaglio
import app.foresta.famiglia.contenuti.DettaglioContenuto
import app.foresta.famiglia.contenuti.ErroriCorreggi
import app.foresta.famiglia.contenuti.NotaModello
import app.foresta.famiglia.contenuti.PannelloVerifica
import app.foresta.famiglia.contenuti.ScriviNota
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
import app.foresta.famiglia.nucleo.InvitoNotifiche
import app.foresta.famiglia.nucleo.StatoAggiungi
import app.foresta.famiglia.nucleo.VersoHome
import app.foresta.famiglia.proposte.EsitoProposta
import app.foresta.famiglia.proposte.Proposta
import app.foresta.famiglia.proposte.ProposteContenuto
import app.foresta.famiglia.proposte.Scelta
import app.foresta.famiglia.proposte.StatoProposte
import app.foresta.famiglia.proposte.VersoProposte
import app.foresta.famiglia.proposte.proposta
import app.foresta.famiglia.registrazione.Fase
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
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
        copy(elaborazione = Elaborazione(false, null, null, ErroreElaborazione.file_illeggibile))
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

    /** Scritto, o letto da TalkBack. */
    private fun detto(testo: String) = hasText(testo, substring = true) or hasContentDescription(testo, substring = true)
    private val natale = LocalDate.of(2026, 12, 25)

    /** Un briefing con tutto: le decisioni sono dei contenuti dati. */
    private fun briefing(vararg daVerificare: Contenuto, cambia: Briefing.() -> Briefing = { this }) = letto(
        Briefing(
            natale, OffsetDateTime.now(ZoneOffset.UTC), null, daVerificare.map { DecisioneDaPrendere(contenuto = it.sintesi()) }, 0,
            listOf(evento), listOf(bolletta), listOf(Novita(Autore(giulia.id, "Giulia"), 3, setOf("area-casa"), null, natale)),
        ).cambia(),
    )
    private fun letto(briefing: Briefing) = Letto(BriefingLetto(briefing, Instant.parse("2026-12-25T09:00:00Z")))
    private val evento = VoceCalendario(
        TipoVoce.evento, ulid('V'), "Pranzo dai nonni", natale, "12:30", null, null, false, null, null, null, false, emptySet(), emptySet(),
    )
    private val bolletta = VoceCalendario(
        TipoVoce.pagamento, ulid('W'), "Bolletta della luce", natale.plusDays(3), null, null, null, false, 8_430, "EUR", StatoPagamento.da_pagare,
        false, emptySet(), setOf("area-casa"),
    )
    private val senzaVoci: Briefing.() -> Briefing = { copy(agenda = emptyList(), pagamenti = emptyList(), novita = emptyList()) }

    @Composable
    private fun CasaCon(
        stato: Letto<BriefingLetto>,
        risposto: ContenutoSintesi? = null,
        azione: StatoAzione = fermo,
        invito: InvitoNotifiche? = null,
        decise: StatoProposte = StatoProposte(),
        lettura: Lettura = this.lettura,
    ) = HomeContenuto(
        lettura, stato, risposto, azione, VersoHome({}, {}, {}, {}, {}, {}, nessuna, {}, {}, {}), { _, _ -> }, {}, natale, invito, decise,
    ) { ProposteContenuto(it, decise, fermo, null, { _, _ -> }, {}, {}, nessuna) }
    private val nessuna = VersoProposte({}, {}, null)

    @Test
    fun `F-HOM-02 Home con la domanda, l'agenda, i pagamenti e le novità`() {
        verifica { CasaCon(briefing(incerto)) }
        compose.fotografa("H-Briefing-$scala")
        val ordine = listOf("Per chi è questa circolare?", "Pranzo dai nonni", "Bolletta della luce", "Giulia ha aggiunto 3 contenuti")
            .map { compose.onNode(detto(it)).fetchSemanticsNode().boundsInRoot.top }
        assertEquals(ordine.sorted(), ordine)
        compose.onNode(hasContentDescription("Bolletta della luce, scade lunedì 28, 84 euro e 30")).assert(hasClickAction())
        compose.onNode(hasContentDescription("Pranzo dai nonni, oggi, tutta la famiglia, alle 12.30")).assert(hasClickAction())
        nonC("niente da segnalare")
        c("Ciao, Ema")
        c("Chiedi a Foresta")
    }

    @Test
    fun `F-HOM-02 chi è stato rimosso non diventa tutta la famiglia`() {
        val rimossa = ulid('R')
        val agenda = listOf(
            evento.copy(personeIds = setOf(rimossa)),
            evento.copy(titolo = "Recita", personeIds = setOf(giulia.id, rimossa)),
            evento.copy(titolo = "Cena", personeIds = finto.famiglia!!.membri.map { it.id }.toSet()),
        )
        verifica { CasaCon(briefing { copy(agenda = agenda, pagamenti = listOf(bolletta.copy(personeIds = setOf(rimossa)))) }) }
        listOf(
            "Pranzo dai nonni, oggi, Persona rimossa, alle 12.30", "Recita, oggi, Giulia e Persona rimossa, alle 12.30",
            "Cena, oggi, tutta la famiglia, alle 12.30", "Bolletta della luce, scade lunedì 28, Persona rimossa, 84 euro e 30",
        ).forEach { compose.onNode(hasContentDescription(it)).assertExists() }
    }

    @Test
    fun `F-HOM-02 una decisione alla volta, le altre in coda`() {
        val altro = finto.contenuti.aggiungi("Modulo", domande = listOf(DomandaFinta("areeIds", "Di quale area?")))
        verifica { CasaCon(briefing(incerto, altro) { copy(altreDecisioni = 2) }) }
        c("Per chi è questa circolare?")
        nonC("Di quale area?")
        c("1 altro da verificare")
        c("Poi ce ne sono altre 2 da confermare") // Oltre a quelle elencate.
    }

    @Test
    fun `F-HOM-02 un importo in un'altra valuta non diventa euro`() {
        verifica { CasaCon(briefing { copy(pagamenti = listOf(bolletta.copy(valuta = "CHF"))) }) }
        compose.onNode(hasContentDescription("Bolletta della luce, scade lunedì 28, 84 CHF e 30")).assertExists()
        compose.onNode(hasText("84,30\u00A0CHF"), useUnmergedTree = true).assertExists()
    }

    @Test
    fun `F-HOM-06 senza nulla lo dice in una riga`() {
        verifica { CasaCon(briefing(cambia = senzaVoci)) }
        compose.fotografa("H-Niente-$scala")
        c("Oggi non c’è niente da segnalare")
    }

    @Test
    fun `F-HOM-04 senza rete e senza briefing un messaggio solo, anche se la famiglia è di prima`() {
        verifica { CasaCon(Letto(errore = rete), lettura = lettura.copy(errore = rete)) }
        c("Non riesco a leggere i dati")
        nonC("Sei offline")
    }

    @Test
    fun `F-HOM-04 un briefing di ieri lo dice, e non mostra ciò che è passato`() {
        verifica {
            CasaCon(briefing { copy(giorno = natale.minusDays(1), introduzione = "Ieri era ieri", agenda = listOf(evento.copy(giorno = natale.minusDays(1), titolo = "Passato"), evento)) }.copy(errore = rete))
        }
        compose.fotografa("H-Vecchio-$scala")
        c("Questo briefing è di ieri")
        c("Sei offline")
        compose.onNode(detto("Pranzo dai nonni, oggi")).assertExists()
        compose.onNode(detto("Passato")).assertDoesNotExist()
        nonC("Ieri era ieri")
    }

    @Test
    fun `F-HOM-01 l'introduzione del modello è solo testo`() {
        verifica { CasaCon(briefing { copy(introduzione = "Giornata\npiena: https://esempio.invalid  **tocca**") }) }
        val frase = compose.onNodeWithText("Giornata piena: https://esempio.invalid **tocca**")
        frase.assert(hasClickAction().not())
        val stili = frase.fetchSemanticsNode().config[SemanticsProperties.Text].single()
        assertTrue(stili.getLinkAnnotations(0, stili.length).isEmpty())
    }

    @Test
    fun `F-HOM-05 una proposta si decide dalla home, e l'esito resta sopra la prossima decisione`() {
        val evento = finto.voci.aggiungiEvento("Recita", natale.plusDays(3), da = incerto)
        val stato = briefing { copy(decisioni = listOf(DecisioneDaPrendere(evento = evento), DecisioneDaPrendere(contenuto = incerto.sintesi()))) }
        var decise by mutableStateOf(StatoProposte())
        verifica { CasaCon(stato, decise = decise) }
        compose.fotografa("H-Proposta-$scala")
        c("Recita, lunedì 28")
        nonC("Per chi è questa circolare?")
        val proposta = stato.dati!!.briefing.decisioni[0].proposta() as Proposta.DiEvento
        decise = StatoProposte(EsitoProposta.Mia(proposta, Scelta.CALENDARIO), setOf(proposta.versione))
        compose.waitForIdle()
        c("aggiunto al calendario")
        c("Per chi è questa circolare?")
        nonC("Recita, lunedì 28")
    }

    @Test
    fun `F-NOT-05 le notifiche si chiedono dal briefing, senza decisioni in sospeso`() {
        var scelte = ""
        val invito = InvitoNotifiche({ scelte += "attiva " }, { scelte += "no" })
        var stato by mutableStateOf(briefing())
        verifica { CasaCon(stato, invito = invito) }
        compose.fotografa("H-Notifiche-$scala")
        compose.onNodeWithText("Attiva").performClick()
        compose.onNodeWithText("Non ora").performClick()
        assertEquals("attiva no", scelte)
        stato = briefing(incerto)
        compose.waitForIdle()
        nonC("Non ora")
    }

    @Test
    fun `Home dopo una risposta, con un avviso`() =
        verifica { CasaCon(briefing(cambia = senzaVoci), incerto.sintesi(), StatoAzione(avviso = R.string.errore_versione)) }

    @Test
    fun `Home senza rete dice la causa e si riprova`() {
        verifica { CasaCon(Letto(errore = rete)) }
        compose.onNodeWithText("Riprova").assert(hasClickAction())
        c("Chiedi a Foresta")
    }

    private fun archivio(elenco: StatoElenco, lettura: Lettura = this.lettura): @Composable () -> Unit =
        { ArchivioContenuto(lettura, elenco, VersoArchivio({}, {}, {}, {}, {}, {}, {}, {}), {}, {}) }

    @Test
    fun `F-SEZ-01 Archivio`() {
        verifica(archivio(pieno))
        listOf("Giulia", "Casa", "Note", "Pagella").forEach { assertTrue(it, compose.onAllNodes(hasText(it, substring = true)).fetchSemanticsNodes().isNotEmpty()) }
    }

    @Test
    fun `F-HOM-02 le novità di chi non è più in famiglia`() {
        val filtro = FiltroContenuti(autoreId = ulid('Z'), aggiuntiDal = natale.minusDays(1))
        verifica { ArchivioNovitaContenuto(lettura, pieno.copy(filtro = filtro), natale, {}, {}, {}, {}) }
        c("Aggiunti da qualcuno, da ieri")
        nonC(ulid('Z'))
    }

    @Test
    fun `F-ACQ-05 gli appunti si leggono solo quando la finestra è attiva`() {
        RuntimeEnvironment.getApplication().getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("", "Codice inventato"))
        var attiva by mutableStateOf(false)
        val finestra = object : WindowInfo {
            override val isWindowFocused get() = attiva
        }
        val foresta = finto.foresta(DepositoFinto())
        val operazioni = Operazioni(foresta)
        val modello = NotaModello(foresta, operazioni, Bozze(BozzeFinte(), operazioni.ambito))
        compose.mostra(scala) {
            CompositionLocalProvider(LocalWindowInfo provides finestra) { ScriviNota(modello, lettura, incolla = true) {} }
        }
        compose.waitUntil(LIMITE) { modello.stato.value.pronta }
        compose.waitForIdle()
        assertEquals("", modello.testo.text.toString())
        nonC("Negli appunti non")
        compose.runOnIdle { attiva = true }
        compose.waitForIdle()
        assertEquals("Codice inventato", modello.testo.text.toString())
    }

    @Test
    fun `Archivio vuoto`() = verifica(archivio(vuoto))

    @Test
    fun `Archivio, la pagina dopo non arriva`() = verifica(archivio(pieno.copy(erroreAltre = rete)))

    private fun sezione(raccolta: Raccolta, elenco: StatoElenco, lettura: Lettura = this.lettura): @Composable () -> Unit =
        { SezioneContenuto(raccolta, lettura, elenco, "", { _, _ -> }, {}, {}, {}, {}, {}, {}) }

    @Test
    fun `F-SEZ-01 F-SEZ-02 F-SEZ-03 senza rete l'avviso c'è se si vede qualcosa di prima, e una volta sola`() {
        val senzaRete = lettura.copy(errore = rete)
        val manca = pieno.copy(voci = null, cursore = null, errore = rete)
        var quale by mutableStateOf(0)
        var elenco by mutableStateOf(manca)
        compose.mostra(scala) {
            when (quale) {
                0 -> archivio(elenco, senzaRete)()
                1 -> sezione(Raccolta.Note, elenco, senzaRete)()
                2 -> sezione(Raccolta.DaVerificare, elenco, senzaRete)()
                else -> RicercaContenuto(TextFieldState("luce"), FiltriRicerca(), senzaRete, elenco, {}, {}, {}, {}, {})
            }
        }
        repeat(4) {
            quale = it
            elenco = manca
            compose.waitForIdle()
            c("Non riesco a leggere i dati")
            if (it < 2) c("Sei offline") else nonC("Sei offline") // Persone, aree e conteggi sono di prima.
            elenco = pieno // Restano i dati, con il loro avviso.
            compose.waitForIdle()
            nonC("Non riesco a leggere i dati")
            c("Sei offline")
        }
    }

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

    @Test
    fun `F-SEZ-03 TalkBack dice quanti risultati ci sono, senza spostare nulla`() {
        val due = pieno.copy(voci = pieno.voci!!.take(2), cursore = null)
        var elenco by mutableStateOf(due.copy(voci = null, inCorso = true))
        verifica { RicercaContenuto(TextFieldState("luce"), FiltriRicerca(), lettura, elenco, {}, {}, {}, {}, {}) }
        val annuncio = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        fun detto(testo: String, inizio: Boolean = false) = compose.onAllNodes(annuncio and hasContentDescription(testo, substring = inizio)).fetchSemanticsNodes().size
        fun filtri() = compose.onNodeWithText("Filtri").fetchSemanticsNode().boundsInRoot
        val dove = filtri()
        assertEquals("mentre cerca", 0, detto("Trovat", true))
        listOf(due to "Trovati 2 contenuti", due.copy(voci = due.voci!!.take(1)) to "Trovato 1 contenuto", due.copy(cursore = "poi") to "Trovati almeno 2 contenuti")
            .forEach { (stato, testo) ->
                elenco = stato
                compose.waitForIdle()
                assertEquals(testo, 1, detto(testo))
            }
        elenco = vuoto
        compose.waitForIdle()
        assertEquals("lo dice già la schermata", 0, detto("Trovat", true))
        assertEquals(dove, filtri())
    }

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
        dettaglio(inLettura.copy(elaborazione = Elaborazione(false, null, OffsetDateTime.now(ZoneOffset.UTC).plusHours(9), null))),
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
        val dipendenze = finto.segui(Dipendenze(foresta, GoogleFinto(), BozzeFinte(), contesto))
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
        val dipendenze = finto.segui(Dipendenze(foresta, GoogleFinto(), BozzeFinte(), RuntimeEnvironment.getApplication()))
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
        val dipendenze = finto.segui(Dipendenze(foresta, GoogleFinto(), BozzeFinte(), RuntimeEnvironment.getApplication()))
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
        verifica { AggiungiContenuto(lettura, pieno, StatoAggiungi(), {}, {}, {}, {}, {}, AzioniCarico({}, {}, {}, {}), fermi) }
        c("Pagella")
        listOf("Scegli un file").forEach { nonC(it) }
    }

    private val fermi = AzioniScanner({}, {}, {})
    private val niente = AzioniCarico({}, {}, {}, {})
    private fun carico(
        nome: String,
        stato: StatoCaricamento,
        inviati: Long = 0,
        causa: CausaCaricamento? = null,
        mime: String = "application/pdf",
        esistente: String? = null,
    ) = FileInCarico(nome, "lotto", false, nome, mime, 1_900_000, inviati, stato, causa, null, esistente)
    private val lungo = "Comunicazione_della_scuola_per_la_gita_di_primavera_versione_definitiva.pdf"
    private val doppione = carico("Ricetta.jpg", StatoCaricamento.DOPPIONE, mime = "image/jpeg", esistente = ulid('Z'))
    private val falliti = CausaCaricamento.entries.map { carico("Fallito $it.pdf", StatoCaricamento.FALLITO, causa = it) }

    @Test
    fun `F-ACQ-12 F-ACQ-13 F-ACQ-14 Aggiungi con i file in coda`() {
        val coda = listOf(carico(lungo, StatoCaricamento.IN_ATTESA, 1_150_000), carico("Poi.pdf", StatoCaricamento.IN_ATTESA), doppione) + falliti
        val stato = StatoAggiungi(coda, copio = 1, rifiutati = listOf(Rifiutato("Video.mp4", R.string.rifiutato_grande, 50)), oltre = true)
        verifica { AggiungiContenuto(lettura, pieno, stato, {}, {}, {}, {}, {}, niente, fermi) }
        compose.fotografa("B-Aggiungi-$scala")
        listOf("1,1 di 1,8 MB", "In attesa", "C’è già in Foresta").forEach { c(it) }
        // Un file troppo grande non si riprova: si toglie.
        assertEquals(2, compose.onAllNodes(hasText("Riprova") and hasClickAction()).fetchSemanticsNodes().size)
        assertEquals(5, compose.onAllNodes(hasText("Togli") and hasClickAction()).fetchSemanticsNodes().size)
    }

    @Test
    fun `F-ACQ-06 Aggiungi distingue chi sta registrando da chi è in pausa`() {
        var nota by mutableStateOf<Fase?>(null)
        verifica { AggiungiContenuto(lettura, pieno, StatoAggiungi(), {}, {}, {}, {}, {}, niente, fermi, nota = nota) }
        mapOf(null to "Registra", Fase.ASCOLTA to "Sto registrando", Fase.PAUSA to "Riprendi la nota vocale", Fase.FINITA to "Nota vocale da salvare").forEach { (fase, testo) ->
            nota = fase
            compose.onNode(hasText(testo) and hasClickAction()).assertExists()
        }
        nota = Fase.ASCOLTA
        compose.fotografa("E-Aggiungi-$scala")
    }

    @Test
    fun `F-ACQ-07 Aggiungi mentre lo scanner si apre`() {
        verifica { AggiungiContenuto(lettura, pieno, StatoAggiungi(scanner = StatoScanner.APRO), {}, {}, {}, {}, {}, niente, fermi) }
        c("Apro lo scanner")
        // Non si tocca due volte, e TalkBack dice cosa succede.
        compose.onNode(hasText("Scansiona un documento") and hasClickAction())
            .assertIsNotEnabled()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        compose.fotografa("C-Aggiungi-$scala")
    }

    @Test
    fun `F-ACQ-07 una scansione che aspetta lo spazio si riprova o si toglie`() {
        val ferma = ScansioneFerma(File("inventato.pdf"), "Scansione 2026-12-24.pdf", Utente(ulid('U'), ulid('F')), MotivoFerma.SPAZIO)
        val riprovate = mutableListOf<ScansioneFerma>()
        val tolte = mutableListOf<ScansioneFerma>()
        val azioni = AzioniScanner({}, {}, {}, { riprovate += it }, { tolte += it })
        verifica { AggiungiContenuto(lettura, vuoto, StatoAggiungi(ferme = listOf(ferma)), {}, {}, {}, {}, {}, niente, azioni) }
        c("Fai posto e riprova")
        compose.fotografa("D-Aggiungi-$scala")
        compose.onNodeWithText("Riprova").performScrollTo().performClick()
        assertEquals(listOf(ferma) to emptyList<ScansioneFerma>(), riprovate to tolte)
        compose.onNodeWithText("Togli").performScrollTo().performClick()
        assertEquals(listOf(ferma) to listOf(ferma), riprovate to tolte)
    }

    @Test
    fun `F-ACQ-15 i file persi si dicono, senza nomi, e l'avviso si chiude`() {
        val ferma = ScansioneFerma(File("inventato.pdf"), "Scansione 2026-12-24.pdf", Utente(ulid('U'), ulid('F')), MotivoFerma.PROTEZIONE)
        var chiusi = 0
        var eliminati = 0
        val stato = StatoAggiungi(
            rifiutati = listOf(Rifiutato("Ricetta.jpg", R.string.rifiutato_protezione)),
            ferme = listOf(ferma, ferma.copy(motivo = MotivoFerma.INTERROTTA), ferma.copy(motivo = MotivoFerma.SPAZIO, alSicuro = false)),
            mancanti = Mancanti(persi = true, illeggibili = true),
        )
        verifica { AggiungiContenuto(lettura, vuoto, stato, {}, {}, {}, {}, {}, niente, fermi, { chiusi++ }, { eliminati++ }) }
        listOf(
            "Alcuni file in attesa sono andati persi: aggiungili di nuovo",
            "Alcuni file in attesa adesso non si aprono",
            "Il telefono non riesce a proteggere il file. Riprova; se non basta, riavvia il telefono",
            "Il telefono non riesce a proteggere la scansione. Riprova; se non basta, riavvia il telefono: intanto la tengo qui",
            "Non è ancora in Foresta, ma è sul telefono. Riprova ad aggiungerla",
            "Non sono riuscito a metterla al sicuro. Fai posto e riprova senza chiudere Foresta, altrimenti si perde",
        ).forEach { c(it) }
        nonC("spazio")
        assertEquals(1, compose.onAllNodes(hasText("la tengo qui", substring = true)).fetchSemanticsNodes().size)
        compose.fotografa("E-Aggiungi-$scala")
        compose.onNodeWithText("Chiudi").performScrollTo().performClick()
        assertEquals(1, chiusi)
        compose.onNodeWithText("Elimina").performScrollTo().performClick()
        assertEquals(0, eliminati)
        c("Eliminare questi file?")
        compose.onNode(hasText("Elimina") and hasAnyAncestor(isDialog())).performClick()
        assertEquals(1, eliminati)
        nonC("Eliminare questi file?")
    }

    @Test
    fun `F-ACQ-07 l'avviso prima di scansionare`() {
        var continua = 0
        var chiudi = 0
        verifica { FinestraScanner(StatoScanner.AVVISO, AzioniScanner({}, { continua++ }, { chiudi++ })) {} }
        c("Google non le riceve. Riceve però dati tecnici sul telefono, sull’app e sull’uso dello scanner, con un identificativo dell’installazione.")
        compose.onNodeWithText("Continua").performClick()
        assertEquals(1 to 0, continua to chiudi)
        compose.onNodeWithText("Annulla").performClick()
        assertEquals(1 to 1, continua to chiudi)
    }

    @Test
    fun `F-ACQ-07 senza scanner si propone Foto o file`() {
        var stato by mutableStateOf(StatoScanner.NON_SUPPORTATO)
        var scelte = 0
        var chiusi = 0
        verifica { FinestraScanner(stato, AzioniScanner({}, {}, { chiusi++ })) { scelte++ } }
        val testi = mapOf(
            StatoScanner.NON_SUPPORTATO to "Serve più memoria",
            StatoScanner.NON_PRONTO to "Riprova tra poco",
            StatoScanner.NON_RIUSCITO to "Non ho ricevuto nessuna pagina",
        )
        testi.forEach { (quale, testo) ->
            stato = quale
            c(testo)
            compose.onNodeWithText("Foto o file").performClick()
        }
        assertEquals(3 to 3, scelte to chiusi)
    }

    private fun pannello(stato: StatoCondividi, azioni: AzioniCarico = niente) {
        verifica { PannelloCondividi(stato, {}, {}, {}, azioni) }
    }

    @Test
    fun `F-ACQ-11 pannello con l'anteprima`() {
        val file = listOf(carico(lungo, StatoCaricamento.PREPARATO), carico("Modello.odt", StatoCaricamento.PREPARATO, mime = "application/x-inventato"))
        pannello(StatoCondividi(preparo = false, file = file, rifiutati = listOf(Rifiutato("Vuoto.pdf", R.string.rifiutato_vuoto)), oltre = 3))
        compose.fotografa("B-Anteprima-$scala")
        listOf("Aggiungi 2 file", "Annulla", "Lo conservo, ma non ne leggo il testo").forEach { c(it) }
    }

    @Test
    fun `F-ACQ-12 pannello mentre carica`() {
        val file = listOf(carico("Uno.pdf", StatoCaricamento.CARICATO), carico(lungo, StatoCaricamento.IN_ATTESA, 1_150_000), carico("Tre.pdf", StatoCaricamento.IN_ATTESA))
        pannello(StatoCondividi(preparo = false, file = file, confermato = true, fermo = Fermo.RETE))
        compose.fotografa("B-Carico-$scala")
        listOf("1,1 di 1,8 MB", "In attesa della rete", "Chiudi").forEach { c(it) }
    }

    @Test
    fun `F-ACQ-10 F-ACQ-13 pannello con una scelta da fare`() {
        var aperto = 0
        pannello(StatoCondividi(preparo = false, file = listOf(doppione) + falliti, confermato = true), AzioniCarico({ aperto++ }, {}, {}, {}))
        compose.fotografa("B-Scelta-$scala")
        compose.onNodeWithText("Apri quello esistente").performClick()
        assertEquals(1, aperto)
    }

    @Test
    fun `F-ACQ-11 pannello finito, in preparazione e senza nessuno`() {
        var stato by mutableStateOf(StatoCondividi(preparo = false, file = listOf(carico("Uno.pdf", StatoCaricamento.CARICATO)), confermato = true))
        verifica { PannelloCondividi(stato, {}, {}, {}, niente) }
        listOf("Aggiunto 1 file", "Apri Foresta", "Chiudi").forEach { c(it) }
        stato = StatoCondividi()
        compose.waitForIdle()
        c("Annulla")
        nonC("Aggiungi 1 file")
        stato = StatoCondividi(preparo = false, impedimento = Impedimento(R.string.condividi_fuori, R.string.condividi_fuori_testo))
        compose.waitForIdle()
        c("Prima entra in Foresta")
        compose.onNode(hasText("Apri Foresta") and hasClickAction()).assertExists()
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "scala {0}")
        fun scale() = listOf(1f, 2f)
    }
}
