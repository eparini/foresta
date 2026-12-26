package app.foresta.famiglia.comuni

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import app.foresta.famiglia.caricamento.connesso
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

/** Se la rete c'è e porta davvero fuori, adesso e a ogni cambiamento. Finisce se il telefono non permette di ascoltare. */
fun Context.rete(): Flow<Boolean> = callbackFlow {
    val reti = getSystemService(ConnectivityManager::class.java)
    val ascolto = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            val _ = trySend(networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
        }

        override fun onLost(network: Network) {
            val _ = trySend(false)
        }
    }
    trySend(connesso()) // Senza rete l'ascolto non dice nulla.
    // Alcuni telefoni rifiutano l'ascolto per un loro difetto: `NetworkStateTracker.startTracking` di WorkManager
    // intercetta queste due eccezioni. Anche chiedere se la rete c'è può fallire: ci pensa `connesso`.
    // Non vale chiudere l'app: chi mostra qualcosa riprova comunque a intervalli.
    try {
        reti.registerDefaultNetworkCallback(ascolto)
    } catch (_: SecurityException) {
        close()
        return@callbackFlow
    } catch (_: IllegalArgumentException) {
        close()
        return@callbackFlow
    }
    awaitClose { reti.unregisterNetworkCallback(ascolto) }
}

/**
 * La rete mancava ed è tornata. Conta solo ciò che dura [STABILE]: una rete che va e viene, o il passaggio dal Wi-Fi ai
 * dati, non fanno una raffica di richieste. Il telefono ripete che c'è a ogni cambio di segnale: l'attesa non ricomincia.
 */
suspend fun Flow<Boolean>.aOgniRitorno(fai: () -> Unit) {
    var cEra = true
    distinctUntilChanged().collectLatest { ce ->
        delay(STABILE)
        if (ce && !cEra) fai()
        cEra = ce
    }
}

private const val STABILE = 1_000L
