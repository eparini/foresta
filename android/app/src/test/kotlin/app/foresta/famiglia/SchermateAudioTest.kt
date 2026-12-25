package app.foresta.famiglia

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import app.foresta.contratto.models.Battuta
import app.foresta.contratto.models.Contenuto
import app.foresta.contratto.models.Elaborazione
import app.foresta.contratto.models.ErroreElaborazione
import app.foresta.contratto.models.StatoContenuto
import app.foresta.contratto.models.Trascrizione
import app.foresta.dati.documento
import app.foresta.famiglia.audio.Ascolto
import app.foresta.famiglia.audio.AzioniAscolto
import app.foresta.famiglia.audio.DaTrascrivere
import app.foresta.famiglia.audio.LettoreContenuto
import app.foresta.famiglia.audio.StatoAscolto
import app.foresta.famiglia.audio.TrascrizioneContenuto
import app.foresta.famiglia.comuni.Letto
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.comuni.tempo
import app.foresta.famiglia.comuni.tempoLetto
import app.foresta.famiglia.contenuti.DettaglioContenuto
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config

/** F-SEZ-04, F-ACQ-06: l'audio nel dettaglio, con testo normale e doppio. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h4000dp")
class SchermateAudioTest(private val scala: Float) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "testo {0}")
        fun scale() = listOf(1f, 2f)
    }

    @get:Rule
    val compose = createComposeRule()
    private val finto = BackendFinto().also { it.close() }.conFamiglia()
    private val fatto = mutableListOf<String>()
    private val azioni = AzioniAscolto(
        suona = { fatto += "suona" }, pausa = { fatto += "pausa" }, vai = { fatto += "vai $it" },
        sposta = { fatto += "sposta $it" }, ascoltaDa = { fatto += "da $it" },
    )
    private val battute = listOf(Battuta(0, "Ricordati il latte."), Battuta(12, "E di chiamare l’idraulico per la caldaia, giovedì mattina."), Battuta(75, "Fine."))

    private fun contenuto(battute: List<Battuta>?, cambia: Contenuto.() -> Contenuto = { this }) =
        finto.contenuti.aggiungiAudio("Nota vocale 25 dicembre", ByteArray(10), battute, 95, cambia)

    private fun mostra(c: Contenuto, stato: () -> StatoAscolto, letta: Letto<Trascrizione> = Letto(Trascrizione(95, battute)), azione: StatoAzione = StatoAzione()) =
        compose.verifica(scala) {
            DettaglioContenuto(
                c, null, finto.famiglia!!, azione, {}, {}, {}, { fatto += "riprova" }, {}, {}, {},
                audio = {
                    LettoreContenuto(stato(), c.documento!!, azioni)
                    if (c.documento!!.trascrivibile) {
                        DaTrascrivere({ val _ = fatto.add("trascrivi") }.takeUnless { azione.inCorso })
                    } else {
                        TrascrizioneContenuto(letta, {}, stato(), false, azioni.ascoltaDa)
                    }
                },
            )
        }

    @Test
    fun `F-SEZ-04 si ascolta, si salta e si va alla battuta`() {
        var stato by mutableStateOf(StatoAscolto())
        mostra(contenuto(battute), { stato })
        compose.onNodeWithText("1:35", useUnmergedTree = true).assertExists()
        compose.onNode(hasContentDescription("Ascolta")).performScrollTo().performClick()
        compose.onNode(isSelected()).assertDoesNotExist()
        stato = StatoAscolto(Ascolto.SUONA, 13_400, 95_000)
        compose.onNode(hasContentDescription("Pausa")).performClick()
        compose.onNode(hasContentDescription("Indietro di 10 secondi")).performClick()
        compose.onNode(hasContentDescription("Avanti di 10 secondi")).performClick()
        compose.onNode(hasContentDescription("Da 12 secondi: E di chiamare l’idraulico per la caldaia, giovedì mattina.")).assertIsSelected()
        compose.onNode(hasContentDescription("Da 1 minuto e 15 secondi: Fine.") and hasClickAction()).performClick()
        assertEquals(listOf("suona", "pausa", "sposta -10000", "sposta 10000", "da 75"), fatto)
        compose.fotografa("Audio-$scala")
    }

    @Test
    fun `F-SEZ-04 la barra si legge e si muove anche con TalkBack`() {
        mostra(contenuto(battute), { StatoAscolto(Ascolto.FERMO, 65_000, 95_000) })
        compose.onNode(hasContentDescription("Punto dell’ascolto") and hasStateDescription("1 minuto e 5 secondi di 1 minuto e 35 secondi"))
            .performSemanticsAction(SemanticsActions.SetProgress) { val _ = it(30_000f) }
        assertEquals(listOf("vai 30000"), fatto)
        // I due tempi scritti sotto non si leggono una seconda volta.
        compose.onNode(hasText("1:35")).assertDoesNotExist()
    }

    @Test
    fun `F-ACQ-06 senza parole riconosciute lo si dice`() {
        mostra(contenuto(emptyList()), { StatoAscolto() }, Letto(Trascrizione(95, emptyList())))
        compose.onNodeWithText("Non ho riconosciuto parole.").assertExists()
    }

    @Test
    fun `F-ACQ-06 un audio mai trascritto si trascrive solo a richiesta`() {
        mostra(contenuto(null), { StatoAscolto(avviso = R.string.audio_occupato) })
        compose.onNodeWithText("Lo faccio solo se me lo chiedi", substring = true).assertExists()
        compose.onNodeWithText("Trascrivi").performScrollTo().performClick()
        assertEquals(listOf("trascrivi"), fatto)
        compose.onNodeWithText("Non riesco a cercare", substring = true).assertDoesNotExist()
        compose.fotografa("AudioDaTrascrivere-$scala")
    }

    @Test
    fun `F-ACQ-06 mentre lo si chiede il comando è spento`() {
        mostra(contenuto(null), { StatoAscolto() }, azione = StatoAzione(inCorso = true))
        compose.onNodeWithText("Trascrivi").assertIsNotEnabled()
        compose.onNode(hasContentDescription("Ascolta")).assertIsEnabled()
    }

    @Test
    fun `F-ACQ-06 un audio troppo lungo si ascolta ma non si riprova`() {
        val lungo = contenuto(battute) {
            copy(stato = StatoContenuto.errore, elaborazione = Elaborazione(false, null, null, ErroreElaborazione.audio_troppo_lungo))
        }
        mostra(lungo, { StatoAscolto() })
        compose.onNodeWithText("Dura più di 60 minuti", substring = true).assertExists()
        compose.onNode(hasText("Riprova")).assertDoesNotExist()
        compose.onNode(hasContentDescription("Ascolta")).assertExists()
    }

    @Test
    fun `F-ACQ-06 una trascrizione lunga si mostra un pezzo per volta`() {
        val tante = List(250) { Battuta(it * 10, "Battuta $it") }
        compose.mostra(scala) {
            Column(Modifier.verticalScroll(rememberScrollState())) { TrascrizioneContenuto(Letto(Trascrizione(2_500, tante)), {}, StatoAscolto(), false) {} }
        }
        fun righe() = compose.onAllNodes(hasContentDescription(": Battuta", substring = true)).fetchSemanticsNodes().size
        assertEquals(100, righe())
        compose.onNodeWithText("Mostra altre").performScrollTo().performClick()
        assertEquals(200, righe())
        compose.onNodeWithText("Mostra altre").performScrollTo().performClick()
        assertEquals(250, righe())
        compose.onNodeWithText("Mostra altre").assertDoesNotExist()
    }

    @Test
    fun `i tempi si scrivono e si leggono`() {
        assertEquals(listOf("0:00", "2:05", "1:02:05"), listOf(0, 125, 3_725).map(::tempo))
        assertEquals(
            listOf("0 secondi", "1 secondo", "2 minuti e 5 secondi", "1 ora", "1 ora, 2 minuti e 5 secondi"),
            listOf(0, 1, 125, 3_600, 3_725).map(::tempoLetto),
        )
        compose.verifica(scala) { LettoreContenuto(StatoAscolto(), contenuto(battute).documento!!, azioni) }
    }
}
