package app.foresta.dati

import app.foresta.contratto.models.Origine
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.OffsetDateTime
import javax.crypto.AEADBadTagException
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable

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
 * @property testo solo per una nota: non ha una copia a parte, così è cifrato anche lui.
 * @property tentata una creazione è partita, e non si sa se è arrivata.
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
    val testo: String? = null,
    val tentata: Boolean = false,
    val consentiDoppione: Boolean = false,
    val causa: CausaCaricamento? = null,
    val tentativi: Int = 0,
    @Contextual val senzaPadroneDal: OffsetDateTime? = null,
)

/**
 * Una cartella per voce: `dati` è la copia, `voce` ciò che se ne sa, cifrato. Prima si scrive la copia
 * e per ultima la voce, che si sostituisce in un colpo solo: una cartella senza voce è rimasta a metà.
 *
 * La conferma è un file solo per tutto l'invio, accanto alle cartelle: o c'è o non c'è. Una voce ancora
 * `PREPARATO` di un invio confermato vale come in attesa.
 *
 * Tutto è bloccante e lancia [IOException].
 */
internal class ArchivioCaricamenti(private val cartella: File, private val cifra: Cifra) {
    fun dati(id: String) = File(File(cartella, id), "dati")
    private fun voce(id: String) = File(File(cartella, id), "voce")
    private fun conferma(lottoId: String) = File(cartella, lottoId + CONFERMA)

    fun crea(id: String): File = dati(id).also { Files.createDirectories(it.parentFile!!.toPath()) }

    /** Finché una voce non si legge, non si sa di quale invio sia: le conferme restano tutte. */
    private var tutteLette = true

    /** Le voci intere. Ciò che è rimasto a metà si elimina. */
    fun leggi(): List<VoceCaricamento> {
        val lette = cartella.listFiles().orEmpty().filter { it.isDirectory }.map { it.name }.sorted().mapNotNull(::leggi)
        val lotti = lette.map { it.lottoId }.toSet()
        cartella.listFiles().orEmpty().filter { it.isFile }.forEach {
            if (tutteLette && it.name.removeSuffix(CONFERMA) !in lotti) it.delete()
        }
        return lette.map {
            if (it.stato == StatoCaricamento.PREPARATO && conferma(it.lottoId).exists()) it.copy(stato = StatoCaricamento.IN_ATTESA) else it
        }
    }

    private fun leggi(id: String): VoceCaricamento? {
        val file = voce(id)
        try {
            if (file.exists()) return FormatoJson.decodeFromString(VoceCaricamento.serializer(), cifra.decifra(file.readBytes()))
        } catch (_: AEADBadTagException) {
            // Rovinata, o la chiave di allora non c'è più: non si leggerà mai.
        } catch (_: IllegalArgumentException) {
            // Rovinata. SerializationException ne è un caso.
        } catch (_: Exception) {
            tutteLette = false
            return null // Un guasto passeggero del disco o del Keystore non deve costare il file.
        }
        elimina(id)
        return null
    }

    fun scrivi(voce: VoceCaricamento) {
        val cifrata = try {
            cifra.cifra(FormatoJson.encodeToString(VoceCaricamento.serializer(), voce))
        } catch (e: Exception) { // Il tipo cambia da un telefono all'altro.
            throw IOException(e)
        }
        sostituisci(voce(voce.id), cifrata)
    }

    /** Una volta basta: i file scelti insieme confermano lo stesso invio uno a uno. */
    fun scriviConferma(lottoId: String) {
        if (!conferma(lottoId).exists()) sostituisci(conferma(lottoId), ByteArray(0))
    }

    private fun sostituisci(file: File, dati: ByteArray) {
        val nuova = File(file.path + ".nuova")
        nuova.outputStream().use {
            it.write(dati)
            it.fd.sync()
        }
        Files.move(nuova.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    /** Prima la voce: se ci si ferma a metà, il resto si elimina alla prossima lettura. */
    fun elimina(id: String) {
        voce(id).delete()
        File(cartella, id).deleteRecursively()
    }

    /** Dopo aver eliminato l'ultima voce dell'invio. */
    fun eliminaConferma(lottoId: String) {
        if (tutteLette) conferma(lottoId).delete()
    }

    private companion object {
        const val CONFERMA = ".confermato"
    }
}
