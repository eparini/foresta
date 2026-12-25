package app.foresta.famiglia.nucleo

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.foresta.contratto.models.Area
import app.foresta.contratto.models.Briefing
import app.foresta.contratto.models.Famiglia
import app.foresta.contratto.models.Novita
import app.foresta.contratto.models.StatoContenuto
import app.foresta.contratto.models.TipoVoce
import app.foresta.contratto.models.VoceCalendario
import app.foresta.dati.Cambiamento
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Foresta
import app.foresta.design.IconaVoce
import app.foresta.design.componenti.IconaSuFondo
import app.foresta.design.componenti.Riga
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.giornoVicino
import app.foresta.famiglia.comuni.importo
import app.foresta.famiglia.comuni.importoLetto
import app.foresta.famiglia.comuni.voce
import app.foresta.famiglia.contenuti.Riletture
import app.foresta.famiglia.contenuti.sintesi
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * @property briefing nullo finché non si è letto nulla, nemmeno dal telefono.
 * @property errore dell'ultima lettura: con [briefing] presente è quello di prima.
 */
data class StatoBriefing(
    val briefing: Briefing? = null,
    val lettoAlle: Instant? = null,
    val inCorso: Boolean = false,
    val errore: ErroreForesta? = null,
)

/** F-HOM-01, F-HOM-04: prima quello salvato sul telefono, poi quello del server. */
class BriefingModello(private val foresta: Foresta) : ViewModel() {
    private val _stato = MutableStateFlow(StatoBriefing())
    val stato: StateFlow<StatoBriefing> = _stato.asStateFlow()

    /** Quello di chi ha aperto la schermata, che non gli sopravvive. */
    private val mio = foresta.turno
    private var lavoro: Job? = null
    private val riletture = Riletture(viewModelScope, ::aggiorna)

    init {
        viewModelScope.launch {
            val salvato = foresta.giornata.salvato(mio) ?: return@launch
            // La risposta del server può essere arrivata prima.
            _stato.update { if (it.briefing == null) it.copy(briefing = salvato.briefing, lettoAlle = salvato.lettoAlle) else it }
        }
        viewModelScope.launch { foresta.contenuti.cambiamenti.collect(::applica) }
    }

    fun davanti(davanti: Boolean) = riletture.davanti(davanti, inCorso = lavoro?.isActive == true, aspetta = senzaRete())

    fun aggiorna() {
        lavoro?.cancel()
        riletture.iniziata()
        // Senza dati un nuovo tentativo mostra il caricamento; con i dati resta l'avviso di prima.
        _stato.update { it.copy(inCorso = true, errore = it.errore.takeIf { _ -> it.briefing != null }) }
        lavoro = viewModelScope.launch {
            try {
                val letto = foresta.giornata.leggi(mio)
                _stato.value = StatoBriefing(letto.briefing, letto.lettoAlle)
            } catch (e: ErroreForesta) {
                _stato.update { it.copy(inCorso = false, errore = e) }
            }
            riletture.finita(riuscita = _stato.value.errore == null, aspetta = senzaRete())
        }
    }

    /** Una domanda a cui si è risposto sparisce subito, senza aspettare la rilettura. */
    private fun applica(cambiamento: Cambiamento) {
        if (cambiamento.id != null) {
            val dopo = cambiamento.dopo?.sintesi()?.takeIf { it.stato == StatoContenuto.da_verificare && it.eliminatoIl == null }
            _stato.update { s ->
                val decisioni = s.briefing?.decisioni?.mapNotNull { d ->
                    if (d.contenuto?.id == cambiamento.id) dopo?.let { d.copy(contenuto = it) } else d
                } ?: return@update s
                s.copy(briefing = s.briefing.copy(decisioni = decisioni))
            }
        }
        riletture.cambiato()
    }

    private fun senzaRete() = _stato.value.errore is ErroreForesta.ReteAssente
}

/**
 * La frase del giorno (F-HOM-01). Può averla scritta il modello: è solo testo, su una riga, e vale solo per
 * il suo giorno. Nulla se l'app deve usare la sua.
 */
