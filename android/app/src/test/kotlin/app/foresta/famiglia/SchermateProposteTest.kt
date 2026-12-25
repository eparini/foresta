package app.foresta.famiglia

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.foresta.contratto.models.Autore
import app.foresta.contratto.models.Categoria
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.Pagamento
import app.foresta.contratto.models.Ripetizione
import app.foresta.contratto.models.StatoEvento
import app.foresta.contratto.models.StatoPagamento
import app.foresta.dati.ErroreForesta
import app.foresta.design.Colori
import app.foresta.famiglia.BackendFinto.Companion.membro
import app.foresta.famiglia.comuni.Letto
import app.foresta.famiglia.comuni.LocalOggi
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.proposte.EsitoProposta
import app.foresta.famiglia.proposte.Proposta
import app.foresta.famiglia.proposte.ProposteContenuto
import app.foresta.famiglia.proposte.Scelta
import app.foresta.famiglia.proposte.StatoProposte
import app.foresta.famiglia.proposte.VersoProposte
import java.io.IOException
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(qualifiers = "w360dp-h2000dp-mdpi")
class SchermateProposteTest(private val scala: Float) {
    @get:Rule
    val compose = createComposeRule()
    private val oggi = LocalDate.of(2026, 12, 25)
    private val sara = membro('S', "Sara", Colore.sole)
    private val finto = BackendFinto().also { it.close() }.conFamiglia(sara)
    private val voci = finto.voci.also { it.oggi = oggi }
    private val io = finto.io.membroId
    private val nota = finto.contenuti.aggiungi("Recita di Giulia", Categoria.nota)
    private val recita = Proposta.DiEvento(
        voci.aggiungiEvento("Recita", LocalDate.of(2026, 12, 28), "16:30", da = nota, citazione = "la recita è lunedì alle 16 e mezza", dataCerta = false),
    )
    private val scelte = mutableListOf<String>()

    private fun mostra(proposte: List<Proposta>, stato: StatoProposte = StatoProposte(), azione: StatoAzione = StatoAzione(), altro: Letto<Pagamento> = Letto(), apri: ((Proposta) -> Unit)? = { scelte += "apri" }) =
        compose.verifica(scala) {
            Prova {
                ProposteContenuto(
                    proposte, stato, azione, io, { p, s -> scelte += "$s ${p.id}" }, { scelte += "annulla" }, { scelte += "chiudi" },
                    VersoProposte({ scelte += "modifica" }, apri, { id, _ -> scelte += "fonte $id" }), altro,
                )
            }
        }

    @Composable
    private fun Prova(contenuto: @Composable () -> Unit) = CompositionLocalProvider(LocalOggi provides { oggi }) {
        Box(Modifier.background(Colori.radura).padding(16.dp)) { contenuto() }
    }

    private fun c(testo: String) = compose.onNodeWithText(testo, substring = true).assertExists()
    private fun nonC(testo: String) = compose.onNodeWithText(testo, substring = true).assertDoesNotExist()
    private fun premi(testo: String) = compose.onNode(hasText(testo) and hasClickAction()).performClick()

    @Test
    fun `F-CAL-03 una data incerta invita a controllarla con le parole del testo`() {
        mostra(listOf(recita, recita.copy(evento = recita.evento.copy(id = "altra"))))
        c("Trovato nella nota «Recita di Giulia»")
        c("Recita, lunedì 28 alle 16.30")
        c("Controlla la data: ho letto solo «la recita è lunedì alle 16 e mezza»")
        c("Poi ce n’è un’altra da confermare")
        fun dove(testo: String) = compose.onNode(hasText(testo) and hasClickAction()).getUnclippedBoundsInRoot()
        assertEquals("con il testo grande il pulsante principale ha una riga sua", scala == 2f, dove("Scarta").top >= dove("Aggiungi al calendario").bottom)
        listOf("Aggiungi al calendario", "Scarta", "Modifica", "Vedi da dove arriva").forEach(::premi)
        assertEquals(listOf("CALENDARIO ${recita.id}", "SCARTA ${recita.id}", "modifica", "fonte ${nota.id}"), scelte)
        compose.fotografa("proposta-evento-$scala")
    }

