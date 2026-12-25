package app.foresta.famiglia

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import app.foresta.dati.ErroreForesta
import app.foresta.dati.ListaVista
import app.foresta.dati.Mancanti
import app.foresta.dati.Scarto
import app.foresta.dati.StatoListe
import app.foresta.dati.VoceVista
import app.foresta.famiglia.liste.AzioniListe
import app.foresta.famiglia.liste.Dettate
import app.foresta.famiglia.liste.ListeContenuto
import app.foresta.famiglia.liste.StatoSchermoListe
import java.io.IOException
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(qualifiers = "w390dp-h1800dp-mdpi")
class SchermateListeTest(private val scala: Float) {
    @get:Rule
    val compose = createComposeRule()

    /** Come `design/anteprime/Liste.png`. */
    private val spesa = ListaVista(
        "lista-spesa",
        "Spesa",
        listOf("Latte" to "2 litri", "Pane" to null, "Mele" to "1 kg", "Pasta" to "3 pacchi", "Panettone" to "2").map { (t, q) -> VoceVista(t, t, q, false) } +
            listOf("Uova" to "6", "Detersivo piatti" to null).map { (t, q) -> VoceVista(t, t, q, true) },
    )
    private val farmacia = ListaVista("lista-farmacia", "Farmacia", emptyList())
    private val fatte = mutableListOf<String>()
    private val testo = TextFieldState()
    private var riesce = true
    private var stato by mutableStateOf(con(spesa))

    private fun con(lista: ListaVista, errore: ErroreForesta? = null, inAttesa: Int = 0) = StatoSchermoListe(
        StatoListe(listOf(lista, if (lista.id == farmacia.id) spesa else farmacia), Instant.parse("2026-12-25T13:20:00Z"), inAttesa),
        lista,
        errore = errore,
        inCorso = false,
    )

    private fun mostra(iniziale: StatoSchermoListe = stato) {
        stato = iniziale
        compose.verifica(scala) {
            ListeContenuto(
                stato,
                testo,
                AzioniListe(
                    apri = { fatte += "apri $it" },
                    vediLeAltre = { fatte += "altre" },
                    aggiungi = {
                        assertEquals(stato.aperta, it)
                        fatte += "aggiungi ${testo.text}"
                        testo.edit { replace(0, length, "") }
                        true
                    },
                    spunta = { _, v, si ->
                        fatte += "spunta ${v.testo} $si"
                        val altre = stato.aperta!!.voci - v
                        stato = con(stato.aperta!!.copy(voci = altre.filter { !it.spuntata } + v.copy(spuntata = si) + altre.filter { it.spuntata }))
                    },
                    correggi = { l, v, t, q, chiudi -> fatte += "correggi in ${l.nome} ${v.testo}/${v.quantita}: $t/$q"; if (riesce) chiudi() },
                    aggiungiComeNuova = { l, t, q, chiudi -> fatte += "nuova in ${l.nome} $t/$q"; chiudi() },
                    elimina = { l, v -> fatte += "elimina in ${l.nome} ${v.testo}" },
                    togliSpuntate = { fatte += "togli in ${it.nome}" },
                    crea = { n, chiudi -> fatte += "crea $n"; chiudi() },
                    rinomina = { l, n, chiudi -> fatte += "rinomina ${l.nome} $n"; chiudi() },
                    eliminaLista = { fatte += "elimina lista ${it.nome}" },
                    rileggi = { fatte += "rileggi" },
                    letto = { fatte += "letto" },
                    dettate = { d, _ -> fatte += "dettate $d" },
                    avvisa = {},
                    chiudiPerse = { fatte += "viste" },
                    eliminaIlleggibili = { fatte += "elimina illeggibili" },
                    parla = { fatte += "parla ${it.nome}" },
                ),
            )
        }
    }

    private fun c(testo: String) = compose.onAllNodes(hasText(testo, substring = true)).onFirst().assertExists()
    private fun comando(testo: String) = compose.onNode((hasText(testo) or hasContentDescription(testo)) and hasClickAction() and !isToggleable())
    private fun campo(etichetta: String) = compose.onNode(hasSetTextAction() and hasText(etichetta))
    private fun stato(testo: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, testo)

