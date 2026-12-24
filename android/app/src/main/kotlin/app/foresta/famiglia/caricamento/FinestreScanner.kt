package app.foresta.famiglia.caricamento

import android.content.IntentSender
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import app.foresta.design.Colori
import app.foresta.design.Forme
import app.foresta.design.Stili
import app.foresta.design.componenti.Pulsante
import app.foresta.design.componenti.StilePulsante
import app.foresta.famiglia.R

enum class StatoScanner {
    FERMO,

    /** Prima del primo uso: vedi [AvvisoScanner]. */
    AVVISO,
    APRO,
    NON_SUPPORTATO,
    NON_PRONTO,
    NON_RIUSCITO,
}

class AzioniScanner(val scansiona: () -> Unit, val continua: () -> Unit, val chiudi: () -> Unit)

/**
 * Come `rememberLauncherForActivityResult`, ma con una chiave fissa. Quella casuale sta nello stato di
 * Compose, e se Android chiude l'app con lo scanner davanti non si ritrova: il risultato andrebbe perso.
 */
@Composable
fun rememberScanner(finito: (ActivityResult) -> Unit): (IntentSender) -> Unit {
    val registro = checkNotNull(LocalActivityResultRegistryOwner.current).activityResultRegistry
    val attuale by rememberUpdatedState(finito)
    var apertura by remember { mutableStateOf<ActivityResultLauncher<IntentSenderRequest>?>(null) }
    DisposableEffect(registro) {
        // Un risultato già arrivato si consegna subito, qui dentro.
        val registrata = registro.register("scanner", ActivityResultContracts.StartIntentSenderForResult()) { attuale(it) }
        apertura = registrata
        onDispose { registrata.unregister() }
    }
    return { apertura?.launch(IntentSenderRequest.Builder(it).build()) }
}

/** L'avviso, o perché lo scanner non c'è: allora si propone [scegli]. */
@Composable
fun FinestraScanner(stato: StatoScanner, azioni: AzioniScanner, scegli: () -> Unit) {
    val invece = {
        azioni.chiudi()
        scegli()
    }
    when (stato) {
        StatoScanner.FERMO, StatoScanner.APRO -> Unit
        StatoScanner.AVVISO ->
            Finestra(R.string.scanner_avviso, R.string.scanner_avviso_testo, R.string.continua, azioni.continua, R.string.annulla, azioni.chiudi)
        StatoScanner.NON_SUPPORTATO ->
            Finestra(R.string.scanner_non_supportato, R.string.scanner_non_supportato_testo, R.string.foto_o_file, invece, R.string.chiudi, azioni.chiudi)
        StatoScanner.NON_PRONTO ->
            Finestra(R.string.scanner_non_pronto, R.string.scanner_non_pronto_testo, R.string.foto_o_file, invece, R.string.chiudi, azioni.chiudi)
        StatoScanner.NON_RIUSCITO ->
            Finestra(R.string.scanner_non_riuscito, R.string.scanner_non_riuscito_testo, R.string.foto_o_file, invece, R.string.chiudi, azioni.chiudi)
    }
}

@Composable
private fun Finestra(
    @StringRes titolo: Int,
    @StringRes testo: Int,
    @StringRes si: Int,
    premi: () -> Unit,
    @StringRes no: Int,
    chiudi: () -> Unit,
) = AlertDialog(
    onDismissRequest = chiudi,
    confirmButton = { Pulsante(stringResource(si), premi, stile = StilePulsante.AZIONE) },
    dismissButton = { Pulsante(stringResource(no), chiudi) },
    title = { Text(stringResource(titolo), Modifier.semantics { heading() }, style = Stili.titoloDecisione) },
    text = { Text(stringResource(testo), Modifier.verticalScroll(rememberScrollState()), style = Stili.testo, color = Colori.bosco) },
    shape = Forme.scheda,
    containerColor = Colori.carta,
)
