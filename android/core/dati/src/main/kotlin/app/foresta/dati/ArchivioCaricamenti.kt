package app.foresta.dati

import app.foresta.contratto.models.Origine
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.OffsetDateTime
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException

enum class StatoCaricamento {
    /** Copiato, ma la persona non ha ancora detto di aggiungerlo. */
    PREPARATO,
    IN_ATTESA,

    /** F-ACQ-10: c'è già, e la persona non ha ancora scelto. */
    DOPPIONE,

    /** Dopo i tentativi automatici, o perché riprovare da soli non serve. */
    FALLITO,

    /** La copia non c'è più. */
    CARICATO,
}

enum class CausaCaricamento { SERVIZIO, TROPPO_GRANDE, NON_ACCETTATO, COPIA_ROVINATA }

/**
 * Un file da caricare, o un testo condiviso. Contiene ciò che serve per riprendere da qualunque punto.
 * L'URL firmato non c'è: se ne chiede un altro.
 *
 * @property chiave l'`Idempotency-Key`. Finché è la stessa il corpo della creazione non cambia.
 * @property contenutoId il record sul server, dopo la creazione.
 * @property esistenteId per [StatoCaricamento.DOPPIONE].
 * @property senzaPadroneDal da quando si è visto che chi l'ha aggiunto non è dentro.
 */
@Serializable
internal data class VoceCaricamento(
    val id: String,
    val utente: Utente,
    val lottoId: String,
    @Contextual val origine: Origine,
    val nota: Boolean,
    val nome: String,
    val mime: String,
    val byte: Long,
    val sha256: String,
    @Contextual val quando: OffsetDateTime,
    val chiave: String,
    val stato: StatoCaricamento,
    val contenutoId: String? = null,
    val esistenteId: String? = null,
    val consentiDoppione: Boolean = false,
    val causa: CausaCaricamento? = null,
    val tentativi: Int = 0,
    @Contextual val senzaPadroneDal: OffsetDateTime? = null,
)

/**
 * Una cartella per voce: `dati` è la copia, `voce` ciò che se ne sa. Prima si scrive la copia e per
 * ultima la voce, che si sostituisce in un colpo solo: una cartella senza voce è rimasta a metà.
 * Tutto è bloccante e lancia [IOException].
 */
internal class ArchivioCaricamenti(private val cartella: File) {
    fun dati(id: String) = File(File(cartella, id), "dati")
    private fun voce(id: String) = File(File(cartella, id), "voce")

    fun crea(id: String): File = dati(id).also { Files.createDirectories(it.parentFile!!.toPath()) }

    /** Le voci intere. Ciò che è rimasto a metà si elimina. */
    fun leggi(): List<VoceCaricamento> = cartella.list().orEmpty().sorted().mapNotNull { id ->
        val file = voce(id)
        val letta = if (!file.exists()) {
            null
        } else {
            try {
                FormatoJson.decodeFromString(VoceCaricamento.serializer(), file.readText())
            } catch (_: SerializationException) {
                null
            } catch (_: IOException) {
                return@mapNotNull null // Un guasto passeggero non deve costare il file.
            }
        }
        if (letta == null) elimina(id)
        letta
    }

    fun scrivi(voce: VoceCaricamento) {
        val file = voce(voce.id)
        val nuova = File(file.path + ".nuova")
        nuova.outputStream().use {
            it.write(FormatoJson.encodeToString(VoceCaricamento.serializer(), voce).encodeToByteArray())
            it.fd.sync()
        }
        Files.move(nuova.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    /** Prima la voce: se ci si ferma a metà, il resto si elimina alla prossima lettura. */
    fun elimina(id: String) {
        voce(id).delete()
        File(cartella, id).deleteRecursively()
    }
}
