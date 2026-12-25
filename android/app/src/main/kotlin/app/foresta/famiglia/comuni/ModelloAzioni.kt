package app.foresta.famiglia.comuni

import androidx.annotation.StringRes
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.SavedStateHandleSaveableApi
import androidx.lifecycle.viewmodel.compose.saveable
import app.foresta.contratto.models.CodiceErrore
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Turno
import app.foresta.famiglia.R
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** @property avviso testo da mostrare accanto al comando. */
data class StatoAzione(val inCorso: Boolean = false, @param:StringRes val avviso: Int? = null)

/** Una azione alla volta: finché [azione] è in corso le schermate spengono i comandi. */
abstract class ModelloAzioni(private val operazioni: Operazioni) : ViewModel() {
    private val _azione = MutableStateFlow(StatoAzione())
    val azione: StateFlow<StatoAzione> = _azione.asStateFlow()

    /** Falso da quando la schermata non è più davanti: un avviso messo lì non lo vedrebbe nessuno. */
    private var davanti = true

    fun davanti(davanti: Boolean) {
        this.davanti = davanti
    }

    protected fun avvisa(@StringRes testo: Int?) {
        _azione.value = _azione.value.copy(avviso = testo)
    }

    /** Avvisa sopra qualunque schermata, anche se questa si chiude. */
    protected fun segnala(@StringRes testo: Int, @StringRes titolo: Int? = null) =
        operazioni.segnala(AvvisoGenerale(testo, titolo))

    /**
     * Rimedio per le azioni da cui dipende la schermata di partenza: su un rifiuto `Foresta` rilegge
     * il profilo, e la radice può cambiare passo prima che l'avviso si veda.
     */
    protected fun segnalaRifiuto(errore: ErroreForesta): Boolean {
        if (errore !is ErroreForesta.Rifiutato || errore.stato !in 403..412) return false
        testoDi(errore)?.let { segnala(it) }
        return true
    }

    /**
     * @param continua l'azione arriva in fondo anche se la schermata si chiude, e allora un errore si
     * vede altrove. Falso se senza la schermata non ha senso.
     * @param chiudeSessione la fine della sessione può essere l'esito voluto: l'interruzione si dice solo se l'azione fallisce.
     * @param rimedio per gli errori che la schermata sa trattare; restituisce vero se l'ha fatto.
     * @param blocco riceve il turno del momento del tocco, da passare a ogni richiesta anche dopo un'attesa.
     */
    protected fun esegui(
        continua: Boolean = true,
        chiudeSessione: Boolean = false,
        rimedio: (ErroreForesta) -> Boolean = { false },
        blocco: suspend (Turno) -> Unit,
    ) {
        if (_azione.value.inCorso) return
        _azione.value = StatoAzione(inCorso = true)
        val mio = operazioni.turno
        val modifica = if (continua) operazioni.inizia(chiudeSessione) else null
        (if (continua) operazioni.ambito else viewModelScope).launch {
            var errore: ErroreForesta? = null
            try {
                blocco(mio)
            } catch (e: ErroreForesta) {
                errore = e
            } finally {
                val daDire = modifica == null || operazioni.concludi(modifica)
                errore?.let { if (daDire) spiega(it, continua, rimedio, interrotta = modifica != null) }
                _azione.value = _azione.value.copy(inCorso = false)
            }
        }
    }

    /** Una schermata può dirlo con parole sue. */
    @StringRes
    protected open fun testo(errore: ErroreForesta): Int? = testoDi(errore)

    private fun spiega(
        errore: ErroreForesta,
        continua: Boolean,
        rimedio: (ErroreForesta) -> Boolean,
        interrotta: Boolean,
    ) {
        if (errore is ErroreForesta.SessioneFinita && interrotta) return operazioni.segnala(Operazioni.INTERROTTA)
        if (rimedio(errore)) return
        val testo = testo(errore) ?: return
        when {
            davanti || !continua -> avvisa(testo)
            errore is ErroreForesta.EsitoIncerto -> segnala(testo) // Non si sa se è riuscita.
            else -> segnala(testo, R.string.modifica_fallita)
        }
    }
}

/** Lo stato di [ModelloAzioni.azione], tenendo il modello informato se la schermata è davanti. */
@Composable
fun statoDi(modello: ModelloAzioni): State<StatoAzione> {
    LifecycleResumeEffect(modello) {
        modello.davanti(true)
        onPauseOrDispose { modello.davanti(false) }
    }
    return modello.azione.collectAsStateWithLifecycle()
}

