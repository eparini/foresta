package app.foresta.famiglia.contenuti

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import app.foresta.contratto.models.FileContenuto
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Foresta
import app.foresta.dati.Turno
import java.io.File
import java.io.IOException

/**
 * Le copie dei file aperti o condivisi con altre app (F-SEZ-04). Stanno nella cache, che non finisce
 * nei backup, e si eliminano all'avvio e quando finisce la sessione.
 */
class FileAperti(private val contesto: Context) {
    private val cartella = File(contesto.cacheDir, "aperti")

    /** L'indirizzo da dare all'altra app. */
    suspend fun copia(foresta: Foresta, mio: Turno, id: String, file: FileContenuto): Uri {
        val copia = File(File(cartella, id), nomeSicuro(file.nomeOriginale))
        foresta.contenuti.scarica(mio, id) { dati ->
            // Un'altra app può avere ancora aperta la copia di prima: si scrive a parte e si scambia.
            val parziale = sulTelefono { File.createTempFile("parziale", null, copia.parentFile!!.apply { mkdirs() }) }
            try {
                // Con il file già creato, una sessione che finisce da qui in poi lo trova e lo elimina.
                foresta.richiedi(mio)
                val uscita = sulTelefono { parziale.outputStream() }
                uscita.use {
                    val blocco = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val letti = dati.read(blocco)
                        if (letti < 0) break
                        sulTelefono { it.write(blocco, 0, letti) }
                    }
                }
                sulTelefono { if (!parziale.renameTo(copia)) throw IOException("Copia non riuscita") }
            } finally {
                parziale.delete()
            }
        }
        return FileProvider.getUriForFile(contesto, "${contesto.packageName}.file", copia)
    }

    /** Il resto delle [IOException] viene dalla rete. */
    private inline fun <T> sulTelefono(blocco: () -> T): T = try {
        blocco()
    } catch (e: IOException) {
        throw ErroreForesta.CopiaNonScritta(e)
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
    val nomeTagliato = pulito.removeSuffix(estensione).entro(BYTE_NOME - estensione.encodeToByteArray().size).trimEnd()
    return (nomeTagliato + estensione).ifEmpty { "documento" }
}

/** Il file system conta i byte, non i caratteri, e ne accetta 255. */
private const val BYTE_NOME = 200

/** L'inizio che sta in [massimo] byte UTF-8, senza spezzare un carattere. */
private fun String.entro(massimo: Int): String {
    var byte = 0
    var fine = 0
    while (fine < length) {
        val carattere = codePointAt(fine)
        byte += when {
            carattere < 0x80 -> 1
            carattere < 0x800 -> 2
            carattere < 0x10000 -> 3
            else -> 4
        }
        if (byte > massimo) break
        fine += Character.charCount(carattere)
    }
    return take(fine)
}
