package app.foresta.famiglia.contenuti

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import app.foresta.contratto.models.FileContenuto
import app.foresta.dati.Contenuti
import java.io.File
import java.io.IOException

/**
 * Le copie dei file aperti o condivisi con altre app (F-SEZ-04). Stanno nella cache, che non finisce
 * nei backup, e si eliminano all'avvio e quando finisce la sessione.
 */
class FileAperti(private val contesto: Context) {
    private val cartella = File(contesto.cacheDir, "aperti")

    /** L'indirizzo da dare all'altra app. */
    suspend fun copia(contenuti: Contenuti, id: String, file: FileContenuto): Uri {
        val copia = File(File(cartella, id), nomeSicuro(file.nomeOriginale))
        contenuti.scarica(id) { dati ->
            // Un'altra app può avere ancora aperta la copia di prima: si scrive a parte e si scambia.
            val parziale = File.createTempFile("parziale", null, copia.parentFile!!.apply { mkdirs() })
            try {
                parziale.outputStream().use { dati.copyTo(it) }
                if (!parziale.renameTo(copia)) throw IOException("Copia non riuscita")
            } finally {
                parziale.delete()
            }
        }
        return FileProvider.getUriForFile(contesto, "${contesto.packageName}.file", copia)
    }

    fun svuota() {
        cartella.deleteRecursively()
    }
}

/** Il nome viene da fuori: non deve poter uscire dalla cartella né confondere chi lo legge. */
internal fun nomeSicuro(nome: String): String {
    val pulito = nome.map { if (it.isISOControl() || it.category == CharCategory.FORMAT || it in "/\\:*?\"<>|") '_' else it }
        .joinToString("").trim(' ', '.')
    // L'estensione dice alle altre app come aprirlo: se il nome è lungo si taglia prima.
    val estensione = pulito.substringAfterLast('.', "").takeIf { it.length in 1..10 }?.let { ".$it" }.orEmpty()
    return (pulito.removeSuffix(estensione).take(80).trimEnd() + estensione).ifEmpty { "documento" }
}
