package app.foresta.famiglia

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.view.WindowInsets
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.io.File
import kotlinx.coroutines.job
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** La tastiera vera sopra la finestra vera: ciò che Robolectric e le prove di una sola schermata non vedono. */
@RunWith(AndroidJUnit4::class)
class TastieraSulTelefonoTest {
    @get:Rule
    val compose = createEmptyComposeRule()
    private val strumenti = InstrumentationRegistry.getInstrumentation()
    private val app = strumenti.targetContext.applicationContext as AppSulTelefono
    private val schermo = Schermo(strumenti.uiAutomation)

    @Before
    fun prepara() {
        schermo.comando("settings put secure show_ime_with_hard_keyboard 1")
        schermo.comando("input keyevent KEYCODE_WAKEUP")
        schermo.comando("wm dismiss-keyguard")
        app.daCapo()
        app.startActivity(Intent(app, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        aspetta(hasText("Chiedi a Foresta"))
    }

    @After
    fun chiudi() {
        strumenti.runOnMainSync { aperta()?.finishAndRemoveTask() }
        app.dipendenze.operazioni.ambito.coroutineContext.job.cancel()
        app.finto.close()
    }

    private fun aperta() = ActivityLifecycleMonitorRegistry.getInstance().let { registro ->
        Stage.entries.filter { it != Stage.DESTROYED }.flatMap(registro::getActivitiesInStage).filterIsInstance<MainActivity>().firstOrNull()
    }

    private fun aspetta(cosa: SemanticsMatcher) = schermo.finche(cosa.description) {
        compose.waitForIdle()
        compose.onAllNodes(cosa).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }

    private fun tocca(cosa: SemanticsMatcher) {
        val pulsante = cosa and hasClickAction() and isEnabled()
        aspetta(pulsante)
        compose.onAllNodes(pulsante)[0].performClick()
    }

    /** Quanto è alta la tastiera, o zero. */
    private fun tastiera(): Int {
        var alta = 0
        strumenti.runOnMainSync { alta = aperta()!!.window.decorView.rootWindowInsets.getInsets(WindowInsets.Type.ime()).bottom }
        return alta
    }

    private fun foto(nome: String): Bitmap {
        compose.waitForIdle()
        Thread.sleep(1_000) // La tastiera e la finestra finiscono di muoversi.
        return strumenti.uiAutomation.takeScreenshot().also { immagine ->
            File(app.cacheDir, "tastiera-$nome.png").outputStream().use { immagine.compress(Bitmap.CompressFormat.PNG, 90, it) }
        }
    }

    /** L'intestazione deve restare dov'era, e il campo stare sopra la tastiera. [inFondo]: ci deve stare appoggiato. */
    private fun prova(nome: String, inFondo: Boolean = false, ultimo: Boolean = false) {
        val campo = hasSetTextAction()
        aspetta(campo)
        fun scelto() = compose.onAllNodes(campo).run { if (ultimo) onLast() else onFirst() }
        if (ultimo) scelto().performScrollTo() // Il più basso è quello che la tastiera coprirebbe.
        val indietro = compose.onNode(hasContentDescription("Indietro") or hasContentDescription("Chiudi")).fetchSemanticsNode().boundsInRoot
        val fascia = Rect(indietro.left.toInt(), indietro.top.toInt(), indietro.right.toInt(), indietro.bottom.toInt())
        strumenti.runOnMainSync { aperta()!!.window.insetsController!!.hide(WindowInsets.Type.ime()) }
        schermo.finche("$nome: tastiera chiusa") { tastiera() == 0 }
        val prima = foto("$nome-prima")
        scelto().performClick()
        schermo.finche("$nome: tastiera aperta") {
            compose.waitForIdle()
            tastiera() > 0
        }
        val dopo = foto(nome)
        val uguali = (fascia.left until fascia.right step 3).all { x -> (fascia.top until fascia.bottom step 3).all { y -> prima.getPixel(x, y) == dopo.getPixel(x, y) } }
        assertTrue("$nome: l'intestazione si è mossa", uguali)
        val nodo = scelto().fetchSemanticsNode()
        assertTrue("$nome: è lui che si scrive", nodo.config[SemanticsProperties.Focused])
        val sopra = dopo.height - tastiera() - nodo.boundsInRoot.bottom
        val dp = app.resources.displayMetrics.density
        assertTrue("$nome: il campo è sotto la tastiera di ${-sopra}", sopra >= 0)
        if (inFondo) assertTrue("$nome: tra campo e tastiera ci sono ${sopra / dp} dp", sopra < 40 * dp)
    }

    @Test
    fun inChatLIntestazioneRestaEIlCampoStaSullaTastiera() { // F-CHA-01
        tocca(hasText("Chiedi a Foresta"))
        prova("chat", inFondo = true)
    }

    @Test
    fun scrivendoUnaNotaLIntestazioneResta() { // F-ACQ-05
        tocca(hasText("Aggiungi") or hasContentDescription("Aggiungi"))
        tocca(hasText("Scrivi", substring = true))
        prova("nota")
    }

    @Test
    fun cercandoLIntestazioneResta() { // F-RIC-01
        tocca(hasText("Archivio"))
        tocca(hasText("Cerca", substring = true) or hasContentDescription("Cerca", substring = true))
        prova("cerca")
    }

    @Test
    fun suUnEventoLIntestazioneResta() { // F-CAL-02
        tocca(hasText("Calendario"))
        tocca(hasText("Nuovo evento") or hasContentDescription("Nuovo evento"))
        prova("evento")
        prova("evento-ultimo", ultimo = true)
    }

    @Test
    fun suUnPagamentoLIntestazioneResta() { // F-PAG-02
        tocca(hasText("Archivio"))
        tocca(hasText("Pagamenti e spese"))
        tocca(hasText("Nuovo pagamento") or hasContentDescription("Nuovo pagamento"))
        prova("pagamento-ultimo", ultimo = true)
    }

    @Test
    fun suUnMembroLIntestazioneResta() { // F-NUC-04
        tocca(hasText("Aggiungi un membro"))
        prova("membro-ultimo", ultimo = true)
    }
}
