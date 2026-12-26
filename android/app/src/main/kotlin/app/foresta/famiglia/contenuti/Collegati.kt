package app.foresta.famiglia.contenuti

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.foresta.contratto.models.Contenuto
import app.foresta.contratto.models.Evento
import app.foresta.contratto.models.Famiglia
import app.foresta.contratto.models.Pagamento
import app.foresta.contratto.models.StatoEvento
import app.foresta.contratto.models.StatoPagamento
import app.foresta.design.IconaVoce
import app.foresta.design.componenti.Azione
import app.foresta.design.componenti.Divisorio
import app.foresta.design.componenti.IconaSuFondo
import app.foresta.design.componenti.PannelloDecisione
import app.foresta.design.componenti.Riga
import app.foresta.design.componenti.SchedaElenco
import app.foresta.famiglia.R
import app.foresta.famiglia.calendario.prossima
import app.foresta.famiglia.comuni.LocalOggi
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.comuni.TitoloSezione
import app.foresta.famiglia.comuni.elenco
import app.foresta.famiglia.comuni.giornoVicino
import app.foresta.famiglia.comuni.iconaArea
import app.foresta.famiglia.comuni.importo
import app.foresta.famiglia.comuni.nome
import app.foresta.famiglia.comuni.oraDetta
import app.foresta.famiglia.comuni.scadenzaDetta
import app.foresta.famiglia.pagamenti.RigaPagamento
import app.foresta.famiglia.proposte.Proposta

/** Che cosa si può fare con gli eventi e i pagamenti di un contenuto (F-SEZ-04). */
class AzioniCollegati(
    val evento: (String) -> Unit = {},
    val pagamento: (String) -> Unit = {},
    val segnaPagato: (Pagamento) -> Unit = {},
    val proposte: @Composable (List<Proposta>) -> Unit = {},
)

val Contenuto.proposte: List<Proposta>
    get() = (collegati.eventi.map(Proposta::DiEvento) + collegati.pagamenti.map(Proposta::DiPagamento)).filter { it.daDecidere }

/** I confermati nati da qui: di quelli di cui è solo la ricevuta non si chiede nulla (F-ELI-04). */
class NatiDaQui(val eventi: Int, val pagamenti: Int) {
    val nessuno get() = eventi + pagamenti == 0

    constructor(contenuto: Contenuto) : this(
        contenuto.collegati.eventi.count { it.stato == StatoEvento.confermato && it.provenienza?.fonte?.contenutoId == contenuto.id },
        contenuto.collegati.pagamenti.count { it.stato.aperto && it.provenienza?.fonte?.contenutoId == contenuto.id },
    )
}

private val StatoPagamento.aperto get() = this == StatoPagamento.da_pagare || this == StatoPagamento.pagato

@Composable
fun anche(nati: NatiDaQui): String = stringResource(
    R.string.elimina_anche,
    elenco(
        listOfNotNull(
            pluralStringResource(R.plurals.quanti_eventi, nati.eventi, nati.eventi).takeIf { nati.eventi > 0 },
            pluralStringResource(R.plurals.quanti_pagamenti, nati.pagamenti, nati.pagamenti).takeIf { nati.pagamenti > 0 },
        ),
    ),
)

/** Le proposte, o il primo pagamento da fare: una decisione sola per schermata. */
@Composable
fun Decisioni(contenuto: Contenuto, azione: StatoAzione, collegati: AzioniCollegati) {
    collegati.proposte(contenuto.proposte) // Anche senza più proposte resta l'esito dell'ultima.
    if (contenuto.proposte.isNotEmpty()) return
    val pagamento = contenuto.collegati.pagamenti.find { it.stato == StatoPagamento.da_pagare } ?: return
    val scadenza = scadenzaDetta(pagamento.scadenza, pagamento.inRitardo, LocalOggi.current())
    PannelloDecisione(
        "${pagamento.nome}. $scadenza",
        importo(pagamento.importoCentesimi, pagamento.valuta),
        Azione(stringResource(R.string.segna_pagato)) { collegati.segnaPagato(pagamento) },
        abilitato = !azione.inCorso,
    )
}

@Composable
fun ElementiCollegati(contenuto: Contenuto, famiglia: Famiglia, collegati: AzioniCollegati) {
    val eventi = contenuto.collegati.eventi.filter { it.stato == StatoEvento.confermato }
    val pagamenti = contenuto.collegati.pagamenti.filter { it.stato.aperto }
    if (eventi.isEmpty() && pagamenti.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TitoloSezione(stringResource(R.string.collegati))
        SchedaElenco {
            eventi.forEachIndexed { indice, evento ->
                if (indice > 0) Divisorio()
                RigaEvento(evento, famiglia) { collegati.evento(evento.id) }
            }
            pagamenti.forEachIndexed { indice, pagamento ->
                if (indice > 0 || eventi.isNotEmpty()) Divisorio()
                RigaPagamento(pagamento, famiglia) { collegati.pagamento(pagamento.id) }
            }
        }
    }
}

@Composable
private fun RigaEvento(evento: Evento, famiglia: Famiglia, apri: () -> Unit) = Riga(
    evento.titolo,
    Modifier.semantics { role = Role.Button },
    dettaglio = giornoVicino(evento.prossima(LocalOggi.current()), LocalOggi.current()).replaceFirstChar(Char::uppercase),
    valore = evento.ora?.let(::oraDetta),
    premi = apri,
) { IconaSuFondo(iconaArea(famiglia, evento.areeIds) ?: IconaVoce.FESTA) }
