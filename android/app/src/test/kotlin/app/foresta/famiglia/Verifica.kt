package app.foresta.famiglia

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import app.foresta.design.TemaForesta
import java.io.File
import org.junit.Assert.assertTrue
import org.robolectric.RuntimeEnvironment

fun ComposeContentTestRule.mostra(scala: Float, schermata: @Composable () -> Unit) = setContent {
    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scala)) {
        TemaForesta(schermata)
    }
}

/** Aree da 48 dp, un nome e un ruolo per ogni comando, nessun testo tagliato. */
fun ComposeContentTestRule.verifica(scala: Float, schermata: @Composable () -> Unit) {
    mostra(scala, schermata)
    val minimo = with(density) { 48.dp.toPx() } - 1
    val comandi = onAllNodes(hasClickAction()).fetchSemanticsNodes()
    assertTrue(comandi.isNotEmpty())
    comandi.forEach { nodo ->
        val nome = nodo.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() } +
            nodo.config.getOrElse(SemanticsProperties.Text) { emptyList() }.map { it.text }
        assertTrue("comando senza nome: ${nodo.config}", nome.any { it.isNotBlank() })
        assertTrue("$nome alto ${nodo.touchBoundsInRoot.height}", nodo.touchBoundsInRoot.height >= minimo)
        // TalkBack dice che cosa è: "pulsante", "casella", "scheda".
        assertTrue("$nome senza ruolo", SemanticsProperties.Role in nodo.config || SemanticsProperties.EditableText in nodo.config)
        assertTrue("$nome largo ${nodo.touchBoundsInRoot.width}", nodo.touchBoundsInRoot.width >= minimo)
    }
    onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
        .fetchSemanticsNodes().forEach { nodo ->
            val esiti = mutableListOf<TextLayoutResult>()
            assertTrue(nodo.config[SemanticsActions.GetTextLayoutResult].action!!(esiti))
            esiti.forEach {
                // `hasVisualOverflow` è vero anche per una frazione di pixel.
                val largo = (0 until it.lineCount).maxOf { riga -> it.getLineRight(riga) - it.getLineLeft(riga) }
                assertTrue("tagliato: ${it.layoutInput.text}", largo <= it.size.width + 1)
                assertTrue("tagliato sotto: ${it.layoutInput.text}", it.multiParagraph.height <= it.size.height + 1)
                assertTrue("parola spezzata: ${it.layoutInput.text}", !it.spezzaUnaParola())
                assertTrue("riga nascosta: ${it.layoutInput.text}", !it.multiParagraph.didExceedMaxLines)
            }
        }
}

/** Le sillabe con il trattino vanno bene, un taglio dove capita no. Un indirizzo o il nome di un file non sono parole. */
private fun TextLayoutResult.spezzaUnaParola() = layoutInput.style.hyphens != Hyphens.Auto && (0 until lineCount - 1).any { riga ->
    val testo = layoutInput.text.text
    val fine = getLineEnd(riga)
    val parola = testo.take(fine).takeLastWhile { !it.isWhitespace() } + testo.drop(fine).takeWhile { !it.isWhitespace() }
    testo[fine - 1].isLetter() && testo[fine].isLetter() && parola.length <= 26
}

/** Per guardarla: vedi [cartellaSchermate]. */
fun ComposeTestRule.fotografa(nome: String) {
    waitForIdle()
    val immagine = onRoot().captureToImage().asAndroidBitmap()
    File(cartellaSchermate(RuntimeEnvironment.getApplication()), "$nome.png").outputStream().use { immagine.compress(Bitmap.CompressFormat.PNG, 100, it) }
}
