package app.foresta.famiglia.aree

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.foresta.contratto.models.Area
import app.foresta.dati.Foresta
import app.foresta.dati.Lettura
import app.foresta.design.Colori
import app.foresta.design.componenti.Divisorio
import app.foresta.design.componenti.IconaSuFondo
import app.foresta.design.componenti.SchedaElenco
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.Avviso
import app.foresta.famiglia.comuni.ModelloAzioni
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.comuni.Nota
import app.foresta.famiglia.comuni.Pagina
import app.foresta.famiglia.comuni.PulsanteLargo
import app.foresta.famiglia.comuni.RigaApribile
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.comuni.statoDi
import app.foresta.famiglia.comuni.TestiRiga
import app.foresta.famiglia.comuni.TitoloSezione
import app.foresta.famiglia.comuni.voce
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Le aree attive nell'ordine scelto, con Altro sempre in fondo. */
fun List<Area>.attive(): List<Area> = filter { !it.archiviata }.sortedBy { it.protetta }

/** Le attive con [id] spostata di [passi]. Altro non si muove e nessuna lo supera. */
fun List<Area>.spostata(id: String, passi: Int): List<Area> {
    val mobili = filter { !it.protetta }.toMutableList()
    val da = mobili.indexOfFirst { it.id == id }
    if (da < 0) return this
    val area = mobili.removeAt(da)
    mobili.add((da + passi).coerceIn(0, mobili.size), area)
    return mobili + filter { it.protetta }
}

/** Le attive con [id] subito dopo [precedente], o in cima. Nullo se una delle due non è più attiva. */
fun List<Area>.messaDopo(id: String, precedente: String?): List<Area>? {
    val area = find { it.id == id } ?: return null
    val altre = filter { it.id != id }
    val posto = if (precedente == null) 0 else altre.indexOfFirst { it.id == precedente } + 1
    if (precedente != null && posto == 0) return null
    return altre.take(posto) + area + altre.drop(posto)
}

/** F-NUC-10. */
class AreeModello(private val foresta: Foresta, operazioni: Operazioni) : ModelloAzioni(operazioni) {
    /** L'ordine scelto, finché il server non risponde. */
    private val _provvisorio = MutableStateFlow<List<String>?>(null)
    val provvisorio: StateFlow<List<String>?> = _provvisorio

    /** @param mossa l'area spostata, che in [ids] è già al posto nuovo. */
    fun ordina(mossa: String, ids: List<String>) {
        if (azione.value.inCorso) return
        _provvisorio.value = ids
        esegui { mio ->
            try {
                val precedente = ids.getOrNull(ids.indexOf(mossa) - 1)
                // Se l'elenco non è più quello che si vedeva, il server rifiuta `ids` e lo spiega.
                foresta.ordinaAree(mio) { aree -> aree.attive().messaDopo(mossa, precedente)?.map { it.id } ?: ids }
            } finally {
                _provvisorio.value = null
            }
        }
    }
}

@Composable
fun Aree(
    modello: AreeModello,
    lettura: Lettura,
    indietro: () -> Unit,
    apri: (String) -> Unit,
    aggiungi: () -> Unit,
) {
    val azione by statoDi(modello)
    val provvisorio by modello.provvisorio.collectAsStateWithLifecycle()
    AreeContenuto(lettura, provvisorio, azione, indietro, apri, aggiungi, modello::ordina)
}

@Composable
fun AreeContenuto(
    lettura: Lettura,
    provvisorio: List<String>?,
    azione: StatoAzione,
    indietro: () -> Unit,
    apri: (String) -> Unit,
    aggiungi: () -> Unit,
    ordina: (mossa: String, ids: List<String>) -> Unit,
) {
    val dati = lettura.dati ?: return
    val aree = dati.famiglia?.aree ?: return
    val archiviate = aree.filter { it.archiviata }
    val attive = aree.attive().let { a -> provvisorio?.mapNotNull { id -> a.find { it.id == id } } ?: a }

    @Composable
    fun quanti(area: Area): String? = dati.conteggi?.let {
        val numero = it.perArea[area.id] ?: 0
        pluralStringResource(R.plurals.contenuti, numero, numero)
    }

    Pagina(
        stringResource(R.string.aree),
        indietro,
        lettura = lettura,
        piede = {
            Avviso(azione.avviso)
            PulsanteLargo(stringResource(R.string.aree_aggiungi), aggiungi)
        },
    ) {
        Nota(stringResource(R.string.aree_istruzioni))
        ElencoOrdinabile(attive, !azione.inCorso, apri, ordina) { quanti(it) }
        if (archiviate.isNotEmpty()) {
            TitoloSezione(stringResource(R.string.aree_archiviate))
            SchedaElenco {
                archiviate.forEachIndexed { indice, area ->
                    if (indice > 0) Divisorio()
                    RigaApribile(area.nome, dettaglio = quanti(area), premi = { apri(area.id) }) {
                        IconaSuFondo(area.icona.voce)
                    }
                }
            }
        }
    }
}

