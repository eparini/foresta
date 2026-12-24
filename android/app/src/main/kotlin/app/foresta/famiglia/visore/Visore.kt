package app.foresta.famiglia.visore

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.toMutableStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.foresta.design.Colori
import app.foresta.design.Icone
import app.foresta.design.Stili
import app.foresta.design.componenti.Pulsante
import app.foresta.design.componenti.PulsanteIcona
import app.foresta.design.componenti.Riga
import app.foresta.design.componenti.RigaErrore
import app.foresta.design.componenti.SchedaElenco
import app.foresta.design.componenti.StilePulsante
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.Avviso
import app.foresta.famiglia.comuni.Cornice
import app.foresta.famiglia.comuni.DatiMancanti
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.comuni.statoDi
import app.foresta.famiglia.contenuti.FilePronto
import app.foresta.famiglia.membri.NonCePiu
import kotlin.math.roundToInt

@Composable
fun Visore(modello: VisoreModello, indietro: () -> Unit, passa: (FilePronto) -> Boolean) {
    val azione by statoDi(modello)
    val stato by modello.stato.collectAsStateWithLifecycle()
    LaunchedEffect(stato.pronto) { stato.pronto?.let { modello.passato(passa(it)) } }
    if (stato.sparito) NonCePiu(indietro)
    else VisoreContenuto(stato, azione, indietro, modello::riprova, modello::apriAltrove, modello::pagina)
}

/** PDF e immagini dentro Foresta. Con "Apri con un'altra app" si va dove si può copiare, stampare o firmare. */
@Composable
fun VisoreContenuto(
    stato: StatoVisore,
    azione: StatoAzione,
    indietro: () -> Unit,
    riprova: () -> Unit,
    apriAltrove: () -> Unit,
    carica: suspend (indice: Int, larghezza: Int) -> PaginaVista?,
) {
    // Nasce con il documento: è allora che si sa da che pagina partire.
    val elenco = if (stato.quante == null) null else rememberLazyListState(stato.prima)
    val zoom = if (elenco == null) null else rememberSaveable(elenco, saver = Zoom.custode(elenco)) { Zoom(elenco) }
    val altrove: @Composable (Modifier) -> Unit = {
        if (stato.scaricato) {
            Pulsante(
                stringResource(if (azione.inCorso) R.string.attendi else R.string.visore_altrove),
                apriAltrove,
                it.heightIn(min = 52.dp),
                StilePulsante.CHIARO,
                abilitato = !azione.inCorso,
            )
        }
    }
    // Con il telefono girato l'altezza serve alla pagina: i comandi stanno in una riga sola.
    val finestra = LocalWindowInfo.current.containerDpSize
    val basso = finestra.height < 480.dp && finestra.width > finestra.height
    Cornice(
        stato.titolo ?: stringResource(R.string.app_name),
        indietro,
        piede = {
            Avviso(azione.avviso)
            val comandi = stato.quante != null && elenco != null && zoom != null
            if (comandi) Comandi(stato.quante, elenco, zoom) { if (basso) altrove(Modifier.widthIn(max = finestra.width / 2)) }
            if (!comandi || !basso) altrove(Modifier.fillMaxWidth())
        },
    ) {
        when {
            stato.guasto != null -> Scheda {
                when (stato.guasto) {
                    Guasto.PROTETTO -> Riga(stringResource(R.string.visore_protetto), dettaglio = stringResource(R.string.visore_protetto_testo))
                    Guasto.ROVINATO -> Riga(stringResource(R.string.visore_rovinato), dettaglio = stringResource(R.string.visore_rovinato_testo))
                    Guasto.TROPPO_GRANDE -> Riga(stringResource(R.string.visore_grande), dettaglio = stringResource(R.string.visore_grande_testo))
                    Guasto.INTERROTTO ->
                        RigaErrore(stringResource(R.string.visore_interrotto), stringResource(R.string.visore_interrotto_testo), riprova)
                }
            }
            stato.quante != null && elenco != null && zoom != null -> Pagine(stato.quante, elenco, zoom, carica)
            else -> Column(Modifier.weight(1f).padding(16.dp)) { DatiMancanti(stato.errore, stato.errore == null, riprova) }
        }
    }
}

@Composable
private fun ColumnScope.Scheda(contenuto: @Composable () -> Unit) =
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp)) { SchedaElenco { contenuto() } }

@Composable
private fun Comandi(quante: Int, elenco: LazyListState, zoom: Zoom, altri: @Composable RowScope.() -> Unit) = Row(
    Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    val attuale by remember(elenco) { derivedStateOf { elenco.alCentro() } }
    Text(stringResource(R.string.visore_pagina, attuale + 1, quante), Modifier.weight(1f).padding(horizontal = 4.dp), style = Stili.voce)
    // Per chi non può allargare con due dita.
    if (zoom.puoRidurre) PulsanteIcona(Icone.riduci, stringResource(R.string.visore_riduci), zoom::riduci, fondo = Colori.carta)
    if (zoom.puoIngrandire) PulsanteIcona(Icone.aggiungi, stringResource(R.string.visore_ingrandisci), zoom::ingrandisci, fondo = Colori.carta)
    altri()
}

