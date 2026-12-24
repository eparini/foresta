package app.foresta.famiglia.caricamento

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.foresta.contratto.models.Origine
import app.foresta.dati.Caricamenti
import app.foresta.dati.EsitoCopia
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Fermo
import app.foresta.dati.FileInCarico
import app.foresta.dati.StatoCaricamento
import app.foresta.dati.StatoSessione
import app.foresta.dati.Turno
import app.foresta.dati.nuovoUlid
import app.foresta.famiglia.Dipendenze
import app.foresta.famiglia.R
import app.foresta.famiglia.Verso
import app.foresta.famiglia.comuni.testoDi
import app.foresta.famiglia.contenuti.erroreNota
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Perché non si può aggiungere nulla. */
data class Impedimento(@param:StringRes val titolo: Int, @param:StringRes val testo: Int, val apriForesta: Boolean = true)

/**
 * F-ACQ-11.
 *
 * @property file quelli copiati, com'è adesso ognuno.
 * @property oltre quanti superavano il massimo.
 * @property confermo tra il tocco e la scrittura della conferma: chiudere adesso nasconderebbe un errore.
 * @property errore la conferma non è riuscita: non è stato aggiunto nulla, e si può riprovare.
 */
data class StatoCondividi(
    val preparo: Boolean = true,
    val impedimento: Impedimento? = null,
    val file: List<FileInCarico> = emptyList(),
    val rifiutati: List<Rifiutato> = emptyList(),
    val oltre: Int = 0,
    val testoScartato: Boolean = false,
    val confermo: Boolean = false,
    @param:StringRes val errore: Int? = null,
    val confermato: Boolean = false,
    val fermo: Fermo? = null,
) {
    /** Tutto è arrivato e non resta nulla da decidere. */
    val concluso get() = confermato && file.isNotEmpty() && file.all { it.stato == StatoCaricamento.CARICATO }
}

/**
 * Il pannello sopra l'app di origine. Copia subito tutto (F-ACQ-15) e solo dopo lascia aggiungere: da lì
 * in poi ciò che si vede è lo stato della coda, che non dipende da questa schermata.
 */
