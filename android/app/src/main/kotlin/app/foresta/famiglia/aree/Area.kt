package app.foresta.famiglia.aree

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.foresta.contratto.models.Area
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.ModificaArea
import app.foresta.contratto.models.NuovaArea
import app.foresta.dati.Foresta
import app.foresta.dati.FormatoJson
import app.foresta.dati.Lettura
import app.foresta.design.componenti.AzioneDistruttiva
import app.foresta.design.componenti.CampoTesto
import app.foresta.design.componenti.Pulsante
import app.foresta.design.componenti.StilePulsante
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.Avviso
import app.foresta.famiglia.comuni.ChiaveCreazione
import app.foresta.famiglia.comuni.DialogoConferma
import app.foresta.famiglia.comuni.Etichetta
import app.foresta.famiglia.comuni.ModelloAzioni
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.comuni.Nota
import app.foresta.famiglia.comuni.Pagina
import app.foresta.famiglia.comuni.PulsanteLargo
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.comuni.statoDi
import app.foresta.famiglia.comuni.campo
import app.foresta.famiglia.comuni.erroreNome
import app.foresta.famiglia.membri.NonCePiu
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Archiviate comprese, come nel contratto. */
const val AREE_MASSIME = 50

/** F-NUC-10. Senza [id] crea un'area; altrimenti la rinomina, la sposta, la archivia o la riattiva. */
class AreaModello(
    private val foresta: Foresta,
    operazioni: Operazioni,
    private val salvato: SavedStateHandle,
    val id: String?,
) : ModelloAzioni(operazioni) {
    private var base: Area? =
        salvato.get<String>("base")?.let { FormatoJson.decodeFromString(Area.serializer(), it) } ?: attuale()
        set(valore) {
            field = valore
            if (valore != null) salvato["base"] = FormatoJson.encodeToString(Area.serializer(), valore)
        }

    val nome = salvato.campo("nome", base?.nome.orEmpty())
    private val chiave = ChiaveCreazione(salvato)
    private val _erroreNome = MutableStateFlow<Int?>(null)
    val errore: StateFlow<Int?> = _erroreNome
    private val _concluso = MutableStateFlow(false)
    val concluso: StateFlow<Boolean> = _concluso

    init {
        base = base // Anche nello stato salvato.
    }

    private fun aree() = foresta.lettura.value.dati?.famiglia?.aree.orEmpty()
    private fun attuale() = aree().find { it.id == id }

    fun salva() {
        val scritto = nome.text.trim().toString()
        _erroreNome.value = erroreNome(scritto) ?: R.string.errore_troppe_aree.takeIf { id == null && aree().size >= AREE_MASSIME }
        if (_erroreNome.value != null) return
        if (id == null) {
            val corpo = NuovaArea(scritto)
            esegui { mio ->
                foresta.creaArea(mio, chiave.per(corpo), corpo)
                chiave.usata()
                _concluso.value = true
            }
        } else if (scritto == base?.nome) {
            _concluso.value = true
        } else {
            modifica(ModificaArea(nome = scritto))
        }
    }

    fun archivia(archiviata: Boolean) = modifica(ModificaArea(archiviata = archiviata))

    private fun modifica(corpo: ModificaArea) {
        val partenza = base ?: return
        esegui(
            rimedio = { e ->
                if (e.codice == CodiceErrore.versione_superata) riparti(partenza)
                false // L'avviso serve comunque.
            },
        ) { mio ->
            foresta.modificaArea(mio, partenza.id, partenza.etag, corpo)
            _concluso.value = true
        }
    }

    private fun riparti(vecchia: Area) {
        val nuova = attuale() ?: return
        if (nome.text.trim().toString() == vecchia.nome) nome.setTextAndPlaceCursorAtEnd(nuova.nome)
        base = nuova
    }

    fun sposta(passi: Int) = esegui { mio ->
        val partenza = base ?: return@esegui
        foresta.ordinaAree(mio) { aree -> aree.attive().spostata(partenza.id, passi).map { it.id } }
        // Spostarla ne cambia solo l'etag. Se è cambiato altro è stato qualcun altro: si resta alla
        // versione di partenza, e salvare darà un conflitto.
        attuale()?.let { if (it.copy(etag = partenza.etag) == partenza) base = it }
    }
}

