package app.foresta.dati

import android.content.Context
import android.util.AtomicFile
import java.io.File

/** Testi scritti e non ancora inviati, o letti l'ultima volta. Le chiamate sono bloccanti; un telefono guasto si comporta come un deposito vuoto. */
interface DepositoBozze {
    fun leggi(nome: String): String?
    fun scrivi(nome: String, testo: String)
    fun cancella(nome: String)

    /** Solo se non c'è più nulla da leggere: la prossima scrittura ne crea un'altra. */
    fun eliminaChiave() {}

    /** Tutto ciò che c'è, anche se non si legge. */
    fun elenco(): List<Scritto>
}

/** @property alle quando, in millisecondi. */
class Scritto(val nome: String, val byte: Long, val alle: Long)

/** Cifrate, e in una cartella che Android non copia nei backup né su un altro telefono (SPEC 11). */
class BozzeCifrate(contesto: Context, nome: String = "bozze") : DepositoBozze {
    private val cartella = File(contesto.noBackupFilesDir, nome)
    private val cifrario = Cifrario("foresta.$nome")

    private fun file(nome: String): AtomicFile {
        require(nome.all { it.isLetterOrDigit() || it == '-' })
        return AtomicFile(File(cartella, nome))
    }

    override fun leggi(nome: String): String? = try {
        cifrario.decifra(file(nome).readFully())
    } catch (_: Exception) {
        null
    }

    override fun scrivi(nome: String, testo: String) {
        try {
            cartella.mkdirs()
            val dati = cifrario.cifra(testo)
            val file = file(nome)
            val uscita = file.startWrite()
            try {
                uscita.write(dati)
                file.finishWrite(uscita)
            } catch (e: Exception) {
                file.failWrite(uscita)
                throw e
            }
        } catch (_: Exception) {
            // La bozza resta solo in memoria: meglio che non poter scrivere la nota.
        }
    }

    override fun cancella(nome: String) = file(nome).delete()

    override fun eliminaChiave() {
        if (cartella.list().isNullOrEmpty()) cifrario.eliminaChiave()
    }

    // `AtomicFile` lascia un file .new se l'app muore mentre scrive.
    override fun elenco(): List<Scritto> =
        cartella.listFiles().orEmpty().groupBy { it.name.substringBefore('.') }
            .map { (nome, file) -> Scritto(nome, file.sumOf { it.length() }, file.maxOf { it.lastModified() }) }
}