    @Test
    fun `F-CAL-04 di un evento ripetuto si dice la prossima volta, e l'ultima se la serie è finita`() {
        fun proposta(id: String, giorno: LocalDate, ripetizione: Ripetizione?) =
            Proposta.DiEvento(recita.evento.copy(id = id, titolo = id, giorno = giorno, ora = null, ripetizione = ripetizione))
        val autunno = LocalDate.of(2026, 10, 5) // Un lunedì.
        val casi = listOf(
            proposta("Nuoto", autunno, Ripetizione(Ripetizione.Ogni.settimana)) to "Nuoto, lunedì 28",
            proposta("Corso", autunno, Ripetizione(Ripetizione.Ogni.settimana, LocalDate.of(2026, 11, 20))) to "Corso, lunedì 16 novembre",
            proposta("Gita", autunno, null) to "Gita, lunedì 5 ottobre",
        )
        var quale by mutableStateOf(casi.first().first)
        compose.verifica(scala) { Prova { ProposteContenuto(listOf(quale), StatoProposte(), StatoAzione(), io, { _, _ -> }, {}, {}, VersoProposte({}, null, null), Letto()) } }
        casi.forEach { (proposta, atteso) ->
            quale = proposta
            c(atteso)
        }
    }

    @Test
    fun `una data certa non chiede controlli e durante l'invio non si preme`() {
        mostra(listOf(recita.copy(recita.evento.copy(provenienza = recita.provenienza!!.copy(dataCerta = true)))), azione = StatoAzione(inCorso = true))
        nonC("Controlla la data")
        compose.onNode(hasText("Scarta") and hasClickAction()).assertIsNotEnabled()
    }

    @Test
    fun `F-PAG-05 la ricevuta di un pagamento aperto si collega con la prima scelta`() {
        mostra(listOf(ricevuta()), altro = Letto(bolletta))
        c("Sembra la ricevuta di «Bolletta della luce». Scade lunedì 28. Se la colleghi, lo segno come pagato.")
        premi("Collega")
        assertEquals("ABBINA", scelte.single().substringBefore(' '))
        compose.fotografa("proposta-ricevuta-$scala")
    }

    @Test
    fun `F-PAG-05 di un pagamento già segnato a mano si dice che chi e quando non cambiano`() {
        mostra(listOf(ricevuta()), altro = Letto(bolletta.copy(stato = StatoPagamento.pagato)))
        c("Sembra la ricevuta di «Bolletta della luce»: il pagamento è già segnato come fatto. Se la colleghi, chi ha pagato e quando non cambia.")
        nonC("lo segno come pagato")
        premi("Collega")
        assertEquals("ABBINA", scelte.single().substringBefore(' '))
    }

    private val bolletta = voci.aggiungiPagamento("Bolletta della luce", 8_430, oggi.plusDays(3), "Energia inventata")
    private fun ricevuta() = Proposta.DiPagamento(voci.aggiungiPagamento("Luce", 8_430, null, "Energia inventata", da = nota, saldato = true))

    @Test
    fun `F-PAG-05 finché non si sa quale pagamento, Collega non si preme e le altre scelte sì`() {
        mostra(listOf(ricevuta()), altro = Letto(inCorso = true))
        c("Controllo quale")
        compose.onNode(hasText("Collega") and hasClickAction()).assertIsNotEnabled()
        premi("Già pagato")
        assertEquals(listOf("PAGATO"), scelte.map { it.substringBefore(' ') })
    }

    @Test
    fun `F-PAG-05 di un altro pagamento, letto prima, non si dice il nome`() {
        mostra(listOf(ricevuta()), altro = Letto(bolletta.copy(id = "ALTRO", causale = "Altra bolletta")))
        nonC("Altra bolletta")
        compose.onNode(hasText("Collega") and hasClickAction()).assertIsNotEnabled()
    }

