package app.foresta.famiglia

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.ActivityResult
import app.foresta.famiglia.caricamento.Preparazione
import app.foresta.famiglia.caricamento.ScannerDocumenti
import app.foresta.famiglia.caricamento.ScannerGoogle
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Clock
import kotlinx.coroutines.CompletableDeferred

/** Al posto di Play Services. Il risultato si legge e si elimina con il codice vero. */
class ScannerFinto private constructor(
    private val contesto: Context,
    private val orologio: () -> Clock,
    private val vero: ScannerGoogle,
) : ScannerDocumenti by vero {
    constructor(contesto: Context, orologio: () -> Clock = Clock::systemUTC) : this(contesto, orologio, ScannerGoogle(contesto, orologio))

    val cartella = File(contesto.cacheDir, "mlkit_docscan_ui_client")

    /** Nullo se lo scanner si apre. */
    var guasto: Preparazione? = null

    /** Finché non è completo Play Services non risponde. */
    var risposta = CompletableDeferred(Unit)
    var pronto = true

    /** Con Robolectric non si apre nulla. */
    var apre: Intent = Intent("app.foresta.prova.SCANNER").setPackage(contesto.packageName)
    var aperture = 0
        private set

    override suspend fun prepara(attivita: Activity): Preparazione {
        aperture++
        risposta.await()
        guasto?.let { return it }
        val come = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        return Preparazione.Pronto(PendingIntent.getActivity(contesto, 0, apre, come).intentSender)
    }

    override suspend fun pronto() = pronto

    /** Quante sono finite. */
    @Volatile
    var pulizie = 0
        private set

    @Volatile
    var eliminate = 0
        private set

    override suspend fun elimina(pdf: File) {
        vero.elimina(pdf)
        eliminate++
    }

    override suspend fun svuota(soloVecchie: Boolean) {
        vero.svuota(soloVecchie)
        pulizie++
    }

    /**
     * Un PDF inventato, dove lo mette la libreria, scritto quando dice [orologio]. Compare già con la sua
     * data: con quella vera, chi elimina le copie vecchie potrebbe vederlo e toglierlo, secondo l'ora.
     */
    fun pdf(testo: String = "%PDF-1.7 tre pagine", nome: String = "123.pdf"): File {
        cartella.mkdirs()
        val altrove = File.createTempFile("scansione", null, contesto.filesDir)
        altrove.writeText(testo)
        check(altrove.setLastModified(orologio().millis()))
        return File(cartella, nome).also { Files.move(altrove.toPath(), it.toPath(), StandardCopyOption.REPLACE_EXISTING) }
    }

    companion object {
        fun risultato(indirizzo: Uri?): Intent =
            Intent().putExtra("extra_scanning_result", GmsDocumentScanningResult.zza(emptyList<Uri>(), null, indirizzo, 3))

        fun riuscito(pdf: File) = ActivityResult(Activity.RESULT_OK, risultato(Uri.fromFile(pdf)))
        val annullato = ActivityResult(Activity.RESULT_CANCELED, null)
    }
}
