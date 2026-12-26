package app.foresta.famiglia.comuni

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Lettura
import app.foresta.design.ColorePersona
import app.foresta.design.Colori
import app.foresta.design.Forme
import app.foresta.design.Icone
import app.foresta.design.Stili
import app.foresta.design.componenti.Azione
import app.foresta.design.componenti.AzioneDistruttiva
import app.foresta.design.componenti.FasciaSuperiore
import app.foresta.design.componenti.Pulsante
import app.foresta.design.componenti.RigaErrore
import app.foresta.design.componenti.RigaOffline
import app.foresta.design.componenti.RigheInCaricamento
import app.foresta.design.componenti.SchedaElenco
import app.foresta.design.componenti.StilePulsante
import app.foresta.famiglia.R
import java.time.Instant

/** Schermata con fascia, contenuto che scorre e comandi fermi in basso. */
@Composable
fun Pagina(
    titolo: String,
    indietro: (() -> Unit)?,
    modifier: Modifier = Modifier,
    azioni: @Composable RowScope.() -> Unit = {},
    lettura: Lettura? = null,
    avviso: @Composable () -> Unit = { if (lettura != null) DatiNonAggiornati(lettura) },
    piede: @Composable (ColumnScope.() -> Unit)? = null,
    contenuto: @Composable ColumnScope.() -> Unit,
) = Cornice(titolo, indietro, modifier, azioni, avviso, piede) {
    Column(
        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = contenuto,
    )
}

/**
 * Come [Pagina], per un elenco che può essere lungo. Ogni blocco distanzia da sé il seguente: vedi [blocco].
 *
 * @param dalBasso il primo elemento è l'ultimo in basso, e da lì si parte: per una conversazione.
 */
@Composable
fun PaginaElenco(
    titolo: String,
    indietro: (() -> Unit)?,
    modifier: Modifier = Modifier,
    azioni: @Composable RowScope.() -> Unit = {},
    avviso: @Composable () -> Unit = {},
    piede: @Composable (ColumnScope.() -> Unit)? = null,
    dalBasso: Boolean = false,
    scorrimento: LazyListState = rememberLazyListState(),
    contenuto: LazyListScope.() -> Unit,
) = Cornice(titolo, indietro, modifier, azioni, avviso, piede) {
    LazyColumn(
        Modifier.weight(1f).fillMaxWidth(),
        contentPadding = MargineElenco,
        state = scorrimento,
        reverseLayout = dalBasso,
        verticalArrangement = Arrangement.Top, // Se c'è poco si parte comunque dall'alto.
        content = contenuto,
    )
}

/** Gli elementi hanno già sotto 12 dp. */
val MargineElenco = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 4.dp)

/** Un elemento di [PaginaElenco] diverso dalle righe. */
fun LazyListScope.blocco(chiave: String, contenuto: @Composable () -> Unit) =
    item(chiave) { Box(Modifier.fillMaxWidth().padding(bottom = 12.dp)) { contenuto() } }

/** Fascia e comandi fermi, e in mezzo ciò che si vuole. */
@Composable
fun Cornice(
    titolo: String,
    indietro: (() -> Unit)?,
    modifier: Modifier = Modifier,
    azioni: @Composable RowScope.() -> Unit = {},
    avviso: @Composable () -> Unit = {},
    piede: @Composable (ColumnScope.() -> Unit)? = null,
    corpo: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier
            .fillMaxSize()
            .semantics { paneTitle = titolo } // TalkBack dice che si è cambiata schermata, o mese.
            .background(Colori.radura)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)),
    ) {
        Box(Modifier.background(Colori.alba).lontanoDaiBordi()) {
            FasciaSuperiore(titolo, indietro = indietro, azioni = azioni)
        }
        Column(Modifier.weight(1f).lontanoDaiBordi()) {
            avviso()
            corpo()
            if (piede != null) Piede(contenuto = piede)
        }
    }
}

/** In orizzontale la fotocamera e la barra di navigazione stanno di lato. Il fondo arriva comunque al bordo. */
@Composable
fun Modifier.lontanoDaiBordi() = windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))

