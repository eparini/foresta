package app.foresta.famiglia.audio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.foresta.contratto.models.FileContenuto
import app.foresta.dati.ErroreForesta
import app.foresta.dati.FileRemoto
import app.foresta.dati.Foresta
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.Lettore
import app.foresta.famiglia.comuni.testoDi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class Ascolto { FERMO, PREPARO, SUONA }

/**
 * @property posizione in millesimi di secondo. Resta anche dopo un errore: si riprende da lì.
 * @property durata nulla finché non si apre il file, se non la dice il server.
 * @property avviso perché non suona.
 */
data class StatoAscolto(val ascolto: Ascolto = Ascolto.FERMO, val posizione: Int = 0, val durata: Int? = null, val avviso: Int? = null)

/**
 * Ascolta un contenuto audio (F-SEZ-04) e ne legge la trascrizione (F-ACQ-06).
 *
 * @param secondo da dove, se si arriva da una fonte della chat (F-CHA-02). L'audio non parte da solo.
 */
class AscoltoModello(private val foresta: Foresta, private val apri: ApriAudio, private val id: String, secondo: Int?) : ViewModel() {
    private val mio = foresta.turno
    private val _stato = MutableStateFlow(StatoAscolto(posizione = (secondo ?: 0) * 1_000))
    val stato: StateFlow<StatoAscolto> = _stato.asStateFlow()
    val trascrizione = Lettore(viewModelScope, foresta, foresta.contenuti.cambiamenti) { foresta.contenuti.trascrizione(mio, id) }

    private var lettore: LettoreAudio? = null
    private var file: FileRemoto? = null
    private var pronto = false
    private var orologio: Job? = null

    fun suona(documento: FileContenuto) {
        if (_stato.value.ascolto != Ascolto.FERMO) return
        _stato.update { s ->
            val inFondo = s.durata != null && s.posizione >= s.durata
            s.copy(ascolto = Ascolto.PREPARO, avviso = null, posizione = if (inFondo) 0 else s.posizione)
        }
        if (lettore == null) {
            val nuovo = foresta.contenuti.aPezzi(mio, id, documento)
            file = nuovo
            lettore = apri.apri(nuovo, Ascoltatore(nuovo))
        } else if (pronto) {
            lettore?.vai(_stato.value.posizione)
            parti()
        }
    }

    private fun parti() {
        val suona = lettore?.suona() == true
        _stato.update { it.copy(ascolto = if (suona) Ascolto.SUONA else Ascolto.FERMO, avviso = R.string.audio_occupato.takeUnless { suona }) }
        if (!suona) return
        orologio?.cancel()
        orologio = viewModelScope.launch {
            while (true) {
                delay(OGNI)
                segna()
            }
        }
    }

    private fun segna() {
        if (!pronto || _stato.value.ascolto != Ascolto.SUONA) return
        val adesso = lettore?.posizione ?: return
        _stato.update { it.copy(posizione = adesso) }
    }

    fun pausa() {
        segna()
        orologio?.cancel()
        if (_stato.value.ascolto == Ascolto.SUONA) lettore?.pausa()
        _stato.update { it.copy(ascolto = Ascolto.FERMO) }
    }

    /** [posizione] in millesimi. Se suona continua da lì. */
    fun vai(posizione: Int) {
        val dove = posizione.coerceIn(0, _stato.value.durata ?: Int.MAX_VALUE)
        _stato.update { it.copy(posizione = dove) }
        if (pronto) lettore?.vai(dove)
    }

    fun sposta(millesimi: Int) {
        segna()
        vai(_stato.value.posizione + millesimi)
    }

    /** Un tocco su una battuta. */
    fun ascoltaDa(secondo: Int, documento: FileContenuto) {
        vai(secondo * 1_000)
        suona(documento)
    }

    private inner class Ascoltatore(private val suo: FileRemoto) : AscoltaLettore {
        private val attuale get() = file === suo

        override fun pronto(durata: Int) {
            if (!attuale) return
            pronto = true
            _stato.update { it.copy(durata = durata.takeIf { d -> d > 0 } ?: it.durata) }
            vai(_stato.value.posizione)
            if (_stato.value.ascolto == Ascolto.PREPARO) parti()
        }

        override fun finito() {
            if (!attuale) return
            if (suo.guasto != null) return guasto()
            pausa()
            _stato.update { it.copy(posizione = it.durata ?: it.posizione) }
        }

        override fun guasto() {
            if (!attuale) return
            val perche = suo.guasto
            segna()
            chiudi()
            _stato.update { it.copy(ascolto = Ascolto.FERMO, avviso = perche?.let(::causa) ?: R.string.audio_non_riuscito) }
        }

        override fun interrotto() {
            if (attuale) pausa()
        }
    }

    private fun causa(errore: ErroreForesta) = testoDi(errore)

    private fun chiudi() {
        orologio?.cancel()
        pronto = false
        file = null
        lettore?.chiudi()
        lettore = null
    }

    override fun onCleared() = chiudi()

    private companion object {
        const val OGNI = 250L
    }
}
