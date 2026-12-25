package app.foresta.famiglia

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.foresta.contratto.models.Battuta
import app.foresta.contratto.models.Categoria
import app.foresta.contratto.models.Fonte
import app.foresta.contratto.models.NuovoEvento
import app.foresta.contratto.models.TipoVoce
import app.foresta.design.TemaForesta
import app.foresta.famiglia.audio.AudioSulTelefono
import app.foresta.famiglia.visore.ApriPagine
import app.foresta.famiglia.visore.ApriSulTelefono
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import mockwebserver3.MockResponse
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Come [PercorsoArchivioTest], per la chat. */
@RunWith(AndroidJUnit4::class)
class PercorsoChatTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()
    private val backend = BackendFinto().conFamiglia()
    private val voce = VoceFinta()
    private val audio = AudioFinto(subito = 9_000)

    /** Ciò che "sente" il telefono, e quante volte ha ascoltato. */
    private var sentito = "Quando è la festa?"
    private var ascolti = 0

    @After
    fun chiudi() {
        compose.activity.getSharedPreferences("voce", 0).edit().clear().commit()
        backend.close()
    }

    private val registro = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                ascolti++
                val dati = Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, arrayListOf(sentito))
                dispatchResult(requestCode, Activity.RESULT_OK, dati)
            }
        }
    }

    private fun apri() {
        val pagine: ApriPagine = if (conRobolectric) PagineFinte() else ApriSulTelefono(compose.activity.application)
        if (!conRobolectric) {
            val pdf = pdfInventato(3)
            backend.file = { MockResponse.Builder().body(Buffer().write(pdf)).build() }
        }
        val dipendenze = backend.segui(Dipendenze(
            backend.foresta(DepositoFinto("refresh")), GoogleFinto(), BozzeFinte(), compose.activity.application, voce = voce, pagine = pagine,
            audio = if (conRobolectric) audio else AudioSulTelefono(compose.activity.application),
        ))
        compose.activity.mostraSempre {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registro) { TemaForesta { Radice(dipendenze) } }
        }
        aspetta(hasText("Ciao, Ema"))
    }

    private fun quanti(cerca: SemanticsMatcher) = compose.onAllNodes(cerca).fetchSemanticsNodes().size
    private fun aspetta(cerca: SemanticsMatcher) = compose.waitUntil(10_000) { quanti(cerca) > 0 }
    private fun tocca(cerca: SemanticsMatcher) {
        val comando = cerca and hasClickAction() and isEnabled()
        aspetta(comando)
        compose.onAllNodes(comando)[0].performClick()
    }
    private val campo = hasSetTextAction()

    @Test
    fun domandaRispostaFonteECronologia() { // F-CHA-01, F-CHA-02, F-CHA-03
        val circolare = backend.contenuti.aggiungi("Circolare della scuola")
        backend.chat.risponde = { RispostaFinta(listOf("La festa ", "è il 12 giugno."), "12 giugno", listOf(Fonte(circolare.id, circolare.titolo, "pdf", 2, null, true))) }
        backend.chat.cancello = CountDownLatch(1)
        apri()
        tocca(hasText("Chiedi a Foresta"))
        aspetta(campo)
        compose.onNode(campo).performTextInput("Quando è la festa della scuola?")
        tocca(hasContentDescription("Invia"))
        aspetta(hasContentDescription("Scrivo la risposta…"))

        // Chi torna indietro ritrova la risposta che sta arrivando.
        tocca(hasContentDescription("Indietro"))
        tocca(hasText("Chiedi a Foresta"))
        aspetta(hasContentDescription("Scrivo la risposta…"))
        backend.chat.cancello.countDown()
        aspetta(hasText("La festa è il 12 giugno."))
        aspetta(hasText("12 giugno"))

        tocca(hasText("PDF, pagina 2", substring = true))
        aspetta(hasText("Pagina 2 di 3"))
        // Indietro si passa dal dettaglio, che non riapre il visore.
        tocca(hasContentDescription("Indietro"))
        aspetta(hasText("Cosa ho letto"))
        tocca(hasContentDescription("Indietro"))
        aspetta(hasText("La festa è il 12 giugno."))
        assertEquals(listOf("Quando è la festa della scuola?"), backend.chat.domande)

        tocca(hasContentDescription("Conversazioni precedenti"))
        tocca(hasText("Nuova conversazione"))
        aspetta(hasText("Per esempio"))
        tocca(hasContentDescription("Conversazioni precedenti"))
        tocca(hasText("Quando è la festa della scuola?"))
        aspetta(hasText("La festa è il 12 giugno."))

        tocca(hasContentDescription("Conversazioni precedenti"))
        tocca(hasContentDescription("Elimina, Quando è la festa della scuola?"))
        tocca(hasText("Elimina") and hasAnyAncestor(isDialog()))
        aspetta(hasText("Non hai ancora fatto domande"))
        tocca(hasContentDescription("Indietro"))
        aspetta(hasText("Per esempio"))
        assertTrue(backend.chat.tutte.isEmpty())
    }

    @Test
    fun fonteDiUnAudioSiApreAlSuoMinuto() { // F-CHA-02, F-SEZ-04, F-ACQ-06
        val battute = listOf(Battuta(0, "Ricordati il latte."), Battuta(3, "La festa è il 12 giugno."), Battuta(6, "Fine."))
        val nota = backend.contenuti.aggiungiAudio("Nota vocale", suonoInventato(9), battute, durata = 9)
        backend.chat.risponde = { RispostaFinta(listOf("È il 12."), fonti = listOf(Fonte(nota.id, nota.titolo, "ogg", null, 3, true, Categoria.audio))) }
        apri()
        tocca(hasText("Chiedi a Foresta"))
        aspetta(campo)
        compose.onNode(campo).performTextInput("Quando è la festa?")
        tocca(hasContentDescription("Invia"))
        tocca(hasContentDescription("Nota vocale, OGG, da 3 secondi"))
        aspetta(hasContentDescription("Da 3 secondi: La festa è il 12 giugno.") and isSelected())
        compose.waitForIdle()
        assertEquals("non parte da solo", 0, backend.indirizzi)
        aspetta(hasContentDescription("Ascolta"))
        tocca(hasContentDescription("Da 6 secondi: Fine."))
        aspetta(hasContentDescription("Pausa"))
        aspetta(hasContentDescription("Da 6 secondi: Fine.") and isSelected())
        if (conRobolectric) audio.ultimo.ascolta.finito()
        aspetta(hasContentDescription("Ascolta")) // Arrivato in fondo.
        assertTrue(conRobolectric || backend.indirizzi > 0)
        // Chi se ne va non lo sente più.
        tocca(hasContentDescription("Ascolta"))
        aspetta(hasContentDescription("Pausa"))
        tocca(hasContentDescription("Indietro"))
        aspetta(hasText("È il 12."))
        if (conRobolectric) compose.waitUntil(10_000) { !audio.ultimo.suona }
    }

    @Test
    fun fonteSenzaPaginaApreIlDettaglio() { // F-CHA-02
        val circolare = backend.contenuti.aggiungi("Circolare della scuola")
        backend.chat.risponde = { RispostaFinta(listOf("È il 12."), fonti = listOf(Fonte(circolare.id, circolare.titolo, "pdf", null, null, true))) }
        apri()
        tocca(hasText("Chiedi a Foresta"))
        aspetta(campo)
        compose.onNode(campo).performTextInput("Quando è la festa?")
        tocca(hasContentDescription("Invia"))
        tocca(hasText("Circolare della scuola") and hasText("PDF"))
        aspetta(hasText("Cosa ho letto"))
        aspetta(hasText("Apri il PDF"))
        compose.waitForIdle()
        assertEquals("il visore si apre solo se lo si chiede", 0, quanti(hasText(" di 3", substring = true)))
        tocca(hasContentDescription("Indietro"))
        aspetta(hasText("È il 12."))
    }

    @Test
    fun eventiEPagamentiCitatiSiAprono() { // F-CHA-01, F-CHA-02, F-CHA-03
        val festa = backend.voci.aggiungiEvento("Festa della scuola", LocalDate.of(2027, 6, 12))
        val quota = backend.voci.aggiungiPagamento("Quota della festa", 1_500)
        backend.chat.risponde = {
            RispostaFinta(listOf("È il 12 giugno."), voci = listOf(backend.voci.citata(TipoVoce.evento, festa.id), backend.voci.citata(TipoVoce.pagamento, quota.id)))
        }
        apri()
        tocca(hasText("Chiedi a Foresta"))
        aspetta(campo)
        compose.onNode(campo).performTextInput("Quando è la festa?")
        tocca(hasContentDescription("Invia"))
        tocca(hasContentDescription("Quota della festa, Pagamento, 15 euro"))
        aspetta(hasText("Segna pagato"))
        tocca(hasContentDescription("Indietro"))
        tocca(hasText("Festa della scuola") and hasText("Evento, ", substring = true))
        tocca(hasText("Elimina evento"))
        // Eliminato da qui: tornando alla risposta non si apre più.
        aspetta(hasText("Evento non disponibile"))
        assertEquals(0, quanti(hasText("Evento non disponibile") and hasClickAction()))

        // Lo stesso dalla cronologia.
        tocca(hasContentDescription("Conversazioni precedenti"))
        tocca(hasText("Nuova conversazione"))
        aspetta(hasText("Per esempio"))
        tocca(hasContentDescription("Conversazioni precedenti"))
        tocca(hasText("Quando è la festa?"))
        aspetta(hasText("Evento non disponibile"))
        tocca(hasContentDescription("Quota della festa, Pagamento, 15 euro"))
        aspetta(hasText("Segna pagato"))
    }

    @Test
    fun schedaDaConfermareEAnnullare() { // F-CHA-04, F-CHA-05, F-CHA-06
        val cena = backend.chat.creaEvento(NuovoEvento("Cena dai nonni", LocalDate.of(2027, 1, 9), ora = "19:30"), daConfermare = true)
        backend.chat.risponde = { RispostaFinta(listOf("Controlla la scheda."), azioni = listOf(cena)) }
        apri()
        tocca(hasText("Chiedi a Foresta"))
        aspetta(campo)
        compose.onNode(campo).performTextInput("Segna la cena")
        tocca(hasContentDescription("Invia"))
        aspetta(hasText("Aggiungo al calendario?"))
        assertTrue("senza conferma non succede nulla", backend.voci.tuttiEventi.isEmpty())
        tocca(hasText("Conferma"))
        tocca(hasText("Aggiunto al calendario"))
        aspetta(hasText("Elimina evento"))
        tocca(hasContentDescription("Indietro"))
        tocca(hasText("Annulla"))
        aspetta(hasText("Evento non aggiunto"))
        assertTrue(backend.voci.tuttiEventi.single().eliminatoIl != null)
        tocca(hasText("Ripristina"))
        aspetta(hasText("Aggiunto al calendario"))
        assertTrue(backend.voci.tuttiEventi.single().eliminatoIl == null)
    }

    @Test
    fun dallaSchedaAllaListaESiVedeSubito() { // F-CHA-05, F-CHA-06, F-LIS-04
        val scheda = backend.chat.modificaLista("Garze", "Cerotti", id = ListeFinte.FARMACIA, daConfermare = true)
        backend.chat.risponde = { RispostaFinta(listOf("Controlla la scheda."), azioni = listOf(scheda)) }
        apri()
        tocca(hasText("Liste"))
        aspetta(hasText("Qui non c’è ancora niente", substring = true))
        tocca(hasText("Home"))
        tocca(hasText("Chiedi a Foresta"))
        aspetta(campo)
        compose.onNode(campo).performTextInput("Aggiungi garze e cerotti")
        tocca(hasContentDescription("Invia"))
        aspetta(hasText("Conferma"))
        assertEquals("senza conferma non succede nulla", emptyList<String>(), backend.liste.voci(ListeFinte.FARMACIA))
        tocca(hasText("Conferma"))
        aspetta(hasText("Annulla"))
        // Si apre la sua, non la prima.
        tocca(hasText("Farmacia", substring = true))
        aspetta(hasText("Mancano 2 cose", substring = true))
        aspetta(hasText("Garze") and isToggleable())
        compose.activity.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        tocca(hasText("Annulla"))
        aspetta(hasText("Ripristina"))
        assertEquals(emptyList<String>(), backend.liste.voci(ListeFinte.FARMACIA))
    }

    @Test
    fun laListaDellaSchedaNonCePiu() { // F-CHA-05, F-LIS-01
        val scheda = backend.chat.modificaLista("Viti", nuova = "Ferramenta")
        backend.chat.risponde = { RispostaFinta(listOf("Fatto."), azioni = listOf(scheda)) }
        apri()
        tocca(hasText("Chiedi a Foresta"))
        aspetta(campo)
        compose.onNode(campo).performTextInput("Crea la lista Ferramenta")
        tocca(hasContentDescription("Invia"))
        aspetta(hasText("Lista creata", substring = true))
        backend.liste.eliminaAltrove(backend.liste.tutte.single { it.nome == "Ferramenta" }.id)
        repeat(2) {
            tocca(hasText("Lista creata", substring = true))
            aspetta(hasText("Questa lista non c’è più", substring = true))
            assertEquals("non si scrive in un'altra", 0, quanti(campo))
            compose.activity.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
            aspetta(hasText("Lista creata", substring = true))
        }
        tocca(hasText("Lista creata", substring = true))
        tocca(hasText("Vedi le altre liste"))
        aspetta(hasText("Qui non c’è ancora niente", substring = true))
        aspetta(campo)
    }

    @Test
    fun aVoceDallaHome() { // F-CHA-07
        apri()
        tocca(hasContentDescription("Parla"))
        aspetta(hasText("Prima di parlare"))
        assertEquals("prima si spiega", 0, ascolti)
        tocca(hasText("Continua"))
        aspetta(campo and hasText("Quando è la festa?"))
        compose.waitForIdle()
        assertEquals("parte solo con un tocco", emptyList<String>(), backend.chat.domande)
        tocca(hasContentDescription("Invia"))
        aspetta(hasText("Non trovo niente."))
        // La seconda volta ascolta subito.
        tocca(hasContentDescription("Parla"))
        aspetta(campo and hasText("Quando è la festa?"))
        assertEquals(2, ascolti)
        // Dalla home parla subito, ma tornando indietro da un'altra schermata non ascolta di nuovo.
        tocca(hasContentDescription("Indietro"))
        tocca(hasContentDescription("Parla"))
        aspetta(hasContentDescription("Conversazioni precedenti"))
        compose.waitUntil(10_000) { ascolti == 3 }
        tocca(hasContentDescription("Conversazioni precedenti"))
        aspetta(hasText("Nuova conversazione"))
        tocca(hasContentDescription("Indietro"))
        aspetta(campo)
        compose.waitForIdle()
        assertEquals(3, ascolti)
    }

    @Test
    fun senzaRiconoscimentoVocaleNienteMicrofono() { // F-CHA-07
        voce.presente = false
        apri()
        assertEquals(0, quanti(hasContentDescription("Parla")))
        tocca(hasText("Chiedi a Foresta"))
        aspetta(campo)
        assertEquals(0, quanti(hasContentDescription("Parla")))
    }
}