class CondividiModello(
    private val dipendenze: Dipendenze,
    private val salvato: SavedStateHandle,
    private val ricevuto: Ricevuto,
    private val mime: String?,
) : ViewModel() {
    private val coda = dipendenze.caricamenti
    private val foresta = dipendenze.foresta

    /** Se Android chiude l'app con il pannello aperto, le copie si ritrovano da qui. */
    private val lottoId = salvato.get<String>(LOTTO) ?: nuovoUlid().also { salvato[LOTTO] = it }

    /** Quello di chi c'era quando si è aperto il pannello. */
    private var mio: Turno? = null
    private val _stato = MutableStateFlow(StatoCondividi(confermato = salvato[CONFERMATO] ?: false))

    val stato: StateFlow<StatoCondividi> = combine(_stato, coda.file, coda.coda) { stato, file, coda ->
        stato.copy(file = file.filter { it.lottoId == lottoId }, fermo = coda.fermo)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, _stato.value)

    private val copia: Job = viewModelScope.launch {
        try {
            prepara()
        } catch (e: ErroreForesta) {
            impedisci(e)
        }
        _stato.update { it.copy(preparo = false) }
    }

    private suspend fun prepara() {
        foresta.avvia()
        val turno = foresta.turno
        if (foresta.statoSessione.value != StatoSessione.Aperta) return impedisci(FUORI)
        if (foresta.utente.value == null) {
            // Con la rete si impara chi è; senza, i file non saprebbero di chi essere.
            foresta.aggiorna()
            if (foresta.utente.value == null) return foresta.lettura.value.errore?.let(::impedisci) ?: impedisci(SENZA_NUCLEO)
        }
        mio = turno
        val ritrovati = coda.ritrova(lottoId)
        if (ritrovati.any { it.stato != StatoCaricamento.PREPARATO }) segnaConfermato()
        if (_stato.value.confermato) return
        // Se l'app è stata chiusa a metà copia si ricomincia: qualcosa potrebbe mancare.
        if (ritrovati.isNotEmpty()) {
            if (salvato.get<Boolean>(COPIATO) == true) return
            coda.rinuncia(lottoId)
        }
        _stato.update { it.copy(oltre = ricevuto.oltre, testoScartato = ricevuto.testoScartato) }
        ricevuto.file.forEach { indirizzo ->
            coda.copiaDa(dipendenze.contesto, turno, lottoId, Origine.condivisione, indirizzo, mime)?.let { no ->
                _stato.update { it.copy(rifiutati = it.rifiutati + no) }
            }
        }
        val testo = ricevuto.testo
        if (testo != null) {
            val errore = erroreNota(testo)
                ?: R.string.rifiutato_spazio.takeIf { _ -> coda.copiaTesto(turno, lottoId, testo) !is EsitoCopia.Riuscita }
            if (errore != null) return impedisci(Impedimento(R.string.condividi_nulla, errore, apriForesta = false))
        } else if (ricevuto.file.isEmpty()) {
            return impedisci(NULLA)
        }
        salvato[COPIATO] = true
    }

    private suspend fun Caricamenti.ritrova(lottoId: String) = file.first().filter { it.lottoId == lottoId }

    private fun impedisci(perche: Impedimento) = _stato.update { it.copy(impedimento = perche) }

    private fun impedisci(errore: ErroreForesta) =
        impedisci(testoDi(errore)?.let { Impedimento(R.string.condividi_non_ora, it) } ?: FUORI)

    private fun segnaConfermato() {
        salvato[CONFERMATO] = true
        _stato.update { it.copy(confermato = true, confermo = false) }
    }

    /** Continua anche se il pannello si chiude subito dopo il tocco. */
    fun aggiungi() {
        val turno = mio ?: return
        if (_stato.value.confermo || _stato.value.confermato || copia.isActive) return
        _stato.update { it.copy(confermo = true, errore = null) }
        nellaCoda {
            try {
                conferma(turno, lottoId)
                segnaConfermato() // Solo adesso è al sicuro anche se l'app si chiude.
            } catch (e: ErroreForesta.CopiaNonScritta) {
                _stato.update { it.copy(errore = testoDi(e)) }
            } finally {
                _stato.update { it.copy(confermo = false) }
            }
        }
    }

    fun aggiungiComunque(file: FileInCarico) = conTurno { aggiungiComunque(it, file.id) }

    fun riprova() = conTurno { riprova(it) }

    fun togli(file: FileInCarico) = conTurno { togli(it, file.id) }

    private fun conTurno(azione: suspend Caricamenti.(Turno) -> Unit) {
        val turno = mio ?: return
        nellaCoda { azione(turno) }
    }

    private fun nellaCoda(azione: suspend Caricamenti.() -> Unit) {
        dipendenze.operazioni.ambito.launch {
            try {
                coda.azione()
            } catch (e: ErroreForesta) {
                impedisci(e)
            }
        }
    }

    /** Il pannello si chiude per davvero. Senza un sì, le copie non restano. */
    fun chiuso() {
        if (_stato.value.confermo || _stato.value.confermato) return
        dipendenze.operazioni.ambito.launch {
            copia.cancelAndJoin()
            coda.rinuncia(lottoId)
        }
    }

    /** F-ACQ-10. Dopo lo sblocco: la copia non serve più, e l'app si apre su quel contenuto. */
    fun apre(file: FileInCarico) {
        dipendenze.verso.value = Verso.Contenuto(mio ?: return, file.esistenteId ?: return)
        togli(file)
    }

    private companion object {
        const val LOTTO = "lotto"
        const val COPIATO = "copiato"
        const val CONFERMATO = "confermato"
        val FUORI = Impedimento(R.string.condividi_fuori, R.string.condividi_fuori_testo)
        val SENZA_NUCLEO = Impedimento(R.string.condividi_fuori, R.string.condividi_senza_nucleo_testo)
        val NULLA = Impedimento(R.string.condividi_nulla, R.string.condividi_nulla_testo, apriForesta = false)
    }
}
