package app.foresta.design.componenti

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.foresta.design.Colori
import app.foresta.design.Forme
import app.foresta.design.Icone
import app.foresta.design.Stili
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** Fascia delle schermate diverse dalla home. */
@Composable
fun FasciaSuperiore(
    titolo: String,
    modifier: Modifier = Modifier,
    indietro: (() -> Unit)? = null,
    azioni: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier
            .fillMaxWidth()
            .background(Colori.alba)
            .windowInsetsPadding(WindowInsets.statusBars)
            .heightIn(min = 72.dp)
            .padding(start = if (indietro == null) 20.dp else 6.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (indietro != null) PulsanteIcona(Icone.indietro, "Indietro", indietro)
        Titolo(titolo, Modifier.weight(1f))
        azioni()
    }
}

/** Va a capo tra le parole. Se una non sta in una riga, con il testo ingrandito, si divide in sillabe e non dove capita. */
@Composable
private fun Titolo(testo: String, modifier: Modifier = Modifier) = BoxWithConstraints(modifier) {
    val misura = rememberTextMeasurer()
    val laPiuLunga = remember(misura, testo) { misura.measure(testo, Stili.titoloSchermata).multiParagraph.minIntrinsicWidth }
    val stile = if (laPiuLunga <= constraints.maxWidth) Stili.titoloSchermata else TitoloInSillabe
    Text(testo, Modifier.semantics { heading() }, style = stile)
}

private val TitoloInSillabe = Stili.titoloSchermata.copy(hyphens = Hyphens.Auto, lineBreak = LineBreak.Paragraph, localeList = LocaleList("it"))

/** Fascia della home, l'unica con gli alberi. Cresce se il testo è ingrandito. */
@Composable
fun FasciaHome(data: String, frase: String, modifier: Modifier = Modifier, avatar: @Composable () -> Unit) {
    Box(modifier.fillMaxWidth().background(Colori.alba)) {
        Alberi(Modifier.align(Alignment.BottomCenter))
        Column(
            Modifier
                .windowInsetsPadding(WindowInsets.statusBars)
                .heightIn(min = 172.dp)
                .padding(start = 20.dp, top = 12.dp, end = 16.dp, bottom = 52.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(data, Modifier.weight(1f), style = Stili.voce)
                avatar()
            }
            Text(frase, Modifier.semantics { heading() }, style = Stili.titoloSchermata)
        }
    }
}

private const val LARGHEZZA_ALBERI = 390f
private const val ALTEZZA_ALBERI = 52f

private fun albero(x: Float, cima: Float, s: Float) =
    "M$x ${cima}l${7.2f * s} ${16 * s}h${-3.2f * s}l${7.2f * s} ${16 * s}h${-22.4f * s}l${7.2f * s} ${-16 * s}h${-3.2f * s}z"

private val AlberiLontani = listOf(
    14f to 14f, 48f to 8f, 88f to 16f, 128f to 10f, 170f to 16f, 206f to 9f,
    248f to 15f, 284f to 8f, 322f to 15f, 358f to 9f, 386f to 16f,
).joinToString("") { (x, y) -> albero(x, y, (46f - y) / 32f) } +
    "M0 38C70 30 130 40 200 37C270 33 330 40 390 35V52H0Z"

private val AlberiVicini = listOf(30f to 20f, 68f to 16f, 150f to 18f, 228f to 20f, 304f to 17f, 340f to 22f)
    .joinToString("") { (x, y) -> albero(x, y, (50f - y) / 32f) } +
    "M0 45C80 39 150 47 220 45C290 42 340 47 390 43V52H0Z"

@Composable
private fun Alberi(modifier: Modifier = Modifier) {
    val lontani = remember { PathParser().parsePathString(AlberiLontani).toPath() }
    val vicini = remember { PathParser().parsePathString(AlberiVicini).toPath() }
    Canvas(modifier.fillMaxWidth().aspectRatio(LARGHEZZA_ALBERI / ALTEZZA_ALBERI).clearAndSetSemantics {}) {
        scale(size.width / LARGHEZZA_ALBERI, pivot = Offset.Zero) {
            drawPath(lontani, Color(0xFFA9CF9C))
            drawPath(vicini, Color(0xFF4B8F5F))
        }
    }
}

enum class Destinazione(val testo: String, internal val icona: ImageVector) {
    HOME("Home", Icone.home),
    CALENDARIO("Calendario", Icone.calendario),
    ARCHIVIO("Archivio", Icone.archivio),
    LISTE("Liste", Icone.liste),
}

