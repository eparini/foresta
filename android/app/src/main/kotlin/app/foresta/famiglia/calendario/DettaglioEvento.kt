package app.foresta.famiglia.calendario

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Evento
import app.foresta.contratto.models.Famiglia
import app.foresta.contratto.models.Ripetizione
import app.foresta.contratto.models.StatoEvento
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Foresta
import app.foresta.dati.Lettura
import app.foresta.design.Colori
import app.foresta.design.Forme
import app.foresta.design.Stili
import app.foresta.design.componenti.AzioneDistruttiva
import app.foresta.design.componenti.Pulsante
import app.foresta.design.componenti.Riga
import app.foresta.design.componenti.SchedaElenco
import app.foresta.design.componenti.StilePulsante
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.Arrivo
import app.foresta.famiglia.comuni.Avviso
import app.foresta.famiglia.comuni.DatiMancanti
import app.foresta.famiglia.comuni.Dato
import app.foresta.famiglia.comuni.Eliminato
import app.foresta.famiglia.comuni.Letto
import app.foresta.famiglia.comuni.Lettore
import app.foresta.famiglia.comuni.LocalOggi
import app.foresta.famiglia.comuni.ModelloAzioni
import app.foresta.famiglia.comuni.NonAggiornati
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.comuni.Pagina
import app.foresta.famiglia.comuni.PulsanteLargo
import app.foresta.famiglia.comuni.SCALA_A_CAPO
import app.foresta.famiglia.comuni.SchedaDati
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.comuni.distanza
import app.foresta.famiglia.comuni.elenco
import app.foresta.famiglia.comuni.giornoIntero
import app.foresta.famiglia.comuni.nomiAree
import app.foresta.famiglia.comuni.nomiPersone
import app.foresta.famiglia.comuni.oraDetta
import app.foresta.famiglia.comuni.statoDi
import app.foresta.famiglia.comuni.statoLetto
import app.foresta.famiglia.membri.NonCePiu
import app.foresta.famiglia.proposte.Proposta
import app.foresta.famiglia.proposte.Proposte
import app.foresta.famiglia.proposte.ProposteModello
import app.foresta.famiglia.proposte.VersoProposte
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Il dettaglio di un evento, che si può eliminare e ripristinare. */
class EventoModello(private val foresta: Foresta, private val operazioni: Operazioni, private val id: String) : ModelloAzioni(operazioni) {
    private val mio = foresta.turno
    val evento = Lettore(viewModelScope, foresta, foresta.voci.cambiamenti, foresta.contenuti.cambiamenti) { foresta.voci.evento(mio, id) }
    private val _concluso = MutableStateFlow(false)
    val concluso: StateFlow<Boolean> = _concluso.asStateFlow()

    fun elimina() = esegui { mio ->
        foresta.voci.eliminaEvento(mio, id)
        operazioni.eliminato(Eliminato(Eliminato.Tipo.EVENTO, id))
        _concluso.value = true
    }

    fun ripristina() = esegui { mio -> evento.mostra(foresta.voci.ripristinaEvento(mio, id)) }

    override fun testo(errore: ErroreForesta) =
        if (errore.codice == CodiceErrore.versione_superata) R.string.voce_cambiata else super.testo(errore)

    /** Uno scartato si può riprendere. */
    fun riproponi() {
        val attuale = evento.stato.value.dati ?: return
        esegui { mio -> evento.mostra(foresta.voci.riproponiEvento(mio, id, attuale.etag)) }
    }
}

/**
 * @param giorno quello della ricorrenza toccata. Nullo se si arriva da un'altra parte. Vale finché resta una ricorrenza
 * dell'evento, per esempio non dopo averlo spostato: allora si mostra la prossima.
 */
@Composable
fun DettaglioEvento(
    modello: EventoModello,
    proposte: ProposteModello,
    lettura: Lettura,
    giorno: LocalDate?,
    indietro: () -> Unit,
    modifica: () -> Unit,
    contenuto: (String, Int?) -> Unit,
) {
    val azione by statoDi(modello)
    val letto by statoLetto(modello.evento)
    val concluso by modello.concluso.collectAsStateWithLifecycle()
    LaunchedEffect(concluso) { if (concluso) indietro() }
    val famiglia = lettura.dati?.famiglia
    val evento = letto.dati
    when {
        letto.sparito -> NonCePiu(indietro)
        evento == null || famiglia == null ->
            Pagina(stringResource(R.string.evento), indietro) { DatiMancanti(letto.errore, letto.inCorso, modello.evento::aggiorna) }
        else -> EventoContenuto(
            letto, evento, famiglia, azione, giorno, indietro, modifica, modello::elimina, modello::ripristina, modello::riproponi, contenuto,
        ) {
            Proposte(
                proposte,
                listOf(Proposta.DiEvento(evento)),
                lettura.dati?.io?.membroId,
                VersoProposte(modifica = { modifica() }, apri = null, fonte = null),
            )
        }
    }
}

