package app.foresta.famiglia.liste

import androidx.annotation.StringRes
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Foresta
import app.foresta.dati.ListaVista
import app.foresta.dati.Liste
import app.foresta.dati.Scarto
import app.foresta.dati.StatoListe
import app.foresta.dati.Turno
import app.foresta.dati.VoceVista
import app.foresta.famiglia.R
import app.foresta.famiglia.chat.EsitoVoce
import app.foresta.famiglia.comuni.Eliminato
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.comuni.campo
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * @property aperta nulla se non ce n'è nessuna, o se non si sono ancora lette.
 * @property rimandate il server ha chiesto di aspettare: ciò che è in attesa riparte da solo.
 * @property dettate ciò che si è sentito, da rivedere prima di aggiungerlo.
 */
data class StatoSchermoListe(
    val dati: StatoListe = StatoListe(),
    val aperta: ListaVista? = null,
    val errore: ErroreForesta? = null,
    val inCorso: Boolean = true,
    val rimandate: Boolean = false,
    val dettate: List<String>? = null,
    @param:StringRes val avviso: Int? = null,
)

/**
 * F-LIS-01…08. Ogni modifica si vede subito; mentre la schermata è davanti un solo giro manda ciò che aspetta
 * e rilegge, uno dopo l'altro.
 *
 * @param iniziale la lista da aprire, se si arriva da altrove.
 */
