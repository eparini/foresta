package app.foresta.famiglia

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.foresta.dati.Utente
import app.foresta.famiglia.BackendFinto.Companion.ulid
import app.foresta.famiglia.caricamento.MotivoFerma
import app.foresta.famiglia.caricamento.ScansioneFerma
import app.foresta.famiglia.registrazione.AzioniRegistra
import app.foresta.famiglia.registrazione.Fase
import app.foresta.famiglia.registrazione.FinestraNotifiche
import app.foresta.famiglia.registrazione.Interruzione
import app.foresta.famiglia.registrazione.NonRegistrata
import app.foresta.famiglia.registrazione.NotaInCorso
import app.foresta.famiglia.registrazione.NoteVocali
import app.foresta.famiglia.registrazione.PermessoMicrofono
import app.foresta.famiglia.registrazione.RegistraContenuto
import app.foresta.famiglia.registrazione.RigaSegno
import app.foresta.famiglia.registrazione.segno
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config

/** F-ACQ-06: la schermata `Registra`, con testo normale e doppio. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp")
class SchermateRegistraTest(private val scala: Float) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "testo {0}")
        fun scale() = listOf(1f, 2f)
    }

    @get:Rule
    val compose = createComposeRule()
    private val fatto = mutableListOf<String>()
    private val azioni = AzioniRegistra(
        { fatto += "tocca" }, { fatto += "salva" }, { fatto += "butta" }, { fatto += "impostazioni" },
        { fatto += "salva ${it.motivo}" }, { fatto += "butta ${it.motivo}" },
    )
    private val voce = List(NoteVocali.BARRE - 8) { (it * 7 % 10) / 10f }
    private var nota by mutableStateOf<NotaInCorso?>(null)
    private var errore by mutableStateOf<NonRegistrata?>(null)
    private var permesso by mutableStateOf(PermessoMicrofono.DATO)

    private fun mostra(ferme: List<ScansioneFerma> = emptyList()) =
        compose.verifica(scala) { RegistraContenuto(nota, errore, permesso, ferme, { fatto += "indietro" }, azioni) }

    private fun c(testo: String) = compose.onNode(hasText(testo, substring = true)).assertExists()
    private fun tocca(testo: String) = compose.onNode(hasText(testo) and hasClickAction()).performClick()

    @Test
    fun `mentre si registra`() {
        nota = NotaInCorso(durata = 42_900, livelli = voce)
        mostra()
        c("0:42")
        c("Ti ascolto")
        compose.onNode(hasContentDescription("42 secondi")).assertExists()
        compose.fotografa("R-Registra-$scala")
        compose.onNode(hasContentDescription("Pausa")).performClick()
        tocca("Salva")
        // C'è già qualcosa: si chiede.
        tocca("Butta via")
        assertEquals(listOf("tocca", "salva"), fatto)
        c("quello che hai detto si perde")
        compose.fotografa("R-Butta-$scala")
        compose.onNode(hasText("Butta via") and hasAnyAncestor(isDialog())).performClick()
        assertEquals("butta", fatto.last())
        // Appena cominciata non c'è nulla da perdere.
        nota = NotaInCorso(durata = 900)
        tocca("Butta via")
        assertEquals(4, fatto.size)
    }

    @Test
    fun `prima della prima si dice a che serve la notifica`() {
        compose.verifica(scala) { FinestraNotifiche({ fatto += "continua" }, { fatto += "non ora" }) { fatto += "chiudi" } }
        c("una notifica ti ricorda che il microfono è acceso")
        c("quando passi a un’altra app mi metto in pausa")
        compose.fotografa("R-Avviso-$scala")
        tocca("Continua")
        tocca("Non ora")
        assertEquals(listOf("continua", "non ora"), fatto)
    }

    @Test
    fun `il segno nelle altre schermate dice com'è la nota`() {
        var segno by mutableStateOf(NotaInCorso().segno)
        compose.verifica(scala) { Column { segno?.let { RigaSegno(it) { fatto += "torna" } } } }
        compose.fotografa("R-Segno-$scala")
        tocca("Sto registrando una nota vocale")
        assertEquals("torna", fatto.single())
        segno = NotaInCorso(Fase.PAUSA, interruzione = Interruzione.NASCOSTA).segno
        c("Nota vocale in pausa")
        segno = NotaInCorso(Fase.FINITA, interruzione = Interruzione.LIMITE).segno
        c("Nota vocale da salvare")
        assertEquals("l'ha messa in pausa la persona", null, NotaInCorso(Fase.PAUSA).segno)
    }

    @Test
    fun `in pausa, e quando si ferma da sola`() {
        nota = NotaInCorso(Fase.PAUSA, 3_595_000 - 1, voce)
        mostra()
        c("59:54")
        c("In pausa")
        compose.onNode(hasContentDescription("Riprendi")).assertExists()
        compose.fotografa("R-Pausa-$scala")
    }

    @Test
    fun `ogni interruzione dice che cosa si può fare`() {
        nota = NotaInCorso(durata = 56 * 60_000L)
        mostra()
        c("Restano meno di 5 minuti")
        nota = nota!!.copy(durata = NoteVocali.LIMITE - 30_000)
        c("Resta meno di un minuto")
        nota = nota!!.copy(fase = Fase.PAUSA, interruzione = Interruzione.MICROFONO_OCCUPATO)
        c("tocca per riprendere")
        compose.onNode(hasText("Apri le impostazioni")).assertDoesNotExist()
        nota = nota!!.copy(interruzione = Interruzione.DETTATURA)
        c("mentre detti il microfono serve lì")
        nota = nota!!.copy(interruzione = Interruzione.NASCOSTA)
        c("eri in un’altra app, e senza la notifica lì non continuo")
        compose.fotografa("R-Nascosta-$scala")
        compose.onNode(hasText("Apri le impostazioni")).performScrollTo().performClick()
        assertEquals("impostazioni", fatto.last())
        mapOf(Interruzione.LIMITE to "al massimo 60 minuti", Interruzione.SPAZIO to "Lo spazio sul telefono è finito", Interruzione.GUASTO to "si è interrotta").forEach { (perche, testo) ->
            nota = nota!!.copy(fase = Fase.FINITA, interruzione = perche)
            c(testo)
            compose.onNode(hasContentDescription("Riprendi")).assertDoesNotExist()
            compose.onNode(hasText("Salva") and hasClickAction()).assertExists()
        }
        compose.fotografa("R-Guasto-$scala")
    }

    @Test
    @Config(qualifiers = "w360dp-h2000dp")
    fun `senza una nota si dice perché, e quelle rimaste si salvano o si buttano`() {
        val ferma = ScansioneFerma(File("inventato.ogg"), "Nota vocale 2026-12-24 10.00.ogg", Utente(ulid('U'), ulid('F')))
        permesso = PermessoMicrofono.NEGATO_PER_SEMPRE
        mostra(listOf(ferma))
        c("mi serve il microfono")
        compose.fotografa("R-Permesso-$scala")
        compose.onNode(hasText("Apri le impostazioni")).performScrollTo().performClick()
        compose.onNode(hasText("Salva")).performScrollTo().performClick()
        compose.onNode(hasText("Butta via")).performScrollTo().performClick()
        assertEquals(listOf("impostazioni", "salva ${MotivoFerma.INTERROTTA}"), fatto)
        compose.onNode(hasText("Butta via") and hasAnyAncestor(isDialog())).performClick()
        assertEquals("butta ${MotivoFerma.INTERROTTA}", fatto.last())
        permesso = PermessoMicrofono.DATO
        c("Tocca e parla")
        compose.onNode(hasText("Apri le impostazioni")).assertDoesNotExist()
        mapOf(NonRegistrata.MICROFONO to "Il microfono non si apre", NonRegistrata.SPAZIO to "Fai posto e riprova", NonRegistrata.VUOTA to "Non ho sentito nulla").forEach { (perche, testo) ->
            errore = perche
            c(testo)
        }
    }
}