    @Test
    fun `F-PAG-05 se il pagamento non si legge lo dice, e si segna pagata senza collegarla`() {
        mostra(listOf(ricevuta()), altro = Letto(errore = ErroreForesta.ReteAssente(IOException())))
        c("non riesco a leggere quale")
        compose.onNode(hasText("Collega") and hasClickAction()).assertIsNotEnabled()
        premi("Già pagato")
        assertEquals(1, scelte.size)
        compose.fotografa("proposta-ricevuta-non-letta-$scala")
    }

    @Test
    fun `F-PAG-05 se il pagamento ha già una ricevuta non si propone di collegarla`() {
        mostra(listOf(ricevuta()), altro = Letto(bolletta.copy(stato = StatoPagamento.pagato, ricevuta = ricevuta().provenienza!!.fonte)))
        c("non si può più collegare")
        nonC("Collega")
        premi("Già pagato")
        assertEquals(1, scelte.size)
    }

    @Test
    fun `F-HOM-05 dal dettaglio stesso la decisione di un altro si chiude, non si apre`() {
        val decisa = recita.copy(recita.evento.copy(stato = StatoEvento.confermato, decisione = voci.decisione(Autore(sara.id, "Sara"))))
        mostra(emptyList(), StatoProposte(EsitoProposta.GiaDecisa(decisa)), apri = null)
        nonC("Apri")
        premi("Chiudi")
        assertEquals(listOf("chiudi"), scelte)
    }

    @Test
    fun `F-PAG-02 importo e scadenza, con le due conferme`() {
        val p = voci.aggiungiPagamento("Riparazione", 12_000, LocalDate.of(2026, 12, 20), "Idraulico inventato", da = nota)
        mostra(listOf(Proposta.DiPagamento(p)))
        c("Riparazione, 120,00\u00A0€")
        c("Idraulico inventato. In ritardo, scadeva domenica 20 dicembre")
        premi("Da pagare")
        premi("Già pagato")
        assertEquals(listOf("DA_PAGARE", "PAGATO"), scelte.map { it.substringBefore(' ') })
    }

    @Test
    fun `Annulla dopo la decisione`() {
        mostra(emptyList(), StatoProposte(EsitoProposta.Mia(recita, Scelta.CALENDARIO)), StatoAzione(avviso = R.string.errore_rete))
        c("Recita: aggiunto al calendario")
        premi("Annulla")
        assertEquals(listOf("annulla"), scelte)
        compose.fotografa("proposta-esito-$scala")
    }

    @Test
    fun `F-HOM-05 la decisione di un altro si dice con il suo nome`() {
        val decisa = recita.copy(recita.evento.copy(stato = StatoEvento.confermato, decisione = voci.decisione(Autore(sara.id, "Sara"))))
        mostra(emptyList(), StatoProposte(EsitoProposta.GiaDecisa(decisa)))
        c("Sara l’ha già aggiunto al calendario")
        nonC("Annulla")
        premi("Apri")
        assertEquals(listOf("apri"), scelte)
    }

    @Test
    fun `F-HOM-05 la mia da un altro telefono, e uno scarto si chiude soltanto`() {
        val p = voci.aggiungiPagamento("Luce", 8_430, null, "Energia inventata", da = nota, stato = StatoPagamento.scartato) {
            copy(decisione = voci.decisione(Autore(io!!, "Ema")))
        }
        mostra(emptyList(), StatoProposte(EsitoProposta.GiaDecisa(Proposta.DiPagamento(p))))
        c("L’hai già scartato")
        nonC("collegato")
        premi("Chiudi")
        assertEquals(listOf("chiudi"), scelte)
    }

    @Test
    fun `F-PAG-05 una ricevuta collegata da un altro non si dice scartata`() {
        val p = voci.aggiungiPagamento("Luce", 8_430, null, "Energia inventata", da = nota, stato = StatoPagamento.scartato) {
            copy(decisione = voci.decisione(Autore("altro", "Sara")))
        }.copy(abbinatoA = "ALTRO")
        mostra(emptyList(), StatoProposte(EsitoProposta.GiaDecisa(Proposta.DiPagamento(p))))
        c("Sara l’ha già collegato a un altro pagamento")
        nonC("scartato")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "scala {0}")
        fun scale() = listOf(1f, 2f)
    }
}
