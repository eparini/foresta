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
 * @property rimandata zero, o quando è toccato a questo file fermare un giro: più è alto, più va in fondo.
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
    val rimandata: Int = 0,
    @Contextual val senzaPadroneDal: OffsetDateTime? = null,
)

/** In un colpo solo: se non riesce resta ciò che c'era. Bloccante, lancia [IOException]. */
internal fun File.sostituisci(dati: ByteArray) {
    val nuova = File("$path.nuova")
    nuova.outputStream().use {
        it.write(dati)
        it.fd.sync()
    }
    Files.move(nuova.toPath(), toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
}

/** Il telefono non riesce a cifrare: non è lo spazio che manca. */
internal class NonCifrataIO(causa: Exception) : IOException(causa)

/**
 * Una cartella per voce: `dati` è la copia, `voce` ciò che se ne sa, cifrato. Prima si scrive la copia
 * e per ultima la voce, che si sostituisce in un colpo solo: una cartella senza voce è rimasta a metà.
 *
 * La conferma è un file solo per tutto l'invio, accanto alle cartelle: o c'è o non c'è. Una voce ancora
 * `PREPARATO` di un invio confermato vale come in attesa.
 *
 * Di una voce che non si legge non si sa nulla: il segno vuoto `confermata`, accanto, dice che la persona
 * la aspettava. Se è persa per sempre lo ricorda il file [PERSI], finché la persona non lo ha visto.
 *
 * Tutto è bloccante e lancia [IOException].
 */
internal class ArchivioCaricamenti(private val cartella: File, private val cifra: Cifra) {
    fun dati(id: String) = File(File(cartella, id), "dati")
    private fun voce(id: String) = File(File(cartella, id), "voce")
    private fun segno(id: String) = File(File(cartella, id), "confermata")
    private val avvisoPersi = File(cartella, PERSI)
    private fun conferma(lottoId: String) = File(cartella, lottoId + CONFERMA)

    fun crea(id: String): File = dati(id).also { Files.createDirectories(it.parentFile!!.toPath()) }

    /** Ci sono, ma il Keystore o il disco adesso non le fa leggere. Le conferme restano tutte: non si sa di quale invio siano. */
    private val nonLette = mutableSetOf<String>()

    /** Vero se la persona aspetta qualcosa che adesso non si legge. */
    val illeggibili get() = nonLette.any { segno(it).exists() }

    /** Vero se qualcosa che la persona aspettava non si leggerà mai più. */
    val persi get() = avvisoPersi.exists()

    fun dimenticaPersi() {
        avvisoPersi.delete()
    }

    fun eliminaIlleggibili() {
        nonLette.forEach(::elimina)
        nonLette.clear()
    }

    /** Le voci intere. Ciò che è rimasto a metà si elimina. */
    fun leggi(): List<VoceCaricamento> {
        val lette = cartella.listFiles().orEmpty().filter { it.isDirectory }.map { it.name }.sorted().mapNotNull(::leggi)
        val lotti = lette.map { it.lottoId }.toSet()
        cartella.listFiles().orEmpty().filter { it.isFile && it != avvisoPersi }.forEach {
            if (nonLette.isEmpty() && it.name.removeSuffix(CONFERMA) !in lotti) it.delete()
        }
        return lette.map(::conConferma)
    }

    /** Quelle che prima non si leggevano, e adesso sì. */
    fun rileggi(): List<VoceCaricamento> {
        val ids = nonLette.sorted()
        nonLette.clear()
        return ids.mapNotNull(::leggi).map(::conConferma)
    }

    private fun conConferma(voce: VoceCaricamento) =
        if (voce.stato == StatoCaricamento.PREPARATO && conferma(voce.lottoId).exists()) voce.copy(stato = StatoCaricamento.IN_ATTESA) else voce

    private fun leggi(id: String): VoceCaricamento? {
        val file = voce(id)
        try {
            if (file.exists()) return FormatoJson.decodeFromString(VoceCaricamento.serializer(), cifra.decifra(file.readBytes()))
        } catch (_: AEADBadTagException) {
            // Rovinata, o la chiave di allora non c'è più: non si leggerà mai.
        } catch (_: IllegalArgumentException) {
            // Rovinata. SerializationException ne è un caso.
        } catch (_: Exception) {
            nonLette += id
            return null // Un guasto passeggero del disco o del Keystore non deve costare il file.
        }
        if (file.exists() && segno(id).exists()) { // Senza voce è un file già arrivato o tolto, di cui restava un pezzo.
            try {
                avvisoPersi.createNewFile()
            } catch (_: IOException) {
                nonLette += id
                return null // Meglio dopo che in silenzio.
            }
        }
        elimina(id)
        return null
    }

    /** Lancia [NonCifrataIO] se il guasto è del Keystore. */
    fun scrivi(voce: VoceCaricamento) {
        if (voce.stato != StatoCaricamento.PREPARATO) segno(voce.id).createNewFile() // Prima: cifrare può non riuscire.
        val cifrata = try {
            cifra.cifra(FormatoJson.encodeToString(VoceCaricamento.serializer(), voce))
        } catch (e: Exception) { // Il tipo cambia da un telefono all'altro.
            throw NonCifrataIO(e)
        }
        voce(voce.id).sostituisci(cifrata)
    }

    /** Una volta basta: i file scelti insieme confermano lo stesso invio uno a uno. */
    fun scriviConferma(lottoId: String) {
        if (!conferma(lottoId).exists()) conferma(lottoId).sostituisci(ByteArray(0))
    }

    /** Prima la voce: se ci si ferma a metà, il resto si elimina alla prossima lettura. */
    fun elimina(id: String) {
        voce(id).delete()
        File(cartella, id).deleteRecursively()
    }

    /** Oltre a [voci], una copia che sta entrando o una voce che adesso non si legge. Può essere di chiunque. */
    fun altreOltre(voci: Set<String>) = cartella.listFiles().orEmpty().any { it.isDirectory && it.name !in voci }

    fun eliminaChiave() = cifra.eliminaChiave()

    /** Dopo aver eliminato l'ultima voce dell'invio. */
    fun eliminaConferma(lottoId: String) {
        if (nonLette.isEmpty()) conferma(lottoId).delete()
    }

    private companion object {
        const val CONFERMA = ".confermato"
        const val PERSI = "persi"
    }
}
