package app.foresta.famiglia.contenuti

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import app.foresta.contratto.models.ContenutoSintesi
import app.foresta.contratto.models.DomandaVerifica
import app.foresta.contratto.models.ModificaContenuto
import app.foresta.contratto.models.ModificaContenutoRispostaVerifica
import app.foresta.dati.Foresta
import app.foresta.design.componenti.Azione
import app.foresta.design.componenti.PannelloDecisione
import app.foresta.design.componenti.SchedaAzione
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.ModelloAzioni
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.comuni.StatoAzione
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first

/** F-CAT-03: risponde alle domande sui contenuti incerti. */
class VerificaModello(private val foresta: Foresta, operazioni: Operazioni) : ModelloAzioni(operazioni) {
    private val _risposto = MutableStateFlow<ContenutoSintesi?>(null)

    /** Quello della risposta appena salvata. */
    val risposto: StateFlow<ContenutoSintesi?> = _risposto.asStateFlow()

    fun rispondi(voce: ContenutoSintesi, opzioneId: String) {
        val domanda = voce.domandaVerifica ?: return
        esegui { mio ->
            _risposto.value = null
            _risposto.value = foresta.contenuti.modifica(mio, voce.id, voce.etag, risposta(domanda, opzioneId)).sintesi()
        }
    }

    fun dimentica() {
        _risposto.value = null
    }
}

fun risposta(domanda: DomandaVerifica, opzioneId: String) =
    ModificaContenuto(rispostaVerifica = ModificaContenutoRispostaVerifica(domanda.id, opzioneId))

/**
 * La domanda su un contenuto. Senza risposte pronte, o se riguarda un campo che questa app non conosce,
 * porta alla correzione.
 *
 * @param apri nullo se il contenuto è già aperto.
 */
@Composable
fun PannelloVerifica(voce: ContenutoSintesi, azione: StatoAzione, rispondi: (String) -> Unit, correggi: () -> Unit, apri: (() -> Unit)?) {
    val domanda = voce.domandaVerifica ?: return
    val opzioni = if (campoDi(domanda) == null) emptyList() else domanda.opzioni
    val azioni = opzioni.map { Azione(it.etichetta) { rispondi(it.id) } }
        .ifEmpty { listOf(Azione(stringResource(R.string.correggi), correggi)) }
    PannelloDecisione(
        voce.titolo,
        domanda.domanda,
        azioni.first(),
        alternative = azioni.drop(1) + listOfNotNull(apri?.let { Azione(stringResource(R.string.apri), it) }),
        abilitato = !azione.inCorso,
    )
}

/** Il contratto non permette di annullare una risposta: la si può correggere. */
@Composable
fun RispostaSalvata(voce: ContenutoSintesi, correggi: () -> Unit) = SchedaAzione(
    stringResource(R.string.risposta_salvata),
    voce.titolo,
    Azione(stringResource(R.string.correggi), correggi),
    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
)
