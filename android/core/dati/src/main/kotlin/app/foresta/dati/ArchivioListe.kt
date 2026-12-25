package app.foresta.dati

import java.io.File
import java.io.IOException
import java.nio.file.Files
import javax.crypto.AEADBadTagException
import kotlinx.serialization.Serializable

@Serializable
internal class CodeSalvate(val code: List<CodaDi>)

/**
 * Le modifiche alle liste non ancora inviate, di chiunque usi questo telefono. Come per i file da caricare
 * (F-ACQ-15) ciò che adesso non si legge resta dov'è, e ciò che è perso per sempre si ricorda finché qualcuno
 * non lo ha visto. Tutto è bloccante.
 *
 * @param cartella non deve finire nei backup.
 */
class ArchivioListe(private val cartella: File, private val cifra: Cifra = cifraConRiserva("foresta.liste")) {
    private val code = File(cartella, "code")
    private val avvisoPerse = File(cartella, "perse")

    internal val perse get() = avvisoPerse.exists()

    internal fun dimenticaPerse() {
        avvisoPerse.delete()
    }

    /** @return nullo se ci sono, ma il Keystore o il disco adesso non le fa leggere: allora non si devono coprire. */
    internal fun leggi(): List<CodaDi>? {
        if (!code.exists()) return emptyList()
        val testo = try {
            cifra.decifra(code.readBytes())
        } catch (_: AEADBadTagException) {
            return segnaPerse() // Rovinate, o la chiave di allora non c'è più.
        } catch (_: Exception) { // Il tipo cambia da un telefono all'altro.
            return null
        }
        return try {
            FormatoJson.decodeFromString(CodeSalvate.serializer(), testo).code
        } catch (_: IllegalArgumentException) {
            segnaPerse() // Un formato che questa versione non conosce non è una coda vuota.
        }
    }

    private fun segnaPerse(): List<CodaDi>? = try {
        avvisoPerse.createNewFile()
        elimina()
        emptyList()
    } catch (_: IOException) {
        null // Meglio dopo che in silenzio.
    }

    /** Lancia [IOException] se non riesce: allora resta ciò che c'era. */
    internal fun scrivi(nuove: List<CodaDi>) {
        if (nuove.isEmpty()) return elimina()
        val cifrate = try {
            cifra.cifra(FormatoJson.encodeToString(CodeSalvate.serializer(), CodeSalvate(nuove)))
        } catch (e: Exception) { // Come sopra.
            throw NonCifrataIO(e)
        }
        Files.createDirectories(cartella.toPath())
        code.sostituisci(cifrate)
    }

    internal fun elimina() {
        Files.deleteIfExists(code.toPath())
    }
}
