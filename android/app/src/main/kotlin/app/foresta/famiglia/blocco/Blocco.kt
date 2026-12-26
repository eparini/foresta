package app.foresta.famiglia.blocco

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * F-SIC-01, F-SIC-02. Se ciò che c'è nell'app si può vedere. Nasce chiuso con il processo, si richiude
 * dopo [ATTESA] senza schermate davanti e a ogni uscita: chi accede dopo deve sbloccare anche lui.
 *
 * Si usa dal thread principale.
 *
 * @param adesso da quanto è acceso il telefono, sonno compreso. Cambiare l'ora non lo sposta.
 */
class Blocco(private val sblocco: Sblocco, private val adesso: () -> Long) {
    private val _chiuso = MutableStateFlow(true)
    val chiuso: StateFlow<Boolean> = _chiuso.asStateFlow()

    private val _errore = MutableStateFlow<EsitoSblocco?>(null)

    /** Perché l'ultimo sblocco non è riuscito, se non è stata la persona a rinunciare. */
    val errore: StateFlow<EsitoSblocco?> = _errore.asStateFlow()

    /** Girando il telefono quella nuova può arrivare prima che finisca la vecchia. */
    private var schermate = 0
    private var dietroDal: Long? = null

    /** La richiesta davanti alla persona. */
    private var annulla: (() -> Unit)? = null
    private var richiesta = 0

    /** Si propone una volta sola a ogni apertura: chi rinuncia usa il pulsante. */
    private var proposto = false

    /** @return vero se si è chiuso adesso: ciò che c'era sullo schermo va coperto subito. */
    fun davanti(): Boolean {
        val dal = dietroDal
        dietroDal = null
        schermate++
        proposto = false
        if (!sblocco.serve) {
            apri()
            return false
        }
        if (_chiuso.value || dal == null || adesso() - dal < ATTESA) return false
        chiudi()
        return true
    }

    fun dietro() {
        schermate--
        if (schermate == 0) dietroDal = adesso()
    }

    /** Uno sblocco chiesto prima non vale più. */
    fun chiudi() {
        lascia()
        proposto = false
        _errore.value = null
        _chiuso.value = true
    }

    private fun apri() {
        _errore.value = null
        _chiuso.value = false
        // Dal pannello di Condividi: l'app si apre adesso, e i minuti contano da qui.
        if (schermate == 0) dietroDal = adesso()
    }

    private fun lascia() {
        richiesta++
        annulla?.invoke()
        annulla = null
    }

    fun proponi() {
        if (!_chiuso.value || proposto || annulla != null) return
        proposto = true
        sblocca()
    }

    /**
     * @param soloPin se impronta e volto adesso non vanno.
     * @param poi solo se riesce. Senza un blocco schermo non c'è nulla da sbloccare (F-SIC-01 [A]).
     */
    fun sblocca(soloPin: Boolean = false, poi: () -> Unit = {}) {
        lascia()
        if (!sblocco.serve) {
            apri()
            return poi()
        }
        val questa = richiesta
        var risposto = false
        val fermala = sblocco.chiedi(soloPin) { esito ->
            if (questa != richiesta) return@chiedi
            risposto = true
            annulla = null
            if (esito == EsitoSblocco.RIUSCITO) {
                apri()
                poi()
            } else {
                _errore.value = esito.takeIf { it != EsitoSblocco.ANNULLATO }
            }
        }
        if (!risposto) annulla = fermala
    }

    companion object {
        /** [A] F-SIC-02. */
        const val MINUTI = 5
        const val ATTESA = MINUTI * 60_000L
    }
}
