package app.foresta.famiglia

import android.net.ConnectivityManager
import app.foresta.famiglia.comuni.aOgniRitorno
import app.foresta.famiglia.comuni.rete
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowConnectivityManager

/** Quando la rete del telefono torna. */
@RunWith(RobolectricTestRunner::class)
class ReteTest {
    private val app = RuntimeEnvironment.getApplication()

    @Test
    @Config(shadows = [SenzaPermesso::class])
    fun `un telefono che rifiuta l'ascolto non chiude l'app`() = assertEquals(1, runBlocking { app.rete().toList() }.size)

    @Test
    @Config(shadows = [Difettoso::class])
    fun `un telefono con un difetto nell'ascolto non chiude l'app`() = assertEquals(1, runBlocking { app.rete().toList() }.size)

    @Test
    fun `il segnale che cambia non rimanda il ritorno`() {
        val rete = MutableSharedFlow<Boolean>(extraBufferCapacity = 64)
        val ambito = CoroutineScope(Dispatchers.Main)
        var ritorni = 0
        ambito.launch { rete.aOgniRitorno { ritorni++ } }
        fun dice(ce: Boolean, dopo: Long) {
            rete.tryEmit(ce)
            shadowOf(app.mainLooper).idleFor(Duration.ofMillis(dopo))
        }
        shadowOf(app.mainLooper).idle()
        dice(true, 1_500)
        dice(false, 1_500)
        repeat(4) { dice(true, 400) } // La rete è sempre quella: cambia solo la forza del segnale.
        assertEquals(1, ritorni)
        repeat(4) { dice(true, 1_500) }
        assertEquals(1, ritorni)
        ambito.cancel()
    }

    @Implements(ConnectivityManager::class)
    class SenzaPermesso : ShadowConnectivityManager() {
        override fun registerDefaultNetworkCallback(networkCallback: ConnectivityManager.NetworkCallback?) = throw SecurityException("Inventata")
    }

    @Implements(ConnectivityManager::class)
    class Difettoso : ShadowConnectivityManager() {
        override fun registerDefaultNetworkCallback(networkCallback: ConnectivityManager.NetworkCallback?) = throw IllegalArgumentException("Inventata")
    }
}
