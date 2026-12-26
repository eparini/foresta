package app.foresta.famiglia.archivio

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.foresta.contratto.models.Categoria
import app.foresta.contratto.models.Famiglia
import app.foresta.contratto.models.TipoDocumento
import app.foresta.dati.FiltroContenuti
import app.foresta.dati.FormatoJson
import app.foresta.dati.Lettura
import app.foresta.design.componenti.CampoTesto
import app.foresta.design.componenti.Filtri
import app.foresta.design.componenti.Pulsante
import app.foresta.design.componenti.StatoVuoto
import app.foresta.design.componenti.StilePulsante
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.AnnuncioNascosto
import app.foresta.famiglia.comuni.Avviso
import app.foresta.famiglia.comuni.AzioneTesto
import app.foresta.famiglia.comuni.CampoData
import app.foresta.famiglia.comuni.Etichetta
import app.foresta.famiglia.comuni.Nota
import app.foresta.famiglia.comuni.PaginaElenco
import app.foresta.famiglia.comuni.blocco
import app.foresta.famiglia.comuni.campo
import app.foresta.famiglia.contenuti.ElencoModello
import app.foresta.famiglia.contenuti.ElencoNonAggiornato
import app.foresta.famiglia.contenuti.RigaContenuto
import app.foresta.famiglia.contenuti.StatoElenco
import app.foresta.famiglia.contenuti.nome
import app.foresta.famiglia.contenuti.statoElenco
import app.foresta.famiglia.contenuti.voci
import java.time.LocalDate
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable

/** @property tipo `nota` cerca tra le note, che sono una categoria e non un tipo di documento. */
@Serializable
data class FiltriRicerca(
    @Contextual val tipo: TipoDocumento? = null,
    val membroId: String? = null,
    val areaId: String? = null,
    @Contextual val dal: LocalDate? = null,
    @Contextual val al: LocalDate? = null,
) {
    val quanti get() = listOfNotNull(tipo, membroId, areaId, dal ?: al).size
    val rovesciati get() = dal != null && al != null && al < dal
}

/** Il server accetta da 2 a 200 caratteri e non più di 10 parole. Nullo se non c'è ancora nulla da cercare. */
fun filtroRicerca(testo: String, filtri: FiltriRicerca): FiltroContenuti? {
    val cercato = testo.trim().split(Regex("\\s+")).take(10).joinToString(" ").take(200).trim().takeIf { it.length >= 2 }
    if (cercato == null && filtri.quanti == 0 || filtri.rovesciati) return null
    val nota = filtri.tipo == TipoDocumento.nota
    return FiltroContenuti(
        testo = cercato,
        categoria = Categoria.nota.takeIf { nota },
        tipoDocumento = filtri.tipo.takeIf { !nota },
        membroId = filtri.membroId,
        areaId = filtri.areaId,
        dal = filtri.dal,
        al = filtri.al,
    )
}

/** F-SEZ-03. */
class RicercaModello(private val salvato: SavedStateHandle) : ViewModel() {
    val testo = salvato.campo("testo")
    private val _filtri = MutableStateFlow(
        salvato.get<String>("filtri")?.let { FormatoJson.decodeFromString(FiltriRicerca.serializer(), it) } ?: FiltriRicerca(),
    )
    val filtri: StateFlow<FiltriRicerca> = _filtri.asStateFlow()

    fun filtra(filtri: FiltriRicerca) {
        salvato["filtri"] = FormatoJson.encodeToString(FiltriRicerca.serializer(), filtri)
        _filtri.value = filtri
    }
}

@Composable
fun Ricerca(modello: RicercaModello, voci: ElencoModello, lettura: Lettura, indietro: () -> Unit, apri: (String) -> Unit) {
    val elenco by statoElenco(voci)
    val filtri by modello.filtri.collectAsStateWithLifecycle()
    // Mentre si scrive non si cerca a ogni lettera.
    LaunchedEffect(filtri) {
        snapshotFlow { modello.testo.text.toString() }.collectLatest {
            val filtro = filtroRicerca(it, filtri)
            if (filtro != elenco.filtro) delay(ATTESA_SCRITTURA)
            voci.filtra(filtro)
        }
    }
    RicercaContenuto(modello.testo, filtri, lettura, elenco, indietro, modello::filtra, apri, voci::aggiorna, voci::altre)
}

