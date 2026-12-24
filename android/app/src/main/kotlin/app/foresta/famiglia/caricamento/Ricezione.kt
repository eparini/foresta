package app.foresta.famiglia.caricamento

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.IntentCompat
import app.foresta.dati.FormatoFile
import app.foresta.dati.Sorgente
import app.foresta.dati.chiediAltraApp
import app.foresta.famiglia.contenuti.nomeSicuro
import java.io.IOException
import java.time.Duration

/**
 * Ciò che un'altra app ha mandato (F-ACQ-01). Chiunque può mandare qualunque cosa.
 *
 * @property testoScartato c'era anche un testo, ma con un file non si prende: di solito è il suo nome o un collegamento.
 * @property oltre quanti file superano il massimo di F-ACQ-03.
 */
class Ricevuto(val file: List<Uri>, val testo: String?, val testoScartato: Boolean, val oltre: Int)

fun Context.ricevuto(intento: Intent): Ricevuto {
    val mandati = try {
        when (intento.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intento, Intent.EXTRA_STREAM, Uri::class.java))
            // Prima di Android 13 il tipo degli elementi non è controllato.
            Intent.ACTION_SEND_MULTIPLE ->
                (IntentCompat.getParcelableArrayListExtra(intento, Intent.EXTRA_STREAM, Uri::class.java) as List<*>?)
                    .orEmpty().filterIsInstance<Uri>()
            else -> emptyList()
        }
    } catch (_: RuntimeException) {
        emptyList() // Extra illeggibili.
    }
    val testo = try {
        intento.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() }
    } catch (_: RuntimeException) {
        null
    }
    val file = accettabili(mandati)
    val solo = mandati.isEmpty() && intento.action == Intent.ACTION_SEND
    return Ricevuto(
        file.take(FormatoFile.FILE_MASSIMI),
        testo.takeIf { solo },
        testoScartato = testo != null && file.isNotEmpty(),
        maxOf(0, file.size - FormatoFile.FILE_MASSIMI),
    )
}

/**
 * Solo `content://` di altre app. Un `file://`, o un indirizzo dei nostri provider, farebbe leggere a
 * Foresta i propri file privati per conto di chi non può.
 */
fun Context.accettabili(indirizzi: List<Uri>): List<Uri> = indirizzi.distinct().filter { indirizzo ->
    // `10@app` è l'app dell'utente 10 di Android.
    val chi = indirizzo.authority.orEmpty().substringAfterLast('@')
    indirizzo.scheme == "content" && chi.isNotEmpty() && chi != packageName && !chi.startsWith("$packageName.") &&
        packageManager.resolveContentProvider(chi, 0)?.packageName != packageName
}

/** A rispondere è l'altra app. Se non lo fa entro [massimo] si va avanti senza nome. */
suspend fun Context.sorgente(indirizzo: Uri, dichiarato: String?, massimo: Duration = ATTESA_NOME): Sorgente {
    val nome = try {
        chiediAltraApp(massimo) {
            contentResolver.query(indirizzo, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }
    } catch (_: IOException) {
        null
    }
    val mime = try {
        chiediAltraApp(massimo) { contentResolver.getType(indirizzo) }
    } catch (_: IOException) {
        null
    }
    // Un nome enorme si taglia prima di lavorarci: conta anche la fine, dove sta l'estensione.
    val corto = nome.orEmpty().let { if (it.length > NOME_MASSIMO) it.take(NOME_MASSIMO / 2) + it.takeLast(NOME_MASSIMO / 2) else it }
    return Sorgente(nomeSicuro(corto), mime ?: dichiarato) {
        contentResolver.openInputStream(indirizzo) ?: throw IOException("Non si apre")
    }
}

private const val NOME_MASSIMO = 400
private val ATTESA_NOME: Duration = Duration.ofSeconds(10)
