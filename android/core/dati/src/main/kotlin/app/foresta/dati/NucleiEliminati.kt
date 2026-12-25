package app.foresta.dati

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** @property utenteId chi era dentro. Nullo quando le sue bozze sono già cancellate: da lì può scriverne altre. */
data class NucleoEliminato(val famigliaId: String, val utenteId: String?)

/**
 * F-ESP-02. I nuclei che non ci sono più e di cui questo telefono ha ancora dei dati. Si segna prima di
 * chiudere la sessione e si toglie per ultimo: se l'app si ferma a metà, al prossimo avvio si ricomincia.
 * Solo identificativi, in chiaro. Tutto è bloccante.
 *
 * @param cartella non deve finire nei backup. Nullo se deve valere solo in memoria.
 */
internal class NucleiEliminati(private val cartella: File?) {
    private val elenco = cartella?.let { File(it, "eliminati") }
    private val avviso = cartella?.let { File(it, "da-dire") }

    private val _restano = MutableStateFlow(leggi())
    val restano: StateFlow<List<NucleoEliminato>> = _restano.asStateFlow()

    /** Vero finché non accede qualcuno: lo può aver scoperto un lavoro in background, con l'app chiusa. */
    var daDire = avviso?.exists() == true
        private set

    private fun leggi(): List<NucleoEliminato> = try {
        elenco?.takeIf { it.exists() }?.readLines().orEmpty().mapNotNull { riga ->
            val (famigliaId, utenteId) = riga.split(' ').takeIf { it.size == 2 } ?: return@mapNotNull null
            NucleoEliminato(famigliaId, utenteId.takeIf { it != NESSUNO })
        }
    } catch (_: IOException) {
        emptyList()
    }

    @Synchronized
    fun segna(utente: Utente?) {
        daDire = true
        try {
            if (cartella != null) Files.createDirectories(cartella.toPath())
            avviso?.createNewFile()
        } catch (_: IOException) {
            // Si dice almeno finché l'app è aperta.
        }
        if (utente != null) cambia { filter { it.famigliaId != utente.famigliaId } + NucleoEliminato(utente.famigliaId, utente.utenteId) }
    }

    /** Le bozze sono della persona, che può averne altre in un'altra famiglia: si cancellano una volta sola. */
    @Synchronized
    fun senzaBozze(famigliaId: String) = cambia { map { if (it.famigliaId == famigliaId) it.copy(utenteId = null) else it } }

    @Synchronized
    fun finito(famigliaId: String) = cambia { filter { it.famigliaId != famigliaId } }

    @Synchronized
    fun detto() {
        daDire = false
        avviso?.delete()
    }

    private fun cambia(cambia: List<NucleoEliminato>.() -> List<NucleoEliminato>) {
        val nuovi = _restano.value.cambia()
        try {
            if (nuovi.isEmpty()) {
                elenco?.delete()
            } else {
                elenco?.sostituisci(nuovi.joinToString("\n") { "${it.famigliaId} ${it.utenteId ?: NESSUNO}" }.encodeToByteArray())
            }
        } catch (_: IOException) {
            // Senza spazio nemmeno per questo: si cancella adesso, ma non dopo un riavvio.
        }
        _restano.value = nuovi
    }

    private companion object {
        const val NESSUNO = "-"
    }
}
