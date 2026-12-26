package app.foresta.famiglia

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import app.foresta.contratto.models.Origine
import app.foresta.dati.Caricamenti
import app.foresta.dati.Sorgente
import app.foresta.dati.StatoCaricamento
import app.foresta.dati.nuovoUlid
import app.foresta.famiglia.caricamento.connesso
import app.foresta.famiglia.comuni.aOgniRitorno
import app.foresta.famiglia.comuni.rete
import java.time.Clock
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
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

    @get:Rule
    val temporanea = TemporaryFolder()

    @Test
    @Config(shadows = [SenzaPermesso::class])
    fun `un telefono che rifiuta l'ascolto non chiude l'app`() = assertEquals(1, runBlocking { app.rete().toList() }.size)

    @Test
    @Config(shadows = [Difettoso::class])
    fun `un telefono con un difetto nell'ascolto non chiude l'app`() = assertEquals(1, runBlocking { app.rete().toList() }.size)

    @Test
    @Config(shadows = [Muto::class])
    fun `un telefono che non dice se la rete c'è non chiude l'app, e si prova`() = assertTrue(runBlocking { app.rete().first() })

    /** Se valesse "senza rete", il primo si riproverebbe per sempre. */
    @Test
    @Config(shadows = [Muto::class])
    fun `F-ACQ-08 F-ACQ-13 un telefono che non dice se la rete c'è non ferma la coda`() {
        BackendFinto().conFamiglia().use { finto ->
            runBlocking {
                val foresta = finto.foresta(DepositoFinto("refresh"))
                foresta.avvia()
                foresta.aggiorna()
                val coda = Caricamenti(temporanea.root, foresta, connesso = app::connesso, cifra = CifraFinta()) {}
                coda.riprendi(persona = true)
                listOf("uno", "due").forEach { nome ->
                    val lotto = nuovoUlid(Clock.systemUTC())
                    coda.copia(foresta.turno, lotto, Origine.condivisione, Sorgente(nome, "application/pdf") { nome.byteInputStream() })
                    coda.conferma(foresta.turno, lotto)
                }
                finto.caricamenti.muti = setOf("uno")
                repeat(Caricamenti.TENTATIVI) { coda.carica() }
                assertEquals(
                    mapOf("uno" to StatoCaricamento.FALLITO, "due" to StatoCaricamento.CARICATO),
                    coda.file.first().associate { it.nome to it.stato },
                )
            }
        }
    }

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
    class Muto : ShadowConnectivityManager() {
        override fun getNetworkCapabilities(network: Network?): NetworkCapabilities = throw SecurityException("Inventata")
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
