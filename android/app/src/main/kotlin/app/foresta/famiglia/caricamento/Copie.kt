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
import app.foresta.dati.ErroreForesta
import app.foresta.dati.EsitoCopia
import app.foresta.dati.FormatoFile
import app.foresta.dati.Turno
import app.foresta.famiglia.R

/** Un file che non si è potuto prendere: si dice quale e perché. */
data class Rifiutato(val nome: String, @param:StringRes val motivo: Int, val mega: Long? = null)

@Composable
fun motivoDi(rifiutato: Rifiutato) =
    if (rifiutato.mega == null) stringResource(rifiutato.motivo) else stringResource(rifiutato.motivo, rifiutato.mega)

/** Nullo se la copia è riuscita. */
suspend fun Caricamenti.copiaDa(contesto: Context, mio: Turno, lottoId: String, origine: Origine, indirizzo: Uri, mime: String?): Rifiutato? =
    prendi(contesto, mio, lottoId, origine, indirizzo, mime) {}

/** Per chi scegliendo il file ha già detto di aggiungerlo: copia e conferma. Nullo se è riuscito tutto. */
suspend fun Caricamenti.aggiungiDa(contesto: Context, mio: Turno, lottoId: String, origine: Origine, indirizzo: Uri): Rifiutato? =
    prendi(contesto, mio, lottoId, origine, indirizzo, null) {
        try {
            conferma(mio, lottoId)
        } catch (e: ErroreForesta.CopiaNonScritta) {
            rinuncia(lottoId) // Si dice che non è andata: non deve restare a metà.
            throw e
        }
    }

private suspend fun Caricamenti.prendi(
    contesto: Context,
    mio: Turno,
    lottoId: String,
    origine: Origine,
    indirizzo: Uri,
    mime: String?,
    poi: suspend () -> Unit,
): Rifiutato? {
    val sorgente = contesto.sorgente(indirizzo, mime)
    return when (val esito = copia(mio, lottoId, origine, sorgente)) {
        is EsitoCopia.Riuscita -> try {
            poi()
            null
        } catch (_: ErroreForesta.CopiaNonScritta) {
            Rifiutato(sorgente.nome, R.string.rifiutato_spazio)
        }
        is EsitoCopia.TroppoGrande -> Rifiutato(sorgente.nome, R.string.rifiutato_grande, FormatoFile.massimo(esito.mime) / (1024 * 1024))
        EsitoCopia.Vuoto -> Rifiutato(sorgente.nome, R.string.rifiutato_vuoto)
        EsitoCopia.NonLeggibile -> Rifiutato(sorgente.nome, R.string.rifiutato_illeggibile)
        EsitoCopia.SenzaSpazio -> Rifiutato(sorgente.nome, R.string.rifiutato_spazio)
    }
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
