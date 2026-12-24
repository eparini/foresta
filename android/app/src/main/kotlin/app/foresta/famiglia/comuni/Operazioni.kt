package app.foresta.famiglia.comuni

import androidx.annotation.StringRes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class AvvisoGenerale(@param:StringRes val testo: Int, @param:StringRes val titolo: Int? = null)

/**
 * Ciò che dura più di una schermata: le modifiche avviate, che arrivano in fondo anche se si torna
 * indietro, e gli avvisi che la schermata di partenza non può più mostrare.
 */
class Operazioni {
    val ambito = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _avvisi = MutableStateFlow<List<AvvisoGenerale>>(emptyList())

    /** Il primo è quello da mostrare. */
    val avvisi: StateFlow<List<AvvisoGenerale>> = _avvisi.asStateFlow()

    fun segnala(avviso: AvvisoGenerale) = _avvisi.update { if (avviso in it) it else it + avviso }

    fun letto() = _avvisi.update { it.drop(1) }
}
