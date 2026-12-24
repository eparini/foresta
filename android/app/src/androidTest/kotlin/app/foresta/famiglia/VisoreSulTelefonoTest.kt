package app.foresta.famiglia

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.foresta.famiglia.visore.ApriSulTelefono
import app.foresta.famiglia.visore.Guasto
import app.foresta.famiglia.visore.NonMostrabile
import app.foresta.famiglia.visore.PaginaVista
import app.foresta.famiglia.visore.Pagine
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** F-CHA-02. PDF e foto veri, letti dal processo isolato: quello che le prove su questo computer non hanno. */
@RunWith(AndroidJUnit4::class)
class VisoreSulTelefonoTest {
    private val strumenti = InstrumentationRegistry.getInstrumentation()
    private val contesto = strumenti.targetContext
    private val file = File(contesto.cacheDir, "prova-visore")
    private val apri = ApriSulTelefono(contesto)
    private var pagine: Pagine? = null

    @After
    fun chiudi() {
        strumenti.runOnMainSync { pagine?.chiudi() }
        file.delete()
        val limite = System.nanoTime() + 10_000_000_000
        while (lettori().isNotEmpty()) check(System.nanoTime() < limite) { "Un lettore è rimasto vivo" }
    }

    private fun prova(blocco: suspend () -> Unit) = runBlocking(Dispatchers.Main) { withTimeout(60_000) { blocco() } }

    private suspend fun apri(dati: ByteArray, mime: String = "application/pdf"): Pagine {
        pagine?.chiudi()
        file.writeBytes(dati)
        return apri.apri(file, mime).also { pagine = it }
    }

    private suspend fun rifiuto(dati: ByteArray, mime: String = "application/pdf") = try {
        apri(dati, mime)
        null
    } catch (e: NonMostrabile) {
        e.guasto
    }