    @Test
    fun `F-LIS-02 voci con quantità, spuntate in fondo, lette come un elemento solo`() {
        mostra()
        compose.fotografa("Liste-$scala")
        c("Spesa")
        compose.onNode(hasText("Latte") and hasText("2 litri") and isToggleable() and stato("Da prendere")).performClick()
        assertEquals(listOf("spunta Latte true"), fatte)
        comando("Modifica Pane").assertExists()
        comando("Nuova lista").assertExists()
        comando("Parla").performClick()
        assertEquals("parla Spesa", fatte.last())
    }

    @Test
    fun `una voce spuntata lascia al suo posto la successiva, e si dice`() {
        mostra()
        val prima = compose.onNode(hasText("Latte") and isToggleable())
        val id = prima.fetchSemanticsNode().id
        val dove = prima.getUnclippedBoundsInRoot().top
        prima.performClick()
        val pane = compose.onNode(hasText("Pane") and isToggleable())
        assertEquals("il fuoco di TalkBack segue il nodo: è lo stesso", id, pane.fetchSemanticsNode().id)
        assertEquals("e non scorre", dove, pane.getUnclippedBoundsInRoot().top)
        val detto = compose.onNode(hasContentDescription("Preso: Latte")).fetchSemanticsNode()
        assertTrue(SemanticsProperties.LiveRegion in detto.config)
    }

    @Test
    fun `F-LIS-03 si aggiunge dalla tastiera, che resta aperta`() {
        mostra()
        val campo = compose.onNode(hasSetTextAction())
        listOf("Farina", "Zucchero").forEach {
            campo.performTextInput(it)
            campo.performImeAction()
        }
        assertEquals(listOf("aggiungi Farina", "aggiungi Zucchero"), fatte)
        assertTrue(campo.fetchSemanticsNode().config[SemanticsProperties.Focused])
        campo.performTextInput("Sale")
        comando("Aggiungi").performClick()
        assertEquals("aggiungi Sale", fatte.last())
    }

    @Test
    fun `si corregge e si elimina una voce`() {
        mostra()
        comando("Modifica Latte").performClick()
        compose.waitForIdle()
        c("Modifica voce")
        campo("Quantità").performTextReplacement("3 litri")
        // Nel frattempo Sara cambia il testo: ciò che si manda dice da dove si è partiti.
        stato = con(spesa.copy(voci = spesa.voci.map { if (it.testo == "Latte") it.copy(testo = "Latte intero") else it }))
        compose.waitForIdle()
        comando("Salva").performClick()
        assertEquals(listOf("correggi in Spesa Latte/2 litri: Latte/3 litri"), fatte)
        comando("Modifica Pane").performClick()
        campo("Voce").performTextReplacement("x".repeat(201))
        comando("Salva").assertIsNotEnabled()
        c("Al massimo 200 caratteri")
        comando("Elimina voce").performClick()
        assertEquals("elimina in Spesa Pane", fatte.last())
    }

    @Test
    fun `F-LIS-01 una lista si crea, si rinomina e si elimina dopo una conferma`() {
        mostra(con(farmacia))
        compose.fotografa("ListeVuota-$scala")
        c("Qui non c’è ancora niente")
        comando("Nuova lista").performClick()
        comando("Crea").assertIsNotEnabled()
        campo("Nome").performTextInput("Ferramenta")
        comando("Crea").performClick()
        comando("Modifica lista").performClick()
        campo("Nome").performTextReplacement("Farmacia nuova")
        comando("Salva").performClick()
        comando("Modifica lista").performClick()
        comando("Elimina lista").performClick()
        c("Eliminare «Farmacia»?")
        comando("Elimina").performClick()
        assertEquals(listOf("crea Ferramenta", "rinomina Farmacia Farmacia nuova", "elimina lista Farmacia"), fatte)
    }

    @Test
    fun `F-LIS-05 senza rete si vede da quando, e che cosa aspetta`() {
        mostra(con(spesa, ErroreForesta.ReteAssente(IOException()), inAttesa = 2))
        compose.fotografa("ListeOffline-$scala")
        c("Sei offline")
        c("2 modifiche partono appena torna la connessione")
    }