@Composable
fun BarraNavigazione(
    attuale: Destinazione,
    vai: (Destinazione) -> Unit,
    aggiungi: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val minimo = with(LocalDensity.current) { Stili.navigazione.fontSize.value.dp.toSp() }
    Row(
        modifier
            .fillMaxWidth()
            .background(Colori.radura)
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .selectableGroup(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Destinazione.entries.forEachIndexed { indice, voce ->
            if (indice == 2) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier
                            .size(56.dp, 52.dp)
                            .clip(Forme.area)
                            .background(Colori.sole)
                            .clickable(role = Role.Button, onClick = aggiungi),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icone.aggiungi, contentDescription = "Aggiungi", tint = Colori.bosco)
                    }
                }
            }
            val tinta = if (voce == attuale) Colori.bosco else Colori.muschio
            Column(
                Modifier
                    .weight(1f)
                    .clip(Forme.casella)
                    .selectable(voce == attuale, role = Role.Tab) { vai(voce) }
                    .heightIn(min = 52.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(voce.icona, contentDescription = null, tint = tinta)
                // Con il testo ingrandito l'etichetta cresce finché c'è spazio. Mai sotto i 13 sp normali.
                BasicText(
                    voce.testo,
                    style = Stili.navigazione.copy(color = tinta),
                    maxLines = 1,
                    softWrap = false,
                    autoSize = TextAutoSize.StepBased(minimo, Stili.navigazione.fontSize, 0.25.sp),
                )
            }
        }
    }
}

private val GiornoLetto = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ITALIAN)

/** Mese con settimana da lunedì. I giorni fuori mese si vedono ma non si scelgono. */
@Composable
fun MeseCalendario(
    mese: YearMonth,
    scelto: LocalDate,
    oggi: LocalDate,
    conVoci: Set<LocalDate>,
    scegli: (LocalDate) -> Unit,
    modifier: Modifier = Modifier,
) {
    val minimo = with(LocalDensity.current) { Stili.navigazione.fontSize.value.dp.toSp() }
    // I nomi crescono tutti insieme, finché ci sta il più largo.
    val massimo = minOf(Stili.navigazione.fontSize.value, minimo.value * 1.5f).sp
    val primo = mese.atDay(1).with(DayOfWeek.MONDAY)
    val settimane = ((mese.atEndOfMonth().toEpochDay() - primo.toEpochDay()) / 7 + 1).toInt()
    Column(modifier.fillMaxWidth().clip(Forme.scheda).background(Colori.carta).padding(8.dp)) {
        Row(Modifier.clearAndSetSemantics {}) {
            DayOfWeek.entries.forEach {
                Box(Modifier.weight(1f).padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                    BasicText(
                        it.getDisplayName(TextStyle.SHORT, Locale.ITALIAN),
                        Modifier.padding(horizontal = 2.dp),
                        style = Stili.navigazione.copy(color = Colori.muschio),
                        maxLines = 1,
                        softWrap = false,
                        autoSize = TextAutoSize.StepBased(minimo, massimo, 0.25.sp),
                    )
                }
            }
        }
        repeat(settimane) { settimana ->
            Row(Modifier.selectableGroup()) {
                repeat(7) { colonna ->
                    val giorno = primo.plusDays(settimana * 7L + colonna)
                    Giorno(
                        giorno = giorno,
                        nelMese = YearMonth.from(giorno) == mese,
                        scelto = giorno == scelto,
                        oggi = giorno == oggi,
                        conVoci = giorno in conVoci,
                        scegli = { scegli(giorno) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun Giorno(
    giorno: LocalDate,
    nelMese: Boolean,
    scelto: Boolean,
    oggi: Boolean,
    conVoci: Boolean,
    scegli: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val fondo = when {
        !nelMese -> Color.Transparent
        scelto -> Colori.bosco
        oggi -> Colori.alba
        else -> Color.Transparent
    }
    Column(
        modifier
            .clip(Forme.campo)
            .background(fondo)
            .selectable(scelto && nelMese, enabled = nelMese, role = Role.Button, onClick = scegli)
            .heightIn(min = 48.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = giorno.format(GiornoLetto) +
                    (if (oggi) ", oggi" else "") + if (conVoci && nelMese) ", con voci" else ""
            },
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            giorno.dayOfMonth.toString(),
            Modifier.clearAndSetSemantics {},
            style = if (nelMese) Stili.voce else Stili.testo,
            color = if (!nelMese) Colori.muschio else if (scelto) Colori.carta else Colori.bosco,
        )
        val punto = if (!conVoci || !nelMese) Color.Transparent else if (scelto) Colori.sole else Colori.felce
        Box(Modifier.size(6.dp).clip(CircleShape).background(punto))
    }
}
