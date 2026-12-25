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
    val esito = copia(mio, lottoId, origine, sorgente)
    if (esito !is EsitoCopia.Riuscita) return esito.rifiutato(sorgente.nome)
    return try {
        poi()
        null
    } catch (_: ErroreForesta.CopiaNonScritta) {
        EsitoCopia.SenzaSpazio.rifiutato(sorgente.nome)
    }
}

/** Nullo se la copia è riuscita. */
fun EsitoCopia.rifiutato(nome: String, @StringRes illeggibile: Int = R.string.rifiutato_illeggibile): Rifiutato? = when (this) {
    is EsitoCopia.Riuscita -> null
    is EsitoCopia.TroppoGrande -> Rifiutato(nome, R.string.rifiutato_grande, FormatoFile.massimo(mime) / (1024 * 1024))
    EsitoCopia.Vuoto -> Rifiutato(nome, R.string.rifiutato_vuoto)
    EsitoCopia.NonLeggibile -> Rifiutato(nome, illeggibile)
    EsitoCopia.SenzaSpazio -> Rifiutato(nome, R.string.rifiutato_spazio)
    EsitoCopia.NonProtetto -> Rifiutato(nome, R.string.rifiutato_protezione)
}

/**
 * Il permesso delle notifiche si chiede una volta, quando servono: subito dopo aver aggiunto il primo
 * file. Senza, i caricamenti funzionano lo stesso.
 *
 * @return vero se va chiesto adesso. Da quel momento non si chiede più.
 */
fun Context.chiediNotifiche(): Boolean {
    if (!notificheDaChiedere()) return false
    notificheChieste(CHIESTE)
    return true
}

private fun Context.notificheChieste(vararg quando: String) =
    getSharedPreferences("notifiche", Context.MODE_PRIVATE).edit { quando.forEach { putBoolean(it, true) } }

/** F-ACQ-06. A parte dalle altre volte: chi non voleva gli avvisi può voler vedere quando il microfono è acceso. */
fun Context.notificheDaChiedereRegistrando() = notificheDaChiedere(CHIESTE_REGISTRANDO)
fun Context.notificheChiesteRegistrando() = notificheChieste(CHIESTE_REGISTRANDO, CHIESTE)

/** Come [chiediNotifiche], senza che da quel momento valga come chiesto. */
fun Context.notificheDaChiedere(quando: String = CHIESTE): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
    ContextCompat.checkSelfPermission(this, PERMESSO_NOTIFICHE) != PackageManager.PERMISSION_GRANTED &&
    !getSharedPreferences("notifiche", Context.MODE_PRIVATE).getBoolean(quando, false)

private const val CHIESTE = "chieste"
private const val CHIESTE_REGISTRANDO = "chieste_registrando"
