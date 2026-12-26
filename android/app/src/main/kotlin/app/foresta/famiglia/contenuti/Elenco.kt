package app.foresta.famiglia.contenuti

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.foresta.contratto.models.ContenutoSintesi
import app.foresta.dati.Cambiamento
import app.foresta.dati.ErroreForesta
import app.foresta.dati.FiltroContenuti
import app.foresta.dati.Foresta
import app.foresta.dati.Lettura
import app.foresta.design.Colori
import app.foresta.design.Forme
import app.foresta.design.Stili
import app.foresta.design.componenti.Divisorio
import app.foresta.design.componenti.RigaErrore
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.Annunciato
import app.foresta.famiglia.comuni.DatiMancanti
import app.foresta.famiglia.comuni.DatiNonAggiornati
import app.foresta.famiglia.comuni.FamigliaNonAggiornata
import app.foresta.famiglia.comuni.NonAggiornati
import app.foresta.famiglia.comuni.blocco
import app.foresta.famiglia.comuni.testoDi
import java.time.Instant
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * @property filtro nullo se non c'è ancora nulla da cercare.
 * @property voci nulle finché non si è letto nulla.
 * @property errore dell'ultima lettura: con [voci] presenti sono quelle di prima.
 */
data class StatoElenco(
    val filtro: FiltroContenuti?,
    val voci: List<ContenutoSintesi>? = null,
    val cursore: String? = null,
    val inCorso: Boolean = false,
    val errore: ErroreForesta? = null,
    val erroreAltre: ErroreForesta? = null,
    val lettiAlle: Instant? = null,
)

/**
 * Un elenco a pagine, dal più recente. Si aggiorna da solo quando qualcosa cambia da questo telefono
 * e mentre il server sta leggendo un contenuto, ma solo finché la schermata è davanti.
 */
class ElencoModello(
    private val foresta: Foresta,
    filtro: FiltroContenuti?,
    private val pagina: Int = 30,
) : ViewModel() {
    private val _stato = MutableStateFlow(StatoElenco(filtro))
    val stato: StateFlow<StatoElenco> = _stato.asStateFlow()

    /** Quello di chi ha aperto la schermata, che non gli sopravvive. */
    private val mio = foresta.turno

    /** L'unica lettura in corso: chi ne avvia un'altra la annulla, e il suo risultato non arriva più. */
    private var lavoro: Job? = null
    private val riletture = Riletture(viewModelScope, foresta.ritorni, ::aggiorna)

    init {
        viewModelScope.launch { foresta.contenuti.cambiamenti.collect(::applica) }
    }

    fun davanti(davanti: Boolean) =
        riletture.davanti(davanti, inCorso = lavoro?.isActive == true, aspetta = aspetta())

    fun filtra(filtro: FiltroContenuti?) {
        if (filtro == _stato.value.filtro) return
        lavoro?.cancel()
        _stato.value = StatoElenco(filtro)
        riletture.cambiato()
    }

    /** Rilegge tutto ciò che si vede, anche se sono più pagine. */
    fun aggiorna() {
        val filtro = _stato.value.filtro ?: return
        lavoro?.cancel()
        riletture.iniziata()
        val quante = _stato.value.voci?.size ?: 0
        // Senza dati un nuovo tentativo mostra il caricamento; con i dati resta l'avviso di prima.
        _stato.update { it.copy(inCorso = true, errore = it.errore.takeIf { _ -> it.voci != null }, erroreAltre = null) }
        lavoro = viewModelScope.launch {
            foresta.lettura.value.errore?.let { if (it is ErroreForesta.ReteAssente) ricorda(filtro, it) } // Si sa già che manca la rete: non si aspetta.
            try {
                val lette = mutableListOf<ContenutoSintesi>()
                var cursore: String? = null
                do {
                    val letta = foresta.contenuti.elenca(mio, filtro, cursore, if (quante > pagina) PAGINA_MASSIMA else pagina)
                    lette += letta.voci
                    cursore = letta.cursoreSuccessivo
                } while (cursore != null && lette.size < quante)
                _stato.value = StatoElenco(filtro, lette.distinctBy { it.id }, cursore, lettiAlle = Instant.now())
            } catch (e: ErroreForesta) {
                ricorda(filtro, e)
                _stato.update { it.copy(inCorso = false, errore = e) }
            }
            riletture.finita(riuscita = _stato.value.errore == null, aspetta = aspetta())
        }
    }

    /** Se il server non risponde si vede la prima pagina com'era l'ultima volta, anche a processo chiuso. */
    private suspend fun ricorda(filtro: FiltroContenuti, motivo: ErroreForesta) {
        if (_stato.value.voci != null) return
        val ricordata = foresta.dallaCopia(motivo) { foresta.contenuti.elenca(mio, filtro) } ?: return
        val pagina = ricordata.dati
        _stato.update { it.copy(voci = pagina.voci, cursore = pagina.cursoreSuccessivo, errore = motivo, lettiAlle = ricordata.alle) }
    }

    /** La pagina seguente. Non parte mentre si rilegge: la riga in fondo la richiederà dopo. */
    fun altre() {
        val adesso = _stato.value
        val filtro = adesso.filtro ?: return
        val cursore = adesso.cursore ?: return
        if (lavoro?.isActive == true) return
        _stato.update { it.copy(erroreAltre = null) }
        lavoro = viewModelScope.launch {
            try {
                val letta = foresta.contenuti.elenca(mio, filtro, cursore, pagina)
                _stato.update {
                    // Il cursore è una posizione e non dovrebbe ripetere voci, ma due uguali farebbero chiudere l'app.
                    it.copy(voci = (it.voci.orEmpty() + letta.voci).distinctBy { v -> v.id }, cursore = letta.cursoreSuccessivo)
                }
            } catch (e: ErroreForesta) {
                _stato.update { it.copy(erroreAltre = e) }
            }
        }
    }

    private fun applica(cambiamento: Cambiamento) {
        if (cambiamento.id != null) {
            _stato.update { s ->
                val dopo = cambiamento.dopo?.sintesi()?.takeIf {
                    s.filtro != null && (it.eliminatoIl != null) == s.filtro.cestino &&
                        (s.filtro.stati.isEmpty() || it.stato in s.filtro.stati)
                }
                s.copy(voci = s.voci?.mapNotNull { if (it.id == cambiamento.id) dopo else it })
            }
        }
        riletture.cambiato()
    }

    private fun aspetta() = _stato.value.voci.orEmpty().any { inLettura(it.stato, it.elaborazione) } ||
        _stato.value.errore is ErroreForesta.ReteAssente
}

