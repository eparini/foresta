package app.foresta.famiglia.visore

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.foresta.dati.FormatoFile
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** @property testo vuoto se non ce n'è, nullo se non si può sapere. */
class PaginaVista(val immagine: ImageBitmap, val testo: String?)

/** Un documento aperto. Si usa dal thread principale. */
interface Pagine {
    val quante: Int

    /** Nullo se non si riesce a mostrarla. */
    suspend fun pagina(indice: Int, larghezza: Int): PaginaVista?

    fun chiudi()
}

class NonMostrabile(val protetto: Boolean) : Exception()

fun interface ApriPagine {
    /** @throws NonMostrabile */
    suspend fun apri(file: File, mime: String): Pagine
}

class ApriSulTelefono(private val contesto: Context) : ApriPagine {
    override suspend fun apri(file: File, mime: String): Pagine {
        if (FormatoFile.immagine(mime)) return Immagine(file).apply { controlla() }
        val pdf = PdfIsolato(contesto, file)
        try {
            coroutineScope {
                var aperto = false
                // Se la lettura si blocca, chi se ne va la interrompe.
                val guardia = launch {
                    try {
                        awaitCancellation()
                    } finally {
                        if (!aperto) pdf.chiudi()
                    }
                }
                pdf.apri()
                aperto = true
                guardia.cancel()
            }
        } catch (e: Throwable) {
            pdf.chiudi()
            throw e
        }
        return pdf
    }
}

/** Una pagina sola. La legge `ImageDecoder`, che raddrizza le foto e le riduce mentre le legge. */
private class Immagine(private val file: File) : Pagine {
    override val quante = 1

    suspend fun controlla() = withContext(Dispatchers.IO) {
        val misure = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, misure)
        if (misure.outWidth <= 0 || misure.outHeight <= 0) throw NonMostrabile(protetto = false)
    }

    override suspend fun pagina(indice: Int, larghezza: Int): PaginaVista? = withContext(Dispatchers.IO) {
        try {
            val immagine = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { lettore, info, _ ->
                val misura = misura(info.size.width, info.size.height, minOf(larghezza, info.size.width))
                lettore.setTargetSize(misura.width, misura.height)
                lettore.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            PaginaVista(immagine.asImageBitmap(), testo = "")
        } catch (_: IOException) {
            null
        } catch (_: RuntimeException) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    override fun chiudi() = Unit
}

/** Il PDF letto da [PdfServizio]. Una richiesta alla volta: chi scorre veloce non ne accumula. */
private class PdfIsolato(private val contesto: Context, private val file: File) : Pagine {
    private val coda = Mutex()
    private var legame: Legame? = null
    private var chiuso = false

    override var quante = 0
        private set

    suspend fun apri() {
        coda.withLock {
            try {
                collega()
            } catch (_: RemoteException) {
                throw NonMostrabile(protetto = false)
            }
        }
    }

    override suspend fun pagina(indice: Int, larghezza: Int): PaginaVista? = coda.withLock {
        try {
            // Android può aver chiuso il lettore mentre l'app era in secondo piano: se ne apre un altro.
            val lettore = legame?.takeIf { it.vivo } ?: collega()
            lettore.chiedi { pdf -> pdf.pagina(indice, larghezza)?.let { PaginaVista(it.asImageBitmap(), pdf.testo(indice)) } }
        } catch (_: RemoteException) {
            null // Questa pagina lo ha fatto cadere, o ci metteva troppo. Le altre si provano ancora.
        } catch (_: NonMostrabile) {
            null
        }
    }

    private suspend fun collega(): Legame {
        legame?.sciogli()
        if (chiuso) throw RemoteException()
        val nuovo = Legame(contesto)
        legame = nuovo
        val esito = nuovo.chiedi { pdf ->
            try {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use(pdf::apri)
            } catch (_: IOException) {
                PdfServizio.ROVINATO
            }
        }
        if (esito <= 0) {
            nuovo.sciogli()
            throw NonMostrabile(protetto = esito == PdfServizio.PROTETTO)
        }
        quante = esito
        return nuovo
    }

    override fun chiudi() {
        chiuso = true
        legame?.sciogli()
    }
}

/** Un processo di [PdfServizio] tutto suo, che finisce con [sciogli]. */
private class Legame(private val contesto: Context) : ServiceConnection {
    private val pronto = CompletableDeferred<IPdf>()
    private val sveglia = Handler(Looper.getMainLooper())

    private var sciolto = false
    private var servizio: IBinder? = null

    /** Che il processo è caduto lo sa prima il binder, poi [onServiceDisconnected]. */
    val vivo get() = !sciolto && servizio?.isBinderAlive != false

    init {
        val riuscito = contesto.bindIsolatedService(
            Intent(contesto, PdfServizio::class.java),
            Context.BIND_AUTO_CREATE,
            UUID.randomUUID().toString().replace("-", ""),
            contesto.mainExecutor,
            this,
        )
        if (!riuscito) sciogli()
    }

    override fun onServiceConnected(nome: ComponentName?, servizio: IBinder?) {
        this.servizio = servizio
        pronto.complete(IPdf.Stub.asInterface(servizio))
    }

    /** Il processo è caduto. Senza sciogliere, Android lo riaprirebbe vuoto. */
    override fun onServiceDisconnected(nome: ComponentName?) = sciogli()

    /** @throws RemoteException se il processo cade o non risponde in tempo. */
    suspend fun <T> chiedi(domanda: (IPdf) -> T): T {
        val scadenza = Runnable(::sciogli)
        sveglia.postDelayed(scadenza, ATTESA)
        try {
            val servizio = pronto.await()
            return withContext(Dispatchers.IO) { domanda(servizio) }
        } finally {
            sveglia.removeCallbacks(scadenza)
        }
    }

    fun sciogli() {
        if (sciolto) return
        sciolto = true
        contesto.unbindService(this)
        pronto.completeExceptionally(RemoteException())
    }

    private companion object {
        /** Anche una pagina pesante su un telefono lento ci mette molto meno. */
        const val ATTESA = 20_000L
    }
}
