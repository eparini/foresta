package app.foresta.famiglia.caricamento

import androidx.annotation.StringRes
import app.foresta.contratto.models.Origine
import app.foresta.dati.Caricamenti
import app.foresta.dati.ErroreForesta
import app.foresta.dati.EsitoCopia
import app.foresta.dati.Foresta
import app.foresta.dati.Sorgente
import app.foresta.dati.StatoSessione
import app.foresta.dati.Turno
import app.foresta.dati.Utente
import app.foresta.dati.nuovoUlid
import app.foresta.famiglia.R
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

enum class MotivoFerma {
    SPAZIO,

    /** Il telefono non riesce a cifrare ciò che se ne sa. */
    PROTEZIONE,

    /** L'app si è chiusa, o chi ha scansionato è uscito, prima di metterla in coda. */
    INTERROTTA,
}

/**
 * Una scansione, o una nota vocale, che non è ancora nella coda. È solo di [utente].
 *
 * @property alSicuro falso se non si è potuta spostare: se l'app si chiude non si ritrova.
 */
data class ScansioneFerma(
    val pdf: File,
    val nome: String,
    val utente: Utente,
    val motivo: MotivoFerma = MotivoFerma.INTERROTTA,
    val alSicuro: Boolean = true,
) {
    /** F-ACQ-06: registrata nell'app. Lo scanner dà solo PDF. */
    val vocale get() = nome.endsWith(".ogg")
}

/**
 * Le scansioni dal ritorno dello scanner alla coda. Ognuna si sposta subito in [cartella], fuori dai
 * backup: spostare non occupa spazio, e il nome del file dice già di chi è, quindi si ritrova anche se
 * l'app si chiude mentre si fa posto. Le note vocali si registrano già qui (vedi [nuova]). Quelle degli altri non si vedono, e dopo
 * [Caricamenti.ATTESA_PADRONE] senza chi le ha fatte si eliminano.
 */
