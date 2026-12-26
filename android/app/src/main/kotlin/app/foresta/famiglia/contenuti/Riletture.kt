package app.foresta.famiglia.contenuti

import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * Quando rileggere ciò che si vede: dopo un cambiamento, se è vecchio e, a intervalli crescenti,
 * mentre si aspetta il server. Solo finché la schermata è davanti.
 *
 * @param ritorni quando la rete torna: intanto può essere cambiato qualcosa, anche se nessuna lettura è fallita.
 */
class Riletture(private val ambito: CoroutineScope, ritorni: Flow<Unit>, private val leggi: () -> Unit) {
    private var davanti = false
    private var daRileggere = true
    private var lette: Instant? = null
    private var attesa = ATTESA_MINIMA
    private var prossima: Job? = null

    init {
        ambito.launch { ritorni.collect { cambiato() } }
    }

    /** @param aspetta come in [finita]. */
    fun davanti(davanti: Boolean, inCorso: Boolean, aspetta: Boolean) {
        this.davanti = davanti
        prossima?.cancel()
        if (!davanti) return
        val vecchie = !inCorso && lette?.isBefore(Instant.now() - Duration.ofSeconds(30)) != false
        if (daRileggere || vecchie) leggi() else programma(aspetta)
    }

    fun cambiato() {
        attesa = ATTESA_MINIMA
        daRileggere = true
        prossima?.cancel()
        if (davanti) leggi()
    }

    fun iniziata() {
        daRileggere = false
        prossima?.cancel()
    }

    /** @param aspetta vero se fra poco ci sarà qualcosa di nuovo, o se manca la rete. */
    fun finita(riuscita: Boolean, aspetta: Boolean) {
        if (riuscita) lette = Instant.now() else daRileggere = true
        programma(aspetta)
    }

    private fun programma(aspetta: Boolean) {
        if (!aspetta) attesa = ATTESA_MINIMA
        if (!davanti || !aspetta) return
        prossima = ambito.launch {
            delay(attesa)
            attesa = minOf(attesa * 2, ATTESA_MASSIMA)
            leggi()
        }
    }

    internal companion object {
        const val ATTESA_MINIMA = 3_000L
        const val ATTESA_MASSIMA = 30_000L
    }
}
