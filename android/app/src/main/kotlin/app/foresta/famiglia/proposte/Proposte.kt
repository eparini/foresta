package app.foresta.famiglia.proposte

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.foresta.contratto.models.Autore
import app.foresta.contratto.models.Categoria
import app.foresta.contratto.models.Evento
import app.foresta.contratto.models.Pagamento
import app.foresta.contratto.models.StatoEvento
import app.foresta.contratto.models.StatoPagamento
import app.foresta.design.componenti.Azione
import app.foresta.design.componenti.PannelloDecisione
import app.foresta.design.componenti.RigaEsito
import app.foresta.design.componenti.SchedaAzione
import app.foresta.famiglia.R
import app.foresta.famiglia.calendario.prossima
import app.foresta.famiglia.comuni.Avviso
import app.foresta.famiglia.comuni.Letto
import app.foresta.famiglia.comuni.LocalOggi
import app.foresta.famiglia.comuni.Nota
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.comuni.giornoVicino
import app.foresta.famiglia.comuni.importo
import app.foresta.famiglia.comuni.nome
import app.foresta.famiglia.comuni.oraDetta
import app.foresta.famiglia.comuni.scadenzaDetta
import app.foresta.famiglia.comuni.statoDi

/**
 * Dove portano le proposte.
 *
 * @property modifica la proposta resta da confermare anche dopo averla corretta.
 * @property apri nullo dove è già aperta.
 * @property fonte il contenuto da cui arriva, alla pagina giusta. Nullo dove è già aperto.
 */
class VersoProposte(
    val modifica: (Proposta) -> Unit,
    val apri: ((Proposta) -> Unit)?,
    val fonte: ((contenutoId: String, pagina: Int?) -> Unit)?,
)

/**
 * La prima proposta da decidere, con l'esito dell'ultima e quante ne restano. Una alla volta: DESIGN 5, regola 3.
 * Non occupa spazio se non c'è nulla da mostrare: chi vuole un titolo sopra usa [daMostrare].
 *
 * @param io il membro che usa l'app.
 */
@Composable
fun Proposte(modello: ProposteModello, proposte: List<Proposta>, io: String?, vai: VersoProposte) {
    val azione by statoDi(modello)
    val stato by modello.stato.collectAsStateWithLifecycle()
    val altro by modello.altro.stato.collectAsStateWithLifecycle()
    val prima = stato.daMostrare(proposte).firstOrNull()
    LifecycleResumeEffect(modello, prima?.versione, prima?.ricevutaDi) {
        modello.guarda(prima)
        onPauseOrDispose { modello.distogli() }
    }
    ProposteContenuto(proposte, stato, azione, io, modello::decidi, modello::annulla, modello::dimentica, vai, altro)
}

/** Ciò che resta da decidere, senza quelle appena decise che l'elenco riporta ancora. */
fun StatoProposte.daMostrare(proposte: List<Proposta>) = proposte.filter { it.daDecidere && it.versione !in decise }

/** @param altro il pagamento a cui la prima proposta si può collegare. */
@Composable
fun ProposteContenuto(
    proposte: List<Proposta>,
    stato: StatoProposte,
    azione: StatoAzione,
    io: String?,
    decidi: (Proposta, Scelta) -> Unit,
    annulla: () -> Unit,
    dimentica: () -> Unit,
    vai: VersoProposte,
    altro: Letto<Pagamento> = Letto(),
) {
    val restano = stato.daMostrare(proposte)
    val prima = restano.firstOrNull()
    if (prima == null && stato.esito == null && azione.avviso == null) return
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when (val esito = stato.esito) {
            is EsitoProposta.Mia -> RigaEsito(testoEsito(esito), { if (!azione.inCorso) annulla() })
            is EsitoProposta.GiaDecisa -> GiaDecisa(esito.proposta, io, dimentica, vai.apri?.let { apri -> { apri(esito.proposta) } })
            null -> Unit
        }
        if (prima != null) PannelloProposta(prima, azione, { decidi(prima, it) }, vai, altro)
        Avviso(azione.avviso)
        if (restano.size > 1) Nota(pluralStringResource(R.plurals.altre_proposte, restano.size - 1, restano.size - 1))
    }
}

