package app.foresta.famiglia.proposte

import androidx.lifecycle.viewModelScope
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.ConfermaPagamento
import app.foresta.contratto.models.DecisioneDaPrendere
import app.foresta.contratto.models.Evento
import app.foresta.contratto.models.Pagamento
import app.foresta.contratto.models.Provenienza
import app.foresta.contratto.models.StatoEvento
import app.foresta.contratto.models.StatoPagamento
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Foresta
import app.foresta.dati.Turno
import app.foresta.dati.giaDeciso
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.Letto
import app.foresta.famiglia.comuni.Lettore
import app.foresta.famiglia.comuni.ModelloAzioni
import app.foresta.famiglia.comuni.Operazioni
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Un evento o un pagamento che Foresta ha trovato e che qualcuno deve confermare (F-CAL-03, F-PAG-02). */
sealed interface Proposta {
    val id: String
    val etag: String
    val provenienza: Provenienza?
    val daDecidere: Boolean

    data class DiEvento(val evento: Evento) : Proposta {
        override val id get() = evento.id
        override val etag get() = evento.etag
        override val provenienza get() = evento.provenienza
        override val daDecidere get() = evento.stato == StatoEvento.proposto && evento.eliminatoIl == null
    }

    data class DiPagamento(val pagamento: Pagamento) : Proposta {
        override val id get() = pagamento.id
        override val etag get() = pagamento.etag
        override val provenienza get() = pagamento.provenienza
        override val daDecidere get() = pagamento.stato == StatoPagamento.proposto && pagamento.eliminatoIl == null
    }

    /** Se cambia, è un'altra proposta: chi l'aveva davanti deve riguardarla. Non dice nulla di [ricevutaDi]. */
    val versione get() = id + etag
}

/** Il pagamento a cui si può collegare. Il server lo sceglie a ogni lettura: può cambiare anche se la proposta è la stessa. */
val Proposta.ricevutaDi: String? get() = (this as? Proposta.DiPagamento)?.pagamento?.abbinabileA

/** Nullo se la decisione riguarda un contenuto, che si verifica altrove. */
fun DecisioneDaPrendere.proposta(): Proposta? = evento?.let(Proposta::DiEvento) ?: pagamento?.let(Proposta::DiPagamento)

enum class Scelta { CALENDARIO, DA_PAGARE, PAGATO, ABBINA, SCARTA }

/** Com'è finita l'ultima proposta. */
sealed interface EsitoProposta {
    /** L'ho decisa io, adesso: si può annullare. [proposta] è com'è diventata. */
    data class Mia(val proposta: Proposta, val scelta: Scelta) : EsitoProposta

    /** Ci aveva già pensato qualcuno. [proposta] è com'è adesso. */
    data class GiaDecisa(val proposta: Proposta) : EsitoProposta
}

/** @property decise versioni che non vanno più mostrate, anche se l'elenco non è ancora stato riletto. */
data class StatoProposte(val esito: EsitoProposta? = null, val decise: Set<String> = emptySet())

/** Il pagamento letto, se la ricevuta gli si può ancora collegare: è da pagare, o già segnato a mano e senza la sua. */
val Letto<Pagamento>.collegabile get() = dati?.takeIf {
    !sparito && it.eliminatoIl == null && it.ricevuta == null && it.stato in setOf(StatoPagamento.da_pagare, StatoPagamento.pagato)
}

/**
 * Conferma, scarto e "Annulla", uguali ovunque si vedano le proposte. L'elenco lo legge chi le mostra, e lo
 * rilegge quando `foresta.voci.cambiamenti` avvisa.
 */
class ProposteModello(private val foresta: Foresta, operazioni: Operazioni) : ModelloAzioni(operazioni) {
    private val _stato = MutableStateFlow(StatoProposte())
    val stato: StateFlow<StatoProposte> = _stato.asStateFlow()

    /** Quello di chi ha aperto la schermata, che non gli sopravvive. */
    private val mio = foresta.turno
    private var davanti: Proposta? = null

    /** F-PAG-05. Il pagamento che "Collega" segnerebbe come pagato: chi decide deve sapere quale. */
    val altro = Lettore(viewModelScope, foresta, foresta.voci.cambiamenti, foresta.contenuti.cambiamenti) {
        foresta.voci.pagamento(mio, davanti!!.ricevutaDi!!)
    }

