package app.foresta.famiglia.contenuti

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.content.FileProvider
import app.foresta.contratto.models.FileContenuto
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Foresta
import app.foresta.dati.Turno
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Le copie dei file aperti qui, o aperti e condivisi con altre app (F-SEZ-04). Stanno nella cache, che non finisce
 * nei backup, e si eliminano all'avvio e quando finisce la sessione.
 */
class FileAperti(private val contesto: Context) {
    private val cartella = File(contesto.cacheDir, "aperti")

    /** Le altre app non ci arrivano: `file_condivisi.xml` non la elenca. */
    private val visore = File(contesto.cacheDir, "visore")

    /** Una cartella nuova per il visore, che la elimina quando si chiude. */
    fun riservata() = File(visore, UUID.randomUUID().toString())

    /** L'indirizzo da dare all'altra app. */
    suspend fun copia(foresta: Foresta, mio: Turno, id: String, file: FileContenuto): Uri {
        val copia = File(File(cartella, id), nomeSicuro(file.nomeOriginale))
        scarica(foresta, mio, id, copia)
        return indirizzo(copia)
    }

    /** Come [copia], da un file che il visore ha già scaricato. */
    suspend fun daAprire(foresta: Foresta, mio: Turno, id: String, nome: String, origine: File): Uri {
        val copia = File(File(cartella, id), nomeSicuro(nome))
        withContext(Dispatchers.IO) {
            try {
                origine.inputStream().use { scrivi(foresta, mio, it, copia) }
            } catch (e: IOException) {
                throw ErroreForesta.CopiaNonScritta(e)
            }
        }
        return indirizzo(copia)
    }

    suspend fun scarica(foresta: Foresta, mio: Turno, id: String, copia: File) =
        foresta.contenuti.scarica(mio, id) { scrivi(foresta, mio, it, copia) }

    /** F-ESP-01, per passarla a un'altra app. @param progresso riceve i byte già scritti, da un altro thread. */
    suspend fun copiaEsportazione(foresta: Foresta, mio: Turno, id: String, nome: String, progresso: (Long) -> Unit): Uri {
        val copia = File(File(cartella, id), nomeSicuro(nome))
        foresta.esportazioni.scarica(mio, id) { scrivi(foresta, mio, it, copia, progresso) }
        return indirizzo(copia)
    }

    /**
     * F-ESP-01, nel documento che la persona ha scelto. Non passa dalla cache: servirebbe il doppio dello spazio.
     * Se non arriva in fondo il documento si elimina: uno ZIP a metà sembrerebbe una copia buona.
     */
    suspend fun salvaEsportazione(foresta: Foresta, mio: Turno, id: String, dove: Uri, progresso: (Long) -> Unit) {
        var fatto = false
        try {
            foresta.esportazioni.scarica(mio, id) { dati ->
                val uscita = sulTelefono { contesto.contentResolver.openOutputStream(dove, "wt") ?: throw IOException("Documento non apribile") }
                try {
                    copia(foresta, mio, dati, uscita, progresso)
                } catch (e: Throwable) {
                    val _ = runCatching { uscita.close() }
                    throw e
                }
                sulTelefono { uscita.close() }
            }
            fatto = true
        } finally {
            if (!fatto) withContext(NonCancellable + Dispatchers.IO) { val _ = runCatching { DocumentsContract.deleteDocument(contesto.contentResolver, dove) } }
        }
    }

    private fun copia(foresta: Foresta, mio: Turno, dati: InputStream, uscita: OutputStream, progresso: (Long) -> Unit) {
        val blocco = ByteArray(BLOCCO)
        var scritti = 0L
        while (true) {
            foresta.richiedi(mio) // Se intanto la sessione finisce, o la famiglia non c'è più, ci si ferma.
            val letti = dati.read(blocco)
            if (letti < 0) break
            sulTelefono { uscita.write(blocco, 0, letti) }
            scritti += letti
            progresso(scritti)
        }
    }

    private fun scrivi(foresta: Foresta, mio: Turno, dati: InputStream, copia: File, progresso: (Long) -> Unit = {}) {
        // Un'altra app può avere ancora aperta la copia di prima: si scrive a parte e si scambia.
        val parziale = sulTelefono { File.createTempFile("parziale", null, copia.parentFile!!.apply { mkdirs() }) }
        try {
            // Con il file già creato, una sessione che finisce da qui in poi lo trova e lo elimina.
            foresta.richiedi(mio)
            val uscita = sulTelefono { parziale.outputStream() }
            uscita.use { copia(foresta, mio, dati, it, progresso) }
            sulTelefono { if (!parziale.renameTo(copia)) throw IOException("Copia non riuscita") }
        } finally {
            parziale.delete()
        }
    }

    private fun indirizzo(copia: File): Uri = try {
        FileProvider.getUriForFile(contesto, "${contesto.packageName}.file", copia)
    } catch (e: IllegalArgumentException) {
        throw ErroreForesta.Imprevisto(e) // Il telefono non sa condividere quella cartella.
    }

    /** Il resto delle [IOException] viene dalla rete. */
    private inline fun <T> sulTelefono(blocco: () -> T): T = try {
        blocco()
    } catch (e: IOException) {
        throw ErroreForesta.CopiaNonScritta(e)
    }

    fun svuota() {
        cartella.eliminaTutto()
        visore.eliminaTutto()
    }
}

/**
 * Chi esce mentre un file è aperto fa partire due pulizie della stessa cartella: qui ciò che è già sparito
 * va bene, mentre `deleteRecursively` pretende che la cartella ci sia ancora quando la apre.
 */
internal fun File.eliminaTutto() {
    listFiles().orEmpty().forEach { it.eliminaTutto() }
    delete()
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

private const val BLOCCO = 64 * 1024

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