fun Briefing.frase(oggi: LocalDate): String? =
    introduzione?.takeIf { giorno == oggi }?.replace(Regex("\\s+"), " ")?.trim()?.take(FRASE_MASSIMA)?.ifEmpty { null }

private const val FRASE_MASSIMA = 200

/** Senza gli eventi già finiti, se il briefing è di un altro giorno. */
fun Briefing.agendaDa(oggi: LocalDate): List<VoceCalendario> = agenda.filter { (it.giornoFine ?: it.giorno) >= oggi }

/** Da quanti giorni prima una scadenza si vede in rosso: gli stessi del primo promemoria (F-CAL-06). */
private const val GIORNI_URGENTI = 5

/** Quando, senza il titolo: "Scade lunedì 28", "Domani", "Fino a sabato 26". */
@Composable
fun quando(voce: VoceCalendario, oggi: LocalDate): String {
    val giorno = giornoVicino(voce.giorno, oggi)
    val fine = voce.giornoFine?.takeIf { it > voce.giorno }?.let { giornoVicino(it, oggi) }
    return when {
        voce.tipo == TipoVoce.pagamento && voce.giorno < oggi -> stringResource(R.string.scadeva, giorno)
        voce.tipo == TipoVoce.pagamento -> stringResource(R.string.scade, giorno)
        fine != null && voce.giorno < oggi -> stringResource(R.string.fino_a, fine).replaceFirstChar(Char::uppercase)
        fine != null -> giorno.replaceFirstChar(Char::uppercase) + ", " + stringResource(R.string.fino_a, fine)
        else -> giorno.replaceFirstChar(Char::uppercase)
    }
}

/** Un evento o un pagamento, letto da TalkBack come "Bolletta della luce, scade lunedì 28, 84 euro e 30". */
@Composable
fun RigaVoce(voce: VoceCalendario, famiglia: Famiglia, oggi: LocalDate, apri: (() -> Unit)?) {
    val pagamento = voce.tipo == TipoVoce.pagamento
    val persone = famiglia.membri.filter { it.id in voce.personeIds }.map { it.nome }
    val chi = when {
        persone.isNotEmpty() && persone.size < famiglia.membri.size -> persone.joinToString()
        pagamento -> null
        else -> stringResource(R.string.tutta_la_famiglia)
    }
    val dettaglio = listOfNotNull(quando(voce, oggi), chi).joinToString()
    val ora = voce.ora?.replace(':', '.')
    val centesimi = voce.importoCentesimi
    val valore = if (centesimi != null) importo(centesimi, null) else ora
    val valoreLetto = if (centesimi != null) importoLetto(centesimi, null) else ora?.let { stringResource(R.string.alle, it) }
    Riga(
        voce.titolo,
        dettaglio = dettaglio,
        valore = valore,
        urgente = pagamento && ChronoUnit.DAYS.between(oggi, voce.giorno) <= GIORNI_URGENTI,
        lettura = listOfNotNull(voce.titolo, dettaglio.replaceFirstChar(Char::lowercase), valoreLetto).joinToString(),
        premi = apri,
    ) { IconaSuFondo(icona(voce, famiglia.aree)) }
}

private fun icona(voce: VoceCalendario, aree: List<Area>): IconaVoce =
    aree.find { it.id in voce.areeIds }?.icona?.voce ?: if (voce.tipo == TipoVoce.pagamento) IconaVoce.BOLLETTE else IconaVoce.FESTA

/** F-HOM-02: "Sara ha aggiunto 3 contenuti". */
@Composable
fun RigaNovita(novita: Novita, famiglia: Famiglia, apri: () -> Unit) = Riga(
    pluralStringResource(R.plurals.ha_aggiunto, novita.quanti, novita.autore.nome, novita.quanti),
    dettaglio = famiglia.aree.filter { it.id in novita.areeIds }.joinToString { it.nome }.ifEmpty { null },
    premi = apri,
) { IconaSuFondo(IconaVoce.DOCUMENTO) }
