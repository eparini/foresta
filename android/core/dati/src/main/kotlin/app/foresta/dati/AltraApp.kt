package app.foresta.dati

import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/** Un'app bloccata tiene occupato il suo thread finché non muore: non può prenderne più di così, e mai quelli degli altri. */
private const val THREAD_MASSIMI = 4
private val altreApp = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(THREAD_MASSIMI))

/**
 * Chiede qualcosa a un'altra app, che può non rispondere mai. Chi chiama smette di aspettare dopo
 * [massimo], o appena rinuncia.
 *
 * @param seTardi per una risposta che nessuno aspetta più.
 */
@OptIn(ExperimentalCoroutinesApi::class)
suspend fun <T> chiediAltraApp(massimo: Duration, seTardi: (T) -> Unit = {}, chiedi: () -> T): T {
    val risposta = CompletableDeferred<T>()
    altreApp.launch {
        if (risposta.isCancelled) return@launch // Mentre era in fila hanno smesso di aspettarla.
        try {
            val avuta = chiedi()
            if (!risposta.complete(avuta)) seTardi(avuta)
        } catch (e: Exception) { // Le app di origine lanciano di tutto, e arriva fin qui.
            risposta.completeExceptionally(e as? IOException ?: IOException(e))
        }
    }
    var presa = false
    try {
        return withTimeout(massimo.toMillis()) { risposta.await() }.also { presa = true }
    } catch (e: TimeoutCancellationException) {
        throw IOException(e)
    } finally {
        // Può essere arrivata proprio mentre si smetteva di aspettare.
        risposta.cancel()
        if (!presa && !risposta.isCancelled && risposta.getCompletionExceptionOrNull() == null) seTardi(risposta.getCompleted())
    }
}
