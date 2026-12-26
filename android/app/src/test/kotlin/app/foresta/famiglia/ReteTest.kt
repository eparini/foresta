package app.foresta.famiglia

import android.net.ConnectivityManager
import app.foresta.famiglia.comuni.rete
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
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

    @Implements(ConnectivityManager::class)
    class SenzaPermesso : ShadowConnectivityManager() {
        override fun registerDefaultNetworkCallback(networkCallback: ConnectivityManager.NetworkCallback?) = throw SecurityException("Inventata")
    }

    @Implements(ConnectivityManager::class)
    class Difettoso : ShadowConnectivityManager() {
        override fun registerDefaultNetworkCallback(networkCallback: ConnectivityManager.NetworkCallback?) = throw IllegalArgumentException("Inventata")
    }
}
