package app.foresta.famiglia

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import app.foresta.contratto.models.Azione
import app.foresta.contratto.models.TipoAzione
import app.foresta.contratto.models.TipoVoce
import app.foresta.contratto.models.VoceCitata
import app.foresta.dati.FiltroContenuti
import app.foresta.dati.FiltroVoci
import app.foresta.famiglia.calendario.Calendario
import app.foresta.famiglia.calendario.CalendarioModello
import app.foresta.famiglia.calendario.DettaglioEvento
import app.foresta.famiglia.calendario.EventoModello
import app.foresta.famiglia.calendario.ModificaEvento
import app.foresta.famiglia.calendario.ModificaEventoModello
import app.foresta.famiglia.calendario.VersoCalendario
import app.foresta.famiglia.comuni.oggiARoma
import app.foresta.famiglia.contenuti.ElencoModello
import app.foresta.famiglia.pagamenti.DettaglioPagamento
import app.foresta.famiglia.pagamenti.ModificaPagamento
import app.foresta.famiglia.pagamenti.ModificaPagamentoModello
import app.foresta.famiglia.pagamenti.Pagamenti
import app.foresta.famiglia.pagamenti.PagamentiModello
import app.foresta.famiglia.pagamenti.PagamentoModello
import app.foresta.famiglia.pagamenti.ScegliRicevuta
import app.foresta.famiglia.pagamenti.VersoPagamenti
import app.foresta.famiglia.pagamenti.VersoPagamento
import app.foresta.famiglia.proposte.Proposta
import app.foresta.famiglia.proposte.ProposteModello
import app.foresta.famiglia.proposte.VersoProposte
import java.time.LocalDate
import kotlinx.serialization.Serializable

@Serializable
internal data object RottaCalendario

/** @property giorno quello della ricorrenza toccata, `YYYY-MM-DD`. */
@Serializable
internal data class RottaEvento(val id: String, val giorno: String? = null)

/** Senza [id] l'evento è nuovo e parte da [giorno]. */
@Serializable
internal data class RottaModificaEvento(val id: String? = null, val giorno: String? = null)

@Serializable
internal data class RottaPagamenti(val membroId: String? = null, val areaId: String? = null)

@Serializable
internal data class RottaPagamento(val id: String)

/** Senza [id] il pagamento è nuovo, e parte dalla persona e dall'area che si stavano guardando. */
@Serializable
internal data class RottaModificaPagamento(val id: String? = null, val membroId: String? = null, val areaId: String? = null)

@Serializable
internal data class RottaRicevuta(val id: String)

/** Dove porta un evento o un pagamento citato nella chat. */
internal fun rottaDi(voce: VoceCitata): Any = if (voce.tipo == TipoVoce.evento) RottaEvento(voce.id) else RottaPagamento(voce.id)

/** Dove porta ciò che ha fatto un'azione della chat. Nullo se non si può aprire. */
internal fun rottaDi(azione: Azione): Any? = azione.risultatoId?.let {
    when (azione.tipo) {
        TipoAzione.crea_evento -> RottaEvento(it)
        TipoAzione.crea_pagamento -> RottaPagamento(it)
        TipoAzione.crea_nota, TipoAzione.correggi_contenuto -> RottaContenuto(it)
        TipoAzione.modifica_lista -> null // Le liste arrivano con F-LIS: qui andrà `RottaListe(it)`.
    }
}

internal fun versoCalendario(apri: (Any) -> Unit) = VersoCalendario(
    evento = { id, giorno -> apri(RottaEvento(id, giorno.toString())) },
    pagamento = { apri(RottaPagamento(it)) },
    nuovo = { apri(RottaModificaEvento(giorno = it.toString())) },
)