    /** La [proposta] che si vede adesso. Se il server ha scelto un altro pagamento per la stessa ricevuta, lo si dice. */
    fun guarda(proposta: Proposta?) {
        val prima = davanti
        val cambiato = prima?.ricevutaDi != proposta?.ricevutaDi
        altro.davanti(false)
        davanti = proposta
        if (cambiato) altro.daCapo()
        if (cambiato && prima?.versione == proposta?.versione && azione.value.avviso == null) avvisa(R.string.proposta_cambiata)
        altro.davanti(proposta?.ricevutaDi != null)
    }

    /** Nessuno la guarda più, per ora: non serve tenerla aggiornata. */
    fun distogli() = altro.davanti(false)

    fun decidi(proposta: Proposta, scelta: Scelta) {
        // Si collega solo al pagamento che si è letto.
        if (scelta == Scelta.ABBINA && altro.stato.value.collegabile?.id != proposta.ricevutaDi) return
        invia(proposta, scelta)
    }

    private fun invia(proposta: Proposta, scelta: Scelta) = esegui { mio ->
        _stato.update { it.copy(esito = null) }
        val esito = try {
            EsitoProposta.Mia(invia(mio, proposta, scelta), scelta)
        } catch (e: ErroreForesta) {
            if (!e.giaDeciso) throw e
            // Se intanto l'ha riproposta, è di nuovo da decidere: l'elenco riletto la mostra.
            leggi(mio, proposta).takeIf { !it.daDecidere }?.let(EsitoProposta::GiaDecisa)
        }
        _stato.update { StatoProposte(esito, it.decise + proposta.versione) }
    }

    /** Solo dopo una decisione presa da qui. */
    fun annulla() {
        val esito = _stato.value.esito as? EsitoProposta.Mia ?: return
        val decisa = esito.proposta
        esegui { mio ->
            try {
                // Di un abbinamento il server ha restituito l'altro pagamento: la versione di questa si legge adesso.
                riproponi(mio, if (esito.scelta == Scelta.ABBINA) leggi(mio, decisa) else decisa)
            } catch (e: ErroreForesta.Rifiutato) {
                // La risposta di prima può essersi persa, o intanto è cambiata: "Annulla" vale per com'è adesso.
                val adesso = leggi(mio, decisa)
                if (!adesso.daDecidere) {
                    _stato.update { it.copy(esito = esito.copy(proposta = adesso)) }
                    throw e
                }
            }
            _stato.update { it.copy(esito = null) }
        }
    }

    fun dimentica() = _stato.update { it.copy(esito = null) }

    override fun testo(errore: ErroreForesta) = when (errore.codice) {
        CodiceErrore.versione_superata -> R.string.proposta_cambiata
        CodiceErrore.stato_non_compatibile -> R.string.proposta_non_compatibile
        else -> super.testo(errore)
    }

    private suspend fun invia(mio: Turno, proposta: Proposta, scelta: Scelta): Proposta {
        val voci = foresta.voci
        val (id, etag) = proposta.id to proposta.etag
        return when (proposta) {
            is Proposta.DiEvento ->
                Proposta.DiEvento(if (scelta == Scelta.SCARTA) voci.scartaEvento(mio, id, etag) else voci.confermaEvento(mio, id, etag))
            is Proposta.DiPagamento -> when (scelta) {
                Scelta.SCARTA -> Proposta.DiPagamento(voci.scartaPagamento(mio, id, etag))
                Scelta.PAGATO -> Proposta.DiPagamento(voci.confermaPagamento(mio, id, etag, ConfermaPagamento.Esito.pagato))
                Scelta.ABBINA -> proposta.also {
                    voci.confermaPagamento(mio, id, etag, ConfermaPagamento.Esito.abbina, proposta.pagamento.abbinabileA)
                }
                Scelta.DA_PAGARE, Scelta.CALENDARIO ->
                    Proposta.DiPagamento(voci.confermaPagamento(mio, id, etag, ConfermaPagamento.Esito.da_pagare))
            }
        }
    }

    private suspend fun riproponi(mio: Turno, proposta: Proposta) {
        when (proposta) {
            is Proposta.DiEvento -> foresta.voci.riproponiEvento(mio, proposta.id, proposta.etag)
            is Proposta.DiPagamento -> foresta.voci.riproponiPagamento(mio, proposta.id, proposta.etag)
        }
    }

    private suspend fun leggi(mio: Turno, proposta: Proposta) = when (proposta) {
        is Proposta.DiEvento -> Proposta.DiEvento(foresta.voci.evento(mio, proposta.id))
        is Proposta.DiPagamento -> Proposta.DiPagamento(foresta.voci.pagamento(mio, proposta.id))
    }
}
