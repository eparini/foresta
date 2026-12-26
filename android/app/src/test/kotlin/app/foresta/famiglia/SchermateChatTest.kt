package app.foresta.famiglia

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.AnnotatedString
import app.foresta.contratto.models.Azione
import app.foresta.contratto.models.AzioneCorrezione
import app.foresta.contratto.models.AzioneLista
import app.foresta.contratto.models.CampoCorretto
import app.foresta.contratto.models.Categoria
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Conversazione
import app.foresta.contratto.models.Fonte
import app.foresta.contratto.models.Messaggio
import app.foresta.contratto.models.NuovaNota
import app.foresta.contratto.models.NuovoEvento
import app.foresta.contratto.models.NuovoPagamento
import app.foresta.contratto.models.Ripetizione
import app.foresta.contratto.models.StatoAzione
import app.foresta.contratto.models.StatoMessaggio
import app.foresta.contratto.models.StrumentoChat
import app.foresta.contratto.models.TipoAzione
import app.foresta.contratto.models.TipoVoce
import app.foresta.contratto.models.VoceCitata
import app.foresta.contratto.models.VoceDaAggiungere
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
import app.foresta.famiglia.chat.SchedaDi
import app.foresta.famiglia.chat.StatoChat
import app.foresta.famiglia.chat.StatoCronologia
import app.foresta.famiglia.comuni.StatoAzione as StatoComando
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
        fonte = { toccate += "${it.contenutoId} ${it.pagina} ${it.secondo}" },
        voce = { toccate += "${it.tipo} ${it.id}" },
        decidi = { azione, fai -> toccate += "${if (fai) "fai" else "annulla"} ${azione.id}" },
        risultato = { azione -> { toccate += "apri ${azione.risultatoId}" }.takeIf { azione.risultatoId != null } },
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
    private fun Mostra(stato: StatoChat, testo: String = "", voce: Boolean = true, lettura: Lettura = this.lettura) = ChatContenuto(stato, TextFieldState(testo), lettura, azioni(voce))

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
        assertEquals(listOf("${bollo.contenutoId} 2 null"), toccate)
        compose.onNode(hasText("Contenuto non disponibile") and hasClickAction()).assertDoesNotExist()
        c("Contenuto non disponibile")
    }

    @Test
    fun `F-CHA-01 F-CHA-02 eventi e pagamenti citati si aprono, quelli spariti no`() {
        val voci = listOf(
            VoceCitata(TipoVoce.evento, ulid('E'), "Festa della scuola", LocalDate.of(2027, 6, 12), null, null, false, true),
            VoceCitata(TipoVoce.pagamento, ulid('P'), "Bollo auto", LocalDate.of(2027, 1, 28), 21_460, "EUR", true, true),
            VoceCitata(TipoVoce.evento, ulid('X'), null, null, null, null, false, false),
            VoceCitata(TipoVoce.pagamento, ulid('Y'), null, null, null, null, false, false),
        )
        verifica { Mostra(conMessaggi(domanda, chat.risposta("Ecco.", fonti = listOf(bollo), voci = voci))) }
        compose.fotografa("ChatVoci-$scala")
        val pulsante = SemanticsMatcher.expectValue(SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Button)
        // Per TalkBack titolo e tipo sono un elemento solo.
        compose.onNode(hasText("Festa della scuola") and hasText("Evento, sabato 12 giugno 2027") and pulsante).performClick()
        compose.onNodeWithText("Pagamento, giovedì 28 gennaio 2027, 214,60\u00A0€, da confermare", useUnmergedTree = true).assertExists()
        compose.onNode(hasContentDescription("Bollo auto, Pagamento, giovedì 28 gennaio 2027, 214 euro e 60, da confermare") and pulsante).performClick()
        assertEquals(listOf("evento ${ulid('E')}", "pagamento ${ulid('P')}"), toccate)
        listOf("Evento non disponibile", "Pagamento non disponibile").forEach {
            compose.onNode(hasText(it) and hasText("È stato eliminato o scartato")).assertExists()
            compose.onNode(hasText(it) and hasClickAction()).assertDoesNotExist()
        }
        compose.onNode(hasText("Ricevuta del bollo auto 2025") and hasClickAction()).assertExists()
    }

    // F-CHA-04, F-CHA-05, F-CHA-06

    private fun scheda(tipo: TipoAzione, stato: StatoAzione = StatoAzione.da_confermare, risultatoId: String? = null) = Azione(ulid('A'), tipo, stato, risultatoId)
    private val cena = NuovoEvento(
        "Cena dai nonni", LocalDate.of(2027, 1, 9), ora = "19:30", oraFine = "22:00", ripetizione = Ripetizione(Ripetizione.Ogni.anno),
        personeIds = setOf(ulid('E')), areeIds = setOf("area-casa"),
    )
    private fun conAzioni(vararg azioni: Azione) = conMessaggi(domanda, chat.risposta("Ecco.").copy(azioni = azioni.toList()))

    /** Nome e valore sono un elemento solo per TalkBack. */
    private fun dato(nome: String, valore: String) = compose.onNode(hasText(nome) and hasText(valore)).assertExists()
    private fun premi(testo: String) = compose.onNode(hasText(testo) and hasClickAction()).performScrollTo().performClick()

    @Test
    fun `F-CHA-06 da confermare si vedono i dati esatti e i due comandi`() {
        verifica { Mostra(conAzioni(scheda(TipoAzione.crea_evento).copy(evento = cena))) }
        c("Aggiungo al calendario?")
        dato("Titolo", "Cena dai nonni")
        dato("Giorno", "sabato 9 gennaio 2027, 19.30")
        dato("Fine", "22.00")
        dato("Si ripete", "Ogni anno")
        dato("Per chi", "Ema")
        compose.fotografa("SchedaEvento-$scala")
        premi("Conferma")
        premi("No, lascia stare")
        assertEquals(listOf("fai ${ulid('A')}", "annulla ${ulid('A')}"), toccate)
        nonC("Annulla")
    }

    @Test
    fun `F-CHA-06 pagamento, nota e lista da confermare`() {
        val luce = NuovoPagamento(8_430, "area-casa", "Luce Chiara", "Bolletta della luce", LocalDate.of(2027, 1, 12))
        val nota = "Prima riga\nSeconda riga"
        val spesa = AzioneLista("Spesa", false, listOf(VoceDaAggiungere("Latte", "2 litri"), VoceDaAggiungere("Pane", null)), listOf("Uova"))
        verifica {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                listOf(
                    scheda(TipoAzione.crea_pagamento).copy(pagamento = luce),
                    scheda(TipoAzione.crea_nota).copy(nota = NuovaNota(nota)),
                    scheda(TipoAzione.modifica_lista).copy(lista = spesa),
                ).forEach { SchedaDi(it, finto.famiglia, true, null, {}, null) }
            }
        }
        dato("Per che cosa", "Bolletta della luce")
        dato("Fornitore", "Luce Chiara")
        compose.onNode(hasContentDescription("Importo, 84 euro e 30")).assertExists()
        dato("Scadenza", "martedì 12 gennaio 2027")
        compose.onNodeWithText(nota).assertExists()
        dato("Lista", "Spesa")
        dato("Aggiungo", "Latte, 2 litri")
        dato("Aggiungo", "Pane")
        dato("Spunto", "Uova")
        compose.fotografa("SchedeAzione-$scala")
    }

    private val correzione = AzioneCorrezione(
        ulid('B'),
        "Bolletta",
        listOf(
            CampoCorretto("importoCentesimi", "8430", "123450"),
            CampoCorretto("scadenza", null, "2027-01-12"),
            CampoCorretto("tipoDocumento", "altro", "bolletta"),
            CampoCorretto("personeIds", null, "Sara"),
            CampoCorretto("garanzia", "x", "y"),
        ),
    )

    @Test
    fun `F-CHA-04 una correzione mostra prima e dopo`() {
        verifica { Mostra(conAzioni(scheda(TipoAzione.correggi_contenuto).copy(correzione = correzione))) }
        dato("Contenuto", "Bolletta")
        fun cambio(nome: String, prima: String, dopo: String) = compose.onNode(hasText(nome) and hasText("Prima: $prima") and hasText("Dopo: $dopo")).assertExists()
        cambio("Importo", "84,30", "1.234,50")
        cambio("Scadenza", "vuoto", "12 gennaio 2027")
        cambio("Tipo", "Altro", "Bolletta")
        cambio("Per chi", "Tutta la famiglia", "Sara")
        cambio("garanzia", "x", "y")
        compose.fotografa("SchedaCorrezione-$scala")
    }

    @Test
    fun `F-CHA-04 un importo corretto ha la sua valuta, e se manca non si suppone`() {
        var valuta by mutableStateOf<String?>("EUR")
        verifica {
            val campo = CampoCorretto("importoCentesimi", "8430", "123450", valuta)
            Mostra(conAzioni(scheda(TipoAzione.correggi_contenuto).copy(correzione = AzioneCorrezione(ulid('B'), "Bolletta", listOf(campo)))))
        }
        fun cambio(prima: String, dopo: String) = compose.onNode(hasText("Prima: $prima") and hasText("Dopo: $dopo")).assertExists()
        cambio("84,30\u00A0€", "1.234,50\u00A0€")
        valuta = "CHF"
        cambio("84,30\u00A0CHF", "1.234,50\u00A0CHF")
        valuta = null
        cambio("84,30", "1.234,50")
    }

    @Test
    fun `F-CHA-05 una conferma superata si spiega, e si può ancora rinunciare`() {
        val azione = scheda(TipoAzione.correggi_contenuto).copy(correzione = correzione)
        verifica { Mostra(conAzioni(azione).copy(erroriAzione = mapOf(azione.id to ErroreForesta.Rifiutato(409, CodiceErrore.azione_superata)))) }
        c("da qui non posso più farlo")
        premi("No, lascia stare")
        assertEquals(listOf("annulla ${ulid('A')}"), toccate)
        compose.fotografa("SchedaConfermaSuperata-$scala")
    }

    @Test
    fun `F-CHA-05 eseguita si apre e si annulla, annullata si ripristina`() {
        var azione by mutableStateOf(scheda(TipoAzione.crea_evento, StatoAzione.eseguita, ulid('R')).copy(evento = cena))
        verifica { Mostra(conAzioni(azione)) }
        compose.onNode(hasText("Aggiunto al calendario") and hasText("Cena dai nonni, sabato 9 gennaio 2027, 19.30") and hasClickAction()).performScrollTo().performClick()
        premi("Annulla")
        assertEquals(listOf("apri ${ulid('R')}", "annulla ${ulid('A')}"), toccate)
        toccate.clear()
        azione = azione.copy(risultatoId = null)
        c("Non c’è più")
        compose.onNode(hasText("Aggiunto al calendario") and hasClickAction()).assertDoesNotExist()
        azione = azione.copy(stato = StatoAzione.annullata)
        c("Evento non aggiunto")
        nonC("Non c’è più")
        compose.fotografa("SchedaAnnullata-$scala")
        premi("Ripristina")
        assertEquals(listOf("fai ${ulid('A')}"), toccate)
    }

    @Test
    fun `F-CHA-05 mentre si decide i comandi sono spenti e un'azione superata si dice in chiaro`() {
        val azione = scheda(TipoAzione.crea_evento, StatoAzione.eseguita, ulid('R')).copy(evento = cena)
        var stato by mutableStateOf(conAzioni(azione).copy(inDecisione = setOf(azione.id)))
        verifica { Mostra(stato) }
        compose.onNode(hasText("Annulla") and hasClickAction()).assertIsNotEnabled()
        stato = stato.copy(inDecisione = emptySet(), erroriAzione = mapOf(azione.id to ErroreForesta.Rifiutato(409, CodiceErrore.azione_superata)))
        compose.onNode(hasText("Nel frattempo qualcuno l’ha modificato", substring = true) and annunciato).assertExists()
        compose.onNode(hasText("Annulla") and hasClickAction()).assertIsEnabled()
        compose.fotografa("SchedaSuperata-$scala")
        stato = stato.copy(erroriAzione = mapOf(azione.id to ErroreForesta.Rifiutato(503, CodiceErrore.scritture_in_corso)))
        compose.onNode(hasText("non ha salvato nulla. Riprova tra poco", substring = true) and annunciato).assertExists()
        compose.onNode(hasText("Annulla") and hasClickAction()).assertIsEnabled()
    }

    @Test
    fun `F-CHA-06 un'azione di un tipo nuovo si mostra senza comandi`() {
        verifica { Mostra(conAzioni(scheda(TipoAzione.crea_evento))) }
        c("Un’azione che non so mostrare")
        listOf("Conferma", "No, lascia stare", "Annulla", "Ripristina").forEach { nonC(it) }
    }

    @Test
    fun `F-CHA-05 una risposta non riuscita mostra ciò che aveva fatto`() {
        val fallita = chat.risposta("", stato = StatoMessaggio.errore)
            .copy(azioni = listOf(scheda(TipoAzione.crea_evento, StatoAzione.eseguita, ulid('R')).copy(evento = cena)), codiceErrore = CodiceErrore.errore_interno)
        verifica { Mostra(conMessaggi(domanda, fallita)) }
        c("Aggiunto al calendario")
        c("Non riesco a rispondere")
    }

    @Test
    fun `F-CHA-02 di un audio si dice da che minuto`() {
        val audio = bollo.copy(titolo = "Nota vocale", estensione = "ogg", pagina = null, secondo = 125, categoria = Categoria.audio)
        verifica { Mostra(conMessaggi(domanda, chat.risposta("Ecco.", fonti = listOf(audio)))) }
        compose.onNodeWithText("OGG, da 2:05", useUnmergedTree = true).assertExists()
        compose.onNode(hasContentDescription("Nota vocale, OGG, da 2 minuti e 5 secondi")).performClick()
        assertEquals(listOf("${bollo.contenutoId} null 125"), toccate)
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
        assertEquals(listOf("${bollo.contenutoId} null null"), toccate)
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
    fun `F-CHA-03 senza rete un messaggio solo, e la conversazione già letta resta con il suo avviso`() {
        val rete = ErroreForesta.ReteAssente(IOException())
        val alle = Instant.parse("2026-12-24T09:00:00Z")
        var stato by mutableStateOf(StatoChat(conversazioneId = ulid('C'), letta = false, errore = rete))
        compose.mostra(scala) { Mostra(stato, lettura = lettura.copy(errore = rete)) }
        c("Non riesco a leggere i dati")
        nonC("Sei offline")
        stato = conMessaggi(domanda, risposta).copy(errore = rete, lettiAlle = alle)
        compose.waitForIdle()
        c("Un solo pagamento")
        c("Sei offline") // Fallisce se ce n'è più di uno.
        nonC("Non riesco a leggere i dati")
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
                StatoCronologia(emptyList()), StatoComando(), {}, {}, {}, {}, {}, {},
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
            CronologiaContenuto(StatoCronologia(voci), StatoComando(), {}, { toccate += "apri $it" }, {}, { toccate += "elimina $it" }, {}, {}, LocalDate.of(2026, 12, 24))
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
        verifica { CronologiaContenuto(stato, StatoComando(), {}, {}, {}, {}, {}, {}) }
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
