package app.foresta.design

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.foresta.design.componenti.Azione
import app.foresta.design.componenti.CampoChat
import app.foresta.design.componenti.DomandaChat
import app.foresta.design.componenti.Filtri
import app.foresta.design.componenti.PannelloDecisione
import app.foresta.design.componenti.Riga
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Ogni prova gira con testo normale e ingrandito al 200%. Lo schermo è molto alto perché l'area
 * toccabile si misura correttamente solo sui comandi visibili.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h9000dp-mdpi")
class CatalogoTest(private val scala: Float) {
    @get:Rule
    val compose = createComposeRule()

    private fun mostra() = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scala)) {
            TemaForesta { Catalogo() }
        }
    }

    @Test
    fun `ogni comando ha un area toccabile di 48 dp e un nome`() {
        mostra()
        val minimo = with(compose.density) { 48.dp.toPx() } - 1
        val nodi = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()
        assertTrue("trovati ${nodi.size} comandi", nodi.size > 40)
        nodi.forEach { nodo ->
            val nome = nodo.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() } +
                nodo.config.getOrElse(SemanticsProperties.Text) { emptyList() }.map { it.text }
            assertTrue("comando senza nome: ${nodo.config}", nome.any { it.isNotBlank() })
            assertTrue("$nome alto ${nodo.touchBoundsInRoot.height}", nodo.touchBoundsInRoot.height >= minimo)
        }
    }

    @Test
    fun `le pillole che vanno a capo non si toccano e il pannello si spegne`() {
        val nomi = listOf("Per tutta la famiglia", "Solo per chi va a scuola", "Non lo so ancora")
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scala)) {
                TemaForesta {
                    Column(Modifier.width(100.dp)) {
                        PannelloDecisione("Circolare", "Per chi è?", Azione(nomi[0]) {}, alternative = nomi.drop(1).map { Azione(it) {} }, abilitato = false)
                        Filtri(nomi.map { "$it?" }, 0, {})
                    }
                }
            }
        }
        val spazio = with(compose.density) { 8.dp.toPx() } - 1
        listOf(nomi, nomi.map { "$it?" }).forEach { gruppo ->
            val righe = gruppo.map { compose.onNodeWithText(it).fetchSemanticsNode().boundsInRoot }.groupBy { it.top }.toSortedMap()
            assertTrue("$righe", righe.size > 1)
            righe.values.map { riga -> riga.maxOf { it.bottom } }.zip(righe.keys.drop(1)).forEach { (sopra, sotto) ->
                assertTrue("$righe", sotto - sopra >= spazio)
            }
        }
        nomi.forEach { compose.onNodeWithText(it).assertIsNotEnabled() }
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-mdpi")
    fun `le etichette della navigazione sono intere e mai sotto 13 sp su uno schermo stretto`() {
        mostra()
        listOf("Home", "Calendario", "Archivio", "Liste").forEach { testo ->
            val esiti = mutableListOf<TextLayoutResult>()
            val misura = compose.onNode(hasText(testo) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
                .fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action
            assertTrue(misura!!(esiti))
            val esito = esiti.single()
            val misuraVista = with(compose.density) { esito.layoutInput.style.fontSize.toPx() } * scala
            assertTrue("$testo a $misuraVista", misuraVista >= 12.9f)
            assertTrue("$testo tagliato", !esito.hasVisualOverflow && esito.getLineRight(0) <= esito.size.width)
        }
    }

    @Test
    fun `TalkBack legge etichetta e testo scritto nel campo`() {
        mostra()
        val campo = compose.onNode(hasText("Nome") and SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText))
            .fetchSemanticsNode().config
        assertTrue(campo[SemanticsProperties.EditableText].text == "Paola")
        assertTrue(SemanticsProperties.ContentDescription !in campo)
    }

    @Test
    fun `l'esempio sparisce appena si scrive`() {
        mostra()
        val campo = compose.onNode(hasText("Soprannomi") and hasSetTextAction())
        campo.assert(hasText("Giuli, la piccola")).performScrollTo().performTextInput("Giu")
        compose.onNodeWithText("Giuli, la piccola", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `senza riconoscimento vocale il campo della chat non ha il microfono`() { // F-CHA-07
        var parla by mutableStateOf<(() -> Unit)?>(null)
        compose.setContent { TemaForesta { CampoChat("Chiedi a Foresta", {}, parla) } }
        compose.onNodeWithText("Chiedi a Foresta").assert(hasClickAction())
        compose.onNodeWithContentDescription("Parla").assertDoesNotExist()
        parla = {}
        compose.onNodeWithContentDescription("Parla").assert(hasClickAction())
    }

    @Test
    fun `una domanda lunga va a capo a 280 dp`() { // DESIGN, Chat
        compose.setContent { TemaForesta { DomandaChat("Quanto ho speso di bollo auto, in tutto, negli ultimi tre anni?") } }
        val largo = compose.onNodeWithText("Quanto ho speso", substring = true).fetchSemanticsNode().boundsInRoot.width
        assertTrue("$largo", largo <= with(compose.density) { 280.dp.toPx() })
    }

    @Test
    fun `l'icona di un pulsante non si legge`() {
        mostra()
        compose.onNodeWithText("Aggiungi un membro")
            .assert(hasClickAction())
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
    }

    @Test
    fun `un'azione distruttiva si può spegnere`() {
        mostra()
        compose.onNodeWithText("Rimuovi dalla famiglia").assertIsEnabled()
        compose.onNodeWithText("Revoca l’invito").assertIsNotEnabled()
    }

    @Test
    fun `la decisione diventa un esito annullabile`() {
        mostra()
        compose.onNodeWithText("Aggiungi al calendario").performScrollTo().performClick()
        compose.onNodeWithText("Dentista aggiunto al calendario").assertIsDisplayed()
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
            .fetchSemanticsNodes().let { assertTrue(it.isNotEmpty()) }
        compose.onAllNodes(hasText("Annulla"))[0].performClick()
        compose.onNodeWithText("Aggiungi al calendario").assertExists()
    }

    @Test
    fun `TalkBack legge la riga come un unico elemento`() {
        mostra()
        compose.onNodeWithContentDescription("Bolletta della luce, scade lunedì 28, 84 euro e 30")
            .performScrollTo()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
        compose.onNodeWithText("84,30 €").assertDoesNotExist()
    }

    @Test
    fun `TalkBack annuncia come pulsante solo una riga che si tocca`() {
        val pulsante = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        compose.setContent {
            TemaForesta {
                Column {
                    Riga("Patente", premi = {})
                    Riga("Luce", lettura = "Bolletta della luce", premi = {})
                    Riga("Ferma")
                }
            }
        }
        compose.onNodeWithText("Patente").assert(pulsante)
        compose.onNodeWithContentDescription("Bolletta della luce").assert(pulsante)
        compose.onNodeWithText("Ferma").assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Role))
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "scala {0}")
        fun scale() = listOf(1f, 2f)
    }
}
