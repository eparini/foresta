package app.foresta.famiglia.comuni

import android.os.Bundle
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.foresta.contratto.models.CodiceErrore
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Foresta
import app.foresta.dati.FormatoJson
import app.foresta.dati.Turno
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.KSerializer

/**
 * @property base la versione da cui si è partiti: nulla per una voce nuova, o finché non si è letta.
 * @property modulo ciò che si vede, tranne i testi, che stanno nei loro campi. Nullo finché non c'è nulla da mostrare.
 */
data class StatoModulo<B : Any, M : Any, E : Any>(
    val base: B?,
    val modulo: M?,
    val errori: E,
    val errore: ErroreForesta? = null,
    val concluso: Boolean = false,
)

/**
 * Crea o modifica una voce. Se intanto un altro l'ha cambiata, i suoi cambiamenti e quelli di chi scrive si
 * uniscono e si chiede di ricontrollare. Ciò che è scritto resta se Android chiude l'app.
 *
 * @param nuova vero se si crea.
 * @param senzaErrori gli errori di un modulo a posto.
 */
abstract class ModelloModulo<B : Any, M : Any, E : Any>(
    private val foresta: Foresta,
    operazioni: Operazioni,
    salvato: SavedStateHandle,
    protected val nuova: Boolean,
    private val senzaErrori: E,
    private val formatoBase: KSerializer<B>,
    private val formatoModulo: KSerializer<M>,
) : ModelloAzioni(operazioni) {
    private val _stato = MutableStateFlow(StatoModulo<B, M, E>(null, null, senzaErrori))
    val stato: StateFlow<StatoModulo<B, M, E>> = _stato.asStateFlow()
    protected val chiave = ChiaveCreazione(salvato)
    private val ripreso: Bundle? = salvato[BOZZA]

    /** I campi di testo, che si leggono e si scrivono solo con [conTesti] e [scriviTesti]. */
    protected abstract fun conTesti(modulo: M): M
    protected abstract fun scriviTesti(modulo: M)
    protected abstract fun vuoto(): M
    protected abstract fun moduloDi(base: B): M
    protected abstract fun convalida(modulo: M): E

    /** Ciò che la persona ha cambiato in [mio] rispetto a [vecchio] resta, il resto prende i valori di [nuovo]. */
    protected abstract fun unisci(mio: M, vecchio: M, nuovo: M): M
    protected abstract suspend fun leggi(mio: Turno): B
    protected abstract suspend fun crea(mio: Turno, modulo: M)

    /** Solo i campi cambiati. Senza cambiamenti non invia nulla. */
    protected abstract suspend fun modifica(mio: Turno, base: B, modulo: M)

    init {
        salvato.setSavedStateProvider(BOZZA) {
            val s = _stato.value
            Bundle().apply {
                s.base?.let { putString(BASE, FormatoJson.encodeToString(formatoBase, it)) }
                s.modulo?.let { putString(MODULO, FormatoJson.encodeToString(formatoModulo, conTesti(it))) }
            }
        }
    }

    /** Si chiama quando i campi esistono già: alla fine del costruttore di chi eredita. */
    fun carica() {
        val modulo = ripreso?.getString(MODULO)?.let { FormatoJson.decodeFromString(formatoModulo, it) }
        val base = ripreso?.getString(BASE)?.let { FormatoJson.decodeFromString(formatoBase, it) }
        when {
            nuova -> riempi(null, modulo ?: vuoto())
            base != null && modulo != null -> riempi(base, modulo)
            else -> {
                val mio = foresta.turno
                viewModelScope.launch {
                    _stato.update { it.copy(errore = null) }
                    try {
                        val letta = leggi(mio)
                        riempi(letta, moduloDi(letta))
                    } catch (e: ErroreForesta) {
                        _stato.update { it.copy(errore = e) }
                    }
                }
            }
        }
    }

    private fun riempi(base: B?, modulo: M) {
        scriviTesti(modulo)
        _stato.update { it.copy(base = base, modulo = modulo) }
    }

    fun cambia(cambia: M.() -> M) = _stato.update { it.copy(modulo = it.modulo?.cambia()) }

    fun salva() {
        val base = _stato.value.base
        val modulo = _stato.value.modulo?.let(::conTesti) ?: return
        val errori = convalida(modulo)
        _stato.update { it.copy(errori = errori) }
        if (errori != senzaErrori) return avvisa(null)
        esegui { mio ->
            if (base == null) {
                crea(mio, modulo)
                chiave.usata()
            } else {
                try {
                    modifica(mio, base, modulo)
                } catch (e: ErroreForesta.Rifiutato) {
                    if (e.codice == CodiceErrore.versione_superata) {
                        val letta = leggi(mio)
                        riempi(letta, unisci(modulo, moduloDi(base), moduloDi(letta)))
                    }
                    throw e
                }
            }
            _stato.update { it.copy(concluso = true) }
        }
    }

    protected fun TextFieldState.scrivi(testo: String) = setTextAndPlaceCursorAtEnd(testo)
    protected val TextFieldState.scritto get() = text.toString()

    private companion object {
        const val BOZZA = "bozzaModulo"
        const val BASE = "base"
        const val MODULO = "modulo"
    }
}

fun String.pulito() = trim().ifEmpty { null }

/** Il valore da inviare: nullo se non è cambiato. Se è stato tolto, lo dice [azzera]. */
fun <T : Any> cambiato(attuale: T?, vecchio: T?, azzera: () -> Unit = {}): T? {
    if (attuale == vecchio) return null
    if (attuale == null) azzera()
    return attuale
}

/** Un campo di [ModelloModulo.unisci]. */
class Unione<M>(private val mio: M, private val vecchio: M, private val nuovo: M) {
    fun <T> di(campo: M.() -> T): T = if (mio.campo() == vecchio.campo()) nuovo.campo() else mio.campo()
}
