package app.foresta.famiglia

import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.Ruolo
import app.foresta.famiglia.BackendFinto.Companion.membro
import app.foresta.famiglia.caricamento.notificheDaChiedere
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Da "Attiva" alla registrazione, con la domanda vera di Android. Solo su un'app appena installata: un permesso
 * già dato non si può togliere senza chiudere il processo delle prove.
 */
@RunWith(AndroidJUnit4::class)
class AttivaNotificheTest {
    private val strumenti = InstrumentationRegistry.getInstrumentation()
    private val app = strumenti.targetContext.applicationContext as AppSulTelefono

    private fun tocca(motivo: String, cerca: (AccessibilityNodeInfo) -> Boolean) {
        fun sotto(nodo: AccessibilityNodeInfo): List<AccessibilityNodeInfo> =
            listOf(nodo) + (0 until nodo.childCount).mapNotNull(nodo::getChild).flatMap(::sotto)
        finche(motivo) {
            val trovato = strumenti.uiAutomation.rootInActiveWindow?.let(::sotto)?.find(cerca) ?: return@finche false
            generateSequence(trovato) { it.parent }.first { it.isClickable }.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
    }

    private fun finche(motivo: String, condizione: () -> Boolean) {
        val limite = System.nanoTime() + LIMITE * 1_000_000
        while (!condizione()) {
            check(System.nanoTime() < limite) { "Non è successo: $motivo" }
            Thread.sleep(100)
        }
    }

    @After
    fun chiudi() {
        if (!provata) return
        app.dipendenze.operazioni.ambito.coroutineContext.job.cancel()
        app.finto.close()
    }

    private var provata = false

    @Test
    fun appenaSiPermetteIlTelefonoSiRegistra() { // F-NOT-01
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && app.notificheDaChiedere())
        provata = true
        app.daCapo()
        app.finto.conFamiglia(membro('S', "Sara", Colore.sole, Ruolo.membro))
        runBlocking {
            app.dipendenze.foresta.avvia()
            app.dipendenze.foresta.aggiorna()
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            tocca("Attiva") { it.text?.toString() == app.getString(R.string.notifiche_attiva) }
            finche("la domanda di Android") { strumenti.uiAutomation.rootInActiveWindow?.packageName != app.packageName }
            assertEquals(emptyList<String>(), app.postino.chiamate)
            tocca("il permesso") { it.viewIdResourceName?.endsWith(":id/permission_allow_button") == true }
            finche("la registrazione") { app.postino.chiamate == listOf("iscrivi") }
        }
    }
}
