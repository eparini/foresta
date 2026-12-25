package app.foresta.famiglia.archivio

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.foresta.contratto.models.Famiglia
import app.foresta.contratto.models.Pagamento
import app.foresta.contratto.models.StatoPagamento
import app.foresta.contratto.models.TipoVoce
import app.foresta.contratto.models.VoceCalendario
import app.foresta.dati.FiltroVoci
import app.foresta.dati.Foresta
import app.foresta.design.IconaVoce
import app.foresta.design.componenti.Azione
import app.foresta.design.componenti.Divisorio
import app.foresta.design.componenti.IconaSuFondo
import app.foresta.famiglia.R
import app.foresta.famiglia.calendario.RigaVoce
import app.foresta.famiglia.calendario.VersoCalendario
import app.foresta.famiglia.calendario.quandoDetto
import app.foresta.famiglia.comuni.DatiMancanti
import app.foresta.famiglia.comuni.Letto
import app.foresta.famiglia.comuni.Lettore
import app.foresta.famiglia.comuni.LocalOggi
import app.foresta.famiglia.comuni.Nota
import app.foresta.famiglia.comuni.TitoloConAzione
import app.foresta.famiglia.comuni.TitoloSezione
import app.foresta.famiglia.comuni.blocco
import app.foresta.famiglia.comuni.giornoIntero
import app.foresta.famiglia.comuni.iconaArea
import app.foresta.famiglia.comuni.oggiARoma
import app.foresta.famiglia.contenuti.ParteScheda
import app.foresta.famiglia.pagamenti.RigaPagamento
import java.time.LocalDate

/** Un evento o un pagamento che aspetta. Uno dei due. */
data class Prossima(val evento: VoceCalendario? = null, val pagamento: Pagamento? = null) {
    val chiave get() = "arrivo-" + (evento?.let { it.id + it.giorno } ?: pagamento!!.id)

    /** Una scadenza passata viene prima di tutto, una che non c'è in fondo. */
    internal val giorno get() = evento?.giorno ?: pagamento?.scadenza ?: LocalDate.MAX
}

/** F-SEZ-02: ciò che aspetta una persona o un'area. Anche i pagamenti in ritardo o senza scadenza, che in calendario non si vedono. */
class InArrivoModello(private val foresta: Foresta, private val filtro: FiltroVoci, private val oggi: () -> LocalDate = ::oggiARoma) : ViewModel() {
    private val mio = foresta.turno
    val prossime = Lettore(viewModelScope, foresta, foresta.voci.cambiamenti, foresta.contenuti.cambiamenti) {
        val da = oggi()
        val eventi = foresta.voci.calendario(mio, da, da.plusMonths(MESI), TipoVoce.evento, filtro).map { Prossima(evento = it) }
        val pagamenti = foresta.voci.pagamenti(mio, StatoPagamento.da_pagare, filtro, limite = QUANTE).voci.map { Prossima(pagamento = it) }
        (eventi + pagamenti).sortedWith(compareBy({ it.giorno }, { it.evento?.ora.orEmpty() })).take(QUANTE)
    }

    private companion object {
        const val MESI = 3L
        const val QUANTE = 5
    }
}

fun LazyListScope.inArrivo(
    letto: Letto<List<Prossima>>,
    famiglia: Famiglia,
    riprova: () -> Unit,
    vai: VersoCalendario,
    pagamenti: () -> Unit,
) {
    blocco("arrivo-titolo") { TitoloConAzione(stringResource(R.string.in_arrivo), Azione(stringResource(R.string.tutti_i_pagamenti), pagamenti)) }
    val prossime = letto.dati
    when {
        prossime == null -> blocco("arrivo-attesa") { DatiMancanti(letto.errore, letto.inCorso, riprova, righe = 2) }
        prossime.isEmpty() -> blocco("arrivo-vuoto") { Nota(stringResource(R.string.niente_in_arrivo)) }
        else -> itemsIndexed(prossime, key = { _, p -> p.chiave }) { indice, voce ->
            ParteScheda(prima = indice == 0, ultima = indice == prossime.lastIndex) {
                if (indice > 0) Divisorio()
                RigaProssima(voce, famiglia, vai)
            }
        }
    }
    blocco("arrivo-contenuti") { TitoloSezione(stringResource(R.string.contenuti)) }
}

@Composable
private fun RigaProssima(voce: Prossima, famiglia: Famiglia, vai: VersoCalendario) {
    voce.pagamento?.let { p -> RigaPagamento(p, famiglia) { vai.pagamento(p.id) } }
    voce.evento?.let { e ->
        RigaVoce(e, quandoDetto(e), giornoIntero(e.giorno, LocalOggi.current()), { vai.apri(e) }) {
            IconaSuFondo(iconaArea(famiglia, e.areeIds) ?: IconaVoce.FESTA)
        }
    }
}