    @Test
    fun `F-LIS-05 ciò che il server ha rimandato si dice senza parlare di errori`() {
        mostra(con(spesa, inAttesa = 2).copy(rimandate = true))
        c("2 modifiche in attesa: partono da sole tra poco")
        stato = con(spesa, inAttesa = 2)
        compose.waitForIdle()
        compose.onNodeWithText("2 modifiche in attesa: partono da sole tra poco").assertDoesNotExist()
    }

    @Test
    fun `senza liste e senza dati`() {
        mostra(StatoSchermoListe(StatoListe(emptyList()), inCorso = false))
        c("Non c’è nessuna lista")
        stato = StatoSchermoListe(errore = ErroreForesta.ReteAssente(IOException()), inCorso = false)
        compose.waitForIdle()
        comando("Riprova").performClick()
        assertEquals(listOf("rileggi"), fatte)
    }

    @Test
    fun `F-CHA-05 la lista chiesta che non c'è si cerca, si dice, e non se ne propone un'altra per scrivere`() {
        val manca = con(spesa).copy(aperta = null, cercata = true)
        fun senzaCampo() {
            compose.waitForIdle()
            compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
            compose.onAllNodes(hasText("Latte")).assertCountEquals(0)
        }
        mostra(manca.copy(inCorso = true))
        c("La cerco")
        senzaCampo()
        stato = manca.copy(errore = ErroreForesta.ReteAssente(IOException()))
        senzaCampo()
        compose.fotografa("ListaCercataOffline-$scala")
        comando("Riprova").performClick()
        stato = manca
        c("Questa lista non c’è più")
        senzaCampo()
        stato = manca.let { it.copy(dati = it.dati.copy(bloccate = true)) }
        c("per ora puoi solo guardare le liste")
        senzaCampo()
        stato = manca
        compose.fotografa("ListaSparita-$scala")
        comando("Vedi le altre liste").performClick()
        assertEquals(listOf("rileggi", "altre"), fatte)
    }

    @Test
    fun `F-LIS-03 le cose dette si correggono o si tolgono`() {
        mostra(con(spesa).copy(dettate = Dettate("lista-farmacia", "Farmacia", listOf("Sale", "Pepe", "Uova"))))
        c("Nella lista «Farmacia»")
        campo("Voce 1").performTextReplacement("Sale e pepe")
        comando("Togli Pepe").performClick()
        comando("Aggiungi 2 voci").performClick()
        assertEquals(listOf("dettate [Sale e pepe, Uova]"), fatte)
    }

    @Test
    fun `ciò che non è arrivato si dice con le sue voci`() {
        mostra(con(spesa).let { it.copy(dati = it.dati.copy(scarti = listOf(Scarto(Scarto.Motivo.LISTA_PIENA, "Spesa", listOf("Pane", "Uova"))))) })
        c("«Spesa» ha già 300 voci, il massimo.")
        c("Non ho aggiunto: Pane, Uova")
        comando("Chiudi").performClick()
        assertEquals(listOf("letto"), fatte)
    }

    @Test
    fun `quantità e nomi lunghi non si tagliano`() {
        val lunga = spesa.copy(
            nome = "Cose da prendere per la cena di Capodanno dai nonni",
            voci = listOf(VoceVista("a", "Formaggio stagionato da grattugiare per la pasta al forno", "due pezzi da mezzo chilo, non di meno", false)) + spesa.voci,
        )
        mostra(con(lunga))
        compose.fotografa("ListeLunga-$scala")
    }

    private fun nonCe(testo: String) = compose.onAllNodes(hasText(testo, substring = true)).assertCountEquals(0)

    /** Un altro ha eliminato Farmacia: si vede Spesa. */
    private fun farmaciaSparisce() {
        stato = con(spesa).let { it.copy(dati = it.dati.copy(liste = listOf(spesa), scarti = listOf(Scarto(Scarto.Motivo.LISTA_ELIMINATA, "Farmacia", emptyList())))) }
        compose.waitForIdle()
        c("«Farmacia» è stata eliminata da qualcun altro.")
        comando("Chiudi").performClick()
        stato = stato.copy(dati = stato.dati.copy(scarti = emptyList()))
        compose.waitForIdle()
    }

