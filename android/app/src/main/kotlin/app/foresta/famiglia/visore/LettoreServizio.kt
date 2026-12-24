package app.foresta.famiglia.visore

import android.app.Service
import android.content.Intent
import android.content.res.AssetFileDescriptor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.util.Size
import androidx.core.graphics.createBitmap
import app.foresta.dati.FormatoFile
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread
import kotlin.math.sqrt

/**
 * Disegna PDF e foto in un processo isolato, senza permessi, rete né file: riceve solo quello da leggere.
 * Lo chiede la documentazione di `PdfRenderer` per i file di cui non ci si fida, e una foto di pochi MB
 * può volerne migliaia per essere letta. Se un file fa cadere o blocca chi lo legge, l'app resta in
 * piedi. Le pagine sono immagini: niente link, moduli o script.
 *
 * Un processo per ogni documento aperto: vedi [Isolato].
 */
open class LettoreServizio : Service() {
    override fun onBind(intent: Intent?): IBinder = Lettore { file, foto -> if (foto) Foto(file) else Pdf(file) }

    /** Il lettore può essere fermo dentro una pagina: solo così smette di certo, e libera la memoria. */
    override fun onDestroy() = Process.killProcess(Process.myPid())

    protected class Lettore internal constructor(private val leggi: (ParcelFileDescriptor, Boolean) -> Documento) : ILettore.Stub() {
        private var documento: Documento? = null

        /** L'ultima immagine data. Quando si chiede la prossima è già arrivata: aspettare il garbage collector, scorrendo veloce, riempirebbe la memoria. */
        private var data: Bitmap? = null

        @Synchronized
        override fun apri(file: ParcelFileDescriptor, foto: Boolean): Int = sorvegliato {
            try {
                val aperto = leggi(file, foto)
                documento = aperto
                aperto.quante
            } catch (_: SecurityException) {
                PROTETTO
            } catch (_: TroppoGrande) {
                TROPPO_GRANDE
            } catch (_: IOException) {
                ROVINATO
            } catch (_: RuntimeException) {
                ROVINATO
            }
        }

        @Synchronized
        override fun pagina(indice: Int, larghezza: Int): Bitmap? {
            data?.recycle()
            data = null
            return prova { it.pagina(indice, larghezza) }.also { data = it }
        }

        @Synchronized
        override fun testo(indice: Int): String? = prova { it.testo(indice) }

        private fun <T> prova(usa: (Documento) -> T): T? = sorvegliato {
            try {
                documento?.let(usa)
            } catch (_: IOException) {
                null
            } catch (_: RuntimeException) {
                null
            } catch (_: OutOfMemoryError) {
                null
            }
        }
    }

    companion object {
        const val PROTETTO = -1
        const val ROVINATO = -2
        const val TROPPO_GRANDE = -3
    }
}

/**
 * Le foto HEIC le legge un servizio di Android che un processo isolato non può chiamare. Qui c'è comunque
 * un processo a parte, con la stessa scadenza e gli stessi limiti: se cade, l'app resta. Ma ha i file e la
 * rete dell'app: legge solo ciò che i primi byte dicono HEIC, qualunque cosa sia stata dichiarata.
 */
class LettoreHeic : LettoreServizio() {
    override fun onBind(intent: Intent?): IBinder = Lettore { file, _ ->
        val inizio = ByteArray(FormatoFile.BYTE_INIZIALI)
        val letti = try {
            Os.pread(file.fileDescriptor, inizio, 0, inizio.size, 0).coerceAtLeast(0)
        } catch (e: ErrnoException) {
            throw IOException(e)
        }
        if (!FormatoFile.heic(FormatoFile.riconosci(inizio.copyOf(letti), null, ""))) throw IOException()
        Foto(file)
    }
}

internal interface Documento {
    val quante: Int
    fun pagina(indice: Int, larghezza: Int): Bitmap
    fun testo(indice: Int): String?
}

private class Pdf(file: ParcelFileDescriptor) : Documento {
    private val pdf = PdfRenderer(file)
    override val quante = pdf.pageCount

    override fun pagina(indice: Int, larghezza: Int) = pdf.openPage(indice).use { pagina ->
        val misura = misura(pagina.width, pagina.height, larghezza)
        createBitmap(misura.width, misura.height).also {
            it.eraseColor(Color.WHITE) // Un PDF non ha uno sfondo suo.
            pagina.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        }
    }

