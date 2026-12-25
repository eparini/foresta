package app.foresta.famiglia

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.foresta.contratto.models.Autore
import app.foresta.contratto.models.Categoria
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.StatoEvento
import app.foresta.contratto.models.StatoPagamento
import app.foresta.contratto.models.TipoDocumento
import app.foresta.design.TemaForesta
import app.foresta.famiglia.BackendFinto.Companion.membro
import app.foresta.famiglia.comuni.giornoIntero
import app.foresta.famiglia.comuni.oggiARoma
import java.io.File
import java.time.Clock
import java.time.LocalDate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Come [PercorsoArchivioTest], per calendario e pagamenti. */
@RunWith(AndroidJUnit4::class)
class PercorsoTempoEDenaroTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()
    private val backend = BackendFinto()
    private val voci get() = backend.voci
    private val giulia = membro('G', "Giulia", Colore.petalo)
    private val oggi = oggiARoma(Clock.systemUTC())

    @After
    fun chiudi() = backend.close()

    private fun apri(scala: Float = 1f) {
        val dipendenze = backend.segui(Dipendenze(backend.foresta(DepositoFinto("refresh")), GoogleFinto(), BozzeFinte(), compose.activity.application))
        compose.activity.mostraSempre {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scala)) {
                TemaForesta { Radice(dipendenze) }
            }
        }
        aspetta(hasText("Ciao, Ema"))
    }

    private fun quanti(cerca: SemanticsMatcher) = compose.onAllNodes(cerca).fetchSemanticsNodes().size
    private fun aspetta(cerca: SemanticsMatcher) = compose.waitUntil(LIMITE) { quanti(cerca) > 0 }
    private fun sparisce(cerca: SemanticsMatcher) = compose.waitUntil(LIMITE) { quanti(cerca) == 0 }

    /** Una riga con più parti ha una descrizione sola, che comincia dal titolo. */
    private fun riga(testo: String) = hasText(testo) or hasContentDescription(testo, substring = true)

    private fun cerca(cosa: SemanticsMatcher) = compose.waitUntil(LIMITE) {
        if (quanti(cosa) == 0 && quanti(hasScrollToNodeAction()) > 0) {
            val _ = runCatching { compose.onAllNodes(hasScrollToNodeAction())[0].performScrollToNode(cosa) }
        }
        quanti(cosa) > 0
    }

    private fun tocca(testo: String) {
        val cosa = riga(testo) and hasClickAction() and isEnabled()
        cerca(cosa)
        val nodo = compose.onAllNodes(cosa)[0]
        val _ = runCatching { nodo.performScrollTo() }
        nodo.performClick()
    }

    private fun scrivi(etichetta: String, testo: String) {
        val campo = hasText(etichetta) and hasSetTextAction()
        cerca(campo)
        compose.onNode(campo).performTextClearance()
        compose.onNode(campo).performTextInput(testo)
    }

    private fun fotografa(nome: String) {
        compose.waitForIdle()
        val immagine = compose.onRoot().captureToImage().asAndroidBitmap()
        File(cartellaSchermate(compose.activity), "$nome.png").outputStream().use { immagine.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun unEventoSiCreaSiCambiaSiEliminaESiRiprende() { // F-CAL-01, F-CAL-02, F-ELI-01
        backend.conFamiglia(giulia)
        apri()
        tocca("Calendario")
        tocca("Nuovo evento")
        scrivi("Titolo", "Saggio di danza")
        scrivi("Ora", "17.30")
        tocca("Giulia")
        tocca("Salva")
        cerca(riga("Saggio di danza"))
        fotografa("T-Calendario")
        val creato = voci.tuttiEventi.single()
        assertEquals(listOf("17:30", oggi, setOf(giulia.id)), listOf(creato.ora, creato.giorno, creato.personeIds))

        tocca("Saggio di danza")
        aspetta(hasText("Elimina evento"))
        fotografa("T-Evento")
        tocca("Modifica")
        scrivi("Ora", "18")
        tocca("Salva")
        aspetta(hasContentDescription("alle 18.00", substring = true))
        tocca("Elimina evento")
        aspetta(hasText("Annulla"))
        assertTrue(voci.evento(creato.id).eliminatoIl != null)
        sparisce(riga("Saggio di danza"))
        tocca("Annulla")
        cerca(riga("Saggio di danza"))
        assertNull(voci.evento(creato.id).eliminatoIl)
    }

    /** Un giorno del mese in corso che non è [tranne]. */
    private fun altroGiorno(tranne: LocalDate) = tranne.withDayOfMonth(if (tranne.dayOfMonth == 15) 16 else 15)
    private fun inGrande(giorno: LocalDate) = hasContentDescription(giornoIntero(giorno, oggi), substring = true) and hasContentDescription("alle", substring = true)

    @Test
    fun unEventoSpostatoMostraIlGiornoNuovo() { // F-CAL-02
        backend.conFamiglia(giulia)
        val evento = voci.aggiungiEvento("Dentista", oggi, "15:00")
        apri()
        tocca("Calendario")
        tocca("Dentista")
        aspetta(inGrande(oggi))
        // Dal modulo.
        tocca("Modifica")
        tocca("Giorno")
        val nuovo = altroGiorno(oggi)
        aspetta(hasText("Scegli"))
        compose.onNode(hasText(giornoIntero(nuovo, oggi), substring = true, ignoreCase = true) and hasClickAction()).performClick()
        tocca("Scegli")
        tocca("Salva")
        aspetta(inGrande(nuovo))
        assertEquals(nuovo, voci.evento(evento.id).giorno)
        assertEquals(0, quanti(inGrande(oggi)))
        tocca("Indietro")

        // Un altro membro lo rimette a oggi: l'elenco non lo sa ancora.
        tocca(giornoIntero(nuovo, oggi))
        cerca(riga("Dentista"))
        voci.cambiaEvento(evento.id) { copy(giorno = oggi) }
        tocca("Dentista")
        aspetta(inGrande(oggi))
        assertEquals(0, quanti(inGrande(nuovo)))
    }

    @Test
    fun nelDettaglioLaDecisioneDiUnAltroSiChiude() { // F-HOM-05
        backend.conFamiglia(giulia)
        val nota = backend.contenuti.aggiungi("Nota", Categoria.nota)
        val evento = voci.aggiungiEvento("Dentista", oggi, da = nota, stato = StatoEvento.confermato)
        val pagamento = voci.aggiungiPagamento("Bolletta", 8_430, oggi, da = nota, stato = StatoPagamento.da_pagare)
        apri()
        tocca("Calendario")
        cerca(riga("Dentista"))
        val diGiulia = voci.decisione(Autore(giulia.id, "Giulia"))
        fun chiude(titolo: String, detto: String, decide: () -> Unit) {
            tocca(titolo)
            aspetta(hasText("Scarta"))
            decide()
            tocca("Scarta")
            aspetta(hasText(detto))
            assertEquals(0, quanti(hasText("Apri")))
            tocca("Chiudi")
            sparisce(hasText(detto))
            tocca("Indietro")
        }
        // Un altro membro la rimette tra le proposte dopo che si è letto l'elenco, e poi decide per primo.
        voci.cambiaEvento(evento.id) { copy(stato = StatoEvento.proposto) }
        chiude("Dentista", "Giulia l’ha già aggiunto al calendario") {
            voci.cambiaEvento(evento.id) { copy(stato = StatoEvento.confermato, decisione = diGiulia) }
        }
        tocca("Archivio")
        tocca("Pagamenti e spese")
        cerca(riga("Bolletta"))
        voci.cambiaPagamento(pagamento.id) { copy(stato = StatoPagamento.proposto) }
        chiude("Bolletta", "Giulia l’ha già messo tra i pagamenti da fare") {
            voci.cambiaPagamento(pagamento.id) { copy(stato = StatoPagamento.da_pagare, decisione = diGiulia) }
        }
    }

    @Test
    fun dallaSezioneSiVedonoSoloISuoiPagamenti() { // F-SEZ-02, F-PAG-10
        backend.conFamiglia(giulia)
        voci.aggiungiPagamento("Luce", 8_430, oggi, area = "area-bollette")
        voci.aggiungiPagamento("Bollo", 21_460, oggi, area = "area-auto")
        apri()
        tocca("Archivio")
        tocca("Bollette")
        tocca("Pagamenti")
        aspetta(hasText("Solo Bollette"))
        cerca(riga("Luce"))
        assertEquals(0, quanti(riga("Bollo")))
    }

    @Test
    fun ilPagamentoNuovoParteDaCioCheSiGuarda() { // F-PAG-04
        backend.conFamiglia(giulia)
        apri()
        tocca("Archivio")
        tocca("Pagamenti e spese")
        tocca("Filtra")
        tocca("Giulia")
        tocca("Bollette")
        tocca("Nuovo pagamento")
        scrivi("Per che cosa", "Luce")
        scrivi("Importo", "84,30")
        tocca("Salva")
        cerca(riga("Luce"))
        assertEquals(setOf(giulia.id) to "area-bollette", voci.tuttiPagamenti.single().run { personeIds to areaId })
    }

    @Test
    fun unaRicevutaSiCollegaESiAnnullaPoiSiPaga() { // F-PAG-02, F-PAG-04, F-PAG-05, F-PAG-07, F-PAG-10
        backend.conFamiglia(giulia)
        val luce = voci.aggiungiPagamento("Bolletta della luce", 8_430, oggi.plusDays(3), "Energia inventata", area = "area-bollette")
        val ricevuta = backend.contenuti.aggiungi("Ricevuta luce") { copy(tipoDocumento = TipoDocumento.ricevuta) }
        val proposta = voci.aggiungiPagamento("Luce", 8_430, null, "Energia inventata", ricevuta, area = "area-bollette")
        apri()
        tocca("Archivio")
        tocca("Pagamenti e spese")
        cerca(riga("Bolletta della luce"))
        fotografa("T-Pagamenti")
        tocca("Collega")
        aspetta(hasText("Annulla"))
        assertEquals(StatoPagamento.pagato, voci.pagamento(luce.id).stato)
        assertEquals(ricevuta.id, voci.pagamento(luce.id).ricevuta!!.contenutoId)
        tocca("Annulla")
        cerca(hasText("Collega"))
        assertEquals(StatoPagamento.proposto, voci.pagamento(proposta.id).stato)
        assertEquals(StatoPagamento.da_pagare, voci.pagamento(luce.id).stato)

        tocca("Bolletta della luce")
        tocca("Segna pagato")
        aspetta(hasText("Torna da pagare"))
        fotografa("T-Pagamento")
        tocca("Indietro")
        tocca("Spese")
        cerca(hasText("Per area"))
        fotografa("T-Spese")
    }

    @Test
    fun laRicevutaSiSceglieTraIContenuti() { // F-PAG-05
        backend.conFamiglia(giulia)
        val luce = voci.aggiungiPagamento("Bolletta della luce", 8_430, oggi.minusDays(3), area = "area-bollette")
        val ricevuta = backend.contenuti.aggiungi("Ricevuta luce")
        backend.contenuti.aggiungi("Dentista", Categoria.nota)
        apri()
        tocca("Archivio")
        tocca("Pagamenti e spese")
        cerca(hasContentDescription("In ritardo", substring = true))
        tocca("Bolletta della luce")
        tocca("Collega la ricevuta")
        aspetta(riga("Dentista"))
        scrivi("Cerca tra i contenuti", "ricevuta")
        sparisce(riga("Dentista"))
        fotografa("T-Ricevuta")
        tocca("Ricevuta luce")
        aspetta(hasText("Scollega"))
        assertEquals(ricevuta.id, voci.pagamento(luce.id).ricevuta!!.contenutoId)
    }

    @Test
    fun conIlTestoRaddoppiatoSiArrivaOvunque() {
        backend.conFamiglia(giulia)
        voci.aggiungiEvento("Dentista", oggi, "15:00")
        voci.aggiungiPagamento("Bolletta della luce", 8_430, oggi, area = "area-bollette")
        apri(scala = 2f)
        tocca("Calendario")
        cerca(riga("Dentista"))
        fotografa("T-Calendario-200")
        tocca("Dentista")
        aspetta(hasText("Elimina evento"))
        fotografa("T-Evento-200")
        tocca("Indietro")
        tocca("Archivio")
        tocca("Pagamenti e spese")
        tocca("Nuovo pagamento")
        aspetta(hasText("Salva"))
        fotografa("T-NuovoPagamento-200")
    }
}
