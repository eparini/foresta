package app.foresta.famiglia

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.speech.RecognizerIntent
import android.view.WindowInsets
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.foresta.contratto.models.Autore
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.ModificaVoce
import app.foresta.dati.ArchivioListe
import app.foresta.dati.BozzeCifrate
import app.foresta.dati.DepositoBozze
import app.foresta.design.TemaForesta
import app.foresta.famiglia.BackendFinto.Companion.membro
import app.foresta.famiglia.ListeFinte.Companion.SPESA
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Come [PercorsoHomeTest], per le liste, con Sara che le cambia da un altro telefono. */
@RunWith(AndroidJUnit4::class)
class PercorsoListeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()
    private val sara = membro('S', "Sara", Colore.sole)
    private val lei = Autore(sara.id, "Sara")
    private val backend = BackendFinto().conFamiglia(sara)
    private val liste get() = backend.liste
    private val microfono = MicrofonoFinto()
    private val deposito = DepositoFinto("refresh")

    /** Sull'emulatore quella vera, con il Keystore. */
    private val copia: DepositoBozze by lazy { if (conRobolectric) BozzeFinte() else BozzeCifrate(compose.activity.application, "prova") }

    /** Lo stesso per le modifiche in attesa. */
    private val cartella by lazy { File(compose.activity.application.noBackupFilesDir, "prova-liste") }
    private fun modifiche() = if (conRobolectric) ArchivioListe(cartella, CifraFinta()) else ArchivioListe(cartella)

    @After
    fun chiudi() {
        listOf("casa", "briefing", "liste").forEach(copia::cancella)
        cartella.deleteRecursively()
        File(compose.activity.noBackupFilesDir, "scansioni").deleteRecursively()
        backend.close()
    }

    private val registro = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                val dati = Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, arrayListOf("latte, pane e uova"))
                dispatchResult(requestCode, Activity.RESULT_OK, dati)
            }
        }
    }

    private fun apri(scala: Float = 1f): Dipendenze {
        val dipendenze = Dipendenze(
            backend.foresta(deposito, copia, modificheListe = modifiche()), GoogleFinto(), BozzeFinte(), compose.activity.application,
            voce = VoceFinta(), postino = PostinoFinto(), microfono = microfono, servizioRegistrazione = {}, registrazioneNascosta = { false },
            pianificaListe = {},
        )
        compose.activity.mostraSempre {
            key(dipendenze) {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, scala),
                    LocalViewModelStoreOwner provides rememberViewModelStoreOwner(),
                    LocalActivityResultRegistryOwner provides registro,
                ) { TemaForesta { Radice(dipendenze) } }
            }
        }
        tocca("Liste")
        return dipendenze
    }

    private fun detto(testo: String) = hasText(testo, substring = true) or hasContentDescription(testo, substring = true)
    private fun quanti(cerca: SemanticsMatcher) = compose.onAllNodes(cerca).fetchSemanticsNodes().size
    private fun aspetta(testo: String) = compose.waitUntil(LIMITE) { quanti(detto(testo)) > 0 }
    private fun sparisce(testo: String) = compose.waitUntil(LIMITE) { quanti(detto(testo)) == 0 }
    private fun tocca(testo: String) {
        val comando = detto(testo) and hasClickAction()
        compose.waitUntil(LIMITE) { quanti(comando) > 0 }
        compose.onAllNodes(comando)[0].performClick()
    }
    private fun voce(testo: String) = hasText(testo) and isToggleable()

    /** Il server ha queste voci. La condizione passa da Compose, perché il tempo della schermata vada avanti. */
    private fun arrivano(vararg voci: String) {
        compose.waitUntil(LIMITE) { quanti(detto("Liste")) >= 0 && liste.voci() == voci.toList() }
        assertEquals(voci.toList(), liste.voci())
    }

    private fun scrivi(testo: String) {
        compose.waitUntil(LIMITE) { quanti(hasSetTextAction()) > 0 }
        compose.onNode(hasSetTextAction()).performTextInput(testo)
        compose.onNode(hasSetTextAction()).performImeAction()
    }

    private fun chiudiTastiera() {
        compose.runOnUiThread { compose.activity.window.insetsController?.hide(WindowInsets.Type.ime()) }
        aspetta("Calendario") // La barra torna.
    }

    private fun fotografa(nome: String) {
        compose.waitForIdle()
        val immagine = compose.onRoot().captureToImage().asAndroidBitmap()
        File(cartellaSchermate(compose.activity), "$nome.png").outputStream().use { immagine.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun laSpesaInDue() { // F-LIS-01, F-LIS-02, F-LIS-03, F-LIS-04, F-LIS-07, F-ELI-01
        liste.aggiungi(SPESA, lei, "Latte", "Pane")
        apri()
        aspetta("Mancano 2 cose")
        listOf("Mele", "Uova", "Pasta").forEach(::scrivi)
        aspetta("Pasta")
        arrivano("Latte", "Pane", "Mele", "Uova", "Pasta")
        assertTrue("la tastiera resta", compose.onNode(hasSetTextAction()).fetchSemanticsNode().config[SemanticsProperties.Focused])
        fotografa("L-tastiera")
        chiudiTastiera()
        compose.onNode(voce("Pane")).performClick()
        arrivano("Latte", "Mele", "Uova", "Pasta", "[Pane]")
        compose.waitUntil(LIMITE) { quanti(hasContentDescription("Preso: Pane")) > 0 }
        // Sara, mentre la lista è aperta.
        val latte = liste.lista().voci.single { it.testo == "Latte" }.id
        liste.altrove(SPESA, lei, ModificaVoce(latte, quantita = "2 litri"))
        liste.aggiungi(SPESA, lei, "Panettone")
        aspetta("Panettone")
        aspetta("2 litri")
        tocca("Modifica Latte")
        aspetta("Modifica voce")
        compose.onNode(hasSetTextAction() and hasText("Voce")).performTextReplacement("Latte intero")
        tocca("Salva")
        arrivano("Latte intero ×2 litri", "Mele", "Uova", "Pasta", "Panettone", "[Pane]")
        tocca("Modifica Mele")
        tocca("Elimina voce")
        arrivano("Latte intero ×2 litri", "Uova", "Pasta", "Panettone", "[Pane]")
        aspetta("Voce eliminata")
        tocca("Annulla")
        arrivano("Latte intero ×2 litri", "Mele", "Uova", "Pasta", "Panettone", "[Pane]")
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(detto("Togli le spuntate"))
        tocca("Togli le spuntate")
        arrivano("Latte intero ×2 litri", "Mele", "Uova", "Pasta", "Panettone")
        tocca("Annulla")
        arrivano("Latte intero ×2 litri", "Mele", "Uova", "Pasta", "Panettone", "[Pane]")
        fotografa("L-Liste")
    }

    @Test
    fun senzaReteEAppChiusa() { // F-LIS-05
        liste.aggiungi(SPESA, lei, "Latte", "Pane")
        apri()
        aspetta("Mancano 2 cose")
        backend.offline = true
        aspetta("Sei offline")
        compose.onNode(voce("Latte")).performClick()
        scrivi("Mele")
        aspetta("2 modifiche partono")
        fotografa("L-offline")
        // Android chiude l'app: resta ciò che è sul telefono.
        compose.activity.runOnUiThread { compose.activity.mostraSempre {} }
        compose.waitForIdle()
        apri()
        aspetta("Mele")
        aspetta("2 modifiche partono")
        assertEquals(listOf("Latte", "Pane"), liste.voci())
        backend.offline = false
        arrivano("Pane", "Mele", "[Latte]")
        sparisce("Sei offline")
    }

    @Test
    fun laVoceSiRivedePrima() { // F-LIS-03, F-CHA-07
        val dipendenze = apri()
        dipendenze.avvisoVoce.segnaLetto(backend.io.utenteId) // La spiegazione è provata con la chat.
        aspetta("Qui non c’è ancora niente")
        tocca("Parla")
        aspetta("Aggiungi 3 voci")
        tocca("Togli Pane")
        tocca("Aggiungi 2 voci")
        arrivano("Latte", "Uova")
    }

    @Test
    fun trecentoVoci() { // F-LIS-08
        liste.aggiungi(SPESA, lei, *Array(299) { "Cosa $it" })
        apri()
        aspetta("Cosa 0")
        scrivi("Ultima")
        aspetta("Ultima") // Si scorre fin lì.
        compose.waitUntil(LIMITE) { quanti(voce("Ultima")) == 1 && liste.voci().size == 300 }
        scrivi("Una di troppo")
        aspetta("La lista è piena")
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(1)
        compose.onNode(voce("Cosa 0")).performClick()
        compose.waitUntil(LIMITE) { quanti(voce("Cosa 1")) == 1 && liste.voci().last() == "[Cosa 0]" }
        assertEquals("la lista non ha seguito la voce in fondo", 0, quanti(voce("Cosa 0")))
    }

    @Test
    fun colTestoGrande() {
        liste.aggiungi(SPESA, lei, "Latte", "Soluzione fisiologica")
        apri(scala = 2f)
        aspetta("Mancano 2 cose")
        fotografa("L-Liste-2.0")
        tocca("Nuova lista")
        compose.waitUntil(LIMITE) { quanti(hasSetTextAction() and hasText("Nome")) > 0 }
        compose.onNode(hasSetTextAction() and hasText("Nome")).performTextInput("Regali")
        tocca("Crea")
        compose.waitUntil(LIMITE) { quanti(detto("Regali")) > 0 && liste.tutte.any { it.nome == "Regali" } }
    }

    @Test
    fun registrandoUnaNotaLaListaSiUsa() = conLaNota(1f) // F-ACQ-06, F-LIS-03

    @Test
    fun registrandoUnaNotaLaListaSiUsaColTestoGrande() = conLaNota(2f)

    private fun conLaNota(scala: Float) {
        liste.aggiungi(SPESA, lei, "Latte", "Pane")
        val dipendenze = apri(scala)
        dipendenze.avvisoVoce.segnaLetto(backend.io.utenteId)
        aspetta("Mancano 2 cose")
        compose.runOnUiThread { dipendenze.noteVocali.inizia() }
        aspetta(IN_CORSO)
        libera(IN_CORSO)
        // Con la tastiera aperta il segno resta, e la barra no.
        compose.onNode(hasSetTextAction()).performClick()
        if (!conRobolectric) sparisce("Calendario")
        aspetta(IN_CORSO)
        libera(IN_CORSO)
        fotografa("L-nota-$scala")
        scrivi("Mele")
        arrivano("Latte", "Pane", "Mele")
        microfono.passa(5_000)
        tocca("Parla")
        aspetta("Aggiungi 3 voci")
        assertEquals("il microfono è uno solo", listOf("pausa"), microfono.ultimo.fatto)
        tocca("Aggiungi 3 voci")
        arrivano("Latte", "Pane", "Mele", "Latte", "Pane", "Uova")
        aspetta(IN_PAUSA)
        libera(IN_PAUSA)
        tocca(IN_PAUSA)
        aspetta("mentre detti il microfono serve lì")
        aspetta("0:05")
        fotografa("L-dettatura-$scala")
        tocca("Riprendi")
        aspetta("Ti ascolto")
        assertEquals("la stessa nota", 1, microfono.presi.size)
    }

    /** Il segno non copre né il campo né i suoi comandi. */
    private fun libera(segno: String) {
        compose.waitForIdle()
        val riga = compose.onNode(detto(segno) and hasClickAction()).fetchSemanticsNode().boundsInRoot
        val schermo = compose.onRoot().fetchSemanticsNode().boundsInRoot
        assertTrue("$segno: $riga in $schermo", riga.height > 0 && riga.bottom <= schermo.bottom)
        listOf(hasSetTextAction(), hasContentDescription("Parla")).forEach {
            val comando = compose.onNode(it).fetchSemanticsNode().boundsInRoot
            assertTrue("$segno: $riga su $comando", comando.height > 0 && comando.bottom <= riga.top)
        }
    }

    @Test
    fun ilServerChiedeDiAspettare() { // F-LIS-05
        apri()
        aspetta("Qui non c’è ancora niente")
        liste.respingi(1, 503, "scritture_in_corso", riprovaDopo = 6)
        scrivi("Mele")
        aspetta("1 modifica in attesa")
        aspetta("Mele")
        assertEquals(0, quanti(detto("Sei offline")))
        assertEquals(emptyList<String>(), liste.voci())
        fotografa("L-rimandata")
        arrivano("Mele")
        sparisce("1 modifica in attesa")
    }

    @Test
    fun scadutaLaSessioneSiRitrovaTutto() { // F-LIS-05
        liste.aggiungi(SPESA, lei, "Latte")
        apri()
        aspetta("Manca 1 cosa")
        backend.offline = true
        scrivi("Mele")
        aspetta("1 modifica parte")
        backend.revocaSessione()
        backend.offline = false
        aspetta("La sessione è finita")
        assertEquals(listOf("Latte"), liste.voci())
        tocca("Accedi con Google")
        // Parte da sola: nessuno ha riaperto le liste.
        tocca("Liste")
        arrivano("Latte", "Mele")
        aspetta("Mele")
    }

    @Test
    fun laConfermaNonCambiaLista() { // F-LIS-01
        liste.aggiungi(SPESA, lei, "Latte")
        apri()
        tocca("Farmacia")
        aspetta("Qui non c’è ancora niente")
        tocca("Modifica lista")
        tocca("Elimina lista")
        aspetta("Eliminare «Farmacia»?")
        liste.eliminaAltrove(ListeFinte.FARMACIA)
        aspetta("«Farmacia» è stata eliminata")
        tocca("Chiudi")
        sparisce("è stata eliminata")
        assertEquals(0, quanti(detto("Eliminare «")))
        assertEquals(listOf("Spesa"), liste.tutte.map { it.nome })
    }

    private companion object {
        const val IN_CORSO = "Sto registrando una nota vocale"
        const val IN_PAUSA = "Nota vocale in pausa"
    }
}
