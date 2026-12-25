package app.foresta.famiglia.comuni

import androidx.annotation.StringRes
import app.foresta.dati.Foresta
import app.foresta.dati.StatoSessione
import app.foresta.dati.Turno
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
 * Ciò che si può ripristinare subito con "Annulla".
 *
 * @property annulla per ciò che torna anche senza rete. Nullo se basta l'identificativo.
 */
data class Eliminato(val tipo: Tipo, val id: String, val annulla: (() -> Unit)? = null) {
    enum class Tipo { CONTENUTO, EVENTO, PAGAMENTO, LISTA, VOCE, SPUNTATE }
}

/**
 * Ciò che dura più di una schermata: le modifiche avviate, che arrivano in fondo anche se si torna
 * indietro, e gli avvisi che la schermata di partenza non può più mostrare. Si usa dal thread
 * principale.
 */
class Operazioni(private val foresta: Foresta) {
    val ambito = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _avvisi = MutableStateFlow<List<AvvisoGenerale>>(emptyList())

    /** Il primo è quello da mostrare. */
    val avvisi: StateFlow<List<AvvisoGenerale>> = _avvisi.asStateFlow()

    private val _eliminato = MutableStateFlow<Eliminato?>(null)

    /** L'ultima cosa eliminata, finché si può annullare (SPEC 5). */
    val eliminato: StateFlow<Eliminato?> = _eliminato.asStateFlow()

    /** @property chiudeSessione la fine della sessione può essere proprio il suo esito. */
    class Modifica(val chiudeSessione: Boolean)

    val turno: Turno get() = foresta.turno

    /** Quelle in corso di cui si può ancora dire l'esito a chi le ha chieste. */
    private val modifiche = mutableSetOf<Modifica>()

    init {
        ambito.launch {
            foresta.statoSessione.collect {
                _eliminato.value = null
                when (it) {
                    // Si dice subito, a chi c'è: quando la modifica finirà potrebbe essere entrato qualcun altro.
                    is StatoSessione.Assente -> {
                        val interrotte = modifiche.removeAll { m -> !m.chiudeSessione }
                        // Se la famiglia non c'è più lo dice la schermata di accesso, e non c'è nulla da rifare.
                        if (interrotte && !it.famigliaEliminata) segnala(INTERROTTA)
                    }
                    StatoSessione.Aperta -> {
                        modifiche.clear()
                        _avvisi.value = emptyList()
                    }
                    StatoSessione.DaLeggere -> Unit
                }
            }
        }
    }

    fun inizia(chiudeSessione: Boolean) = Modifica(chiudeSessione).also { modifiche += it }

    /** @return falso se chi l'ha chiesta lo sa già, o se intanto è entrato qualcun altro. */
    fun concludi(modifica: Modifica): Boolean = modifiche.remove(modifica)

    fun eliminato(eliminato: Eliminato?) {
        _eliminato.value = eliminato
    }

    fun segnala(avviso: AvvisoGenerale) = _avvisi.update { if (avviso in it) it else it + avviso }

    fun letto(avviso: AvvisoGenerale) = _avvisi.update { it - avviso }

    companion object {
        val INTERROTTA = AvvisoGenerale(R.string.modifica_interrotta_testo, R.string.modifica_interrotta)
    }
}