    private fun PaginaVista.scuri(): Int {
        val bitmap = immagine.asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false)
        return (0 until bitmap.height step 3).sumOf { y -> (0 until bitmap.width step 3).count { Color.luminance(bitmap.getPixel(it, y)) < 0.5f } }
    }

    private fun comando(testo: String) =
        ParcelFileDescriptor.AutoCloseInputStream(strumenti.uiAutomation.executeShellCommand(testo)).use { it.readBytes().decodeToString() }

    /** I processi che leggono PDF e foto. */
    private fun lettori() = comando("ps -A -o PID,NAME").lines().filter { "LettoreServizio" in it || it.endsWith(":heic") }.map { it.trim().substringBefore(' ') }

    private fun abbatti() = lettori().forEach { comando("su 0 kill -9 $it") }

    @Test
    fun pagineTestoELimiti() = prova {
        val pdf = apri(pdfInventato(3))
        assertEquals(3, pdf.quante)
        val prima = pdf.pagina(0, 1080)!!
        assertEquals(1080, prima.immagine.width)
        assertTrue(prima.scuri() > 0)
        if (Build.VERSION.SDK_INT >= 35) assertTrue(prima.testo!!, prima.testo.orEmpty().contains("Foglio 1")) else assertNull(prima.testo)
        assertNull(pdf.pagina(3, 1080))
        val grande = pdf.pagina(1, 20_000)!!.immagine
        assertTrue("${grande.width}x${grande.height}", grande.width * grande.height <= 6_000_000)
    }

    @Test
    fun senzaTestoLoSiSa() = prova {
        val vista = apri(pdfInventato(1, testo = false)).pagina(0, 500)!!
        assertEquals(if (Build.VERSION.SDK_INT >= 35) "" else null, vista.testo)
    }

    @Test
    fun rovinatoVuotoEProtetto() = prova {
        assertEquals(Guasto.ROVINATO, rifiuto("contenuto inventato".encodeToByteArray()))
        assertEquals(Guasto.ROVINATO, rifiuto(ByteArray(0)))
        assertEquals(Guasto.ROVINATO, rifiuto(pdfInventato(2).copyOf(300)))
        assertEquals(Guasto.PROTETTO, rifiuto(PROTETTO.encodeToByteArray()))
        assertEquals(Guasto.ROVINATO, rifiuto("contenuto inventato".encodeToByteArray(), "image/jpeg"))
    }

    @Test
    fun pagineEnormiEMigliaia() = prova {
        val enorme = apri(pdfInventato(1, 14_400, 14_400)).pagina(0, 2_160)!!.immagine
        assertTrue(enorme.width * enorme.height <= 6_000_000)
        pagine!!.chiudi()
        val stretta = apri(pdfInventato(1, 3, 14_400)).pagina(0, 2_160)!!.immagine
        assertTrue("${stretta.height}", stretta.height <= 8_192)
        pagine!!.chiudi()
        val lungo = apri(pdfInventato(3_000))
        assertEquals(3_000, lungo.quante)
        assertNotNull(lungo.pagina(2_999, 1080))
    }

    @Test
    fun chiudereFermaIlProcesso() = prova {
        apri(pdfInventato(2))
        assertEquals(1, lettori().size)
        pagine!!.chiudi()
        while (lettori().isNotEmpty()) delay(50)
        assertNull(pagine!!.pagina(0, 100))
    }

    @Test
    fun chiSeNeVaMentreSiApreNonLasciaIlProcesso() = prova {
        file.writeBytes(pdfInventato(2))
        val lavoro = CoroutineScope(Dispatchers.Main).launch(start = CoroutineStart.UNDISPATCHED) { apri.apri(file, "application/pdf") }
        lavoro.cancelAndJoin()
        delay(1_000)
        while (lettori().isNotEmpty()) delay(50)
    }

    /** Oltre 4 GB di immagini, se restassero in memoria. */
    @Test
    fun scorrereALungoNonRiempieLaMemoria() = prova {
        val pdf = apri(pdfInventato(2))
        repeat(200) { assertNotNull("pagina $it", pdf.pagina(it % 2, 2_000)) }
    }

    /** Serve un emulatore con `su`. */
    @Test
    fun seIlLettoreCadeLAppRestaELoRiapre() = prova {
        val pdf = apri(pdfInventato(2))
        assumeTrue("niente su", "uid=0" in comando("su 0 id"))
        abbatti()
        while (lettori().isNotEmpty()) delay(50)
        assertNotNull(pdf.pagina(1, 500))
        // Anche mentre sta lavorando: la pagina in corso si perde, non l'app.
        val inCorso = CoroutineScope(Dispatchers.Main).async { (1..30).count { pdf.pagina(it % 2, 2_000) != null } }
        while (lettori().isEmpty()) delay(20)
        abbatti()
        assertTrue("${inCorso.await()}", inCorso.await() in 1..30)
        assertNotNull(pdf.pagina(0, 500))
    }

    @Test
    fun unaFotoSiVedeRidotta() = prova {
        val foto = ByteArrayOutputStream().also {
            Bitmap.createBitmap(4_000, 3_000, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 80, it)
        }.toByteArray()
        val vista = apri(foto, "image/jpeg").pagina(0, 1_000)!!
        assertEquals(1_000 to 750, vista.immagine.width to vista.immagine.height)
        assertEquals("", vista.testo)
        assertNull("tagliata a metà", apri(foto.copyOf(foto.size / 2), "image/jpeg").pagina(0, 1_000))
    }

    @Test
    fun unaFotoGirataSiRaddrizza() = prova {
        val bitmap = Bitmap.createBitmap(4_000, 3_000, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        android.graphics.Canvas(bitmap).drawRect(0f, 0f, 2_000f, 3_000f, android.graphics.Paint())
        val foto = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
        // Orientamento 6: per vederla dritta si gira di 90 gradi in senso orario.
        val vista = apri(jpegGirato(foto, 6), "image/jpeg").pagina(0, 750)!!.immagine
        assertEquals(750 to 1_000, vista.width to vista.height)
        val dritta = vista.asAndroidBitmap()
        assertTrue("sopra scura", Color.luminance(dritta.getPixel(700, 50)) < 0.1f)
        assertTrue("sotto chiara", Color.luminance(dritta.getPixel(50, 950)) > 0.9f)
    }

    @Test
    fun unaFotoHeicSiVede() = prova {
        val foto = heic(512, 384)
        assumeTrue("questo telefono non sa scriverne", foto != null)
        val vista = apri(foto!!, "image/heic").pagina(0, 256)!!.immagine
        assertEquals(256 to 192, vista.width to vista.height)
        assertEquals(Guasto.ROVINATO, rifiuto("contenuto inventato".encodeToByteArray(), "image/heic"))
        assertEquals(Guasto.TROPPO_GRANDE, rifiuto(heic(512, 512, 21, 21)!!, "image/heic")) // 115 megapixel
        apri(heic(512, 512, 20, 20)!!, "image/heic")
        assertNotNull(misurata("HEIC, 105 megapixel").vista)
    }

    /** Quel processo ha i file e la rete dell'app: non deve leggere altro. */
    @Test
    fun cioCheSiDiceHeicMaNonLoENonSiLegge() = prova {
        val bitmap = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888)
        listOf(Bitmap.CompressFormat.PNG to "image/png", Bitmap.CompressFormat.JPEG to "image/jpeg").forEach { (formato, vero) ->
            val foto = ByteArrayOutputStream().also { bitmap.compress(formato, 80, it) }.toByteArray()
            assertNotNull(vero, apri(foto, vero).pagina(0, 400))
            assertEquals(vero, Guasto.ROVINATO, rifiuto(foto, "image/heic"))
        }
        assertEquals(Guasto.ROVINATO, rifiuto(pdfInventato(1), "image/heic"))
    }

    private class Lettura(val vista: PaginaVista?, val memoria: Int, val millisecondi: Long)

    /** Legge la foto e intanto misura quanta memoria, in MB, usano i processi del lettore. */
    private suspend fun misurata(nome: String, larghezza: Int = 1_080): Lettura = coroutineScope {
        assumeTrue("niente su", "uid=0" in comando("su 0 id"))
        var massima = 0
        val misura = launch(Dispatchers.IO) {
            while (isActive) {
                massima = maxOf(massima, memoria())
                delay(10)
            }
        }
        val inizio = System.nanoTime()
        val vista = pagine!!.pagina(0, larghezza)
        misura.cancelAndJoin()
        Lettura(vista, massima, (System.nanoTime() - inizio) / 1_000_000).also {
            Log.i("VisoreSulTelefono", "$nome: ${it.memoria} MB, ${it.millisecondi} ms, ${if (vista == null) "non mostrata" else "mostrata"}")
        }
    }

    private fun memoria() = lettori().sumOf { pid ->
        comando("su 0 cat /proc/$pid/status").lines()
            .filter { it.startsWith("RssAnon:") || it.startsWith("VmSwap:") }.sumOf { riga -> riga.filter(Char::isDigit).toInt() }
    } / 1024

    /** Pochi MB sul disco, da 0,8 a 1,6 GB per leggerle: prima finiva la memoria del telefono. */
    @Test
    fun unaFotoCheChiedeTroppaMemoriaNonLaOttiene() = prova {
        val bombe = listOf(
            Triple("PNG interlacciato, 196 megapixel", pngInterlacciato(14_000, 14_000), "image/png"),
            Triple("JPEG progressivo, 196 megapixel", jpegGrigio(14_000, 14_000, progressivo = true), "image/jpeg"),
        )
        bombe.forEach { (nome, dati, mime) ->
            assertTrue("$nome: ${dati.size}", dati.size < 5_000_000)
            apri(dati, mime)
            val letta = misurata(nome)
            assertNull(nome, letta.vista)
            assertTrue("$nome: ${letta.memoria} MB", letta.memoria < 700)
            while (lettori().isNotEmpty()) delay(50)
            pagine!!.chiudi()
        }
        assertNotNull("l'app è viva e legge ancora", apri(pdfInventato(1)).pagina(0, 500))
    }

    @Test
    fun oltreIlLimiteDiPixelNonSiLeggeNemmeno() = prova {
        // Basta l'intestazione.
        assertEquals(Guasto.TROPPO_GRANDE, rifiuto(pngInterlacciato(40_000, 40_000, vuoto = true), "image/png"))
        assertEquals(Guasto.TROPPO_GRANDE, rifiuto(jpegGrigio(20_000, 20_000, progressivo = true), "image/jpeg"))
        assertEquals(Guasto.TROPPO_GRANDE, rifiuto(jpegGrigio(65_500, 65_500, progressivo = false, vuoto = true), "image/jpeg"))
    }

    @Test
    fun leFotoDaDuecentoMegapixelSiVedono() = prova {
        apri(jpegGrigio(16_384, 12_288, progressivo = false), "image/jpeg")
        val letta = misurata("JPEG normale, 201 megapixel", 2_160)
        assertEquals(2_160 to 1_620, letta.vista!!.immagine.width to letta.vista.immagine.height)
        assertTrue("${letta.memoria} MB", letta.memoria < 300)
    }

    /** Chi gira il telefono mentre la foto si legge: la seconda lettura aspetta la prima, nello stesso processo. */
    @Test
    fun unaLetturaPerVoltaEChiudereLaFerma() = prova {
        val foto = apri(jpegGrigio(16_384, 12_288, progressivo = false), "image/jpeg")
        val ambito = CoroutineScope(Dispatchers.Main)
        repeat(3) {
            val abbandonata = ambito.launch { foto.pagina(0, 1_000 + it) }
            delay(100)
            abbandonata.cancel()
        }
        val letta = misurata("JPEG normale, 201 megapixel, dopo tre letture abbandonate", 2_000)
        assertEquals(2_000, letta.vista!!.immagine.width)
        assertTrue("${letta.memoria} MB", letta.memoria < 300)
        assertEquals(1, lettori().size)
        val inCorso = ambito.launch { foto.pagina(0, 2_160) }
        delay(100)
        foto.chiudi()
        withTimeout(3_000) { while (lettori().isNotEmpty()) delay(20) }
        inCorso.join()
    }

    /** Chi se ne va mentre il lettore caduto si riapre non deve lasciarlo vivo ma vuoto. */
    @Test
    fun unaRiaperturaInterrottaNonRestaAMeta() = prova {
        val pdf = apri(pdfInventato(2))
        assumeTrue("niente su", "uid=0" in comando("su 0 id"))
        abbatti()
        while (lettori().isNotEmpty()) delay(50)
        CoroutineScope(Dispatchers.Main).launch(start = CoroutineStart.UNDISPATCHED) { pdf.pagina(0, 500) }.cancelAndJoin()
        assertNotNull(pdf.pagina(0, 500))
    }

    private companion object {
        /** Chiede una password che nessuno conosce: le chiavi sono inventate. */
        val PROTETTO = """
            %PDF-1.4
            1 0 obj<</Type/Catalog/Pages 2 0 R>>endobj
            2 0 obj<</Type/Pages/Kids[3 0 R]/Count 1>>endobj
            3 0 obj<</Type/Page/Parent 2 0 R/MediaBox[0 0 200 200]>>endobj
            4 0 obj<</Filter/Standard/V 1/R 2/P -4/O<${"41".repeat(32)}>/U<${"42".repeat(32)}>>>endobj
            trailer<</Root 1 0 R/Size 5/Encrypt 4 0 R/ID[<${"43".repeat(16)}><${"43".repeat(16)}>]>>
            %%EOF
        """.trimIndent()
    }
}
