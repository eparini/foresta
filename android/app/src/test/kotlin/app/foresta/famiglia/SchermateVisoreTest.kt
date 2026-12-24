package app.foresta.famiglia

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.unit.Density
import app.foresta.dati.ErroreForesta
import app.foresta.design.TemaForesta
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.visore.Guasto
import app.foresta.famiglia.visore.Pagine
import app.foresta.famiglia.visore.StatoVisore
import app.foresta.famiglia.visore.VisoreContenuto
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config

/** F-CHA-02. Come [SchermateTest], per il visore. */
@RunWith(ParameterizedRobolectricTestRunner::class)
class SchermateVisoreTest(private val scala: Float) {
    @get:Rule
    val compose = createComposeRule()

    private val finte = PagineFinte()
    private val tocchi = mutableListOf<String>()

    private fun schermata(stato: StatoVisore): @Composable () -> Unit {
        val file = File.createTempFile("visore", null).apply { deleteOnExit() }
        val pagine: Pagine = runBlocking { finte.apri(file, "application/pdf") }
        return {
            VisoreContenuto(stato, StatoAzione(), { tocchi += "indietro" }, { tocchi += "riprova" }, { tocchi += "altrove" }, pagine::pagina)
        }
    }

    private fun mostra(quante: Int, prima: Int = 0) {
        finte.quante = quante
        compose.verifica(scala, schermata(StatoVisore("Bolletta della luce", quante, prima)))
    }

    @Test
    fun `si apre alla pagina giusta e dice dove si e`() {
        mostra(5, prima = 1)
        compose.onNodeWithText("Pagina 2 di 5").assertIsDisplayed()
        compose.onNodeWithContentDescription("Pagina 2 di 5. Testo della pagina 2").assertIsDisplayed()
        compose.fotografa("Visore-$scala")
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(3)
        compose.onNodeWithText("Pagina 4 di 5").assertIsDisplayed()
        compose.onNodeWithText("Apri con un’altra app").performClick()
        assertEquals(listOf("altrove"), tocchi)
    }

    @Test
    fun `TalkBack sa quando non c'e testo, quando non si sa e quando la pagina manca`() {
        finte.testo = { "".takeIf { _ -> it == 0 } }
        finte.guaste = setOf(2)
        mostra(3)
        val elenco = compose.onNode(hasScrollToIndexAction())
        compose.onNodeWithContentDescription("Pagina 1 di 3. Qui non trovo testo", substring = true).assertExists()
        elenco.performScrollToIndex(1)
        compose.onNodeWithContentDescription("Pagina 2 di 3. Su questo telefono non riesco", substring = true).assertExists()
        elenco.performScrollToIndex(2)
        compose.onNodeWithContentDescription("Pagina 3 di 3. Non riesco a mostrare questa pagina", substring = true).assertExists()
        compose.fotografa("VisorePaginaGuasta-$scala")
    }

    @Test
    fun `un documento lunghissimo chiede solo le pagine vicine`() {
        mostra(100_000, prima = 70_000)
        compose.onNodeWithText("Pagina 70001 di 100000").assertIsDisplayed()
        compose.waitForIdle()
        val chieste = finte.chieste.map { it.first }.toSet()
        assertTrue("$chieste", chieste.size <= 6 && chieste.all { it in 69_998..70_005 })
    }

    private fun larga() = compose.onNodeWithContentDescription("Pagina 1 di 2", substring = true).fetchSemanticsNode().size.width

    @Test
    fun `si ingrandisce con i pulsanti, con due dita e con due tocchi`() {
        mostra(2)
        val normale = larga()
        compose.onNodeWithContentDescription("Riduci").assertDoesNotExist()
        compose.onNodeWithContentDescription("Ingrandisci").performClick()
        compose.waitForIdle()
        assertEquals(normale * 1.5f, larga().toFloat(), 1f)
        compose.fotografa("VisoreIngrandito-$scala")
        assertTrue("si ridisegna più nitida", finte.chieste.any { it.second == normale * 2 })
        compose.onNodeWithContentDescription("Riduci").performClick()
        compose.waitForIdle()
        assertEquals(normale, larga())
        gesto { pinch(center - Offset(50f, 0f), center - Offset(200f, 0f), center + Offset(50f, 0f), center + Offset(200f, 0f)) }
        compose.waitForIdle()
        assertTrue("${larga()} da $normale", larga() > normale * 2)
        gesto { pinch(center - Offset(200f, 0f), center - Offset(20f, 0f), center + Offset(200f, 0f), center + Offset(20f, 0f)) }
        compose.waitForIdle()
        assertEquals(normale, larga())
        gesto {
            click(center)
            advanceEventTime(100)
            click(center)
        }
        compose.waitForIdle()
        assertTrue("${larga()} da $normale", larga() > normale * 2)
    }

