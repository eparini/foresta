package app.foresta.famiglia.blocco

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.view.View
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.annotation.StringRes
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.foresta.design.Stili
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.Avviso
import app.foresta.famiglia.comuni.AzioneTesto
import app.foresta.famiglia.comuni.Pagina
import app.foresta.famiglia.comuni.PulsanteLargo
import app.foresta.famiglia.registrazione.RigaSegno

/**
 * Al posto dell'app finché non si sblocca.
 *
 * @param segno della nota vocale in corso, che continua (F-ACQ-06).
 */
@Composable
fun Bloccata(blocco: Blocco, @StringRes segno: Int?, versoNota: () -> Unit) {
    val errore by blocco.errore.collectAsStateWithLifecycle()
    LifecycleResumeEffect(blocco) {
        blocco.proponi()
        onPauseOrDispose {}
    }
    BloccataContenuto(errore, segno, { blocco.sblocca() }, { blocco.sblocca(soloPin = true) }) {
        versoNota()
        blocco.sblocca()
    }
}

@Composable
fun BloccataContenuto(errore: EsitoSblocco?, @StringRes segno: Int?, sblocca: () -> Unit, conPin: () -> Unit, versoNota: () -> Unit) = Pagina(
    stringResource(R.string.app_name),
    indietro = null,
    piede = {
        if (segno != null) RigaSegno(segno, versoNota)
        PulsanteLargo(stringResource(R.string.sblocca), sblocca)
        if (errore != null) AzioneTesto(stringResource(R.string.sblocca_pin), conPin)
    },
) {
    Text(stringResource(R.string.sblocca_testo), style = Stili.testo)
    Avviso(
        when (errore) {
            EsitoSblocco.TROPPI_TENTATIVI -> R.string.sblocca_troppi
            EsitoSblocco.NON_RIUSCITO -> R.string.sblocca_errore
            else -> null
        },
    )
}

/**
 * F-SIC-03. Prima di Android 13 si può solo rendere sicura la finestra, che impedisce anche di fotografare
 * lo schermo: farlo solo quando l'app passa dietro arriva tardi su alcuni telefoni.
 */
fun Activity.oscuraRecenti() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        setRecentsScreenshotEnabled(false)
    } else {
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
}

/**
 * Tornando davanti Android può mostrare per un attimo ciò che c'era, prima che Compose lo sostituisca: si
 * nasconde qui, finestre di dialogo e menu compresi.
 */
fun Activity.copri() {
    findViewById<View>(android.R.id.content).visibility = View.INVISIBLE
    WindowInspector.getGlobalWindowViews().filter { it !== window.decorView && it.context.attivita() === this }
        .forEach { it.visibility = View.INVISIBLE }
}

fun Activity.scopri() {
    findViewById<View>(android.R.id.content).visibility = View.VISIBLE
}

private tailrec fun Context.attivita(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.attivita()
    else -> null
}