@Composable
fun Piede(modifier: Modifier = Modifier, contenuto: @Composable ColumnScope.() -> Unit) = Column(
    modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 10.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    content = contenuto,
)

/** Sotto la fascia, quando si vedono dati letti prima. */
@Composable
fun DatiNonAggiornati(lettura: Lettura) {
    NonAggiornati(lettura.errore, lettura.dati?.lettiAlle)
}

@Composable
fun NonAggiornati(errore: ErroreForesta?, lettiAlle: Instant?) {
    if (errore == null || lettiAlle == null) return
    val testo = if (errore is ErroreForesta.ReteAssente) R.string.offline else R.string.non_aggiornati
    RigaOffline(stringResource(testo, momento(lettiAlle)))
}

/**
 * Come sopra, per una schermata con dati suoi oltre a quelli della famiglia. Se i suoi non ci sono non si dice nulla:
 * al loro posto [DatiMancanti] dice già che cosa non va.
 *
 * @param sempre se [DatiMancanti] può restare fuori dallo schermo: allora vale [FamigliaNonAggiornata].
 */
@Composable
fun NonAggiornati(lettura: Lettura, letto: Letto<*>, alle: Instant? = letto.alle, sempre: Boolean = false) = when {
    letto.dati == null -> if (sempre) FamigliaNonAggiornata(lettura, letto.errore) else Unit
    letto.errore != null -> NonAggiornati(letto.errore, alle)
    else -> DatiNonAggiornati(lettura)
}

/**
 * Quando della schermata si vede solo ciò che è della famiglia. Se la rete manca a [altro], quella mostrata è di prima
 * anche se nessuno ha ancora provato a rileggerla.
 */
@Composable
fun FamigliaNonAggiornata(lettura: Lettura, altro: ErroreForesta?) =
    NonAggiornati(lettura.errore ?: altro as? ErroreForesta.ReteAssente, lettura.dati?.lettiAlle)

/** Al posto dei dati, finché non ci sono: sagome, poi eventualmente l'errore. */
@Composable
fun DatiMancanti(lettura: Lettura, riprova: () -> Unit, righe: Int = 4) =
    DatiMancanti(lettura.errore, lettura.inCorso, riprova, righe)

@Composable
fun DatiMancanti(errore: ErroreForesta?, inCorso: Boolean, riprova: () -> Unit, righe: Int = 4) = Annunciato {
    if (errore == null || inCorso) {
        RigheInCaricamento(righe)
    } else {
        SchedaElenco {
            RigaErrore(
                stringResource(R.string.errore_lettura),
                stringResource(testoDi(errore) ?: R.string.errore_server),
                riprova,
            )
        }
    }
}

/** Ciò che cambia da solo, o per un comando che sta altrove: TalkBack lo legge quando cambia. */
@Composable
fun Annunciato(modifier: Modifier = Modifier, contenuto: @Composable () -> Unit) =
    Box(modifier.semantics { liveRegion = LiveRegionMode.Polite }) { contenuto() }

/**
 * Ciò che chi guarda capisce da solo: TalkBack lo legge quando cambia. Non prende spazio: va in un `Box`, in fondo a un
 * altro elemento.
 */
@Composable
fun AnnuncioNascosto(testo: String?, modifier: Modifier = Modifier) = Spacer(
    modifier.fillMaxWidth().height(1.dp).semantics {
        liveRegion = LiveRegionMode.Polite
        if (testo != null) contentDescription = testo
    },
)

@Composable
fun PulsanteLargo(
    testo: String,
    premi: () -> Unit,
    modifier: Modifier = Modifier,
    stile: StilePulsante = StilePulsante.AZIONE,
    abilitato: Boolean = true,
    icona: ImageVector? = null,
) = Pulsante(testo, premi, modifier.fillMaxWidth().heightIn(min = 52.dp), stile, abilitato, icona)

/** Alternativa senza fondo sotto il pulsante principale. */
@Composable
fun AzioneTesto(testo: String, premi: () -> Unit, modifier: Modifier = Modifier, abilitata: Boolean = true) = Box(
    modifier
        .fillMaxWidth()
        .clip(CircleShape)
        .clickable(enabled = abilitata, role = Role.Button, onClick = premi)
        .heightIn(min = 48.dp)
        .padding(horizontal = 18.dp, vertical = 8.dp),
    contentAlignment = Alignment.Center,
) {
    Text(testo, style = Stili.voce, color = if (abilitata) Colori.bosco else Colori.muschio, textAlign = TextAlign.Center)
}

