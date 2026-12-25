package app.foresta.design.componenti

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak

/**
 * Per un testo accanto a un pulsante. Va a capo tra le parole; se una non sta in una riga, con il testo ingrandito,
 * si divide in sillabe e non dove capita.
 */
@Composable
internal fun TestoStretto(
    testo: String,
    stile: TextStyle,
    modifier: Modifier = Modifier,
    colore: Color = Color.Unspecified,
    intestazione: Boolean = false,
) {
    val misura = rememberTextMeasurer()
    val laPiuLunga = remember(misura, testo, stile) { misura.measure(testo, stile).multiParagraph.minIntrinsicWidth }
    BoxWithConstraints(modifier) {
        Text(
            testo,
            if (intestazione) Modifier.semantics { heading() } else Modifier,
            color = colore,
            style = if (laPiuLunga <= constraints.maxWidth) stile else stile.inSillabe(),
        )
    }
}

private fun TextStyle.inSillabe() = copy(hyphens = Hyphens.Auto, lineBreak = LineBreak.Paragraph, localeList = LocaleList("it"))
