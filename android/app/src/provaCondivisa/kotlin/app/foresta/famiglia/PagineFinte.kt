package app.foresta.famiglia

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.os.Build
import androidx.compose.ui.graphics.asImageBitmap
import app.foresta.famiglia.visore.ApriPagine
import app.foresta.famiglia.visore.NonMostrabile
import app.foresta.famiglia.visore.PaginaVista
import app.foresta.famiglia.visore.Pagine
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CompletableDeferred

val conRobolectric = Build.FINGERPRINT == "robolectric"

/** Al posto del processo che legge i PDF: Robolectric non ne ha uno. */
class PagineFinte(var quante: Int = 3) : ApriPagine {
    var guasto: NonMostrabile? = null
    var aspetta = CompletableDeferred(Unit)
    var testo: (Int) -> String? = { "Testo della pagina ${it + 1}" }
    var guaste = emptySet<Int>()
    var larghe = emptySet<Int>()
    var file: File? = null
        private set
    var aperti = 0
        private set
    val chieste = mutableListOf<Pair<Int, Int>>()

    override suspend fun apri(file: File, mime: String): Pagine {
        this.file = file
        aspetta.await()
        check(file.isFile) { "Il file non c'è" }
        guasto?.let { throw it }
        aperti++
        return object : Pagine {
            override val quante = this@PagineFinte.quante
            override suspend fun pagina(indice: Int, larghezza: Int): PaginaVista? {
                chieste += indice to larghezza
                return if (indice in guaste) null else PaginaVista(if (indice in larghe) largo else foglio(indice), testo(indice))
            }
            override fun chiudi() {
                aperti--
            }
        }
    }

    private val largo = Bitmap.createBitmap(600, 200, Bitmap.Config.ARGB_8888).asImageBitmap()

    private fun foglio(indice: Int) = Bitmap.createBitmap(300, 424, Bitmap.Config.ARGB_8888).apply {
        eraseColor(Color.WHITE)
        val penna = Paint().apply { color = Color.DKGRAY }
        repeat(12) { android.graphics.Canvas(this).drawRect(30f, 40f + it * 26, 270f - it % 3 * 40, 50f + it * 26, penna) }
        repeat(indice + 1) { android.graphics.Canvas(this).drawRect(30f + it * 20, 380f, 42f + it * 20, 392f, penna) }
    }.asImageBitmap()
}

/** Un PDF vero, con il numero su ogni pagina. Solo sul telefono. */
fun pdfInventato(quante: Int, larghezza: Int = 595, altezza: Int = 842, testo: Boolean = true): ByteArray {
    val pdf = PdfDocument()
    repeat(quante) {
        val pagina = pdf.startPage(PdfDocument.PageInfo.Builder(larghezza, altezza, it + 1).create())
        if (testo) pagina.canvas.drawText("Foglio ${it + 1}", 40f, 60f, Paint().apply { textSize = 24f })
        else pagina.canvas.drawRect(40f, 40f, 200f, 200f, Paint())
        pdf.finishPage(pagina)
    }
    return ByteArrayOutputStream().also(pdf::writeTo).toByteArray().also { pdf.close() }
}