@Composable
fun PannelloProposta(proposta: Proposta, azione: StatoAzione, decidi: (Scelta) -> Unit, vai: VersoProposte, altro: Letto<Pagamento> = Letto()) {
    val oggi = LocalOggi.current()
    // Di un pagamento letto prima, se la ricevuta adesso è di un altro, non si dice nulla.
    val collegabile = altro.collegabile?.takeIf { it.id == proposta.ricevutaDi }
    val nonCePiu = altro.sparito || altro.dati != null && altro.collegabile == null
    val collega = proposta.ricevutaDi != null && !nonCePiu
    @Composable
    fun scelta(testo: Int, scelta: Scelta) = Azione(stringResource(testo)) { decidi(scelta) }
    val (titolo, scelte) = when (proposta) {
        is Proposta.DiEvento -> titoloEvento(proposta.evento) to listOf(scelta(R.string.aggiungi_al_calendario, Scelta.CALENDARIO))
        is Proposta.DiPagamento -> {
            val pagamento = proposta.pagamento
            val daPagare = scelta(R.string.da_pagare, Scelta.DA_PAGARE)
            val pagato = scelta(R.string.gia_pagato, Scelta.PAGATO)
            val scelte = when {
                collega -> listOf(scelta(R.string.abbina, Scelta.ABBINA), pagato, daPagare)
                pagamento.propostoPagato == true || proposta.ricevutaDi != null -> listOf(pagato, daPagare)
                else -> listOf(daPagare, pagato)
            }
            titoloPagamento(pagamento) to scelte
        }
    }
    val fonte = proposta.provenienza?.fonte?.takeIf { it.disponibile }
    val altre = listOfNotNull(
        scelta(R.string.scarta, Scelta.SCARTA),
        Azione(stringResource(R.string.modifica)) { vai.modifica(proposta) },
        vai.fonte?.takeIf { fonte != null }?.let { apri ->
            Azione(stringResource(R.string.vedi_fonte)) { apri(fonte!!.contenutoId, fonte.pagina) }
        },
    )
    val note = listOfNotNull(
        (proposta as? Proposta.DiPagamento)?.pagamento?.let { p ->
            val scadenza = scadenzaDetta(p.scadenza, p.scadenza?.isBefore(oggi) == true, oggi)
            if (p.causale != null && p.fornitore != null) "${p.fornitore}. $scadenza" else scadenza
        },
        when {
            proposta.ricevutaDi == null -> null
            collegabile?.stato == StatoPagamento.pagato -> stringResource(R.string.abbina_gia_pagato, collegabile.nome)
            collegabile != null ->
                stringResource(R.string.abbina_spiegazione, collegabile.nome, scadenzaDetta(collegabile.scadenza, collegabile.inRitardo, oggi))
            nonCePiu -> stringResource(R.string.abbina_sparito)
            altro.errore != null -> stringResource(R.string.abbina_non_letto)
            else -> stringResource(R.string.abbina_in_lettura)
        },
        dataIncerta(proposta),
    )
    PannelloDecisione(
        origine(proposta),
        titolo,
        scelte.first(),
        alternative = scelte.drop(1) + altre,
        abilitato = !azione.inCorso,
        pronta = !collega || collegabile != null,
        nota = note.joinToString("\n").ifEmpty { null },
    )
}

/** Il testo non diceva il giorno con sicurezza: si mostra che cosa diceva. */
@Composable
private fun dataIncerta(proposta: Proposta): String? {
    val provenienza = proposta.provenienza?.takeIf { !it.dataCerta } ?: return null
    return provenienza.citazione?.let { stringResource(R.string.data_incerta_citazione, it) } ?: stringResource(R.string.data_incerta)
}

@Composable
private fun origine(proposta: Proposta): String {
    val fonte = proposta.provenienza?.fonte
    val titolo = fonte?.titolo
    return when {
        titolo == null -> stringResource(R.string.da_confermare)
        fonte.categoria == Categoria.nota -> stringResource(R.string.trovato_nella_nota, titolo)
        else -> stringResource(R.string.trovato_in, titolo)
    }
}

@Composable
private fun titoloEvento(evento: Evento): String {
    val oggi = LocalOggi.current()
    val giorno = giornoVicino(evento.prossima(oggi), oggi)
    return evento.ora?.let { stringResource(R.string.evento_giorno_ora, evento.titolo, giorno, oraDetta(it)) }
        ?: stringResource(R.string.evento_giorno, evento.titolo, giorno)
}

@Composable
private fun titoloPagamento(pagamento: Pagamento) =
    stringResource(R.string.pagamento_importo, pagamento.nome, importo(pagamento.importoCentesimi, pagamento.valuta))

private val Proposta.titolo get() = when (this) {
    is Proposta.DiEvento -> evento.titolo
    is Proposta.DiPagamento -> pagamento.nome
}

@Composable
private fun testoEsito(esito: EsitoProposta.Mia): String = stringResource(
    when (esito.scelta) {
        Scelta.CALENDARIO -> R.string.esito_calendario
        Scelta.DA_PAGARE -> R.string.esito_da_pagare
        Scelta.PAGATO -> R.string.esito_pagato
        Scelta.ABBINA -> R.string.esito_abbinato
        Scelta.SCARTA -> R.string.esito_scartato
    },
    esito.proposta.titolo,
)

/** Non è un errore: la decisione di uno vale per tutti (F-HOM-05). */
@Composable
private fun GiaDecisa(proposta: Proposta, io: String?, chiudi: () -> Unit, apri: (() -> Unit)?) {
    val (decisione, scartata) = when (proposta) {
        is Proposta.DiEvento -> proposta.evento.decisione to (proposta.evento.stato == StatoEvento.scartato)
        is Proposta.DiPagamento -> proposta.pagamento.decisione to (proposta.pagamento.stato == StatoPagamento.scartato)
    }
    val pagamento = (proposta as? Proposta.DiPagamento)?.pagamento
    val pagato = pagamento?.stato == StatoPagamento.pagato
    val testo = when {
        pagamento?.abbinatoA != null -> R.string.gia_abbinato to R.string.gia_abbinato_io
        scartata -> R.string.gia_scartato to R.string.gia_scartato_io
        proposta is Proposta.DiEvento -> R.string.gia_in_calendario to R.string.gia_in_calendario_io
        pagato -> R.string.gia_segnato_pagato to R.string.gia_segnato_pagato_io
        else -> R.string.gia_da_pagare to R.string.gia_da_pagare_io
    }
    val chi: Autore? = decisione?.membro
    SchedaAzione(
        proposta.titolo,
        when {
            chi == null -> stringResource(testo.first, stringResource(R.string.qualcuno))
            chi.membroId == io -> stringResource(testo.second)
            else -> stringResource(testo.first, chi.nome)
        },
        if (scartata || apri == null) Azione(stringResource(R.string.chiudi), chiudi) else Azione(stringResource(R.string.apri), apri),
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}