@Composable
fun EventoContenuto(
    letto: Letto<Evento>,
    evento: Evento,
    famiglia: Famiglia,
    azione: StatoAzione,
    giorno: LocalDate?,
    indietro: () -> Unit,
    modifica: () -> Unit,
    elimina: () -> Unit,
    ripristina: () -> Unit,
    riproponi: () -> Unit,
    contenuto: (String, Int?) -> Unit,
    proposta: @Composable () -> Unit = {},
) {
    val eliminato = evento.eliminatoIl != null
    val scartato = evento.stato == StatoEvento.scartato
    Pagina(
        evento.titolo,
        indietro,
        azioni = {
            if (!eliminato && !scartato) Pulsante(stringResource(R.string.modifica), modifica, stile = StilePulsante.CHIARO)
        },
        avviso = { NonAggiornati(letto.errore, letto.alle) },
        piede = {
            Avviso(azione.avviso)
            when {
                eliminato -> PulsanteLargo(stringResource(R.string.ripristina), ripristina, abilitato = !azione.inCorso)
                scartato -> PulsanteLargo(stringResource(R.string.rimetti_tra_le_proposte), riproponi, abilitato = !azione.inCorso)
                evento.stato == StatoEvento.confermato ->
                    AzioneDistruttiva(stringResource(R.string.elimina_evento), elimina, Modifier.fillMaxWidth(), abilitata = !azione.inCorso)
            }
        },
    ) {
        if (eliminato) SchedaElenco { Riga(stringResource(R.string.evento_eliminato)) }
        if (!eliminato && scartato) SchedaElenco { Riga(stringResource(R.string.scartato), dettaglio = stringResource(R.string.scartato_spiegazione)) }
        if (!eliminato) proposta()
        Quando(evento, giorno?.takeIf(evento::ricorre) ?: evento.prossima(LocalOggi.current()))
        val aree = nomiAree(famiglia, evento.areeIds)
        val avvisati = famiglia.membri.filter { it.haAccount }.map { it.nome }
        SchedaDati(
            listOfNotNull(
                Dato(stringResource(R.string.per_chi), nomiPersone(famiglia, evento.personeIds)),
                Dato(stringResource(R.string.area), aree).takeIf { aree.isNotEmpty() },
                Dato(stringResource(R.string.si_ripete), ripetizione(evento.ripetizione)),
                Dato(stringResource(R.string.promemoria), stringResource(R.string.promemoria_evento)),
                Dato(stringResource(R.string.avvisa), elenco(avvisati)),
            ),
        )
        evento.provenienza?.let { Arrivo(it, contenuto) }
        if (evento.ripetizione != null && !eliminato) Text(stringResource(R.string.elimina_ricorrenze), style = Stili.dettaglio, color = Colori.muschio)
    }
}

/**
 * Vero se una ricorrenza comincia [il] giorno. Si conta sempre dalla prima, come fa il server: il 31 gennaio di ogni
 * mese diventa 28 febbraio e poi torna 31 marzo.
 */
internal fun Evento.ricorre(il: LocalDate): Boolean {
    val ripetizione = ripetizione ?: return il == giorno
    if (il < giorno || ripetizione.finoAl?.let { il > it } == true) return false
    return il == volta(ripetizione.ogni, quale(ripetizione.ogni, il))
}

/** La prima ricorrenza non ancora finita [oggi]. Se sono finite tutte, l'ultima. */
internal fun Evento.prossima(oggi: LocalDate): LocalDate {
    val ripetizione = ripetizione ?: return giorno
    val ogni = ripetizione.ogni
    val da = oggi.minusDays(giornoFine?.let { ChronoUnit.DAYS.between(giorno, it) } ?: 0)
    if (da <= giorno) return giorno
    val vicina = quale(ogni, da)
    val prossima = volta(ogni, vicina).takeIf { it >= da } ?: volta(ogni, vicina + 1)
    val finoAl = ripetizione.finoAl ?: return prossima
    if (prossima <= finoAl) return prossima
    val ultima = quale(ogni, maxOf(finoAl, giorno))
    return volta(ogni, ultima).takeIf { it <= finoAl } ?: volta(ogni, maxOf(ultima - 1, 0))
}