class ScansioniFerme(
    private val cartella: File,
    private val foresta: Foresta,
    private val scanner: ScannerDocumenti,
    private val coda: Caricamenti,
    private val orologio: () -> Clock,
) {
    private val serratura = Any()

    /** Quelle che stanno entrando in coda: non sono ferme. Con [serratura]. */
    private val inCorso = mutableSetOf<File>()
    /** I nuclei che non ci sono più: vedi [eliminaNucleo]. Con [serratura]. */
    private val eliminati = mutableSetOf<String>()
    private val tutte = MutableStateFlow<List<ScansioneFerma>>(emptyList())

    /** Quelle di chi è dentro. */
    val mie: Flow<List<ScansioneFerma>> = combine(tutte, foresta.utente) { tutte, utente -> tutte.filter { it.utente == utente } }

    /** Da qui la scansione è di Foresta. Se non si riesce a spostarla resta dov'è, e vale finché l'app è aperta. */
    fun prendi(pdf: File, nome: String, utente: Utente): ScansioneFerma = synchronized(serratura) {
        val qui = posto(nome, utente)
        val dove = try {
            creaCartella()
            Files.move(pdf.toPath(), qui.toPath(), StandardCopyOption.ATOMIC_MOVE)
            qui
        } catch (_: IOException) {
            pdf
        }
        inCorso += dove
        ScansioneFerma(dove, nome, utente, alSicuro = dove == qui)
    }

    private fun posto(nome: String, utente: Utente) =
        File(cartella, listOf(utente.utenteId, utente.famigliaId, nuovoUlid(orologio()), nome).joinToString("."))

    /** F-ACQ-06: dove registrare. Finché non si chiama [tieni] o [accoda] non è ferma. Lancia [IOException]. */
    fun nuova(nome: String, utente: Utente): ScansioneFerma = synchronized(serratura) {
        creaCartella()
        val qui = posto(nome, utente)
        inCorso += qui
        ScansioneFerma(qui, nome, utente)
    }

    /**
     * La mette in coda. Il file si elimina solo se è in coda, o se riprovare non servirebbe: altrimenti torna ferma.
     *
     * @param mio chi l'ha fatta. Nullo se intanto Android ha chiuso l'app: allora vale chi c'è adesso.
     * @return perché non si potrà mai aggiungere.
     */
    suspend fun accoda(scansione: ScansioneFerma, mio: Turno?): Rifiutato? {
        var ferma: MotivoFerma? = MotivoFerma.INTERROTTA
        try {
            val suo = turnoDi(mio, scansione.utente) ?: return null
            val file = scansione.pdf
            val (origine, mime) = if (scansione.vocale) Origine.registrazione to "audio/ogg" else Origine.scanner to "application/pdf"
            // Un passo solo: o è in coda, o il file è ancora qui, anche se Android chiude l'app a metà.
            val esito = coda.aggiungi(suo, nuovoUlid(), origine, Sorgente(scansione.nome, mime, file) { file.inputStream() })
            ferma = when {
                esito == EsitoCopia.SenzaSpazio -> MotivoFerma.SPAZIO
                esito == EsitoCopia.NonProtetto -> MotivoFerma.PROTEZIONE
                esito == EsitoCopia.NonLeggibile && file.exists() -> MotivoFerma.INTERROTTA
                else -> null
            }
            return if (ferma == null) esito.rifiutato(scansione.nome, scansione.illeggibile) else null
        } catch (_: ErroreForesta) {
            return null // Chi l'ha fatta non è più dentro: la ritrova se rientra.
        } finally {
            withContext(NonCancellable) { ferma?.let { tieni(scansione, it) } ?: elimina(scansione) }
        }
    }

    @get:StringRes
    private val ScansioneFerma.illeggibile get() = if (vocale) R.string.nota_vocale_illeggibile else R.string.scansione_illeggibile

    /** @return nullo se dentro non c'è più [utente], in quel nucleo. */
    private suspend fun turnoDi(mio: Turno?, utente: Utente): Turno? {
        foresta.avvia()
        val turno = mio ?: foresta.turno
        if (foresta.statoSessione.value != StatoSessione.Aperta) return null
        if (foresta.utente.value == null) foresta.aggiorna()
        return turno.takeIf { foresta.turno === it && foresta.utente.value == utente }
    }

    /** Lancia [IOException]. Anche una cartella vuota vuole un po' di spazio, uno spostamento no. */
    private fun creaCartella() {
        Files.createDirectories(cartella.toPath())
    }

    fun tieni(scansione: ScansioneFerma, motivo: MotivoFerma) = synchronized(serratura) {
        inCorso -= scansione.pdf
        if (scansione.utente.famigliaId in eliminati) {
            val _ = scansione.pdf.delete()
        } else {
            tutte.update { it + scansione.copy(motivo = motivo) }
        }
    }

    /** @return falso se non c'è più, o se la sta già riprendendo qualcun altro. */
    fun riprendi(scansione: ScansioneFerma): Boolean = synchronized(serratura) {
        if (scansione !in tutte.value) return false
        inCorso += scansione.pdf
        tutte.update { it - scansione }
        true
    }

    /** È in coda, o non serve più. */
    suspend fun elimina(scansione: ScansioneFerma) {
        scanner.elimina(scansione.pdf)
        synchronized(serratura) { inCorso -= scansione.pdf }
    }

    suspend fun togli(scansione: ScansioneFerma) {
        if (riprendi(scansione)) elimina(scansione)
    }

    /** Da chiamare all'avvio e quando cambia chi è dentro: ritrova quelle rimaste ed elimina quelle di chi non rientra. */
    suspend fun controlla() = withContext(Dispatchers.IO) {
        try {
            creaCartella() // Ora, perché quando servirà lo spazio può essere finito.
        } catch (_: IOException) {
            // Si riprova quando serve: vedi [prendi].
        }
        synchronized(serratura) {
            val note = tutte.value.map { it.pdf }.toSet() + inCorso
            tutte.update { prima -> prima + cartella.listFiles().orEmpty().filter { it !in note }.sorted().mapNotNull(::ritrovata) }
        }
        val utente = foresta.utente.value
        // Non si sa ancora chi c'è: può essere proprio il padrone.
        if (utente == null && foresta.statoSessione.value !is StatoSessione.Assente) return@withContext
        val adesso = orologio().millis()
        tutte.value.forEach {
            when {
                // La data del file dice l'ultima volta che il padrone era dentro.
                it.utente == utente -> it.pdf.setLastModified(adesso)
                it.pdf.lastModified() < adesso - Caricamenti.ATTESA_PADRONE.toMillis() -> togli(it)
            }
        }
    }

    /**
     * F-ESP-02: il nucleo non c'è più. Si può ripetere. Quella che si sta registrando o mettendo in coda si
     * elimina quando finisce.
     *
     * @return falso se può essere rimasto qualcosa.
     */
    suspend fun eliminaNucleo(famigliaId: String): Boolean = withContext(Dispatchers.IO) {
        synchronized(serratura) {
            eliminati += famigliaId
            tutte.value.filter { it.utente.famigliaId == famigliaId }.forEach { it.pdf.delete() }
            tutte.update { prima -> prima.filter { it.utente.famigliaId != famigliaId } }
            val sue = cartella.listFiles().orEmpty().filter { ritrovata(it)?.utente?.famigliaId == famigliaId }
            sue.filter { it !in inCorso }.forEach { it.delete() }
            sue.none { it.exists() }
        }
    }

    private fun ritrovata(pdf: File): ScansioneFerma? {
        val parti = pdf.name.split('.', limit = 4)
        return if (parti.size == 4) ScansioneFerma(pdf, parti[3], Utente(parti[0], parti[1])) else null
    }
}
