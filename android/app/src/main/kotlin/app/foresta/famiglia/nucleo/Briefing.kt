package app.foresta.famiglia.nucleo

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.foresta.contratto.models.Area
import app.foresta.contratto.models.Briefing
import app.foresta.contratto.models.Famiglia
import app.foresta.contratto.models.Novita
import app.foresta.contratto.models.StatoContenuto
import app.foresta.contratto.models.TipoVoce
import app.foresta.contratto.models.VoceCalendario
import app.foresta.dati.BriefingLetto
import app.foresta.dati.Cambiamento
import app.foresta.dati.Foresta
import app.foresta.design.IconaVoce
import app.foresta.design.componenti.IconaSuFondo
import app.foresta.design.componenti.Riga
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.Lettore
import app.foresta.famiglia.comuni.giornoVicino
import app.foresta.famiglia.comuni.importo
import app.foresta.famiglia.comuni.importoLetto
import app.foresta.famiglia.comuni.nomiPersone
import app.foresta.famiglia.comuni.oraDetta
import app.foresta.famiglia.comuni.scadenzaDetta
import app.foresta.famiglia.comuni.urgente
import app.foresta.famiglia.comuni.voce
import app.foresta.famiglia.contenuti.sintesi
import java.time.LocalDate
import kotlinx.coroutines.launch

/** F-HOM-01, F-HOM-04: prima quello salvato sul telefono, poi quello del server. */
class BriefingModello(foresta: Foresta) : ViewModel() {
    /** Quello di chi ha aperto la schermata, che non gli sopravvive. */
    private val mio = foresta.turno
    val lettore = Lettore(viewModelScope, foresta, foresta.contenuti.cambiamenti, foresta.voci.cambiamenti) { foresta.giornata.leggi(mio) }

    init {
        viewModelScope.launch {
            val salvato = foresta.giornata.salvato(mio) ?: return@launch
            // La risposta del server può essere arrivata prima.
            if (lettore.stato.value.dati == null) lettore.mostra(salvato)
        }
        viewModelScope.launch { foresta.contenuti.cambiamenti.collect(::applica) }
    }

    /** Una domanda a cui si è risposto sparisce subito, senza aspettare la rilettura. */
    private fun applica(cambiamento: Cambiamento) {
        val letto = lettore.stato.value.dati ?: return
        if (cambiamento.id == null) return
        val dopo = cambiamento.dopo?.sintesi()?.takeIf { it.stato == StatoContenuto.da_verificare && it.eliminatoIl == null }
        val decisioni = letto.briefing.decisioni.mapNotNull { d ->
            if (d.contenuto?.id == cambiamento.id) dopo?.let { d.copy(contenuto = it) } else d
        }
        lettore.mostra(BriefingLetto(letto.briefing.copy(decisioni = decisioni), letto.lettoAlle))
    }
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

/** Quando, senza il titolo: "Scade lunedì 28", "In ritardo, scadeva domenica 20 dicembre", "Domani", "Fino a sabato 26". */
@Composable
fun quando(voce: VoceCalendario, oggi: LocalDate): String {
    val giorno = giornoVicino(voce.giorno, oggi)
    val fine = voce.giornoFine?.takeIf { it > voce.giorno }?.let { giornoVicino(it, oggi) }
    return when {
        voce.tipo == TipoVoce.pagamento -> scadenzaDetta(voce.giorno, voce.inRitardo, oggi)
        fine != null && voce.giorno < oggi -> stringResource(R.string.voce_fino_a, fine).replaceFirstChar(Char::uppercase)
        fine != null -> giorno.replaceFirstChar(Char::uppercase) + ", " + stringResource(R.string.voce_fino_a, fine)
        else -> giorno.replaceFirstChar(Char::uppercase)
    }
}

/** Un evento o un pagamento, letto da TalkBack come "Bolletta della luce, scade lunedì 28, 84 euro e 30". */
@Composable
fun RigaVoce(voce: VoceCalendario, famiglia: Famiglia, oggi: LocalDate, apri: (() -> Unit)?) {
    val pagamento = voce.tipo == TipoVoce.pagamento
    val chi = when {
        voce.personeIds.isNotEmpty() && voce.personeIds != famiglia.membri.map { it.id }.toSet() -> nomiPersone(famiglia, voce.personeIds)
        pagamento -> null
        else -> stringResource(R.string.tutta_la_famiglia).replaceFirstChar(Char::lowercase)
    }
    val dettaglio = listOfNotNull(quando(voce, oggi), chi).joinToString()
    val ora = voce.ora?.let(::oraDetta)
    val centesimi = voce.importoCentesimi
    val valore = if (centesimi != null) importo(centesimi, voce.valuta) else ora
    val valoreLetto = if (centesimi != null) importoLetto(centesimi, voce.valuta) else ora?.let { stringResource(R.string.alle, it) }
    Riga(
        voce.titolo,
        if (apri == null) Modifier else Modifier.semantics { role = Role.Button },
        dettaglio = dettaglio,
        valore = valore,
        urgente = pagamento && urgente(voce.giorno, voce.inRitardo, oggi),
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
    Modifier.semantics { role = Role.Button },
    dettaglio = famiglia.aree.filter { it.id in novita.areeIds }.joinToString { it.nome }.ifEmpty { null },
    premi = apri,
) { IconaSuFondo(IconaVoce.DOCUMENTO) }