private fun Evento.volta(ogni: Ripetizione.Ogni, numero: Long): LocalDate = when (ogni) {
    Ripetizione.Ogni.settimana -> giorno.plusWeeks(numero)
    Ripetizione.Ogni.mese -> giorno.plusMonths(numero)
    Ripetizione.Ogni.anno -> giorno.plusYears(numero)
}

/** Il numero della ricorrenza nella settimana, nel mese o nell'anno di [il]. */
private fun Evento.quale(ogni: Ripetizione.Ogni, il: LocalDate): Long = when (ogni) {
    Ripetizione.Ogni.settimana -> ChronoUnit.DAYS.between(giorno, il) / 7
    Ripetizione.Ogni.mese -> ChronoUnit.MONTHS.between(YearMonth.from(giorno), YearMonth.from(il))
    Ripetizione.Ogni.anno -> (il.year - giorno.year).toLong()
}

private val Mese = DateTimeFormatter.ofPattern("MMMM", Locale.ITALIAN)
private val Settimana = DateTimeFormatter.ofPattern("EEEE", Locale.ITALIAN)

/** Il giorno in grande, con l'ora e quanto manca. */
@Composable
private fun Quando(evento: Evento, giorno: LocalDate) {
    val oggi = LocalOggi.current()
    val durata = evento.giornoFine?.let { ChronoUnit.DAYS.between(evento.giorno, it) } ?: 0
    val nome = giorno.format(Settimana).replaceFirstChar(Char::uppercase)
    val ora = evento.ora?.let(::oraDetta)
    val quando = ora?.let { stringResource(R.string.giorno_ora, nome, it) } ?: nome
    val fine = listOfNotNull(
        giorno.plusDays(durata).takeIf { durata > 0 }?.let { giornoIntero(it, oggi) },
        evento.oraFine?.let(::oraDetta),
    ).joinToString(", ")
    val righe = listOfNotNull(
        stringResource(R.string.tutto_il_giorno).takeIf { ora == null },
        stringResource(R.string.fine, fine).takeIf { fine.isNotEmpty() },
        distanza(giorno, oggi),
    )
    val lettura = (listOfNotNull(giornoIntero(giorno, oggi), ora?.let { stringResource(R.string.alle_ore, it) }) + righe).joinToString()
    val semantica = Modifier.fillMaxWidth().clip(Forme.scheda).background(Colori.carta).padding(16.dp).clearAndSetSemantics { contentDescription = lettura }
    val data: @Composable () -> Unit = {
        Column(
            Modifier.clip(Forme.campo).background(Colori.alba).widthIn(min = 84.dp).padding(horizontal = 10.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(giorno.dayOfMonth.toString(), style = Stili.numero)
            Text(giorno.format(Mese), style = Stili.voce)
            if (giorno.year != oggi.year) Text(giorno.year.toString(), style = Stili.dettaglio)
        }
    }
    val testi: @Composable () -> Unit = {
        Column {
            Text(quando, style = Stili.titoloDecisione)
            righe.forEach { Text(it, style = Stili.dettaglio, color = Colori.muschio) }
        }
    }
    if (LocalDensity.current.fontScale >= SCALA_A_CAPO) {
        Column(semantica, verticalArrangement = Arrangement.spacedBy(12.dp)) { data(); testi() }
    } else {
        Row(semantica, Arrangement.spacedBy(16.dp), Alignment.CenterVertically) { data(); testi() }
    }
}

@Composable
private fun ripetizione(ripetizione: Ripetizione?): String {
    val ogni = stringResource(
        when (ripetizione?.ogni) {
            null -> return stringResource(R.string.no)
            Ripetizione.Ogni.settimana -> R.string.ogni_settimana
            Ripetizione.Ogni.mese -> R.string.ogni_mese
            Ripetizione.Ogni.anno -> R.string.ogni_anno
        },
    )
    return ripetizione.finoAl?.let { stringResource(R.string.ripete_fino_al, ogni, giornoIntero(it, LocalOggi.current())) } ?: ogni
}