private const val ATTESA_SCRITTURA = 350L

@Composable
fun RicercaContenuto(
    testo: TextFieldState,
    filtri: FiltriRicerca,
    lettura: Lettura,
    elenco: StatoElenco,
    indietro: () -> Unit,
    filtra: (FiltriRicerca) -> Unit,
    apri: (String) -> Unit,
    riprova: () -> Unit,
    altre: () -> Unit,
) {
    val famiglia = lettura.dati?.famiglia ?: return
    var aperti by rememberSaveable { mutableStateOf(false) }
    PaginaElenco(stringResource(R.string.cerca), indietro, avviso = { ElencoNonAggiornato(lettura, elenco) }) {
        blocco("testo") {
            Box {
                CampoTesto(
                    stringResource(R.string.cerca_testo),
                    testo,
                    aiuto = stringResource(R.string.cerca_aiuto),
                    esempio = stringResource(R.string.cerca_esempio),
                    tastiera = KeyboardOptions(imeAction = ImeAction.Search),
                )
                AnnuncioNascosto(quantiTrovati(elenco), Modifier.align(Alignment.BottomStart))
            }
        }
        blocco("apriFiltri") {
            val nome = if (filtri.quanti == 0) {
                stringResource(R.string.filtri)
            } else {
                stringResource(R.string.filtri_numero, filtri.quanti)
            }
            val stato = stringResource(if (aperti) R.string.filtri_aperti else R.string.filtri_chiusi)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pulsante(nome, { aperti = !aperti }, Modifier.semantics { stateDescription = stato }, StilePulsante.CHIARO)
                if (filtri.quanti > 0) {
                    Pulsante(stringResource(R.string.togli_filtri), { filtra(FiltriRicerca()) }, stile = StilePulsante.CHIARO)
                }
            }
        }
        if (aperti) {
            blocco("filtri") { CampiFiltri(filtri, famiglia, filtra) }
            blocco("chiudiFiltri") { AzioneTesto(stringResource(R.string.chiudi_filtri), { aperti = false }) }
        }
        when {
            elenco.filtro != null -> voci(elenco, riprova, altre, vuoto = { StatoVuoto(stringResource(R.string.niente_trovato)) }) { voce ->
                RigaContenuto(voce, famiglia, { apri(voce.id) })
            }
            filtri.rovesciati -> blocco("errore") { Avviso(R.string.errore_periodo) }
            else -> blocco("inizio") { Nota(stringResource(R.string.cerca_inizio)) }
        }
    }
}

/** Nullo mentre si cerca, così due ricerche con lo stesso esito si sentono entrambe, e se non c'è nulla: lo dice già la schermata. */
@Composable
private fun quantiTrovati(elenco: StatoElenco): String? {
    val quanti = elenco.voci?.size?.takeIf { it > 0 } ?: return null
    return pluralStringResource(if (elenco.cursore == null) R.plurals.trovati else R.plurals.trovati_almeno, quanti, quanti)
}

@Composable
private fun CampiFiltri(filtri: FiltriRicerca, famiglia: Famiglia, filtra: (FiltriRicerca) -> Unit) =
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Scelta(R.string.tipo, R.string.tutti, TipoDocumento.entries.map { it to stringResource(it.nome) }, filtri.tipo) { filtra(filtri.copy(tipo = it)) }
        Scelta(R.string.persone, R.string.tutte, famiglia.membri.map { it.id to it.nome }, filtri.membroId) { filtra(filtri.copy(membroId = it)) }
        Scelta(R.string.aree, R.string.tutte, famiglia.aree.map { it.id to it.nome }, filtri.areaId) { filtra(filtri.copy(areaId = it)) }
        CampoData(stringResource(R.string.dal), filtri.dal, { filtra(filtri.copy(dal = it)) })
        CampoData(stringResource(R.string.al), filtri.al, { filtra(filtri.copy(al = it)) })
    }

@Composable
private fun <T : Any> Scelta(@StringRes nome: Int, @StringRes ogni: Int, voci: List<Pair<T, String>>, scelta: T?, scegli: (T?) -> Unit) {
    Etichetta(stringResource(nome))
    Filtri(
        listOf(stringResource(ogni)) + voci.map { it.second },
        voci.indexOfFirst { it.first == scelta } + 1,
        { scegli(voci.getOrNull(it - 1)?.first) },
    )
}
