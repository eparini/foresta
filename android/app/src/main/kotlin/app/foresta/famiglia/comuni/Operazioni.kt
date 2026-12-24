package app.foresta.famiglia.comuni

import androidx.annotation.StringRes
import app.foresta.dati.StatoSessione
import app.foresta.famiglia.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AvvisoGenerale(@param:StringRes val testo: Int, @param:StringRes val titolo: Int? = null)

/**
 * Ciò che dura più di una schermata: le modifiche avviate, che arrivano in fondo anche se si torna
 * indietro, e gli avvisi che la schermata di partenza non può più mostrare. Si usa dal thread
 * principale.
 */
class Operazioni(sessione: StateFlow<StatoSessione>) {
    val ambito = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _avvisi = MutableStateFlow<List<AvvisoGenerale>>(emptyList())

    /** Il primo è quello da mostrare. */
    val avvisi: StateFlow<List<AvvisoGenerale>> = _avvisi.asStateFlow()

    /** Un segno per ogni modifica in corso nella sessione aperta. */
    private val modifiche = mutableSetOf<Any>()

    init {
        ambito.launch {
            sessione.collect {
                when (it) {
                    // Si dice subito, a chi c'è: quando la modifica finirà potrebbe essere entrato qualcun altro.
                    is StatoSessione.Assente -> if (modifiche.isNotEmpty()) {
                        modifiche.clear()
                        segnala(INTERROTTA)
                    }
                    StatoSessione.Aperta -> _avvisi.value = emptyList()
                    StatoSessione.DaLeggere -> Unit
                }
            }
        }
    }

    fun inizia(): Any = Any().also { modifiche += it }

    /** @return falso se la sessione in cui era iniziata è finita: chi c'era lo sa già. */
    fun concludi(modifica: Any): Boolean = modifiche.remove(modifica)

    fun segnala(avviso: AvvisoGenerale) = _avvisi.update { if (avviso in it) it else it + avviso }

    fun letto(avviso: AvvisoGenerale) = _avvisi.update { it - avviso }

    companion object {
        val INTERROTTA = AvvisoGenerale(R.string.modifica_interrotta_testo, R.string.modifica_interrotta)
    }
}