private const val PAGINA_MASSIMA = 100

/** Lo stato di un elenco, aggiornandolo finché la schermata è davanti. */
@Composable
fun statoElenco(modello: ElencoModello): State<StatoElenco> {
    LifecycleResumeEffect(modello) {
        modello.davanti(true)
        onPauseOrDispose { modello.davanti(false) }
    }
    return modello.stato.collectAsStateWithLifecycle()
}

/**
 * Sotto la fascia: una riga sola, anche se non si aggiorna né il nucleo né l'elenco. Senza l'elenco dice già tutto [voci].
 *
 * @param sempre se [voci] può restare fuori dallo schermo: allora si dice di quando è la famiglia.
 */
@Composable
fun ElencoNonAggiornato(lettura: Lettura, elenco: StatoElenco, sempre: Boolean = false) = when {
    elenco.voci == null -> if (sempre) FamigliaNonAggiornata(lettura, elenco.errore) else Unit
    elenco.errore != null -> NonAggiornati(elenco.errore, elenco.lettiAlle)
    else -> DatiNonAggiornati(lettura)
}

/** Le righe di un elenco, con gli stati di DESIGN 6. Tutte insieme sembrano una `SchedaElenco`. */
fun LazyListScope.voci(
    elenco: StatoElenco,
    riprova: () -> Unit,
    altre: () -> Unit,
    vuoto: @Composable () -> Unit,
    riga: @Composable (ContenutoSintesi) -> Unit,
) {
    val voci = elenco.voci
    if (voci == null) {
        blocco("attesa") { DatiMancanti(elenco.errore, elenco.inCorso, riprova) }
        return
    }
    if (voci.isEmpty()) {
        blocco("vuoto") { Annunciato(Modifier.fillMaxWidth(), vuoto) } // Anche quando un filtro o una ricerca non trovano nulla.
        return
    }
    val altrePagine = elenco.cursore != null
    itemsIndexed(voci, key = { _, voce -> voce.id }) { indice, voce ->
        ParteScheda(prima = indice == 0, ultima = !altrePagine && indice == voci.lastIndex) {
            if (indice > 0) Divisorio()
            riga(voce)
        }
    }
    if (altrePagine) {
        item("altre") {
            ParteScheda(prima = false, ultima = true) {
                Divisorio()
                val errore = elenco.erroreAltre
                if (errore != null) {
                    RigaErrore(stringResource(R.string.errore_lettura), stringResource(testoDi(errore) ?: R.string.errore_server), altre)
                } else {
                    LaunchedEffect(elenco.cursore, elenco.inCorso) { altre() }
                    Box(Modifier.fillMaxWidth().heightIn(min = 64.dp), contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.carico_altre), style = Stili.dettaglio, color = Colori.muschio)
                    }
                }
            }
        }
    }
}

/** Righe di un elenco lungo che insieme sembrano una `SchedaElenco`. */
@Composable
fun ParteScheda(prima: Boolean, ultima: Boolean, contenuto: @Composable ColumnScope.() -> Unit) {
    val tondo = Forme.scheda.topStart
    val dritto = CornerSize(0)
    Column(
        Modifier
            .padding(bottom = if (ultima) 12.dp else 0.dp)
            .fillMaxWidth()
            .clip(
                RoundedCornerShape(
                    if (prima) tondo else dritto,
                    if (prima) tondo else dritto,
                    if (ultima) tondo else dritto,
                    if (ultima) tondo else dritto,
                ),
            )
            .background(Colori.carta)
            .padding(start = 16.dp, end = 16.dp, top = if (prima) 4.dp else 0.dp, bottom = if (ultima) 4.dp else 0.dp),
        content = contenuto,
    )
}
