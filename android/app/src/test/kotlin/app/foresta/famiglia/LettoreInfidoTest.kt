package app.foresta.famiglia

import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.os.DeadObjectException
import android.os.ParcelFileDescriptor
import app.foresta.famiglia.visore.ApriSulTelefono
import app.foresta.famiglia.visore.Guasto
import app.foresta.famiglia.visore.ILettore
import app.foresta.famiglia.visore.NonMostrabile
import app.foresta.famiglia.visore.Pagine
import java.io.File
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** F-CHA-02. L'app davanti a un lettore che risponde male o non risponde, come farebbe uno compromesso. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class LettoreInfidoTest {
    private val looper = shadowOf(RuntimeEnvironment.getApplication().mainLooper)
    private val file = File.createTempFile("visore", null).apply { writeText("contenuto inventato") }
    private val ambito = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val lettore = Lettore()
    private val contesto = Contesto()

    @After
    fun chiudi() {
        ambito.cancel()
        file.delete()
    }

    private open class Lettore : ILettore.Stub() {
        var apre: () -> Int = { 3 }
        var disegna: () -> Bitmap? = { Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888) }
        var legge: () -> String? = { "Testo" }
        override fun apri(file: ParcelFileDescriptor, foto: Boolean) = apre()
        override fun pagina(indice: Int, larghezza: Int) = disegna()
        override fun testo(indice: Int) = legge()
    }

    /** Al posto di Android: collega [lettore], e quando lo si lascia chiude il "processo", che perde ciò che stava facendo. */
    private inner class Contesto : ContextWrapper(RuntimeEnvironment.getApplication()) {
        var risponde = true
        var legati = 0
        var aperti = 0
        private var chiuso = CompletableFuture<Unit>()
        val fermo = CountDownLatch(1)

        override fun bindIsolatedService(intento: Intent, opzioni: Int, nome: String, esecutore: Executor, legame: ServiceConnection): Boolean {
            legati++
            aperti++
            chiuso = CompletableFuture()
            if (risponde) esecutore.execute { legame.onServiceConnected(intento.component, lettore) }
            return true
        }

        override fun unbindService(legame: ServiceConnection) {
            aperti--
            chiuso.complete(Unit)
        }

        fun bloccati(): Nothing {
            fermo.countDown()
            chiuso.get(30, TimeUnit.SECONDS)
            throw DeadObjectException()
        }
    }

    private fun <T> finito(lavoro: Deferred<T>): T {
        val limite = System.nanoTime() + 10_000_000_000
        while (!lavoro.isCompleted) {
            looper.idle() // Fa girare il thread principale, ma non va avanti con l'orologio.
            check(System.nanoTime() < limite) { "Non finisce" }
            Thread.sleep(5)
        }
        return lavoro.getCompleted()
    }

    private fun apertura() = ambito.async { ApriSulTelefono(contesto).apri(file, "application/pdf") }
    private fun aperto(): Pagine = finito(apertura())
    private fun Pagine.chiesta() = ambito.async { pagina(0, 1_080) }

    private fun guasto(lavoro: Deferred<Pagine>) = try {
        finito(lavoro)
        null
    } catch (e: NonMostrabile) {
        e.guasto
    }

    /** L'orologio è finto: i secondi della scadenza passano subito. */
    private fun scade(lavoro: Deferred<*>) {
        looper.idleFor(Duration.ofSeconds(19))
        assertFalse("troppo presto", lavoro.isCompleted)
        looper.idleFor(Duration.ofSeconds(2))
    }

    private val errori = listOf(IllegalStateException("inventato"), SecurityException("inventato"))

    @Test
    fun `un errore mentre disegna toglie la pagina, non l'app`() {
        val pagine = aperto()
        val buona = lettore.disegna
        errori.forEach { errore ->
            lettore.disegna = { throw errore }
            assertNull("$errore", finito(pagine.chiesta()))
        }
        lettore.disegna = buona
        lettore.legge = { throw errori[0] }
        assertNull(finito(pagine.chiesta()))
        lettore.legge = { "Testo" }
        assertEquals("Testo", finito(pagine.chiesta())!!.testo)
    }

    @Test
    fun `un errore mentre apre non vuol dire che il file e rovinato`() {
        errori.forEach { errore ->
            lettore.apre = { throw errore }
            assertEquals(Guasto.INTERROTTO, guasto(apertura()))
        }
        assertEquals("nessun processo lasciato", 0, contesto.aperti)
    }

    @Test
    fun `un'immagine oltre il limite non si mostra`() {
        val pagine = aperto()
        lettore.disegna = { Bitmap.createBitmap(3_000, 2_000, Bitmap.Config.ALPHA_8) }
        assertNotNull("al limite", finito(pagine.chiesta()))
        lettore.disegna = { Bitmap.createBitmap(3_000, 2_001, Bitmap.Config.ALPHA_8) }
        assertNull(finito(pagine.chiesta()))
    }

    @Test
    fun `una pagina che non arriva scade, e la prossima ha un lettore nuovo`() {
        val pagine = aperto()
        val buona = lettore.disegna
        lettore.disegna = { contesto.bloccati() }
        val lavoro = pagine.chiesta()
        looper.idle()
        assertTrue(contesto.fermo.await(10, TimeUnit.SECONDS))
        scade(lavoro)
        assertNull(finito(lavoro))
        assertEquals(0, contesto.aperti)
        lettore.disegna = buona
        assertNotNull(finito(pagine.chiesta()))
        assertEquals(2, contesto.legati)
    }

    @Test
    fun `un'apertura che non finisce scade`() {
        lettore.apre = { contesto.bloccati() }
        val lavoro = apertura()
        looper.idle()
        assertTrue(contesto.fermo.await(10, TimeUnit.SECONDS))
        scade(lavoro)
        assertEquals(Guasto.INTERROTTO, guasto(lavoro))
        assertEquals(0, contesto.aperti)
    }

    @Test
    fun `scade anche se il processo non parte`() {
        contesto.risponde = false
        val lavoro = apertura()
        looper.idle()
        scade(lavoro)
        assertEquals(Guasto.INTERROTTO, guasto(lavoro))
        assertEquals(0, contesto.aperti)
    }
}
