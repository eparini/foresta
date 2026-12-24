package app.foresta.famiglia

import app.foresta.famiglia.caricamento.AvvisoScanner
import com.google.mlkit.common.sdkinternal.MlKitContext
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = ForestaApp::class)
class ForestaAppTest {
    private fun avviato() = runCatching { MlKitContext.getInstance() }.isSuccess

    /** Android può riaprire per prima la schermata dello scanner: senza ML Kit già avviato l'app si chiuderebbe. */
    @Test
    fun `F-ACQ-07 ML Kit parte con l'app solo se qualcuno ha gia detto Continua`() {
        val app = RuntimeEnvironment.getApplication() as ForestaApp
        app.onCreate()
        assertTrue("prima di Continua non parte nulla di Google (SPEC 11)", !avviato())
        AvvisoScanner(app).segnaLetto("inventato")
        app.onCreate() // Come al prossimo avvio.
        assertTrue(avviato())
    }
}