/** La pagina che occupa il centro: in cima può spuntare ancora il fondo di quella prima. */
private fun LazyListState.alCentro(): Int {
    val centro = layoutInfo.viewportSize.height / 2
    return layoutInfo.visibleItemsInfo.lastOrNull { it.offset <= centro }?.index ?: firstVisibleItemIndex
}

@Composable
private fun ColumnScope.Pagine(
    quante: Int,
    elenco: LazyListState,
    zoom: Zoom,
    carica: suspend (Int, Int) -> PaginaVista?,
) {
    // Si sanno solo dopo averla disegnata: aprirle tutte, se sono migliaia, sarebbe troppo lento.
    // Si conservano solo quelle che si vedono: bastano perché una schermata ricreata riparta dallo stesso punto.
    val proporzioni = rememberSaveable(
        saver = listSaver<SnapshotStateMap<Int, Float>, Any>(
            save = { note -> elenco.layoutInfo.visibleItemsInfo.flatMap { pagina -> note[pagina.index]?.let { listOf(pagina.index, it) }.orEmpty() } },
            restore = { it.chunked(2).map { (indice, valore) -> indice as Int to valore as Float }.toMutableStateMap() },
        ),
    ) { mutableStateMapOf() }
    var solite by rememberSaveable { mutableFloatStateOf(A4) }
    val nitide by remember(zoom) { derivedStateOf { if (zoom.scala > 1.3f) 2 else 1 } }
    val orizzontale = rememberScrollableState(zoom::scorri)
    Box(
        Modifier
            .weight(1f)
            .fillMaxWidth()
            .clipToBounds()
            .pointerInput(zoom) { pizzico(zoom) }
            .pointerInput(zoom) { detectTapGestures(onDoubleTap = zoom::doppioTocco) }
            .scrollable(orizzontale, Orientation.Horizontal, enabled = zoom.puoRidurre),
    ) {
        LazyColumn(
            Modifier.fillMaxSize().layout { misurabile, vincoli ->
                zoom.disponi(IntSize(vincoli.maxWidth, vincoli.maxHeight))
                val larga = (vincoli.maxWidth * zoom.scala).roundToInt()
                val disposta = misurabile.measure(vincoli.copy(minWidth = larga, maxWidth = larga))
                layout(vincoli.maxWidth, disposta.height) {
                    disposta.place(-zoom.x.roundToInt().coerceIn(0, larga - vincoli.maxWidth), 0)
                }
            },
            state = elenco,
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        ) {
            items(quante) { indice ->
                PaginaDocumento(
                    indice,
                    quante,
                    zoom.spazio.width * nitide,
                    proporzioni[indice] ?: solite,
                    misurata = {
                        proporzioni[indice] = it
                        solite = it
                    },
                    carica,
                )
            }
        }
    }
}

private const val A4 = 1 / 1.414f

/** Larghezza diviso altezza. Una pagina strettissima resta scorribile, con i margini ai lati. */
private const val PIU_STRETTA = 1 / 8f

/** Tiene la sua immagine solo finché è vicina allo schermo: in memoria ce ne sono poche, comunque lungo sia il documento. */
@Composable
private fun PaginaDocumento(
    indice: Int,
    quante: Int,
    larghezza: Int,
    proporzioni: Float,
    misurata: (Float) -> Unit,
    carica: suspend (Int, Int) -> PaginaVista?,
) {
    var vista by remember { mutableStateOf<PaginaVista?>(null) }
    var fallita by remember { mutableStateOf(false) }
    LaunchedEffect(larghezza) {
        if (larghezza == 0) return@LaunchedEffect
        val nuova = carica(indice, larghezza)
        if (nuova != null) {
            vista = nuova
            misurata((nuova.immagine.width.toFloat() / nuova.immagine.height).coerceIn(PIU_STRETTA, 1 / PIU_STRETTA))
        }
        fallita = vista == null
    }
    val numero = stringResource(R.string.visore_pagina, indice + 1, quante)
    val immagine = vista?.immagine
    val testo = vista?.testo
    val letto = when {
        fallita -> stringResource(R.string.visore_pagina_no)
        immagine == null -> stringResource(R.string.attendi)
        testo == null -> stringResource(R.string.visore_testo_ignoto)
        testo.isEmpty() -> stringResource(R.string.visore_senza_testo)
        else -> testo
    }
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(proporzioni)
            .background(if (immagine == null) Colori.linea else Colori.carta)
            .semantics(mergeDescendants = true) { contentDescription = "$numero. $letto" },
        contentAlignment = Alignment.Center,
    ) {
        if (immagine != null) Image(immagine, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        if (fallita) Text(letto, Modifier.padding(16.dp), textAlign = TextAlign.Center)
    }
}