@Composable
fun Area(modello: AreaModello, lettura: Lettura, indietro: () -> Unit) {
    val azione by statoDi(modello)
    val errore by modello.errore.collectAsStateWithLifecycle()
    val concluso by modello.concluso.collectAsStateWithLifecycle()
    LaunchedEffect(concluso) { if (concluso) indietro() }
    val aree = lettura.dati?.famiglia?.aree.orEmpty()
    val area = aree.find { it.id == modello.id }
    if (modello.id == null || area != null) {
        AreaContenuto(
            area,
            aree.attive(),
            modello.nome,
            errore,
            azione,
            indietro,
            modello::sposta,
            modello::archivia,
            modello::salva,
        )
    } else {
        NonCePiu(indietro)
    }
}

@Composable
fun AreaContenuto(
    area: Area?,
    attive: List<Area>,
    nome: TextFieldState,
    @StringRes errore: Int?,
    azione: StatoAzione,
    indietro: () -> Unit,
    sposta: (Int) -> Unit,
    archivia: (Boolean) -> Unit,
    salva: () -> Unit,
) {
    var chiede by rememberSaveable { mutableStateOf(false) }
    Pagina(
        area?.nome ?: stringResource(R.string.area_nuova),
        indietro,
        piede = {
            Avviso(azione.avviso)
            PulsanteLargo(
                stringResource(if (area == null) R.string.aree_aggiungi else R.string.salva),
                salva,
                abilitato = !azione.inCorso,
            )
        },
    ) {
        if (area?.archiviata == true) Nota(stringResource(R.string.area_archiviata))
        CampoTesto(
            stringResource(R.string.nome),
            nome,
            esempio = stringResource(R.string.area_nome_esempio).takeIf { area == null },
            errore = errore?.let { stringResource(it) },
            tastiera = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        )
        when {
            area == null -> Unit
            area.protetta -> Nota(stringResource(R.string.aree_altro))
            area.archiviata -> Pulsante(
                stringResource(R.string.area_riattiva),
                { archivia(false) },
                Modifier.fillMaxWidth(),
                StilePulsante.CHIARO,
                abilitato = !azione.inCorso,
            )
            else -> {
                Posizione(area, attive.filter { !it.protetta }, !azione.inCorso, sposta)
                AzioneDistruttiva(stringResource(R.string.area_archivia), { chiede = true }, Modifier.fillMaxWidth())
            }
        }
    }
    if (chiede && area != null) {
        DialogoConferma(
            stringResource(R.string.area_archivia_titolo, area.nome),
            stringResource(R.string.area_archivia_testo),
            stringResource(R.string.area_archivia),
            !azione.inCorso,
            { archivia(true) },
        ) { chiede = false }
    }
}

/** L'alternativa al trascinamento, per chiunque. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Posizione(area: Area, mobili: List<Area>, abilitato: Boolean, sposta: (Int) -> Unit) {
    val posto = mobili.indexOfFirst { it.id == area.id }
    Etichetta(stringResource(R.string.area_posizione))
    Nota(stringResource(R.string.area_posizione_testo, posto + 1, mobili.size))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Pulsante(
            stringResource(R.string.sposta_su),
            { sposta(-1) },
            stile = StilePulsante.CHIARO,
            abilitato = abilitato && posto > 0,
        )
        Pulsante(
            stringResource(R.string.sposta_giu),
            { sposta(1) },
            stile = StilePulsante.CHIARO,
            abilitato = abilitato && posto < mobili.lastIndex,
        )
    }
}
