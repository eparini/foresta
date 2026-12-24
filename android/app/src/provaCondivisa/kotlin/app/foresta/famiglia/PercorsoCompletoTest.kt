package app.foresta.famiglia

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.Conteggi
import app.foresta.contratto.models.Ruolo
import app.foresta.dati.StatoSessione
import app.foresta.design.TemaForesta
import app.foresta.famiglia.BackendFinto.Companion.membro
import app.foresta.famiglia.BackendFinto.Companion.ulid
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * L'app intera contro [BackendFinto]: gira con Robolectric e sull'emulatore. Salva un'immagine di
 * ogni schermata nella cartella dei file dell'app, per confrontarla con `design/anteprime/`.
 */
@RunWith(AndroidJUnit4::class)
class PercorsoCompletoTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()
    private val backend = BackendFinto()
    private val google = GoogleFinto()

    @After
    fun chiudi() = backend.close()

    private fun apri(token: String? = "refresh", scala: Float = 1f): Dipendenze {
        val dipendenze = Dipendenze(backend.foresta(DepositoFinto(token)), google)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scala)) {
                TemaForesta { Radice(dipendenze) }
            }
        }
        return dipendenze
    }

    private fun aspetta(testo: String) =
        compose.waitUntil(10_000) { compose.onAllNodesWithText(testo).fetchSemanticsNodes().isNotEmpty() }

    private fun tocca(testo: String) {
        aspetta(testo)
        compose.onNodeWithText(testo).performClick()
    }

    private fun scorriETocca(testo: String) {
        aspetta(testo)
        compose.onNodeWithText(testo).performScrollTo().performClick()
    }

    /** Il pulsante della finestra di conferma, che può ripetere il testo di quello che l'ha aperta. */
    private fun conferma(testo: String) = compose.onNode(
        hasText(testo) and hasAnyAncestor(isDialog()),
    ).performClick()

    private fun scrivi(etichetta: String, testo: String) {
        val campo = compose.onNode(hasText(etichetta) and hasSetTextAction())
        campo.performTextClearance()
        campo.performTextInput(testo)
    }

    private fun fotografa(nome: String) {
        compose.waitForIdle()
        val cartella = File(compose.activity.getExternalFilesDir(null), "schermate").apply { mkdirs() }
        val immagine = compose.onRoot().captureToImage().asAndroidBitmap()
        File(cartella, "$nome.png").outputStream().use { immagine.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun conTutti() = backend.conFamiglia(
        membro('S', "Sara", Colore.sole, Ruolo.membro),
        membro('G', "Giulia", Colore.petalo, soprannomi = listOf("Giuli", "la piccola")),
        membro('M', "Marco", Colore.germoglio),
    ).apply {
        conteggi = Conteggi(mapOf("area-casa" to 18, "area-auto" to 9), mapOf(ulid('G') to 31), 0, 0, 0)
    }

    @Test
    fun dallAccessoAllaPrimaPersonaInvitata() {
        apri(token = null)
        aspetta("Accedi con Google")
        fotografa("Accesso")
        tocca("Accedi con Google")
        aspetta("Crea la famiglia")
        // Il nome arriva da Google e si può cambiare.
        compose.onNodeWithText("Ema").assertIsDisplayed()
        scrivi("Come si chiama?", "Casa nostra")
        fotografa("CreaFamiglia")
        compose.onNode(hasText("Crea la famiglia") and hasClickAction()).performClick()

        aspetta("Ciao, Ema")
        fotografa("Home")
        tocca("Aggiungi un membro")
        aspetta("Prepara l’invito")
        fotografa("NuovoMembro")
        scrivi("Nome", "Paola")
        scrivi("Email Google", "paola@example.com")
        tocca("Prepara l’invito")
        aspetta("Invito per Paola")
        fotografa("InvitoMandato")
        assertTrue(compose.onAllNodesWithText("paola@example.com", substring = true).fetchSemanticsNodes().isNotEmpty())
        scorriETocca("Revoca l’invito")
        conferma("Revoca l’invito")
        aspetta("Ciao, Ema")
        assertTrue(backend.famiglia!!.inviti.isEmpty())
    }

    @Test
    fun chiEInvitatoEntraEVedeSoloIlSuoProfilo() {
        backend.conInvito()
        apri()
        aspetta("Ema ti invita nella sua famiglia")
        fotografa("Invito")
        tocca("Entra nella famiglia")
        aspetta("Ciao, Paola")
        compose.onNodeWithContentDescription("Impostazioni").performClick()
        aspetta("La tua famiglia")
        fotografa("ImpostazioniMembro")
        listOf("Aggiungi un membro", "Aree").forEach { compose.onNodeWithText(it).assertDoesNotExist() }
        tocca("Paola")
        aspetta("Salva")
        listOf("Rimuovi dalla famiglia", "Ruolo").forEach { compose.onNodeWithText(it).assertDoesNotExist() }
    }

    @Test
    fun rifiutareLInvitoPortaAllAttesa() {
        backend.conInvito()
        val dipendenze = apri()
        tocca("Rifiuta")
        conferma("Rifiuta l’invito")
        aspetta("Non c’è un invito per te")
        fotografa("Attesa")
        tocca("Cambia account")
        aspetta("Accedi con Google")
        assertEquals(StatoSessione.Assente(false), dipendenze.foresta.statoSessione.value)
    }

    @Test
    fun gestisciUnMembro() {
        conTutti()
        apri()
        aspetta("Ciao, Ema")
        compose.onNodeWithContentDescription("Impostazioni").performClick()
        aspetta("La tua famiglia")
        fotografa("Impostazioni")
        tocca("Giulia")
        aspetta("31 contenuti")
        fotografa("Membro")
        scorriETocca("Collega un account Google")
        aspetta("Collega un account")
        fotografa("Collega")
        scrivi("Email Google", "giulia@example.com")
        tocca("Prepara l’invito")
        aspetta("Invito per Giulia")
        compose.onNodeWithContentDescription("Indietro").performClick()
        aspetta("Rimuovi dalla famiglia")
        scorriETocca("Rimuovi dalla famiglia")
        fotografaFinestra("Rimuovi")
        conferma("Rimuovi dalla famiglia")
        aspetta("La tua famiglia")
        compose.onNodeWithText("Giulia").assertDoesNotExist()
    }

    /** `onRoot` non basta con una finestra aperta. */
    private fun fotografaFinestra(nome: String) {
        compose.waitForIdle()
        val cartella = File(compose.activity.getExternalFilesDir(null), "schermate").apply { mkdirs() }
        val immagine = compose.onNode(isDialog()).captureToImage().asAndroidBitmap()
        File(cartella, "$nome.png").outputStream().use { immagine.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun riordinaLeAreeTrascinandoEConLAlternativa() {
        conTutti()
        apri()
        aspetta("Ciao, Ema")
        compose.onNodeWithContentDescription("Impostazioni").performClick()
        scorriETocca("Aree")
        aspetta("Aggiungi un’area")
        fotografa("Aree")
        // Dalla maniglia di Casa fin sotto Auto.
        compose.onNodeWithText("Casa").performTouchInput {
            down(Offset(right - 12f, centerY))
            repeat(10) { moveBy(Offset(0f, height / 10f)) }
            up()
        }
        compose.waitUntil(10_000) { backend.famiglia!!.aree.take(2).map { it.nome } == listOf("Auto", "Casa") }
        // L'azione di TalkBack sulla riga, che torna appena il server ha risposto.
        fun azioni() = compose.onNodeWithText("Casa").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        compose.waitUntil(10_000) { azioni().isNotEmpty() }
        assertEquals(listOf("Sposta su", "Sposta giù"), azioni().map { it.label })
        compose.runOnUiThread { azioni()[0].action() }
        compose.waitUntil(10_000) { backend.famiglia!!.aree.first().nome == "Casa" }
        // I pulsanti nella scheda dell'area.
        tocca("Casa")
        aspetta("Sposta giù")
        fotografa("Area")
        tocca("Sposta giù")
        aspetta("2 di 6")
        scorriETocca("Archivia l’area")
        conferma("Archivia l’area")
        aspetta("Archiviate")
        assertTrue(backend.famiglia!!.aree.single { it.nome == "Casa" }.archiviata)
    }

    @Test
    fun senzaReteRestanoIDatiEUnAvviso() {
        conTutti()
        val dipendenze = apri()
        aspetta("Ciao, Ema")
        backend.offline = true
        runBlocking { dipendenze.foresta.aggiorna() }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Sei offline", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        fotografa("Offline")
    }

    @Test
    fun avvioSenzaRete() {
        conTutti().offline = true
        apri()
        aspetta("Riprova")
        fotografa("AvvioSenzaRete")
        backend.offline = false
        tocca("Riprova")
        aspetta("Ciao, Ema")
    }

    @Test
    fun conIlTestoRaddoppiato() {
        conTutti()
        apri(scala = 2f)
        aspetta("Ciao, Ema")
        fotografa("Home-200")
        compose.onNodeWithContentDescription("Impostazioni").performClick()
        aspetta("La tua famiglia")
        fotografa("Impostazioni-200")
        scorriETocca("Aree")
        aspetta("Aggiungi un’area")
        fotografa("Aree-200")
        compose.onNodeWithContentDescription("Indietro").performClick()
        scorriETocca("Aggiungi un membro")
        aspetta("Userà l’app")
        fotografa("NuovoMembro-200")
    }
}
