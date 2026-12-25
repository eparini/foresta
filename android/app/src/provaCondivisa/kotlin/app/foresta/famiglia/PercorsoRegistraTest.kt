package app.foresta.famiglia

import android.Manifest
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.foresta.contratto.models.Origine
import app.foresta.design.TemaForesta
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** F-ACQ-06, da Aggiungi alla coda. */
@RunWith(AndroidJUnit4::class)
class PercorsoRegistraTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()
    private val backend = BackendFinto().conFamiglia()
    private val microfono = MicrofonoFinto()
    private lateinit var dipendenze: Dipendenze
    private val scansioni get() = File(compose.activity.noBackupFilesDir, "scansioni")

    @After
    fun chiudi() {
        backend.close()
        File(compose.activity.noBackupFilesDir, "caricamenti").deleteRecursively()
        scansioni.deleteRecursively()
    }

    private fun apri() {
        InstrumentationRegistry.getInstrumentation().run { uiAutomation.grantRuntimePermission(targetContext.packageName, Manifest.permission.RECORD_AUDIO) }
        dipendenze = backend.segui(
            Dipendenze(
                backend.foresta(DepositoFinto("refresh")), GoogleFinto(), BozzeFinte(), compose.activity.application,
                cifra = CifraFinta(), pianifica = {}, microfono = microfono, servizioRegistrazione = {},
            ),
        )
        compose.activity.mostraSempre { TemaForesta { Radice(dipendenze) } }
        tocca(hasContentDescription("Aggiungi"))
        tocca(hasText("Registra"))
        aspetta(hasText("Ti ascolto"))
    }

    private fun quanti(cerca: SemanticsMatcher) = compose.onAllNodes(cerca).fetchSemanticsNodes().size
    private fun aspetta(cerca: SemanticsMatcher) = compose.waitUntil(20_000) { quanti(cerca) > 0 }
    private fun tocca(cerca: SemanticsMatcher) {
        val comando = cerca and hasClickAction() and isEnabled()
        aspetta(comando)
        compose.onAllNodes(comando)[0].performClick()
    }

    @Test
    fun siRegistraSiMetteInPausaESiSalva() {
        apri()
        microfono.passa(42_000)
        aspetta(hasText("0:42"))
        // Girare il telefono non la ferma, e non ne comincia un'altra.
        compose.activityRule.scenario.recreate()
        aspetta(hasText("Ti ascolto"))
        assertEquals(1, microfono.presi.size)
        tocca(hasContentDescription("Pausa"))
        aspetta(hasText("In pausa"))
        // Indietro la tiene: da Aggiungi si riprende.
        tocca(hasContentDescription("Indietro"))
        tocca(hasText("Riprendi la nota vocale"))
        aspetta(hasText("0:42"))
        assertEquals(1, microfono.presi.size)
        tocca(hasContentDescription("Riprendi"))
        microfono.passa(3_000)
        aspetta(hasText("0:45"))
        tocca(hasText("Salva"))
        aspetta(hasText("Nota vocale 20", substring = true))
        aspetta(hasText("Foto o file"))
        compose.waitUntil(20_000) { backend.contenuti.tutti.size == 1 || dipendenze.caricamenti.run { scansioni.list().orEmpty().isEmpty() } }
        assertEquals(listOf("pausa", "riprendi", "chiudi"), microfono.ultimo.fatto)
    }

    @Test
    fun primaDiButtarlaSiChiede() {
        apri()
        microfono.passa(5_000)
        aspetta(hasText("0:05"))
        tocca(hasText("Butta via"))
        tocca(hasText("Annulla"))
        microfono.passa(1_000)
        aspetta(hasText("0:06"))
        tocca(hasText("Butta via"))
        tocca(hasText("Butta via") and hasAnyAncestor(isDialog()))
        aspetta(hasText("Foto o file"))
        aspetta(hasText("Registra"))
        compose.waitUntil(20_000) { scansioni.list().orEmpty().isEmpty() }
        assertEquals(0, backend.contenuti.tutti.size)
    }
}