/**
 * Si riordina trascinando la maniglia. In alternativa: azioni di TalkBack sulla riga, oppure i
 * pulsanti nella scheda dell'area.
 */
@Composable
private fun ElencoOrdinabile(
    attive: List<Area>,
    ordinabile: Boolean,
    apri: (String) -> Unit,
    ordina: (mossa: String, ids: List<String>) -> Unit,
    dettaglio: @Composable (Area) -> String?,
) {
    val trascinamento = remember { Trascinamento(attive) }
    LaunchedEffect(attive) { if (trascinamento.id == null) trascinamento.ordine = attive }
    val concludi by rememberUpdatedState {
        val nuovo = trascinamento.ordine.map { it.id }
        val mossa = trascinamento.id
        trascinamento.lascia()
        if (mossa != null && nuovo != attive.map { it.id }) ordina(mossa, nuovo)
    }
    val annulla by rememberUpdatedState {
        trascinamento.lascia()
        trascinamento.ordine = attive
    }
    SchedaElenco {
        val mobili = trascinamento.ordine.count { !it.protetta }
        trascinamento.ordine.forEachIndexed { indice, area ->
            key(area.id) {
                Column(
                    Modifier
                        .onSizeChanged { trascinamento.altezze[area.id] = it.height }
                        .zIndex(if (trascinamento.id == area.id) 1f else 0f)
                        .graphicsLayer { translationY = if (trascinamento.id == area.id) trascinamento.scarto else 0f },
                ) {
                    if (indice > 0) Divisorio()
                    RigaArea(
                        area,
                        if (area.protetta) stringResource(R.string.aree_altro) else dettaglio(area),
                        sposta = { passi: Int -> ordina(area.id, trascinamento.ordine.spostata(area.id, passi).map { it.id }) },
                        puoSalire = ordinabile && !area.protetta && indice > 0,
                        puoScendere = ordinabile && !area.protetta && indice < mobili - 1,
                        apri = { apri(area.id) },
                    ) {
                        if (!area.protetta) {
                            val trascina = Modifier.pointerInput(area.id, ordinabile) {
                                if (ordinabile) {
                                    detectDragGestures(
                                        onDragStart = { trascinamento.prendi(area.id) },
                                        onDragEnd = { concludi() },
                                        onDragCancel = { annulla() },
                                    ) { cambio, spostamento ->
                                        cambio.consume()
                                        trascinamento.muovi(spostamento.y)
                                    }
                                }
                            }
                            // Per TalkBack ci sono le azioni della riga.
                            Box(trascina.size(48.dp).clearAndSetSemantics {}, contentAlignment = Alignment.CenterEnd) {
                                Icon(Maniglia, contentDescription = null, tint = Colori.muschio)
                            }
                        }
                    }
                }
            }
        }
    }
}

private class Trascinamento(iniziale: List<Area>) {
    var ordine by mutableStateOf(iniziale)
    var id by mutableStateOf<String?>(null)
        private set
    var scarto by mutableFloatStateOf(0f)
        private set
    val altezze = HashMap<String, Int>()

    fun prendi(area: String) {
        id = area
        scarto = 0f
    }

    fun lascia() {
        id = null
        scarto = 0f
    }

    /** Quando supera metà della riga vicina, le due si scambiano. */
    fun muovi(y: Float) {
        val mossa = id ?: return
        scarto += y
        while (true) {
            val posto = ordine.indexOfFirst { it.id == mossa }
            val passo = if (scarto > 0) 1 else -1
            val vicina = ordine.getOrNull(posto + passo)?.takeIf { !it.protetta } ?: return
            val altezza = altezze[vicina.id] ?: return
            if (scarto * passo <= altezza / 2f) return
            ordine = ordine.spostata(mossa, passo)
            scarto -= passo * altezza
        }
    }
}

private val Maniglia = ImageVector.Builder("maniglia", 24.dp, 24.dp, 24f, 24f)
    .addPath(addPathNodes("M4 9h16M4 15h16"), stroke = SolidColor(Colori.muschio), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round)
    .build()

@Composable
private fun RigaArea(
    area: Area,
    dettaglio: String?,
    sposta: (Int) -> Unit,
    puoSalire: Boolean,
    puoScendere: Boolean,
    apri: () -> Unit,
    maniglia: @Composable () -> Unit,
) {
    val su = stringResource(R.string.sposta_su)
    val giu = stringResource(R.string.sposta_giu)
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = apri)
            .semantics(mergeDescendants = true) {
                customActions = listOfNotNull(
                    CustomAccessibilityAction(su) { sposta(-1); true }.takeIf { puoSalire },
                    CustomAccessibilityAction(giu) { sposta(1); true }.takeIf { puoScendere },
                )
            }
            .heightIn(min = 64.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconaSuFondo(area.icona.voce)
        TestiRiga(area.nome, dettaglio, Modifier.weight(1f).padding(vertical = 8.dp))
        maniglia()
    }
}
