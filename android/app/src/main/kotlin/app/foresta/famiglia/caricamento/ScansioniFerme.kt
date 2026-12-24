package app.foresta.famiglia.caricamento

import app.foresta.dati.Foresta
import app.foresta.dati.Turno
import app.foresta.dati.Utente
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update

/**
 * Una scansione che il telefono non è riuscito a mettere in coda. È solo di [utente], nel suo turno.
 *
 * @property protezione vero se non riesce a cifrarla; falso se manca lo spazio.
 */
class ScansioneFerma(val pdf: File, val nome: String, val mio: Turno, val utente: Utente, val protezione: Boolean = false)

/**
 * Aspettano che si faccia posto, anche se si lascia Aggiungi. Solo in memoria: per ricordarle altrove
 * servirebbe proprio lo spazio che manca. Se l'app si chiude, il PDF lo elimina [ScannerDocumenti.svuota].
 */
class ScansioniFerme(private val foresta: Foresta, private val scanner: ScannerDocumenti) {
    private val _tutte = MutableStateFlow<List<ScansioneFerma>>(emptyList())
    val tutte: StateFlow<List<ScansioneFerma>> = _tutte.asStateFlow()

    suspend fun tieni(scansione: ScansioneFerma) {
        _tutte.update { it + scansione }
        controlla() // Intanto può essere uscito.
    }

    /** @return falso se non c'è più, o se la sta già riprendendo qualcun altro. */
    fun riprendi(scansione: ScansioneFerma) = scansione in _tutte.getAndUpdate { it - scansione }

    suspend fun togli(scansione: ScansioneFerma) {
        if (riprendi(scansione)) scanner.elimina(scansione.pdf)
    }

    /** Da chiamare quando cambia chi è dentro: quelle degli altri si eliminano. */
    suspend fun controlla() = _tutte.value
        .filter { it.mio !== foresta.turno || it.utente != foresta.utente.value }
        .forEach { togli(it) }
}