    override fun testo(indice: Int): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return null
        return pdf.openPage(indice).use { pagina -> pagina.textContents.joinToString(" ") { it.text }.trim().take(TESTO_MASSIMO) }
    }
}

/** Una pagina sola. La legge `ImageDecoder`, che raddrizza le foto e le riduce mentre le legge. */
private class Foto(private val file: ParcelFileDescriptor) : Documento {
    override val quante = 1

    init {
        val misure = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFileDescriptor(file.fileDescriptor, null, misure)
        if (misure.outWidth <= 0 || misure.outHeight <= 0) throw IOException()
        val massimi = if (misure.outMimeType.orEmpty().startsWith("image/hei")) PIXEL_HEIC else PIXEL_FOTO
        if (misure.outWidth.toLong() * misure.outHeight > massimi) throw TroppoGrande()
    }

    override fun pagina(indice: Int, larghezza: Int): Bitmap {
        val sorgente = ImageDecoder.createSource { AssetFileDescriptor(file.dup(), 0, AssetFileDescriptor.UNKNOWN_LENGTH) }
        return ImageDecoder.decodeBitmap(sorgente) { lettore, info, _ ->
            val misura = misura(info.size.width, info.size.height, minOf(larghezza, info.size.width))
            lettore.setTargetSize(misura.width, misura.height)
            lettore.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }

    override fun testo(indice: Int) = ""
}

private class TroppoGrande : Exception()

/**
 * Quanti pixel può dichiarare una foto: lo stesso limite del server, che basta ai telefoni da 200
 * megapixel. Si sa dall'intestazione, prima di leggerla. Un JPEG normale di 201 megapixel ne vuole 80 MB,
 * perché si riduce mentre si legge.
 */
private const val PIXEL_FOTO = 210_000_000L

/**
 * Le HEIC si leggono intere, e in un processo di Android che [MEMORIA_MASSIMA_KB] non vede: circa 4 byte a
 * pixel, 780 MB per 196 megapixel. Così bastano per i telefoni da 108 megapixel, con meno di 450 MB.
 */
private const val PIXEL_HEIC = 110_000_000L

/**
 * Quanta memoria può usare il processo prima di chiudersi da solo. I pixel non bastano a prevederla: PNG
 * interlacciati, JPEG progressivi e WebP senza perdita si tengono interi, da 3 a 6 byte a pixel. Con questo
 * limite un telefono con 2,5 GB regge senza chiudere né l'app né la schermata iniziale.
 */
private const val MEMORIA_MASSIMA_KB = 512 * 1024

/** `OutOfMemoryError` non basta: chi legge i file usa memoria che la macchina virtuale non conta. */
private fun <T> sorvegliato(lavoro: () -> T): T {
    val guardia = thread(isDaemon = true) {
        try {
            while (true) {
                if (memoria() > MEMORIA_MASSIMA_KB) Process.killProcess(Process.myPid())
                Thread.sleep(20)
            }
        } catch (_: InterruptedException) {
            // Lavoro finito.
        }
    }
    try {
        return lavoro()
    } finally {
        guardia.interrupt()
    }
}

/** In KB, solo la parte di questo processo, anche se Android l'ha già compressa. */
private fun memoria() = File("/proc/self/status").readLines()
    .filter { it.startsWith("RssAnon:") || it.startsWith("VmSwap:") }
    .sumOf { riga -> riga.filter(Char::isDigit).toInt() }

/** Quanto ne ascolta chi usa TalkBack, e molto meno di quanto passa da un processo all'altro. */
private const val TESTO_MASSIMO = 10_000

/** 24 MB per immagine: una pagina A4 larga il doppio di quasi ogni telefono. */
internal const val PIXEL_MASSIMI = 6_000_000

/** Oltre, molti telefoni non riescono a mostrarla. */
private const val LATO_MASSIMO = 8_192.0

/** Quanto grande disegnare una pagina perché riempia [larghezza], senza mai superare i limiti. */
internal fun misura(largo: Int, alto: Int, larghezza: Int): Size {
    val w = largo.coerceAtLeast(1).toDouble()
    val h = alto.coerceAtLeast(1).toDouble()
    val scala = minOf(larghezza.coerceAtLeast(1) / w, sqrt(PIXEL_MASSIMI / (w * h)), LATO_MASSIMO / w, LATO_MASSIMO / h)
    return Size((w * scala).toInt().coerceAtLeast(1), (h * scala).toInt().coerceAtLeast(1))
}