/** Dove portano le proposte, ovunque si vedano. */
internal fun versoProposte(apri: (Any) -> Unit, contenuto: ((String, Int?) -> Unit)?) = VersoProposte(
    modifica = {
        when (it) {
            is Proposta.DiEvento -> apri(RottaModificaEvento(it.id))
            is Proposta.DiPagamento -> apri(RottaModificaPagamento(it.id))
        }
    },
    apri = {
        when (it) {
            is Proposta.DiEvento -> apri(RottaEvento(it.id))
            is Proposta.DiPagamento -> apri(RottaPagamento(it.id))
        }
    },
    fonte = contenuto,
)

/** Calendario e pagamenti (F-CAL, F-PAG). */
internal fun NavGraphBuilder.tempoEDenaro(
    dipendenze: Dipendenze,
    apri: (Any) -> Unit,
    indietro: () -> Unit,
    contenuto: (String, Int?) -> Unit,
) {
    val foresta = dipendenze.foresta
    val operazioni = dipendenze.operazioni
    val oggi = { oggiARoma(dipendenze.orologioLocale()) }

    @Composable
    fun lettura() = foresta.lettura.collectAsStateWithLifecycle()

    composable<RottaCalendario> {
        val lettura by lettura()
        Calendario(viewModel { CalendarioModello(foresta, createSavedStateHandle(), oggi) }, lettura, versoCalendario(apri))
    }
    composable<RottaEvento> { voce ->
        val lettura by lettura()
        val (id, giorno) = voce.toRoute<RottaEvento>()
        DettaglioEvento(
            viewModel { EventoModello(foresta, operazioni, id) },
            viewModel { ProposteModello(foresta, operazioni) },
            lettura,
            giorno?.let(LocalDate::parse),
            indietro,
            modifica = { apri(RottaModificaEvento(id)) },
            contenuto,
        )
    }
    composable<RottaModificaEvento> { voce ->
        val lettura by lettura()
        val (id, giorno) = voce.toRoute<RottaModificaEvento>()
        ModificaEvento(
            viewModel { ModificaEventoModello(foresta, operazioni, createSavedStateHandle(), id, giorno?.let(LocalDate::parse)) },
            lettura,
            indietro,
        )
    }
    composable<RottaPagamenti> { voce ->
        val lettura by lettura()
        val (membroId, areaId) = voce.toRoute<RottaPagamenti>()
        Pagamenti(
            viewModel { PagamentiModello(foresta, createSavedStateHandle(), FiltroVoci(membroId, areaId), oggi) },
            viewModel { ProposteModello(foresta, operazioni) },
            lettura,
            indietro,
            VersoPagamenti(
                pagamento = { apri(RottaPagamento(it)) },
                nuovo = { apri(RottaModificaPagamento(membroId = it.membroId, areaId = it.areaId)) },
                proposte = versoProposte(apri, contenuto),
            ),
        )
    }
    composable<RottaPagamento> { voce ->
        val lettura by lettura()
        val id = voce.toRoute<RottaPagamento>().id
        DettaglioPagamento(
            viewModel { PagamentoModello(foresta, operazioni, id) },
            viewModel { ProposteModello(foresta, operazioni) },
            lettura,
            indietro,
            VersoPagamento(
                modifica = { apri(RottaModificaPagamento(id)) },
                ricevuta = { apri(RottaRicevuta(id)) },
                contenuto = contenuto,
                pagamento = { apri(RottaPagamento(it)) },
            ),
        )
    }
    composable<RottaModificaPagamento> { voce ->
        val lettura by lettura()
        val (id, membroId, areaId) = voce.toRoute<RottaModificaPagamento>()
        ModificaPagamento(
            viewModel { ModificaPagamentoModello(foresta, operazioni, createSavedStateHandle(), id, FiltroVoci(membroId, areaId), oggi) },
            lettura,
            indietro,
        )
    }
    composable<RottaRicevuta> { voce ->
        val lettura by lettura()
        val id = voce.toRoute<RottaRicevuta>().id
        ScegliRicevuta(
            viewModel { PagamentoModello(foresta, operazioni, id) },
            viewModel { ElencoModello(foresta, FiltroContenuti()) },
            lettura,
            indietro,
        )
    }
}