    private fun gesto(azione: TouchInjectionScope.() -> Unit) {
        compose.onNode(hasScrollToIndexAction()).performTouchInput(azione)
    }

    private fun TouchInjectionScope.click(dove: Offset) {
        down(dove)
        advanceEventTime(30)
        up()
    }

    @Test
    fun `protetto, rovinato e in errore si spiegano`() {
        compose.verifica(scala, schermata(StatoVisore("Bolletta della luce", guasto = Guasto.PROTETTO)))
        compose.onNodeWithText("Può servire una password", substring = true).assertIsDisplayed()
        compose.onNode(hasText("Apri con un’altra app") and hasClickAction()).assertExists()
        compose.onNode(hasContentDescription("Ingrandisci")).assertDoesNotExist()
        compose.fotografa("VisoreProtetto-$scala")
    }

    @Test
    fun `troppo grande si spiega, e si apre altrove`() {
        compose.verifica(scala, schermata(StatoVisore("Foto del cortile", guasto = Guasto.TROPPO_GRANDE)))
        compose.onNodeWithText("L’immagine è troppo grande").assertIsDisplayed()
        compose.onNodeWithText("Apri con un’altra app").performClick()
        assertEquals(listOf("altrove"), tocchi)
    }

    @Test
    fun `interrotto non e rovinato, e si riprova`() {
        compose.verifica(scala, schermata(StatoVisore("Bolletta della luce", guasto = Guasto.INTERROTTO)))
        compose.onNodeWithText("Non sono riuscito ad aprirlo").assertIsDisplayed()
        compose.fotografa("VisoreInterrotto-$scala")
        compose.onNodeWithText("Riprova").performClick()
        compose.onNodeWithText("Apri con un’altra app").performClick()
        assertEquals(listOf("riprova", "altrove"), tocchi)
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-land-mdpi")
    fun `con il telefono girato resta spazio alla pagina`() {
        mostra(5)
        val alto = compose.onNode(hasScrollToIndexAction()).fetchSemanticsNode().size.height
        compose.fotografa("VisoreOrizzontale-$scala")
        assertTrue("$alto su 360", alto >= 360 * 55 / 100)
        compose.onNodeWithText("Bolletta della luce").assertIsDisplayed()
        compose.onNodeWithContentDescription("Ingrandisci").assertIsDisplayed()
        compose.onNodeWithText("Apri con un’altra app").performClick()
        assertEquals(listOf("altrove"), tocchi)
    }

    @Test
    fun `l'ingrandimento resta quando la schermata si ricrea`() {
        val ricrea = StateRestorationTester(compose)
        finte.quante = 2
        val contenuto = schermata(StatoVisore("Bolletta della luce", 2))
        ricrea.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scala)) { TemaForesta(contenuto) }
        }
        val normale = larga()
        compose.onNodeWithContentDescription("Ingrandisci").performClick()
        compose.waitForIdle()
        ricrea.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        assertEquals(normale * 1.5f, larga().toFloat(), 1f)
    }

    @Test
    fun `senza rete si riprova, e non c'e niente da aprire altrove`() {
        compose.verifica(scala, schermata(StatoVisore(errore = ErroreForesta.ReteAssente(IOException()))))
        compose.onNodeWithText("Riprova").performClick()
        assertEquals(listOf("riprova"), tocchi)
        compose.onNodeWithText("Apri con un’altra app").assertDoesNotExist()
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "scala {0}")
        fun scale() = listOf(1f, 2f)
    }
}
