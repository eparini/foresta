package app.foresta.famiglia.membri

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Invito
import app.foresta.dati.Foresta
import app.foresta.dati.Lettura
import app.foresta.design.Colori
import app.foresta.design.Forme
import app.foresta.design.componenti.AzioneDistruttiva
import app.foresta.design.componenti.StatoVuoto
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.Avviso
import app.foresta.famiglia.comuni.DialogoConferma
import app.foresta.famiglia.comuni.ModelloAzioni
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.comuni.Nota
import app.foresta.famiglia.comuni.Pagina
import app.foresta.famiglia.comuni.PulsanteLargo
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.comuni.statoDi
import app.foresta.famiglia.comuni.TitoloSezione
import app.foresta.famiglia.comuni.scadenza
import app.foresta.famiglia.comuni.ultimoValore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** F-IMP-06: un invito in attesa si ricondivide o si revoca. */
class InvitoMandatoModello(private val foresta: Foresta, operazioni: Operazioni, private val id: String) : ModelloAzioni(operazioni) {
    private val _revocato = MutableStateFlow(false)
    val revocato: StateFlow<Boolean> = _revocato

    fun revoca() = esegui(
        // Già revocato, magari da questo telefono con la risposta persa: è ciò che si voleva.
        rimedio = { e -> (e.codice == CodiceErrore.non_trovato).also { if (it) _revocato.value = true } },
    ) { mio ->
        foresta.revocaInvito(mio, id)
        _revocato.value = true
    }
}

@Composable
fun InvitoMandato(
    modello: InvitoMandatoModello,
    lettura: Lettura,
    id: String,
    indietro: () -> Unit,
    condividi: (String) -> Unit,
) {
    val azione by statoDi(modello)
    val revocato by modello.revocato.collectAsStateWithLifecycle()
    LaunchedEffect(revocato) { if (revocato) indietro() }
    val invito = lettura.dati?.famiglia?.inviti?.find { it.id == id }
    val ultimo = ultimoValore(invito)
    val mostrato = if (azione.inCorso || revocato) ultimo else invito
    if (mostrato != null) {
        InvitoMandatoContenuto(mostrato, azione, indietro, condividi, modello::revoca)
    } else {
        NonCePiu(indietro)
    }
}

@Composable
fun InvitoMandatoContenuto(
    invito: Invito,
    azione: StatoAzione,
    indietro: () -> Unit,
    condividi: (String) -> Unit,
    revoca: () -> Unit,
) {
    var chiede by rememberSaveable { mutableStateOf(false) }
    val messaggio = stringResource(
        R.string.invito_messaggio,
        invito.nome,
        invito.email.orEmpty(),
        scadenza(invito.scadeIl),
    )
    Pagina(
        stringResource(R.string.invito_per, invito.nome),
        indietro,
        piede = {
            Avviso(azione.avviso)
            PulsanteLargo(stringResource(R.string.invito_condividi), { condividi(messaggio) })
        },
    ) {
        TitoloSezione(stringResource(R.string.invito_pronto))
        Nota(stringResource(R.string.invito_come))
        Text(messaggio, Modifier.fillMaxWidth().clip(Forme.scheda).background(Colori.carta).padding(16.dp))
        AzioneDistruttiva(stringResource(R.string.invito_revoca), { chiede = true }, Modifier.fillMaxWidth())
    }
    if (chiede) {
        DialogoConferma(
            stringResource(R.string.invito_revoca_titolo),
            stringResource(R.string.invito_revoca_testo, invito.nome),
            stringResource(R.string.invito_revoca),
            !azione.inCorso,
            revoca,
        ) { chiede = false }
    }
}

/** La scheda era aperta e qualcun altro ha tolto ciò che mostrava. */
@Composable
fun NonCePiu(indietro: () -> Unit) = Pagina(stringResource(R.string.app_name), indietro) {
    StatoVuoto(stringResource(R.string.errore_non_trovato))
}