/** Esito negativo di un'azione, vicino al comando. TalkBack lo legge appena compare. */
@Composable
fun Avviso(@StringRes testo: Int?, modifier: Modifier = Modifier) {
    Annunciato(modifier) {
        if (testo != null) Text(stringResource(testo), style = Stili.dettaglio, color = Colori.bacca)
    }
}

@Composable
fun TitoloSezione(testo: String, modifier: Modifier = Modifier) = Text(
    testo,
    modifier.padding(start = 4.dp, top = 4.dp, end = 4.dp).semantics { heading() },
    style = Stili.titoloSezione,
)

/** Titolo di sezione con un comando a destra: "Persone", "Gestisci". */
@Composable
fun TitoloConAzione(testo: String, azione: Azione?) = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    TitoloSezione(testo, Modifier.weight(1f))
    if (azione != null) AzioneSottolineata(azione)
}

@Composable
fun AzioneSottolineata(azione: Azione, modifier: Modifier = Modifier) = Box(
    modifier
        .minimumInteractiveComponentSize()
        .clip(Forme.casella)
        .clickable(role = Role.Button, onClick = azione.premi)
        .heightIn(min = 48.dp)
        .padding(horizontal = 4.dp),
    contentAlignment = Alignment.Center,
) {
    Text(azione.testo, style = Stili.dettaglio, textDecoration = TextDecoration.Underline)
}

/** Oltre questa scala del testo ciò che sta di fianco va sotto: DESIGN 8. */
const val SCALA_A_CAPO = 1.5f

@Composable
fun Etichetta(testo: String) = Text(testo, Modifier.padding(horizontal = 4.dp), style = Stili.voce)

@Composable
fun Nota(testo: String) =
    Text(testo, Modifier.padding(horizontal = 4.dp), style = Stili.dettaglio, color = Colori.muschio)

/**
 * Riga che apre qualcosa, con la freccia in fondo. `Riga` del design system non ha posto per un
 * elemento a destra.
 */
