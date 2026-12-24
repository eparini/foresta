package app.foresta.famiglia.caricamento

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult
import androidx.core.content.edit
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.tasks.Task
import com.google.mlkit.common.MlKit
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.documentscanner.GmsDocumentScanner
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import java.io.File
import java.io.IOException
import java.time.Clock
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

sealed interface Preparazione {
    class Pronto(val apri: IntentSender) : Preparazione

    /** Il telefono ha troppa poca memoria: riprovare non serve. */
    data object NonSupportato : Preparazione

    /** Play Services deve ancora scaricarlo, o va aggiornato. */
    data object NonPronto : Preparazione
    data object NonRiuscita : Preparazione
}

sealed interface EsitoScansione {
    data object Annullata : EsitoScansione

    /** Lo scanner è finito senza dare un PDF. */
    data object NonRiuscita : EsitoScansione

    /** Va eliminato con [ScannerDocumenti.elimina], anche se intanto è stato spostato. */
    class Pdf(val file: File) : EsitoScansione
}

/** F-ACQ-07. */
interface ScannerDocumenti {
    suspend fun prepara(attivita: Activity): Preparazione
    fun esito(risultato: ActivityResult): EsitoScansione

    /**
     * Falso se Play Services non ha ancora scaricato lo scanner. Lo scarica quando si apre: se non ci
     * riesce mostra una sua schermata, e a noi arriva solo [EsitoScansione.Annullata].
     */
    suspend fun pronto(): Boolean
    suspend fun elimina(pdf: File)

    /**
     * Elimina le copie che nessuno ritirerà, tranne quelle consegnate da [esito].
     *
     * @param soloVecchie se l'app è appena ripartita, può esserci un risultato in arrivo.
     */
    suspend fun svuota(soloVecchie: Boolean = false)
}

/**
 * ML Kit Document Scanner 16.0.0. Una sua activity dentro Foresta, non esportata, copia il risultato di
 * Play Services in [cartella] e ne dà il percorso come `file://`: non lo elimina mai, tocca a noi. Se la
 * copia non riesce, per esempio senza spazio, il PDF manca e può restarne un pezzo.
 *
 * Prima di [prepara] non si chiama nulla di Google: le sue metriche partono da lì (SPEC 11). Vedi [avviaMlKit].
 */
class ScannerGoogle(private val contesto: Context, private val orologio: () -> Clock = Clock::systemUTC) : ScannerDocumenti {
    private val cartella = File(contesto.cacheDir, "mlkit_docscan_ui_client")
    private val consegnati = mutableSetOf<File>()

    override suspend fun prepara(attivita: Activity): Preparazione {
        svuota()
        return try {
            Preparazione.Pronto(scanner().getStartScanIntent(attivita).attendi())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            preparazioneDa(e)
        }
    }

    private fun scanner(): GmsDocumentScanner {
        avviaMlKit(contesto)
        return GmsDocumentScanning.getClient(opzioni)
    }

    private val opzioni by lazy {
        GmsDocumentScannerOptions.Builder()
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_PDF)
            .setGalleryImportAllowed(false) // Per le foto c'è "Foto o file", con la sua origine.
            .setPageLimit(PAGINE_MASSIME)
            .build()
    }

    override suspend fun pronto(): Boolean = try {
        ModuleInstall.getClient(contesto).areModulesAvailable(scanner()).attendi().areModulesAvailable()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        true // Non si sa: meglio non spiegare un problema che forse non c'è.
    }

    override fun esito(risultato: ActivityResult): EsitoScansione {
        val dati = risultato.data
        if (dati?.hasExtra(StartIntentSenderForResult.EXTRA_SEND_INTENT_EXCEPTION) == true) return EsitoScansione.NonRiuscita
        if (risultato.resultCode != Activity.RESULT_OK) return EsitoScansione.Annullata
        val file = pdf(dati) ?: return EsitoScansione.NonRiuscita
        synchronized(consegnati) { consegnati += file }
        return EsitoScansione.Pdf(file)
    }

    /** Solo un file che la libreria ha messo nella sua cartella: nessun altro file di Foresta passa di qui. */
    private fun pdf(dati: Intent?): File? = try {
        val indirizzo = GmsDocumentScanningResult.fromActivityResultIntent(dati)?.pdf?.uri
        indirizzo?.takeIf { it.scheme == "file" }?.path?.let { File(it).canonicalFile }
            ?.takeIf { it.parentFile == cartella.canonicalFile && it.extension == "pdf" }
    } catch (_: RuntimeException) {
        null
    } catch (_: IOException) {
        null
    }

    override suspend fun elimina(pdf: File) = withContext(Dispatchers.IO) {
        pdf.delete()
        synchronized(consegnati) { consegnati -= pdf }
        Unit
    }

    override suspend fun svuota(soloVecchie: Boolean) = withContext(Dispatchers.IO) {
        val limite = if (soloVecchie) orologio().millis() - ATTESA.toMillis() else Long.MAX_VALUE
        cartella.canonicalFile.listFiles().orEmpty().forEach {
            synchronized(consegnati) { if (it !in consegnati && it.lastModified() < limite) it.delete() }
        }
    }

    companion object {
        val ATTESA: Duration = Duration.ofHours(1)

        /** Un PDF oltre i 50 MB di F-ACQ-03 andrebbe rifatto: così ogni pagina può pesarne 2,5. */
        const val PAGINE_MASSIME = 20
    }
}

private val avviato = AtomicBoolean()

/**
 * ML Kit di suo parte con l'app: il manifest lo impedisce, e parte solo dopo Continua. Una volta per
 * processo: la seconda lancerebbe.
 */
fun avviaMlKit(contesto: Context) {
    if (avviato.compareAndSet(false, true)) MlKit.initialize(contesto)
}

internal fun preparazioneDa(errore: Exception): Preparazione = when ((errore as? MlKitException)?.errorCode) {
    MlKitException.UNSUPPORTED -> Preparazione.NonSupportato
    MlKitException.UNAVAILABLE -> Preparazione.NonPronto
    else -> Preparazione.NonRiuscita
}

private suspend fun <T> Task<T>.attendi(): T = suspendCancellableCoroutine { attesa ->
    addOnSuccessListener { attesa.resume(it) }
    addOnFailureListener { attesa.resumeWithException(it) }
    addOnCanceledListener { attesa.resumeWithException(IOException("Annullato da Play Services")) }
}

/** Chi sa già che lo scanner è di Google. Si ricorda per persona: sullo stesso telefono ne può entrare un'altra. */
class AvvisoScanner(contesto: Context) {
    private val preferenze by lazy { contesto.getSharedPreferences("scanner", Context.MODE_PRIVATE) }
    fun letto(utenteId: String) = preferenze.getBoolean(utenteId, false)
    fun lettoDaQualcuno() = preferenze.all.isNotEmpty()
    fun segnaLetto(utenteId: String) = preferenze.edit { putBoolean(utenteId, true) }
}
