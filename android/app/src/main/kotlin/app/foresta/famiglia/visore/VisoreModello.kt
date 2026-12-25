package app.foresta.famiglia.visore

import androidx.lifecycle.viewModelScope
import app.foresta.contratto.models.CodiceErrore
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Foresta
import app.foresta.dati.FormatoFile
import app.foresta.dati.documento
import app.foresta.famiglia.comuni.ModelloAzioni
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.contenuti.FileAperti
import app.foresta.famiglia.contenuti.eliminaTutto
import app.foresta.famiglia.contenuti.FilePronto
import app.foresta.famiglia.contenuti.Uso
import app.foresta.famiglia.R
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class Guasto {
    PROTETTO,
    ROVINATO,
    TROPPO_GRANDE,

    /** Chi lo leggeva è caduto o ci ha messo troppo: non vuol dire che il file sia rovinato. */
    INTERROTTO,
}

/**
 * @property quante nullo finché il documento non è aperto.
 * @property prima l'indice della pagina da cui partire.
 */
data class StatoVisore(
    val titolo: String? = null,
    val quante: Int? = null,
    val prima: Int = 0,
    val guasto: Guasto? = null,
    val errore: ErroreForesta? = null,
    val pronto: FilePronto? = null,
) {
    val sparito get() = (errore as? ErroreForesta.Rifiutato)?.codice == CodiceErrore.non_trovato

    /** Il file è sul telefono, anche se non si riesce a mostrarlo qui. */
    val scaricato get() = quante != null || guasto != null
}

/**
 * F-CHA-02, F-SEZ-04. Il file sta in una cartella sua finché la schermata è aperta, e solo per chi
 * l'ha aperta: vedi [FileAperti.svuota] per la fine della sessione e per ciò che resta da un arresto.
 *
 * @param pagina da 1, come la dicono le fonti della chat.
 */
class VisoreModello(
    private val foresta: Foresta,
    operazioni: Operazioni,
    private val file: FileAperti,
    private val lettore: ApriPagine,
    private val id: String,
    private val pagina: Int?,
) : ModelloAzioni(operazioni) {
    private val _stato = MutableStateFlow(StatoVisore())
    val stato: StateFlow<StatoVisore> = _stato.asStateFlow()

    private val mio = foresta.turno
    private var lavoro: Job? = null

    /** Ciò che [lavoro] tiene aperto. */
    private class Aperto(val file: File, val nome: String, val mime: String, val pagine: Pagine?)
    private var aperto: Aperto? = null

    private val riapri = Channel<Unit>(Channel.CONFLATED)

    init {
        apri()
    }

    /** Dopo [Guasto.INTERROTTO]: il file c'è già. */
    fun riprova() {
        if (_stato.value.guasto == Guasto.INTERROTTO) riapri.trySend(Unit) else apri()
    }

    fun apri() {
        if (lavoro?.isActive == true) return
        _stato.update { it.copy(errore = null) }
        lavoro = viewModelScope.launch {
            val cartella = file.riservata()
            try {
                tieni(File(cartella, "file"))
            } catch (e: ErroreForesta) {
                _stato.update { it.copy(errore = e) }
            } finally {
                aperto?.pagine?.chiudi()
                aperto = null
                cartella.eliminaTutto()
            }
        }
    }

    private suspend fun tieni(copia: File) {
        val contenuto = foresta.contenuti.leggi(mio, id)
        val documento = contenuto.documento ?: throw ErroreForesta.Imprevisto(IllegalStateException("Contenuto senza file"))
        _stato.update { it.copy(titolo = contenuto.titolo) }
        file.scarica(foresta, mio, id, copia)
        while (true) {
            var guasto: Guasto? = null
            val pagine = try {
                if (FormatoFile.mostrabile(documento.mime)) lettore.apri(copia, documento.mime) else throw NonMostrabile(Guasto.ROVINATO)
            } catch (e: NonMostrabile) {
                guasto = e.guasto
                null
            }
            aperto = Aperto(copia, documento.nomeOriginale, documento.mime, pagine)
            foresta.richiedi(mio)
            _stato.update {
                val prima = ((pagina ?: 1) - 1).takeIf { indice -> pagine != null && indice in 0 until pagine.quante }
                it.copy(quante = pagine?.quante, prima = prima ?: 0, guasto = guasto)
            }
            if (guasto != Guasto.INTERROTTO) awaitCancellation()
            riapri.receive()
            _stato.update { it.copy(guasto = null) }
        }
    }

    /** Nullo se non si riesce a mostrarla. */
    suspend fun pagina(indice: Int, larghezza: Int): PaginaVista? = aperto?.pagine?.pagina(indice, larghezza)

    fun apriAltrove() {
        val aperto = aperto ?: return
        esegui(continua = false) { mio ->
            val indirizzo = file.daAprire(foresta, mio, id, aperto.nome, aperto.file)
            _stato.update { it.copy(pronto = FilePronto(indirizzo, aperto.mime, Uso.APRI)) }
        }
    }

    fun passato(riuscito: Boolean) {
        _stato.update { it.copy(pronto = null) }
        if (!riuscito) avvisa(R.string.nessuna_app)
    }
}
