package app.foresta.famiglia.comuni

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.foresta.contratto.models.CodiceErrore
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Foresta
import app.foresta.famiglia.contenuti.Riletture
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * @property dati nulli finché non si è letto nulla.
 * @property errore dell'ultima lettura: con [dati] presenti sono quelli di prima.
 */
data class Letto<out T : Any>(
    val dati: T? = null,
    val inCorso: Boolean = false,
    val errore: ErroreForesta? = null,
    val alle: Instant? = null,
) {
    /** Eliminato per sempre, o di un'altra famiglia. */
    val sparito get() = (errore as? ErroreForesta.Rifiutato)?.codice == CodiceErrore.non_trovato
}

/**
 * Una lettura che si aggiorna da sola: quando uno dei [cambiamenti] avvisa, quando torna la rete e quando si
 * torna sulla schermata dopo un po'. Solo finché è davanti. Se il server non risponde si vede ciò che si era letto
 * l'ultima volta, anche a processo chiuso.
 */
class Lettore<T : Any>(
    private val ambito: CoroutineScope,
    private val foresta: Foresta,
    vararg cambiamenti: Flow<*>,
    private val leggi: suspend () -> T,
) {
    private val _stato = MutableStateFlow(Letto<T>())
    val stato: StateFlow<Letto<T>> = _stato.asStateFlow()

    /** L'unica lettura in corso: chi ne avvia un'altra la annulla, e il suo risultato non arriva più. */
    private var lavoro: Job? = null
    private val riletture = Riletture(ambito, foresta.ritorni, ::aggiorna)

    init {
        cambiamenti.forEach { ambito.launch { it.collect { riletture.cambiato() } } }
    }

    fun davanti(davanti: Boolean) = riletture.davanti(davanti, inCorso = lavoro?.isActive == true, aspetta = senzaRete())

    /** Si chiede altro: ciò che si vedeva non vale più. */
    fun daCapo() {
        lavoro?.cancel()
        _stato.value = Letto()
        riletture.cambiato()
    }

    /** Il risultato di un'azione, senza aspettare la rilettura. */
    fun mostra(dati: T) = _stato.update { it.copy(dati = dati) }

    fun aggiorna() {
        lavoro?.cancel()
        riletture.iniziata()
        _stato.update { it.copy(inCorso = true, errore = it.errore.takeIf { _ -> it.dati != null }) }
        lavoro = ambito.launch {
            foresta.lettura.value.errore?.let { if (it is ErroreForesta.ReteAssente) ricorda(it) } // Si sa già che manca la rete: non si aspetta.
            try {
                _stato.value = Letto(leggi(), alle = Instant.now())
            } catch (e: ErroreForesta) {
                ricorda(e)
                _stato.update { it.copy(inCorso = false, errore = e) }
            }
            riletture.finita(riuscita = _stato.value.errore == null, aspetta = senzaRete())
        }
    }

    private suspend fun ricorda(motivo: ErroreForesta) {
        if (_stato.value.dati != null) return
        val ricordato = foresta.dallaCopia(motivo, leggi) ?: return
        _stato.update { if (it.dati == null) it.copy(dati = ricordato.dati, errore = motivo, alle = ricordato.alle) else it }
    }

    private fun senzaRete() = _stato.value.errore is ErroreForesta.ReteAssente
}

/** Lo stato di un [Lettore], aggiornandolo finché la schermata è davanti. */
@Composable
fun <T : Any> statoLetto(lettore: Lettore<T>): State<Letto<T>> {
    LifecycleResumeEffect(lettore) {
        lettore.davanti(true)
        onPauseOrDispose { lettore.davanti(false) }
    }
    return lettore.stato.collectAsStateWithLifecycle()
}