    @Test
    fun `le finestre restano della lista su cui si sono aperte, e con lei si chiudono`() {
        val piena = farmacia.copy(voci = listOf(VoceVista("Latte", "Cerotti", null, false)))

        // Anche se chi l'ha eliminata la rimette, la finestra non ricompare da sola.
        fun torna() {
            stato = con(piena)
            compose.waitForIdle()
            compose.onAllNodes(isDialog()).assertCountEquals(0)
        }
        mostra(con(piena))
        comando("Modifica lista").performClick()
        comando("Elimina lista").performClick()
        c("Eliminare «Farmacia»?")
        farmaciaSparisce()
        nonCe("Eliminare «")
        torna()
        comando("Modifica lista").performClick()
        campo("Nome").performTextReplacement("Medicine")
        farmaciaSparisce()
        nonCe("Medicine")
        // Le due voci hanno lo stesso identificativo: conta anche la lista.
        torna()
        comando("Modifica Cerotti").performClick()
        c("Modifica voce")
        farmaciaSparisce()
        nonCe("Modifica voce")
        assertEquals(listOf("letto", "letto", "letto"), fatte)
        torna()
        // Se si guarda un'altra lista ma la sua c'è ancora, la finestra non cambia.
        comando("Modifica lista").performClick()
        stato = con(spesa).let { it.copy(dati = it.dati.copy(liste = listOf(spesa, piena))) }
        compose.waitForIdle()
        comando("Elimina lista").performClick()
        c("Eliminare «Farmacia»?")
        comando("Elimina").performClick()
        assertEquals("elimina lista Farmacia", fatte.last())
    }

    @Test
    fun `F-LIS-07 una voce eliminata mentre la si corregge non fa perdere ciò che si è scritto`() {
        mostra()
        comando("Modifica Latte").performClick()
        campo("Voce").performTextReplacement("Latte intero")
        stato = con(spesa.copy(voci = spesa.voci.drop(1)))
        compose.waitForIdle()
        c("Qualcuno ha appena eliminato questa voce.")
        comando("Elimina voce").assertDoesNotExist()
        compose.fotografa("ListeVoceSparita-$scala")
        comando("Aggiungi come nuova").performClick()
        assertEquals(listOf("nuova in Spesa Latte intero/2 litri"), fatte)
        nonCe("Modifica voce")
    }

    @Test
    fun `una finestra che non riesce a salvare resta, e lo dice`() {
        riesce = false
        mostra()
        comando("Modifica Latte").performClick()
        campo("Voce").performTextReplacement("Latte intero")
        comando("Salva").performClick()
        stato = stato.copy(avviso = R.string.lista_non_salvata)
        compose.waitForIdle()
        c("Il telefono non riesce a salvarlo")
        campo("Voce").assertTextContains("Latte intero")
    }

    @Test
    fun `le modifiche perse e quelle che non si aprono si dicono senza nomi`() {
        mostra(con(spesa).let { it.copy(dati = it.dati.copy(mancanti = Mancanti(persi = true, illeggibili = true))) })
        compose.fotografa("ListePerse-$scala")
        c("sono andate perse")
        comando("Chiudi").performClick()
        comando("Elimina").performClick()
        c("Eliminare queste modifiche?")
        compose.onNode(hasText("Elimina") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        assertEquals(listOf("viste", "elimina illeggibili"), fatte)
    }

    @Test
    fun `finché le modifiche rimaste non si aprono si può solo guardare, senza proporre di eliminarle`() {
        mostra(con(spesa).let { it.copy(dati = it.dati.copy(bloccate = true)) })
        compose.fotografa("ListeBloccate-$scala")
        c("per ora puoi solo guardare le liste")
        comando("Elimina").assertDoesNotExist()
        stato = stato.copy(dati = stato.dati.copy(mancanti = Mancanti(illeggibili = true)))
        compose.waitForIdle()
        nonCe("per ora puoi solo guardare le liste")
        comando("Elimina").assertExists()
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun scale() = listOf(1f, 2f)
    }
}
