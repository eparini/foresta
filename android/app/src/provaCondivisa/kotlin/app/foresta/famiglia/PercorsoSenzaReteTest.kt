package app.foresta.famiglia

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.printToString
import androidx.compose.ui.unit.Density
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.foresta.contratto.models.Categoria
import app.foresta.contratto.models.StatoPagamento
import app.foresta.dati.BozzeCifrate
import app.foresta.dati.DepositoBozze
import app.foresta.design.TemaForesta
import app.foresta.famiglia.comuni.LocalOggi
import java.io.File
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** SPEC 5, "Offline": ciò che si è letto resta anche a processo chiuso. Come [PercorsoHomeTest]. */
@RunWith(AndroidJUnit4::class)
class PercorsoSenzaReteTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()
    private val backend = BackendFinto().conFamiglia()
    private val deposito = DepositoFinto("refresh")

    /** Sull'emulatore quella vera, con il Keystore. */
    private val copia: DepositoBozze by lazy { if (conRobolectric) BozzeFinte() else BozzeCifrate(compose.activity.application, "prova") }

    @After
    fun chiudi() {
        copia.elenco().forEach { copia.cancella(it.nome) }
        backend.close()
    }

    /** Ogni volta è un processo nuovo. */
    private fun apri(scala: Float = 1f): Dipendenze {
        val dipendenze = backend.segui(Dipendenze(backend.foresta(deposito, copia), GoogleFinto(), BozzeFinte(), compose.activity.application, postino = PostinoFinto()))
        compose.activity.mostraSempre {
            key(dipendenze) {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, scala),
                    LocalOggi provides { oggiInventato() },
                    LocalViewModelStoreOwner provides rememberViewModelStoreOwner(),
                ) { TemaForesta { Radice(dipendenze) } }
            }
        }
        return dipendenze
    }

    private fun detto(testo: String) = hasText(testo, substring = true) or hasContentDescription(testo, substring = true)
    private fun quanti(cerca: SemanticsMatcher) = compose.onAllNodes(cerca).fetchSemanticsNodes().size

    /** Anche più in basso: negli elenchi ciò che non si vede non c'è. */
    private fun aspetta(testo: String) = try {
        compose.waitUntil(LIMITE) {
            quanti(detto(testo)) > 0 || runCatching { compose.onNode(hasScrollToNodeAction()).performScrollToNode(detto(testo)) }.isSuccess
        }
    } catch (e: ComposeTimeoutException) {
        throw AssertionError("non si vede: $testo. Si vede:\n${compose.onRoot().printToString()}", e)
    }
    private fun sparisce(testo: String) = compose.waitUntil("si vede ancora: $testo", LIMITE) { quanti(detto(testo)) == 0 }
    private fun tocca(testo: String) {
        val comando = detto(testo) and hasClickAction() and isEnabled()
        aspetta(testo)
        compose.waitForIdle() // Mentre si cambia schermata un tocco non vale.
        compose.waitUntil("non si tocca: $testo", LIMITE) {
            // Un elenco prepara anche righe che non si vedono ancora, e su quelle il tocco va a vuoto.
            val _ = runCatching { compose.onNode(hasScrollToNodeAction()).performScrollToNode(comando) }
            val _ = runCatching { compose.onAllNodes(comando)[0].performScrollTo() }
            compose.onAllNodes(comando).fetchSemanticsNodes().firstOrNull()?.boundsInRoot?.isEmpty == false
        }
        compose.onAllNodes(comando)[0].performClick()
    }

    private fun fotografa(nome: String) {
        compose.waitForIdle()
        val immagine = compose.onRoot().captureToImage().asAndroidBitmap()
        File(cartellaSchermate(compose.activity), "$nome.png").outputStream().use { immagine.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Tutto ciò che si vede, e come si chiama la fotografia se è senza rete. */
    private fun giro(foto: String? = null) {
        fun qui(nome: String) {
            if (foto == null) return
            aspetta("Sei offline. Dati aggiornati")
            fotografa("R-$nome-$foto")
        }
        aspetta("Bolletta della luce")
        qui("Home")
        tocca("Calendario")
        aspetta("Mese")
        aspetta("Cena dai nonni")
        qui("Calendario")
        tocca("Archivio")
        aspetta("Codice del cancello")
        qui("Archivio")
        tocca("Codice del cancello")
        aspetta("Il codice inventato è 0000")
        qui("Nota")
        tocca("Indietro")
        tocca("Pagamenti e spese")
        aspetta("1 pagamento")
        qui("Pagamenti")
        tocca("Bolletta della luce")
        aspetta("Segna pagato")
        qui("Pagamento")
    }

    @Test
    fun cioCheSiELettoRestaEPoiSiRiallinea() {
        val oggi = oggiInventato()
        backend.contenuti.aggiungi("Codice del cancello", Categoria.nota) { copy(testo = "Il codice inventato è 0000") }
        backend.voci.aggiungiEvento("Cena dai nonni", oggi, "20:00")
        val luce = backend.voci.aggiungiPagamento("Bolletta della luce", 8_430, oggi)
        apri()
        giro()
        backend.offline = true
        apri(2f)
        giro("200")
        val dopo = apri()
        giro("100")
        // Non si finge di riuscire.
        tocca("Segna pagato")
        aspetta("Non c’è connessione")
        fotografa("R-NonRiesce")
        assertEquals(StatoPagamento.da_pagare, backend.voci.pagamento(luce.id).stato)
        // Intanto qualcun altro l'ha pagata.
        backend.voci.cambiaPagamento(luce.id) { copy(stato = StatoPagamento.pagato, pagatoIl = oggi) }
        backend.offline = false
        sparisce("Sei offline")
        aspetta("Torna da pagare")
        dopo.operazioni.ambito.launch { dopo.foresta.esci(dopo.foresta.turno) }
        aspetta("Accedi con Google")
        compose.waitUntil(LIMITE) { copia.elenco().isEmpty() }
        assertTrue(quanti(detto("Bolletta")) == 0)
    }
}