/** I testi li sceglie l'app, da `codice`: quelli dell'API sono per chi sviluppa. */
@StringRes
fun testoDi(errore: ErroreForesta): Int? = when (errore) {
    is ErroreForesta.ReteAssente -> R.string.errore_rete
    is ErroreForesta.CopiaNonScritta -> R.string.errore_copia
    is ErroreForesta.ListeBloccate -> R.string.liste_bloccate_modifica
    is ErroreForesta.SessioneFinita -> null // Si torna all'accesso, che lo spiega.
    is ErroreForesta.Imprevisto -> R.string.errore_server
    is ErroreForesta.EsitoIncerto -> R.string.errore_esito_incerto
    is ErroreForesta.Rifiutato -> when (errore.codice) {
        CodiceErrore.dati_non_validi -> R.string.errore_dati
        CodiceErrore.token_google_non_valido -> R.string.accesso_errore
        CodiceErrore.email_non_verificata -> R.string.accesso_email_non_verificata
        CodiceErrore.solo_amministratore -> R.string.errore_solo_amministratore
        CodiceErrore.creazione_non_abilitata -> R.string.errore_creazione
        CodiceErrore.non_trovato -> R.string.errore_non_trovato
        CodiceErrore.gia_in_una_famiglia -> R.string.errore_gia_in_famiglia
        CodiceErrore.gia_presente -> R.string.errore_gia_presente
        CodiceErrore.ultimo_amministratore -> R.string.errore_ultimo_amministratore
        CodiceErrore.invito_non_valido -> R.string.errore_invito_non_valido
        CodiceErrore.area_protetta -> R.string.errore_area_protetta
        CodiceErrore.nome_gia_usato -> R.string.errore_nome_area
        CodiceErrore.elenco_aree_superato -> R.string.errore_ordine_aree
        CodiceErrore.versione_superata -> R.string.errore_versione
        CodiceErrore.stato_non_compatibile -> R.string.errore_stato
        CodiceErrore.troppe_richieste -> R.string.errore_troppe_richieste
        CodiceErrore.scritture_in_corso -> R.string.errore_scritture_in_corso
        else -> R.string.errore_server
    }
}

/**
 * `Idempotency-Key` della creazione in corso. Finché il corpo non cambia, ripetere usa la stessa
 * chiave, anche se nel frattempo Android ha chiuso l'app: una risposta persa non crea due risorse.
 */
class ChiaveCreazione(private val salvato: SavedStateHandle) {
    fun per(corpo: Any): String {
        // Si conserva l'impronta, non il corpo: può contenere un'email.
        val impronta = MessageDigest.getInstance("SHA-256").digest(corpo.toString().encodeToByteArray()).toHexString()
        val precedente = salvato.get<String>(CHIAVE)
        if (precedente != null && salvato.get<String>(IMPRONTA) == impronta) return precedente
        return UUID.randomUUID().toString().also {
            salvato[CHIAVE] = it
            salvato[IMPRONTA] = impronta
        }
    }

    fun usata() {
        salvato.remove<String>(CHIAVE)
        salvato.remove<String>(IMPRONTA)
    }

    private companion object {
        const val CHIAVE = "chiaveCreazione"
        const val IMPRONTA = "improntaCreazione"
    }
}

@OptIn(SavedStateHandleSaveableApi::class)
fun SavedStateHandle.campo(chiave: String, iniziale: String = ""): TextFieldState =
    saveable(chiave, saver = TextFieldState.Saver) { TextFieldState(iniziale) }

/** Stessi limiti del contratto. Nullo se va bene. */
@StringRes
fun erroreNome(nome: String): Int? = when (nome.trim().length) {
    0 -> R.string.errore_nome_vuoto
    in 1..60 -> null
    else -> R.string.errore_nome_lungo
}

fun soprannomiDa(testo: String): List<String> =
    testo.split(',').map(String::trim).filter(String::isNotEmpty).distinctBy(String::lowercase)

@StringRes
fun erroreSoprannomi(soprannomi: List<String>): Int? =
    if (soprannomi.size > 10 || soprannomi.any { it.length > 40 }) R.string.errore_soprannomi else null
