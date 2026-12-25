package app.foresta.famiglia

import app.foresta.contratto.models.Autore
import app.foresta.contratto.models.Categoria
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.StatoEvento
import app.foresta.contratto.models.StatoPagamento
import app.foresta.contratto.models.TipoDocumento
import app.foresta.dati.ErroreForesta
import app.foresta.famiglia.BackendFinto.Companion.membro
import app.foresta.famiglia.calendario.EventoModello
import app.foresta.famiglia.proposte.EsitoProposta
import app.foresta.famiglia.proposte.Proposta
import app.foresta.famiglia.proposte.ProposteModello
import app.foresta.famiglia.proposte.Scelta
import app.foresta.famiglia.proposte.collegabile
import app.foresta.famiglia.proposte.ricevutaDi
import app.foresta.famiglia.proposte.daMostrare
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.concurrent.CountDownLatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ProposteTest {
    @get:Rule
    val banco = Banco()
    private val voci get() = banco.backend.voci
    private val sara = membro('S', "Sara", Colore.sole)
    private val oggi = LocalDate.of(2026, 12, 25)
    private val modello by lazy { ProposteModello(banco.foresta, banco.operazioni) }
    private val esito get() = modello.stato.value.esito

    private fun evento() = Proposta.DiEvento(voci.aggiungiEvento("Recita", oggi.plusDays(3), "16:30", da = nota()))
    private fun nota() = banco.backend.contenuti.aggiungi("Recita lunedì", Categoria.nota)
    private fun fattura(fornitore: String = "Idraulico inventato") =
        Proposta.DiPagamento(voci.aggiungiPagamento("Riparazione", 12_000, oggi.plusDays(9), fornitore, da = banco.backend.contenuti.aggiungi("Fattura")))

    private fun ricevuta() = Proposta.DiPagamento(
        voci.aggiungiPagamento(
            "Riparazione", 12_000, null, "Idraulico inventato",
            da = banco.backend.contenuti.aggiungi("Ricevuta") { copy(tipoDocumento = TipoDocumento.ricevuta, dataDocumento = oggi.minusDays(2)) },
        ),
    )

    private fun guarda(proposta: Proposta) {
        modello.guarda(proposta)
        banco.fino(modello.altro)
    }

    private fun decidi(proposta: Proposta, scelta: Scelta) {
        modello.decidi(proposta, scelta)
        banco.fino(modello)
    }

    @Test
    fun `F-CAL-03 si conferma, sparisce subito e si annulla`() {
        banco.entra(sara)
        val proposta = evento()
        decidi(proposta, Scelta.CALENDARIO)
        assertEquals(StatoEvento.confermato, voci.evento(proposta.id).stato)
        assertEquals(emptyList<Proposta>(), modello.stato.value.daMostrare(listOf(proposta)))
        modello.annulla()
        banco.fino(modello)
        assertNull(esito)
        val dopo = voci.evento(proposta.id)
        assertEquals(StatoEvento.proposto, dopo.stato)
        // Tornata da decidere è una versione nuova: si rivede.
        assertEquals(1, modello.stato.value.daMostrare(listOf(Proposta.DiEvento(dopo))).size)
    }

    @Test
    fun `F-PAG-02 ogni scelta arriva al server con il suo esito`() {
        banco.entra(sara)
        val stati = listOf(Scelta.DA_PAGARE, Scelta.PAGATO, Scelta.SCARTA).map { scelta ->
            fattura().also { decidi(it, scelta) }.let { voci.pagamento(it.id).stato }
        }
        assertEquals(listOf(StatoPagamento.da_pagare, StatoPagamento.pagato, StatoPagamento.scartato), stati)
    }

    @Test
    fun `F-PAG-05 l'abbinamento segna pagato l'altro, e annullarlo riporta tutti e due com'erano`() {
        banco.entra(sara)
        val bolletta = voci.aggiungiPagamento("Bolletta", 12_000, oggi.plusDays(2), "Idraulico inventato")
        assertNull(fattura().pagamento.abbinabileA)
        val ricevuta = ricevuta()
        assertEquals(bolletta.id, ricevuta.pagamento.abbinabileA)
        guarda(ricevuta)
        decidi(ricevuta, Scelta.ABBINA)
        assertEquals(StatoPagamento.pagato, voci.pagamento(bolletta.id).stato)
        assertEquals(oggi.minusDays(2), voci.pagamento(bolletta.id).pagatoIl)
        assertEquals(StatoPagamento.scartato, voci.pagamento(ricevuta.id).stato)
        assertEquals(bolletta.id, voci.pagamento(ricevuta.id).abbinatoA)
        modello.annulla()
        banco.fino(modello)
        assertNull(modello.azione.value.avviso)
        assertEquals(StatoPagamento.da_pagare, voci.pagamento(bolletta.id).stato)
        assertNull(voci.pagamento(bolletta.id).ricevuta)
        assertNull(voci.pagamento(ricevuta.id).abbinatoA)
        assertEquals(StatoPagamento.proposto, voci.pagamento(ricevuta.id).stato)
    }

    @Test
    fun `F-PAG-05 se il primo di due pagamenti uguali lo elimina un altro, si collega al secondo solo dopo averlo letto`() {
        banco.entra(sara)
        val seconda = voci.aggiungiPagamento("Rata di gennaio", 12_000, oggi.plusDays(30), "Idraulico inventato")
        val prima = voci.aggiungiPagamento("Rata di dicembre", 12_000, oggi.plusDays(2), "Idraulico inventato")
        val vista = ricevuta()
        assertEquals("quello che scade prima", prima.id, vista.ricevutaDi)
        guarda(vista)
        assertEquals("Rata di dicembre", modello.altro.stato.value.collegabile!!.causale)

        voci.cambiaPagamento(prima.id) { copy(eliminatoIl = OffsetDateTime.now()) }
        val riletta = Proposta.DiPagamento(voci.pagamento(vista.id))
        assertEquals("la proposta non è cambiata", vista.etag, riletta.etag)
        assertEquals(seconda.id, riletta.ricevutaDi)
        val lente = CountDownLatch(1)
        banco.backend.letture = lente
        modello.guarda(riletta)
        assertEquals(R.string.proposta_cambiata, modello.azione.value.avviso)
        decidi(riletta, Scelta.ABBINA)
        assertEquals("non ancora letto", 0, banco.richieste("POST", "pagamenti/${vista.id}/conferma"))
        lente.countDown()
        banco.fino(modello.altro)
        assertEquals("Rata di gennaio", modello.altro.stato.value.collegabile!!.causale)
        decidi(riletta, Scelta.ABBINA)
        assertEquals(StatoPagamento.pagato, voci.pagamento(seconda.id).stato)
        assertNull(voci.pagamento(prima.id).ricevuta)
    }

    @Test
    fun `F-PAG-05 a un pagamento segnato a mano la ricevuta si collega senza cambiare chi e quando`() {
        banco.entra(sara)
        voci.aggiungiPagamento("Rata aperta", 12_000, oggi.plusDays(2), "Idraulico inventato")
        val aMano = voci.aggiungiPagamento("Rata pagata", 12_000, oggi.minusDays(9), "Idraulico inventato")
        voci.cambiaPagamento(aMano.id) { copy(stato = StatoPagamento.pagato, pagatoIl = oggi.minusDays(7), pagatoDa = Autore(sara.id, "Sara")) }
        val ricevuta = ricevuta()
        assertEquals("viene prima di quello aperto", aMano.id, ricevuta.ricevutaDi)
        guarda(ricevuta)
        decidi(ricevuta, Scelta.ABBINA)
        voci.pagamento(aMano.id).run {
            assertEquals(Triple(StatoPagamento.pagato, oggi.minusDays(7), sara.id), Triple(stato, pagatoIl, pagatoDa!!.membroId))
            assertEquals(ricevuta.provenienza!!.fonte.contenutoId, this.ricevuta!!.contenutoId)
        }
        modello.annulla()
        banco.fino(modello)
        assertEquals(StatoPagamento.pagato to null, voci.pagamento(aMano.id).run { stato to this.ricevuta })
    }

    @Test
    fun `F-PAG-05 se il pagamento non si legge o non c'è più, la ricevuta si segna pagata senza collegarla`() {
        banco.entra(sara)
        val bolletta = voci.aggiungiPagamento("Bolletta", 12_000, oggi.plusDays(2), "Idraulico inventato")
        val ricevuta = ricevuta()
        banco.backend.offline = true
        guarda(ricevuta)
        assertTrue(modello.altro.stato.value.errore is ErroreForesta.ReteAssente)
        banco.backend.offline = false
        decidi(ricevuta, Scelta.ABBINA)
        assertEquals(StatoPagamento.proposto, voci.pagamento(ricevuta.id).stato)

        val sparito = Proposta.DiPagamento(ricevuta.pagamento.copy(abbinabileA = "01JZZZZZZZZZZZZZZZZZZZZZZZ"))
        guarda(sparito)
        assertTrue(modello.altro.stato.value.sparito)
        decidi(sparito, Scelta.PAGATO)
        assertEquals(StatoPagamento.pagato, voci.pagamento(ricevuta.id).stato)
        assertEquals(StatoPagamento.da_pagare, voci.pagamento(bolletta.id).stato)
    }

    @Test
    fun `F-PAG-05 un pagamento che ha già una ricevuta non si può più collegare, anche se la proposta lo dice ancora`() {
        banco.entra(sara)
        val bolletta = voci.aggiungiPagamento("Bolletta", 12_000, oggi.plusDays(2), "Idraulico inventato")
        val ricevuta = ricevuta()
        voci.cambiaPagamento(bolletta.id) { copy(stato = StatoPagamento.pagato, ricevuta = ricevuta.provenienza!!.fonte) }
        guarda(ricevuta)
        assertNull(modello.altro.stato.value.collegabile)
        decidi(ricevuta, Scelta.ABBINA)
        assertEquals(0, banco.richieste("POST", "pagamenti/${ricevuta.id}/conferma"))
    }

    @Test
    fun `F-PAG-05 si abbina al pagamento che si è visto, non a uno uguale arrivato dopo`() {
        banco.entra(sara)
        val bolletta = voci.aggiungiPagamento("Bolletta", 12_000, oggi.plusDays(2), "Idraulico inventato")
        val ricevuta = ricevuta()
        guarda(ricevuta)
        val gemella = voci.aggiungiPagamento("Altra bolletta", 12_000, oggi, "Idraulico inventato")
        voci.cambiaPagamento(bolletta.id) { copy(stato = StatoPagamento.pagato) }
        decidi(ricevuta, Scelta.ABBINA)
        assertEquals(R.string.proposta_non_compatibile, modello.azione.value.avviso)
        assertEquals(StatoPagamento.da_pagare, voci.pagamento(gemella.id).stato)
        assertEquals(StatoPagamento.proposto, voci.pagamento(ricevuta.id).stato)
    }

    @Test
    fun `F-HOM-05 se ha già deciso un altro si vede la sua decisione, senza errore e senza Annulla`() {
        banco.entra(sara)
        val proposta = evento()
        voci.cambiaEvento(proposta.id) { copy(stato = StatoEvento.scartato, decisione = voci.decisione(Autore(sara.id, "Sara"))) }
        decidi(proposta, Scelta.CALENDARIO)
        val adesso = (esito as EsitoProposta.GiaDecisa).proposta as Proposta.DiEvento
        assertEquals("Sara", adesso.evento.decisione!!.membro.nome)
        assertNull(modello.azione.value.avviso)
        modello.annulla()
        assertTrue(!modello.azione.value.inCorso)
        assertEquals(StatoEvento.scartato, voci.evento(proposta.id).stato)
    }

    @Test
    fun `F-HOM-05 se un altro decide e poi ci ripensa, la proposta torna da decidere senza errore`() {
        banco.entra(sara)
        val proposta = evento()
        voci.cambiaEvento(proposta.id) { copy(stato = StatoEvento.scartato, decisione = voci.decisione(Autore(sara.id, "Sara"))) }
        // Il rifiuto è già partito quando viene riproposta.
        banco.backend.primaDiRispondere = { r ->
            if (r.url.encodedPath.endsWith("/conferma")) voci.cambiaEvento(proposta.id) { copy(stato = StatoEvento.proposto, decisione = null) }
        }
        decidi(proposta, Scelta.CALENDARIO)
        assertNull(esito)
        assertNull(modello.azione.value.avviso)
        assertEquals(1, modello.stato.value.daMostrare(listOf(Proposta.DiEvento(voci.evento(proposta.id)))).size)
        banco.backend.primaDiRispondere = {}
        decidi(Proposta.DiEvento(voci.evento(proposta.id)), Scelta.CALENDARIO)
        assertEquals(StatoEvento.confermato, voci.evento(proposta.id).stato)
    }

    @Test
    fun `se si perde la risposta di Annulla, ripeterlo trova la proposta già tornata`() {
        banco.entra(sara)
        val proposta = evento()
        decidi(proposta, Scelta.CALENDARIO)
        // Anche quelle ripetute da OkHttp.
        banco.backend.rispostePerse = 100
        modello.annulla()
        banco.fino(modello)
        banco.backend.rispostePerse = 0
        assertEquals("il server l'ha eseguito", StatoEvento.proposto, voci.evento(proposta.id).stato)
        assertTrue(modello.azione.value.avviso != null)
        assertTrue(esito is EsitoProposta.Mia)
        modello.annulla()
        banco.fino(modello)
        assertNull(modello.azione.value.avviso)
        assertNull(esito)
        assertEquals(StatoEvento.proposto, voci.evento(proposta.id).stato)
    }

    @Test
    fun `una proposta scartata non torna se il suo contenuto è nel cestino`() {
        banco.entra(sara)
        val nota = nota()
        val evento = voci.aggiungiEvento("Recita", oggi, da = nota, stato = StatoEvento.scartato)
        banco.backend.contenuti.elimina(nota.id)
        val modello = EventoModello(banco.foresta, banco.operazioni, evento.id)
        modello.evento.davanti(true)
        banco.fino(modello.evento)
        modello.riproponi()
        banco.fino(modello)
        assertEquals(R.string.errore_stato, modello.azione.value.avviso)
        assertEquals(StatoEvento.scartato, voci.evento(evento.id).stato)
    }

    @Test
    fun `F-CAL-03 una proposta cambiata non si conferma senza riguardarla`() {
        banco.entra(sara)
        val proposta = evento()
        voci.cambiaEvento(proposta.id) { copy(ora = "18:00") }
        decidi(proposta, Scelta.CALENDARIO)
        assertEquals(StatoEvento.proposto, voci.evento(proposta.id).stato)
        assertEquals(R.string.proposta_cambiata, modello.azione.value.avviso)
        assertNull(esito)
    }

    @Test
    fun `Annulla dopo che un altro ha cambiato l'evento lo dice, e la seconda volta riesce`() {
        banco.entra(sara)
        val proposta = evento()
        decidi(proposta, Scelta.CALENDARIO)
        voci.cambiaEvento(proposta.id) { copy(ora = "18:00") }
        modello.annulla()
        banco.fino(modello)
        assertEquals(R.string.proposta_cambiata, modello.azione.value.avviso)
        assertEquals(StatoEvento.confermato, voci.evento(proposta.id).stato)
        modello.annulla()
        banco.fino(modello)
        assertEquals(StatoEvento.proposto, voci.evento(proposta.id).stato)
        assertNull(esito)
    }

    @Test
    fun `F-NUC-08 la decisione di chi è uscito non si vede a chi entra`() {
        banco.entra(sara)
        val proposta = evento()
        val lente = CountDownLatch(1)
        banco.backend.modifiche = lente
        modello.decidi(proposta, Scelta.CALENDARIO)
        banco.finche("partita") { banco.backend.inAttesa == 1 }
        banco.cambiaPersona()
        lente.countDown()
        banco.fino(modello)
        assertNull(esito)
    }
}
