package app.foresta.famiglia.caricamento

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import app.foresta.contratto.models.Origine
import app.foresta.dati.Caricamenti
import app.foresta.dati.EsitoCopia
import app.foresta.dati.FormatoFile
import app.foresta.dati.Turno
import app.foresta.famiglia.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Un file che non si è potuto prendere: si dice quale e perché. */
data class Rifiutato(val nome: String, @param:StringRes val motivo: Int, val mega: Long? = null)

@Composable
fun motivoDi(rifiutato: Rifiutato) =
    if (rifiutato.mega == null) stringResource(rifiutato.motivo) else stringResource(rifiutato.motivo, rifiutato.mega)

/** Nullo se la copia è riuscita. */
suspend fun Caricamenti.copiaDa(contesto: Context, mio: Turno, lottoId: String, origine: Origine, indirizzo: Uri, mime: String?): Rifiutato? {
    val sorgente = withContext(Dispatchers.IO) { contesto.sorgente(indirizzo, mime) }
    return copia(mio, lottoId, origine, sorgente).rifiutato(sorgente.nome)
}

/** Nullo se la copia è riuscita. */
fun EsitoCopia.rifiutato(nome: String, @StringRes illeggibile: Int = R.string.rifiutato_illeggibile): Rifiutato? = when (this) {
    is EsitoCopia.Riuscita -> null
    is EsitoCopia.TroppoGrande -> Rifiutato(nome, R.string.rifiutato_grande, FormatoFile.massimo(mime) / (1024 * 1024))
    EsitoCopia.Vuoto -> Rifiutato(nome, R.string.rifiutato_vuoto)
    EsitoCopia.NonLeggibile -> Rifiutato(nome, illeggibile)
    EsitoCopia.SenzaSpazio -> Rifiutato(nome, R.string.rifiutato_spazio)
}

/**
 * Il permesso delle notifiche si chiede una volta, quando servono: subito dopo aver aggiunto il primo
 * file. Senza, i caricamenti funzionano lo stesso.
 *
 * @return vero se va chiesto adesso. Da quel momento non si chiede più.
 */
fun Context.chiediNotifiche(): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
    if (ContextCompat.checkSelfPermission(this, PERMESSO_NOTIFICHE) == PackageManager.PERMISSION_GRANTED) return false
    val preferenze = getSharedPreferences("notifiche", Context.MODE_PRIVATE)
    if (preferenze.getBoolean("chieste", false)) return false
    preferenze.edit { putBoolean("chieste", true) }
    return true
}
