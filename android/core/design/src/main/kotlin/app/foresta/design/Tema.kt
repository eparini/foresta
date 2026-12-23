package app.foresta.design

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@OptIn(ExperimentalTextApi::class)
private fun famiglia(risorsa: Int, vararg pesi: Int) = FontFamily(
    pesi.map {
        Font(
            risorsa,
            weight = FontWeight(it),
            variationSettings = FontVariation.Settings(FontVariation.weight(it)),
        )
    },
)

private val Gabarito = famiglia(R.font.gabarito, 600, 700)
private val Figtree = famiglia(R.font.figtree, 400, 600, 700)

/** Stili di DESIGN.md, sezione 3. */
object Stili {
    private fun stile(famiglia: FontFamily, peso: Int, misura: Int, interlinea: Int) = TextStyle(
        fontFamily = famiglia,
        fontWeight = FontWeight(peso),
        fontSize = misura.sp,
        lineHeight = interlinea.sp,
    )

    val numero = stile(Gabarito, 600, 34, 37)
    val titoloSchermata = stile(Gabarito, 700, 28, 31)
    val titoloDecisione = stile(Gabarito, 600, 20, 24)
    val importo = stile(Gabarito, 600, 19, 25)
    val titoloSezione = stile(Gabarito, 600, 18, 24)
    val voce = stile(Figtree, 600, 16, 22)
    val testo = stile(Figtree, 400, 16, 22)
    val dettaglio = stile(Figtree, 400, 14, 19)
    val navigazione = stile(Figtree, 600, 13, 17)
}

/** Raggi di DESIGN.md, sezione 4. */
object Forme {
    val scheda = RoundedCornerShape(22.dp)
    val area = RoundedCornerShape(20.dp)
    val campo = RoundedCornerShape(18.dp)
    val icona = RoundedCornerShape(14.dp)
    val casella = RoundedCornerShape(10.dp)
    val foglio = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
}

private val Schema = lightColorScheme(
    primary = Colori.bosco,
    onPrimary = Colori.carta,
    primaryContainer = Colori.foglia,
    onPrimaryContainer = Colori.bosco,
    secondary = Colori.sole,
    onSecondary = Colori.bosco,
    secondaryContainer = Colori.alba,
    onSecondaryContainer = Colori.bosco,
    tertiary = Colori.felce,
    onTertiary = Colori.carta,
    background = Colori.radura,
    onBackground = Colori.bosco,
    surface = Colori.carta,
    onSurface = Colori.bosco,
    surfaceVariant = Colori.foglia,
    onSurfaceVariant = Colori.muschio,
    surfaceContainerLowest = Colori.carta,
    surfaceContainerLow = Colori.carta,
    surfaceContainer = Colori.carta,
    surfaceContainerHigh = Colori.carta,
    surfaceContainerHighest = Colori.carta,
    surfaceTint = Colori.carta,
    outline = Colori.muschio,
    outlineVariant = Colori.linea,
    error = Colori.bacca,
    onError = Colori.carta,
    errorContainer = Colori.petalo,
    onErrorContainer = Colori.bacca,
)

private val Tipografia = Typography(
    displaySmall = Stili.numero,
    headlineMedium = Stili.titoloSchermata,
    titleLarge = Stili.titoloDecisione,
    titleMedium = Stili.titoloSezione,
    titleSmall = Stili.voce,
    bodyLarge = Stili.testo,
    bodyMedium = Stili.dettaglio,
    bodySmall = Stili.dettaglio,
    labelLarge = Stili.voce,
    labelMedium = Stili.navigazione,
    labelSmall = Stili.navigazione,
)

/** Solo chiaro, senza colori dinamici: DESIGN.md, regola 1. */
@Composable
fun TemaForesta(contenuto: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Schema, typography = Tipografia) {
        CompositionLocalProvider(
            LocalContentColor provides Colori.bosco,
            LocalTextStyle provides Stili.testo,
            content = contenuto,
        )
    }
}