@Composable
fun RigaApribile(
    titolo: String,
    modifier: Modifier = Modifier,
    dettaglio: String? = null,
    valore: String? = null,
    altezza: Dp = 64.dp,
    premi: (() -> Unit)?,
    inizio: @Composable (() -> Unit)? = null,
) = Row(
    modifier
        .fillMaxWidth()
        .then(if (premi == null) Modifier else Modifier.clickable(role = Role.Button, onClick = premi))
        .semantics(mergeDescendants = true) {}
        .heightIn(min = altezza)
        .padding(vertical = 8.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    inizio?.invoke()
    TestiRiga(titolo, dettaglio, Modifier.weight(1f))
    if (valore != null) Text(valore, style = Stili.dettaglio, color = Colori.muschio)
    if (premi != null) Icon(Icone.avanti, null, Modifier.size(20.dp), tint = Colori.muschio)
}

@Composable
fun TestiRiga(titolo: String, dettaglio: String?, modifier: Modifier = Modifier) = Column(modifier) {
    Text(titolo, style = Stili.voce)
    if (dettaglio != null) Text(dettaglio, style = Stili.dettaglio, color = Colori.muschio)
}

/** Iniziale su un cerchio più grande di quello delle righe. Il testo non supera mai il cerchio. */
@Composable
fun AvatarGrande(nome: String, colore: ColorePersona, modifier: Modifier = Modifier, misura: Dp = 64.dp) = Box(
    modifier.size(misura).clip(CircleShape).background(colore.fondo).clearAndSetSemantics {},
    contentAlignment = Alignment.Center,
) {
    val testo = with(LocalDensity.current) { (misura * 0.42f).toSp() }
    Text(nome.trim().take(1).uppercase(), style = Stili.titoloSezione.copy(fontSize = testo), color = colore.testo)
}

/** DESIGN, `Impostazioni`: chi non ha ancora accettato l'invito è su fondo neutro. */
@Composable
fun AvatarInAttesa(nome: String, modifier: Modifier = Modifier) = Box(
    modifier.size(44.dp).clip(CircleShape).background(Colori.linea).clearAndSetSemantics {},
    contentAlignment = Alignment.Center,
) {
    Text(nome.trim().take(1).uppercase(), style = Stili.voce)
}

/**
 * [valore], o l'ultimo che c'era: mentre si toglie una risorsa la scheda resta com'è, finché non si
 * chiude.
 */
@Composable
fun <T : Any> ultimoValore(valore: T?): T? {
    val ultimo = remember { mutableStateOf(valore) }
    SideEffect { if (valore != null) ultimo.value = valore }
    return valore ?: ultimo.value
}

class Pillola(val testo: String, val scelta: Boolean, val cambia: (Boolean) -> Unit)

/** Come `Filtri`, ma se ne può scegliere più di una. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PilloleMultiple(voci: List<Pillola>, modifier: Modifier = Modifier, abilitate: Boolean = true) =
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        voci.forEach { voce ->
            Box(
                Modifier
                    .minimumInteractiveComponentSize()
                    .clip(CircleShape)
                    .background(if (voce.scelta) Colori.bosco else Colori.carta)
                    .toggleable(voce.scelta, abilitate, Role.Checkbox, onValueChange = voce.cambia)
                    .heightIn(min = 44.dp)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(voce.testo, style = Stili.voce, color = if (voce.scelta) Colori.carta else Colori.bosco)
            }
        }
    }

/**
 * @param confermabile falso mentre un'altra azione è in corso: `ModelloAzioni` ne accetta una alla
 * volta e la conferma andrebbe persa senza che nessuno se ne accorga.
 * @param scelta qualcosa da decidere insieme alla conferma, sotto il testo.
 */
@Composable
fun DialogoConferma(
    titolo: String,
    testo: String,
    conferma: String,
    confermabile: Boolean,
    confermato: () -> Unit,
    scelta: @Composable (() -> Unit)? = null,
    chiudi: () -> Unit,
) = AlertDialog(
    onDismissRequest = chiudi,
    confirmButton = { AzioneDistruttiva(conferma, { chiudi(); confermato() }, abilitata = confermabile) },
    dismissButton = { Pulsante(stringResource(R.string.annulla), chiudi) },
    title = { Text(titolo, Modifier.semantics { heading() }, style = Stili.titoloDecisione) },
    text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(testo, style = Stili.testo, color = Colori.bosco)
            scelta?.invoke()
        }
    },
    shape = Forme.scheda,
    containerColor = Colori.carta,
)

/** Un avviso di [Operazioni]: la schermata a cui si riferisce può non esserci più. */
@Composable
fun FinestraAvviso(avviso: AvvisoGenerale, chiudi: () -> Unit) = AlertDialog(
    onDismissRequest = chiudi,
    confirmButton = { Pulsante(stringResource(R.string.chiudi), chiudi) },
    title = avviso.titolo?.let {
        { Text(stringResource(it), Modifier.semantics { heading() }, style = Stili.titoloDecisione) }
    },
    text = {
        Text(
            stringResource(avviso.testo),
            Modifier.verticalScroll(rememberScrollState()),
            style = Stili.testo,
            color = Colori.bosco,
        )
    },
    shape = Forme.scheda,
    containerColor = Colori.carta,
)

/** Icona, titolo e testo a tutta altezza su fondo alba: accesso, invito, attesa. */
@Composable
fun PaginaAlba(piede: @Composable ColumnScope.() -> Unit, contenuto: @Composable ColumnScope.() -> Unit) = Column(
    Modifier
        .fillMaxSize()
        .background(Colori.alba)
        .windowInsetsPadding(WindowInsets.safeDrawing),
) {
    // Al centro finché c'è spazio; con il testo ingrandito scorre.
    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            content = contenuto,
        )
    }
    Piede(contenuto = piede)
}

val TitoloGrande: TextStyle = Stili.titoloSchermata.copy(fontSize = 32.sp, lineHeight = 35.sp)
