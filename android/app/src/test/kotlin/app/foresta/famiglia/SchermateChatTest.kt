package app.foresta.famiglia

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.AnnotatedString
import app.foresta.contratto.models.Categoria
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Conversazione
import app.foresta.contratto.models.Fonte
import app.foresta.contratto.models.Messaggio
import app.foresta.contratto.models.StatoMessaggio
import app.foresta.contratto.models.StrumentoChat
import app.foresta.contratto.models.TipoVoce
import app.foresta.contratto.models.VoceCitata
import app.foresta.dati.Dati
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Lettura
import app.foresta.famiglia.BackendFinto.Companion.ulid
import app.foresta.famiglia.chat.AzioniChat
import app.foresta.famiglia.chat.ChatContenuto
import app.foresta.famiglia.chat.CronologiaContenuto
import app.foresta.famiglia.chat.DomandaSospesa
import app.foresta.famiglia.chat.FinestraVoce
import app.foresta.famiglia.chat.InArrivo
import app.foresta.famiglia.chat.StatoChat
import app.foresta.famiglia.chat.StatoCronologia
import app.foresta.famiglia.comuni.StatoAzione
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config

/** Come [SchermateTest], per la chat. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(qualifiers = "w360dp-h4000dp-mdpi")
class SchermateChatTest(private val scala: Float) {
    @get:Rule
    val compose = createComposeRule()

    private val finto = BackendFinto().also { it.close() }.conFamiglia()
    private val chat = finto.chat
    private val lettura = Lettura(Dati(finto.io, finto.famiglia, null, Instant.parse("2026-12-24T09:00:00Z")))
    private val bollo = Fonte(ulid('B'), "Ricevuta del bollo auto 2025", "pdf", 2, null, true, Categoria.documento)
    private val sparita = Fonte(ulid('Z'), null, null, null, null, false)
    private val domanda = chat.domanda("Quanto ho speso di bollo auto l’anno scorso?")
    private val risposta = chat.risposta("Un solo pagamento, il 28 gennaio 2025.", "214,60 €", listOf(bollo, sparita))
    private val toccate = mutableListOf<String>()

    private fun azioni(voce: Boolean = true) = AzioniChat(
        indietro = {},
        cronologia = { toccate += "cronologia" },
        fonte = { id, pagina -> toccate += "$id $pagina" },
        voce = { toccate += "${it.tipo} ${it.id}" },
        invia = { toccate += "invia" },
        parla = { val _ = toccate.add("parla") }.takeIf { voce },
        riprova = { toccate += "riprova" },
        richiedi = { toccate += "richiedi ${it.id}" },
        rileggi = { toccate += "rileggi" },
        nuova = { toccate += "nuova" },
        altri = { toccate += "altri" },
        proponi = { toccate += it },
    )

    @Composable
    private fun Mostra(stato: StatoChat, testo: String = "", voce: Boolean = true) = ChatContenuto(stato, TextFieldState(testo), lettura, azioni(voce))

    private fun verifica(schermata: @Composable () -> Unit) = compose.verifica(scala, schermata)
    private fun c(testo: String) = compose.onNodeWithText(testo, substring = true).assertExists()
    private fun nonC(testo: String) = compose.onNodeWithText(testo, substring = true).assertDoesNotExist()
    private fun conMessaggi(vararg messaggi: Messaggio) = StatoChat(conversazioneId = ulid('C'), messaggi = messaggi.toList())
    private val annunciato = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)

    @Test
    fun `F-CHA-02 domanda, dato principale e fonti che si aprono`() {
        verifica { Mostra(conMessaggi(domanda, risposta)) }
        c("214,60 €")
        c("Un solo pagamento")
        c("PDF, pagina 2")
        compose.fotografa("Chat-$scala")
        compose.onNode(hasText("Ricevuta del bollo auto 2025") and hasClickAction()).performClick()
        assertEquals(listOf("${bollo.contenutoId} 2"), toccate)
        compose.onNode(hasText("Contenuto non disponibile") and hasClickAction()).assertDoesNotExist()
        c("Contenuto non disponibile")
    }

    @Test
    fun `F-CHA-01 F-CHA-02 eventi e pagamenti citati si aprono, quelli spariti no`() {
        val voci = listOf(
            VoceCitata(TipoVoce.evento, ulid('E'), "Festa della scuola", null, null, null, false, true),
            VoceCitata(TipoVoce.pagamento, ulid('P'), "Bollo auto", null, null, null, false, true),
            VoceCitata(TipoVoce.evento, ulid('X'), null, null, null, null, false, false),
            VoceCitata(TipoVoce.pagamento, ulid('Y'), null, null, null, null, false, false),
        )
        verifica { Mostra(conMessaggi(domanda, chat.risposta("Ecco.", fonti = listOf(bollo), voci = voci))) }
        compose.fotografa("ChatVoci-$scala")
        val pulsante = SemanticsMatcher.expectValue(SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Button)
        // Per TalkBack titolo e tipo sono un elemento solo.
        compose.onNode(hasText("Festa della scuola") and hasText("Evento") and pulsante).performClick()
        compose.onNode(hasText("Bollo auto") and hasText("Pagamento") and pulsante).performClick()
        assertEquals(listOf("evento ${ulid('E')}", "pagamento ${ulid('P')}"), toccate)
        listOf("Evento non disponibile", "Pagamento non disponibile").forEach {
            compose.onNode(hasText(it) and hasText("È stato eliminato o scartato")).assertExists()
            compose.onNode(hasText(it) and hasClickAction()).assertDoesNotExist()
        }
        compose.onNode(hasText("Ricevuta del bollo auto 2025") and hasClickAction()).assertExists()
    }

    @Test
    fun `F-CHA-02 di ogni fonte si dice il formato e la pagina che si sanno`() {
        val fonti = listOf(
            bollo.copy(titolo = "Senza pagina", estensione = "jpg", pagina = null, categoria = Categoria.immagine),
            bollo.copy(titolo = "Senza formato", estensione = null, pagina = 3),
            bollo.copy(titolo = "Nota", estensione = null, pagina = null, categoria = Categoria.nota),
        )
        verifica { Mostra(conMessaggi(domanda, chat.risposta("Ecco.", fonti = fonti))) }
        c("JPG")
        compose.onNodeWithText("Nota").performClick()
        assertEquals(listOf("${bollo.contenutoId} null"), toccate)
        c("Pagina 3")
        nonC("null")
        compose.fotografa("ChatFonti-$scala")
    }

    @Test
    fun `la risposta a un'altra domanda si vede in corso`() {
        val altra = chat.risposta("", stato = StatoMessaggio.in_corso)
        val rifiuto = ErroreForesta.Rifiutato(409, CodiceErrore.risposta_in_corso)
        verifica { Mostra(conMessaggi(domanda, altra).copy(arrivo = InArrivo(domanda.testo, errore = rifiuto, ferma = true))) }
        c("Ci sto lavorando…")
        c("Non ho preso la domanda")
        compose.fotografa("ChatAltra-$scala")
    }

    @Test
    fun `con una domanda non presa si riprova solo quella`() {
        val fallita = chat.risposta("", stato = StatoMessaggio.errore).copy(codiceErrore = CodiceErrore.errore_interno)
        verifica { Mostra(conMessaggi(domanda, fallita).copy(arrivo = InArrivo("E poi?", ferma = true))) }
        compose.onNodeWithText("Riprova").performClick() // Fallisce se ce n'è più di uno.
        assertEquals(listOf("riprova"), toccate)
    }

    @Test
    fun `F-CHA-03 di una conversazione eliminata altrove si parla una volta sola`() {
        val errore = ErroreForesta.Rifiutato(404, CodiceErrore.non_trovato)
        verifica { Mostra(StatoChat(arrivo = InArrivo("Quando?", errore = errore, ferma = true))) }
        c("Questa conversazione è stata eliminata")
        nonC("Non riesco a leggere i dati")
        nonC("qualcun altro")
        compose.onNodeWithText("Riprova").performClick() // Fallisce se ce n'è più di uno.
        assertEquals(listOf("riprova"), toccate)
    }

    @Test
    fun `F-CHA-03 una conversazione eliminata altrove, senza domande in sospeso, si dice e se ne apre un'altra`() {
        val errore = ErroreForesta.Rifiutato(404, CodiceErrore.non_trovato)
        var stato by mutableStateOf(StatoChat(conversazioneId = ulid('C'), letta = false, errore = errore))
        verifica { Mostra(stato) }
        fun unSoloRiquadro() {
            c("Hai eliminato questa conversazione")
            listOf("qualcun altro", "Non riesco", "Riprova").forEach { nonC(it) }
        }
        unSoloRiquadro()
        stato = conMessaggi(domanda, risposta).copy(errore = errore, lettiAlle = Instant.parse("2026-12-24T09:00:00Z"))
        compose.waitForIdle()
        unSoloRiquadro()
        compose.onNodeWithText("Nuova conversazione").performClick()
        assertEquals(listOf("nuova"), toccate)
    }

    @Test
    fun `F-CHA-03 le domande in sospeso si ritrovano nella cronologia`() {
        val sospese = listOf(DomandaSospesa("chiave", null, "Quando scade il passaporto?"))
        verifica {
            CronologiaContenuto(
                StatoCronologia(emptyList()), StatoAzione(), {}, {}, {}, {}, {}, {},
                sospese = sospese, apriSospesa = { toccate += "apri $it" }, scarta = { toccate += "scarta $it" },
            )
        }
        compose.fotografa("CronologiaSospese-$scala")
        nonC("Non hai ancora fatto domande")
        compose.onNodeWithText("Quando scade il passaporto?").performClick()
        compose.onNode(hasContentDescription("Elimina, Quando scade il passaporto?")).performClick()
        compose.waitForIdle()
        assertEquals("senza conferma non si elimina", listOf("apri chiave"), toccate)
        compose.onNode(hasText("Elimina") and hasClickAction() and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.isDialog())).performClick()
        assertEquals("scarta chiave", toccate.last())
    }

    @Test
    fun `conversazione vuota con le domande di esempio`() {
        verifica { Mostra(StatoChat()) }
        compose.fotografa("ChatVuota-$scala")
        compose.onNodeWithText("Quando è la festa della scuola?").performClick()
        assertEquals(listOf("Quando è la festa della scuola?"), toccate)
    }

    @Test
    fun `F-CHA-02 la risposta che cresce non si legge a ogni pezzo, quella finita una volta`() {
        var stato by mutableStateOf(conMessaggi().copy(arrivo = InArrivo("Quanto?", cerca = true, strumento = StrumentoChat.cerca_contenuti)))
        verifica { Mostra(stato) }
        compose.onNodeWithContentDescription("Cerco tra i contenuti…").assert(annunciato)
        compose.fotografa("ChatCerca-$scala")
        stato = stato.copy(arrivo = InArrivo("Quanto?", testo = "Un solo", fonti = listOf(bollo)))
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Scrivo la risposta…").assert(annunciato)
        nonC("Un solo") // Per TalkBack: a schermo c'è.
        compose.fotografa("ChatCresce-$scala")
        stato = conMessaggi(domanda, risposta).copy(conclusa = risposta.id)
        compose.waitForIdle()
        compose.onNode(annunciato and SemanticsMatcher("contiene la risposta") { nodo ->
            fun testi(n: androidx.compose.ui.semantics.SemanticsNode): List<String> =
                n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + n.children.flatMap(::testi)
            testi(nodo).any { "Un solo pagamento" in it }
        }).assertExists()
    }

    @Test
    fun `gli errori si dicono con parole nostre`() {
        var stato by mutableStateOf(StatoChat())
        verifica { Mostra(stato) }
        fun ferma(errore: ErroreForesta?, ferma: Boolean = true) {
            stato = StatoChat(arrivo = InArrivo("Quanto?", errore = errore, ferma = ferma))
            compose.waitForIdle()
        }
        ferma(ErroreForesta.Rifiutato(429, CodiceErrore.tetto_ai_raggiunto))
        c("Per oggi la famiglia ha raggiunto il limite di spesa")
        compose.fotografa("ChatTetto-$scala")
        ferma(ErroreForesta.Rifiutato(503, CodiceErrore.chat_non_disponibile))
        c("Adesso non posso rispondere")
        ferma(ErroreForesta.Rifiutato(409, CodiceErrore.risposta_in_corso))
        c("sto già rispondendo a un’altra domanda")
        ferma(ErroreForesta.ReteAssente(IOException()))
        c("Non c’è connessione")
        ferma(null)
        c("Era rimasta sul telefono")
        ferma(ErroreForesta.EsitoIncerto(ErroreForesta.ReteAssente(IOException())), ferma = false)
        c("non mando la domanda due volte")
        ferma(ErroreForesta.EsitoIncerto(ErroreForesta.Rifiutato(429, CodiceErrore.tetto_ai_raggiunto)), ferma = false)
        c("Per oggi la famiglia ha raggiunto il limite di spesa")
        nonC("Non ho preso la domanda")
        stato = StatoChat(arrivo = InArrivo("Quanto?", ferma = true, scaduta = true))
        compose.waitForIdle()
        c("Non so se avevo preso la domanda")
        nonC("Non ho preso la domanda")
        compose.fotografa("ChatScaduta-$scala")
        compose.onNodeWithText("Riprova").performClick()
        assertEquals(listOf("riprova"), toccate)
        val fallita = chat.risposta("", stato = StatoMessaggio.errore).copy(codiceErrore = CodiceErrore.tetto_ai_raggiunto)
        stato = conMessaggi(domanda, fallita)
        compose.waitForIdle()
        c("Per oggi la famiglia ha raggiunto il limite di spesa")
        compose.onNodeWithText("Riprova").performClick()
        assertEquals("richiedi ${fallita.id}", toccate.last())
    }

    @Test
    fun `SPEC 8-6 il testo della risposta non diventa mai un link o una formattazione`() {
        val furbo = "Vai su https://esempio.invalid o [qui](https://esempio.invalid) ![x](https://esempio.invalid/a.png) <b>ora</b> **subito**"
        verifica { Mostra(conMessaggi(domanda, chat.risposta(furbo))) }
        val testo: AnnotatedString = compose.onNodeWithText(furbo).fetchSemanticsNode().config[SemanticsProperties.Text].single()
        assertEquals(furbo, testo.text)
        assertTrue(testo.spanStyles.isEmpty() && testo.paragraphStyles.isEmpty())
        assertTrue(testo.getLinkAnnotations(0, testo.length).isEmpty())
        compose.onNode(hasText(furbo) and hasClickAction()).assertDoesNotExist()
    }

    @Test
    fun `F-CHA-07 il pulsante della voce c'e solo se qualcuno ascolta`() {
        var voce by mutableStateOf(true)
        var testo by mutableStateOf("")
        verifica { Mostra(StatoChat(), testo, voce) }
        compose.onNodeWithContentDescription("Parla").performClick()
        assertEquals(listOf("parla"), toccate)
        voce = false
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Parla").assertDoesNotExist()
        testo = "Quando?"
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Invia").performClick()
        assertEquals("invia", toccate.last())
    }

    @Test
    fun `mentre risponde non si puo inviare altro`() {
        verifica { Mostra(StatoChat(arrivo = InArrivo("Quanto?")), "E poi?") }
        compose.onNodeWithContentDescription("Invia").assertDoesNotExist()
    }

    @Test
    fun `conversazione che si apre, che non si legge e con messaggi piu vecchi`() {
        var stato by mutableStateOf(StatoChat(conversazioneId = ulid('C'), letta = false, leggo = true))
        verifica { Mostra(stato) }
        stato = stato.copy(leggo = false, errore = ErroreForesta.ReteAssente(IOException()))
        compose.waitForIdle()
        compose.onNodeWithText("Riprova").performClick()
        assertEquals(listOf("rileggi"), toccate)
        stato = conMessaggi(domanda, risposta).copy(cursore = "30")
        compose.waitForIdle()
        assertEquals("altri", toccate.last())
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-mdpi")
    fun `una domanda nuova si vede anche se la conversazione e lunga`() {
        val lunga = conMessaggi(*(1..20).flatMap { listOf(chat.domanda("Domanda $it"), chat.risposta("Risposta $it")) }.toTypedArray())
        var stato by mutableStateOf(lunga)
        compose.mostra(scala) { Mostra(stato) }
        compose.onNodeWithText("Risposta 20").assertIsDisplayed()
        stato = lunga.copy(arrivo = InArrivo("E adesso?"))
        compose.waitForIdle()
        compose.onNodeWithText("E adesso?").assertIsDisplayed()
        compose.onNodeWithContentDescription("Ci sto lavorando…").assertIsDisplayed()
        stato = lunga.copy(arrivo = InArrivo("E adesso?", errore = ErroreForesta.ReteAssente(IOException()), ferma = true))
        compose.waitForIdle()
        compose.onNodeWithText("Riprova").assertIsDisplayed()
    }

    @Test
    fun `F-CHA-07 prima di parlare si dice dove va la voce`() {
        verifica { FinestraVoce({ toccate += "continua" }, { toccate += "chiudi" }) }
        c("può mandare la tua voce ai suoi server")
        compose.onNodeWithText("Continua").performClick()
        assertEquals(listOf("continua"), toccate)
    }

    @Test
    fun `F-CHA-03 la cronologia si elimina solo dopo la conferma`() {
        fun voce(lettera: Char, titolo: String?, giorno: Int) = OffsetDateTime.parse("2026-12-${giorno}T09:00:00Z").let { Conversazione(ulid(lettera), titolo, it, it) }
        val voci = listOf(voce('C', "Quanto ho speso di bollo auto l’anno scorso?", 24), voce('D', null, 20))
        verifica {
            CronologiaContenuto(StatoCronologia(voci), StatoAzione(), {}, { toccate += "apri $it" }, {}, { toccate += "elimina $it" }, {}, {}, LocalDate.of(2026, 12, 24))
        }
        compose.fotografa("Cronologia-$scala")
        c("Le vedi solo tu")
        compose.onNodeWithText("Senza titolo").performClick()
        compose.onNode(hasContentDescription("Elimina, Senza titolo")).performClick()
        compose.waitForIdle()
        c("spariscono per sempre")
        assertEquals("senza conferma non si elimina", listOf("apri ${ulid('D')}"), toccate)
        compose.onNodeWithText("Annulla").performClick()
        compose.waitForIdle()
        compose.onNode(hasContentDescription("Elimina, Senza titolo")).performClick()
        compose.waitForIdle()
        compose.onNode(hasText("Elimina") and hasClickAction() and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.isDialog())).performClick()
        assertEquals("elimina ${ulid('D')}", toccate.last())
    }

    @Test
    fun `cronologia vuota e illeggibile`() {
        var stato by mutableStateOf(StatoCronologia(emptyList()))
        verifica { CronologiaContenuto(stato, StatoAzione(), {}, {}, {}, {}, {}, {}) }
        c("Non hai ancora fatto domande")
        stato = StatoCronologia(errore = ErroreForesta.ReteAssente(IOException()))
        compose.waitForIdle()
        c("Riprova")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "scala {0}")
        fun scale() = listOf(1f, 2f)
    }
}
