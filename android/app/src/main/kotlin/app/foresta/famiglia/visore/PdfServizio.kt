package app.foresta.famiglia.visore

import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Size
import androidx.core.graphics.createBitmap
import java.io.IOException
import kotlin.math.sqrt

/**
 * Disegna un PDF in un processo isolato, senza permessi, rete né file: riceve solo quello da leggere.
 * Lo chiede la documentazione di `PdfRenderer` per i file di cui non ci si fida. Se un PDF fa cadere o
 * blocca chi lo legge, l'app resta in piedi. Le pagine sono immagini: niente link, moduli o script.
 *
 * Un processo per ogni documento aperto: vedi [PdfIsolato].
 */
class PdfServizio : Service() {
    override fun onBind(intent: Intent?): IBinder = Lettore()

    /** Il lettore può essere fermo dentro una pagina: solo così smette di certo, e libera la memoria. */
    override fun onDestroy() = Process.killProcess(Process.myPid())

    private class Lettore : IPdf.Stub() {
        private var pdf: PdfRenderer? = null

        /** L'ultima immagine data. Quando si chiede la prossima è già arrivata: aspettare il garbage collector, scorrendo veloce, riempirebbe la memoria. */
        private var data: Bitmap? = null

        @Synchronized
        override fun apri(file: ParcelFileDescriptor): Int = try {
            PdfRenderer(file).also { pdf = it }.pageCount
        } catch (_: SecurityException) {
            PROTETTO
        } catch (_: IOException) {
            ROVINATO
        } catch (_: RuntimeException) {
            ROVINATO
        }

        @Synchronized
        override fun pagina(indice: Int, larghezza: Int): Bitmap? = suPagina(indice) { pagina ->
            data?.recycle()
            data = null
            val misura = misura(pagina.width, pagina.height, larghezza)
            createBitmap(misura.width, misura.height).also {
                it.eraseColor(Color.WHITE) // Un PDF non ha uno sfondo suo.
                pagina.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                data = it
            }
        }

        @Synchronized
        override fun testo(indice: Int): String? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return null
            return suPagina(indice) { pagina -> pagina.textContents.joinToString(" ") { it.text }.trim().take(TESTO_MASSIMO) }
        }

        private fun <T> suPagina(indice: Int, usa: (PdfRenderer.Page) -> T): T? = try {
            pdf?.openPage(indice)?.use(usa)
        } catch (_: RuntimeException) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    companion object {
        const val PROTETTO = -1
        const val ROVINATO = -2

        /** Quanto ne ascolta chi usa TalkBack, e molto meno di quanto passa da un processo all'altro. */
        private const val TESTO_MASSIMO = 10_000
    }
}

/** 24 MB per immagine: una pagina A4 larga il doppio di quasi ogni telefono. */
private const val PIXEL_MASSIMI = 6_000_000.0

/** Oltre, molti telefoni non riescono a mostrarla. */
private const val LATO_MASSIMO = 8_192.0

/** Quanto grande disegnare una pagina perché riempia [larghezza], senza mai superare i limiti. */
internal fun misura(largo: Int, alto: Int, larghezza: Int): Size {
    val w = largo.coerceAtLeast(1).toDouble()
    val h = alto.coerceAtLeast(1).toDouble()
    val scala = minOf(larghezza.coerceAtLeast(1) / w, sqrt(PIXEL_MASSIMI / (w * h)), LATO_MASSIMO / w, LATO_MASSIMO / h)
    return Size((w * scala).toInt().coerceAtLeast(1), (h * scala).toInt().coerceAtLeast(1))
}