class ListeModello(
    private val foresta: Foresta,
    private val operazioni: Operazioni,
    private val salvato: SavedStateHandle,
    iniziale: String? = null,
) : ViewModel() {
    private data class Giro(val errore: ErroreForesta? = null, val finito: Boolean = false, val rimandate: Boolean = false)

    private val giro = MutableStateFlow(Giro())
    private val avviso = MutableStateFlow<Int?>(null)
    private val scelta = salvato.getStateFlow(SCELTA, iniziale)
    private val dettate = salvato.getStateFlow<ArrayList<String>?>(DETTATE, null)

    val testo: TextFieldState = salvato.campo("testo")

    val stato: StateFlow<StatoSchermoListe> =
        combine(foresta.liste.stato, scelta, giro, dettate, avviso) { dati, scelta, giro, dettate, avviso ->
            StatoSchermoListe(dati, aperta(dati, scelta), giro.errore, !giro.finito, giro.rimandate, dettate, avviso)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, StatoSchermoListe())

    private fun aperta(dati: StatoListe, scelta: String?) = dati.liste?.let { liste -> liste.find { it.id == scelta } ?: liste.firstOrNull() }
    private val aperta get() = aperta(foresta.liste.stato.value, scelta.value)

    private var seguito: Job? = null

    /** C'è qualcosa da mandare, o un'altra lista da leggere: il prossimo giro non aspetta. */
    private val sveglia = Channel<Unit>(Channel.CONFLATED)

    fun davanti(davanti: Boolean) {
        val prima = seguito
        seguito?.cancel()
        seguito = if (davanti) viewModelScope.launch { segui() } else null
        // Ciò che è appena stato cambiato parte lo stesso; se manca la rete ci pensa WorkManager.
        if (!davanti && prima != null && foresta.liste.stato.value.inAttesa > 0) manda(foresta.turno)
    }

    private suspend fun segui() {
        val mio = foresta.turno
        var attesa = CADENZA
        while (true) {
            var rimandate = false
            val errore = try {
                foresta.liste.apri(mio) // Prima di tutto ciò che c'è sul telefono, che dice anche quale lista leggere.
                rimandate = !foresta.liste.allinea(mio, aperta?.id)
                null
            } catch (e: ErroreForesta) {
                e
            }
            giro.value = Giro(errore, finito = true, rimandate)
            attesa = if (errore == null) CADENZA else minOf(attesa * 2, ATTESA_MASSIMA)
            withTimeoutOrNull(attesa) { sveglia.receive() }
        }
    }

    private fun manda(mio: Turno) = operazioni.ambito.launch {
        try {
            val _ = foresta.liste.invia(mio)
        } catch (_: ErroreForesta) {
            // Resta in attesa.
        }
    }

    /** Anche se la schermata si chiude, e nell'ordine dei tocchi. */
    private fun cambia(fai: suspend Liste.(Turno) -> Unit) {
        val mio = foresta.turno
        operazioni.ambito.launch {
            try {
                foresta.liste.fai(mio)
            } catch (_: ErroreForesta.SessioneFinita) {
                return@launch // Si torna all'accesso.
            }
            if (seguito == null) manda(mio) else sveglia.trySend(Unit)
        }
    }

    fun rileggi() {
        giro.value = Giro()
        val _ = sveglia.trySend(Unit)
    }

    fun apri(id: String) {
        salvato[SCELTA] = id
        avviso.value = null
        val _ = sveglia.trySend(Unit)
    }

    /** @return falso se il campo resta com'è. */
    fun aggiungi(): Boolean {
        val scritto = testo.text.toString()
        if (scritto.isBlank() || !aggiungi(listOf(scritto))) return false
        testo.clearText()
        return true
    }

    private fun aggiungi(testi: List<String>): Boolean {
        val lista = aperta ?: return false
        if (lista.voci.size + testi.size > Liste.MASSIMO_VOCI) {
            avviso.value = R.string.lista_piena
            return false
        }
        avviso.value = null
        cambia { aggiungi(it, lista.id, testi) }
        return true
    }

    fun spunta(voce: VoceVista, spuntata: Boolean) {
        val lista = aperta ?: return
        cambia { modifica(it, lista.id, voce.id, spuntata = spuntata) }
    }

    /** @param prima com'era quando si è aperta: ciò che non si è toccato non si manda, può averlo cambiato qualcun altro. */
    fun correggi(prima: VoceVista, testo: String, quantita: String) {
        val lista = aperta ?: return
        val nuovo = testo.trim().takeIf { it.isNotEmpty() && it != prima.testo }
        val quanto = quantita.trim().takeIf { it != prima.quantita.orEmpty() }
        if (nuovo != null || quanto != null) cambia { modifica(it, lista.id, prima.id, nuovo, quanto) }
    }

    fun elimina(voce: VoceVista) = togli(listOf(voce), Eliminato.Tipo.VOCE)

    fun togliSpuntate() {
        val spuntate = aperta?.voci.orEmpty().filter { it.spuntata }
        if (spuntate.isNotEmpty()) togli(spuntate, Eliminato.Tipo.SPUNTATE)
    }

    private fun togli(voci: List<VoceVista>, tipo: Eliminato.Tipo) {
        val lista = aperta ?: return
        cambia { togli(it, lista.id, voci) }
        operazioni.eliminato(Eliminato(tipo, voci.first().id) { cambia { rimetti(it, lista.id, voci) } })
    }

    fun crea(nome: String) {
        if (foresta.liste.stato.value.liste.orEmpty().size >= Liste.MASSIMO_LISTE) {
            avviso.value = R.string.troppe_liste
            return
        }
        cambia { apri(crea(it, nome)) }
    }

    fun rinomina(lista: ListaVista, nome: String) {
        if (nome.trim() != lista.nome) cambia { rinomina(it, lista.id, nome) }
    }

    fun eliminaLista(lista: ListaVista) {
        cambia { elimina(it, lista.id) }
        operazioni.eliminato(
            Eliminato(Eliminato.Tipo.LISTA, lista.id) {
                cambia { ripristina(it, lista) }
                apri(lista.id)
            },
        )
    }

    fun letto(scarto: Scarto) = cambia { letto(it, scarto) }

    fun avvisa(@StringRes testo: Int?) {
        avviso.value = testo
    }

    fun sentito(esito: EsitoVoce) {
        avviso.value = when (esito) {
            is EsitoVoce.Sentito -> null.also { salvato[DETTATE] = ArrayList(coseDette(esito.testo)) }
            EsitoVoce.Annullato -> null
            EsitoVoce.NonCapito -> R.string.liste_voce_non_capita
            EsitoVoce.SenzaRete -> R.string.liste_voce_senza_rete
            EsitoVoce.NonRiuscito -> R.string.liste_voce_non_riuscita
        }
    }

    /** @param riviste nullo se si rinuncia. */
    fun dettate(riviste: List<String>?) {
        val buone = riviste.orEmpty().filter { it.isNotBlank() }
        salvato[DETTATE] = null
        if (buone.isNotEmpty()) aggiungi(buone)
    }

    companion object {
        /** F-LIS-04: ciò che fanno gli altri si vede entro 5 secondi. */
        const val CADENZA = 4_000L
        const val ATTESA_MASSIMA = 30_000L
        private const val SCELTA = "lista"
        private const val DETTATE = "dettate"
    }
}

private val STACCO = Regex("""\s*(?:,(?!\d)|[;\n]|\.\s)\s*(?:ed?\s+)?|\s+ed?\s+""", RegexOption.IGNORE_CASE)

/** "Latte, pane e uova" sono tre cose. "Sale e pepe" diventano due: per questo si rivedono prima di aggiungerle. */
fun coseDette(testo: String): List<String> = testo.trim().trimEnd('.').split(STACCO)
    .map { it.trim().replaceFirstChar(Char::titlecase).take(Liste.MASSIMO_TESTO) }.filter { it.isNotEmpty() }
