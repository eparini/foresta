package app.foresta.famiglia

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.Conteggi
import app.foresta.dati.BriefingLetto
import app.foresta.dati.Dati
import app.foresta.dati.ErroreForesta
import app.foresta.dati.FiltroContenuti
import app.foresta.dati.Lettura
import app.foresta.famiglia.BackendFinto.Companion.membro
import app.foresta.famiglia.archivio.ArchivioContenuto
import app.foresta.famiglia.archivio.ArchivioNovitaContenuto
import app.foresta.famiglia.archivio.FiltriRicerca
import app.foresta.famiglia.archivio.Raccolta
import app.foresta.famiglia.archivio.RicercaContenuto
import app.foresta.famiglia.archivio.SezioneContenuto
import app.foresta.famiglia.archivio.VersoArchivio
import app.foresta.famiglia.calendario.AzioniCalendario
import app.foresta.famiglia.calendario.CalendarioContenuto
import app.foresta.famiglia.calendario.ScelteCalendario
import app.foresta.famiglia.calendario.VersoCalendario
import app.foresta.famiglia.calendario.Vista
import app.foresta.famiglia.comuni.Barra
import app.foresta.famiglia.comuni.Letto
import app.foresta.famiglia.comuni.Scheda
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.contenuti.CestinoContenuto
import app.foresta.famiglia.contenuti.StatoElenco
import app.foresta.famiglia.nucleo.HomeContenuto
import app.foresta.famiglia.nucleo.VersoHome
import app.foresta.famiglia.pagamenti.AzioniPagamenti
import app.foresta.famiglia.pagamenti.PagamentiContenuto
import app.foresta.famiglia.pagamenti.SceltePagamenti
import app.foresta.famiglia.pagamenti.VersoPagamenti
import app.foresta.famiglia.pagamenti.VistaPagamenti
import app.foresta.famiglia.proposte.VersoProposte
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config

/** Ciò che si vede senza scorrere, su un telefono comune: 360 × 740 dp. Le altre prove delle schermate le guardano intere. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(qualifiers = "w360dp-h740dp-mdpi")
class AvvisoInVistaTest(private val scala: Float) {
    @get:Rule
    val compose = createComposeRule()

    private val oggi = LocalDate.of(2026, 12, 23)
    private val giulia = membro('G', "Giulia", Colore.petalo)
    private val finto = BackendFinto().also { it.close() }.conFamiglia(giulia, membro('S', "Sara", Colore.sole), membro('L', "Luca", Colore.petalo))
    private val rete = ErroreForesta.ReteAssente(IOException())
    private val dati = Dati(finto.io, finto.famiglia, Conteggi(mapOf("area-casa" to 1), mapOf(giulia.id to 1), 2, 1, 1), Instant.parse("2026-12-23T09:00:00Z"))
    private val vecchia = Lettura(dati, errore = rete)
    /** Senza rete da poco: nessuno ha ancora provato a rileggere la famiglia. */
    private val nonRiletta = Lettura(dati)
    private val manca = StatoElenco(FiltroContenuti(), null, errore = rete)
    private val nessuna = VersoProposte({}, {}, null)

    /** Quanto basta a spingere giù ciò che sta sotto i filtri. */
    private val molteAree = dati.famiglia!!.run {
        copy(aree = aree + (1..9).map { aree.first().copy(id = "area-$it", nome = "Area inventata $it") })
    }.let { vecchia.copy(dati = dati.copy(famiglia = it)) }

    @Composable
    private fun Archivio(lettura: Lettura) = ArchivioContenuto(lettura, manca, VersoArchivio({}, {}, {}, {}, {}, {}, {}, {}), {}, {})

    @Composable
    private fun Sezione(raccolta: Raccolta, lettura: Lettura = vecchia) = SezioneContenuto(raccolta, lettura, manca, "", { _, _ -> }, {}, {}, {}, {}, {}, {})

    @Composable
    private fun Calendario(vista: Vista) = CalendarioContenuto(
        vecchia, ScelteCalendario(vista, oggi, oggi), Letto(errore = rete), AzioniCalendario({}, {}, {}, {}, {}, {}, {}), VersoCalendario({ _, _ -> }, {}, {}),
    )

    @Composable
    private fun Pagamenti(vista: VistaPagamenti) = PagamentiContenuto(
        vecchia, SceltePagamenti(vista, YearMonth.from(oggi)), Letto(errore = rete), AzioniPagamenti({}, {}, {}, {}, {}, {}), {}, VersoPagamenti({}, {}, nessuna),
    ) {}

    @Composable
    private fun Casa(lettura: Lettura) = HomeContenuto(
        lettura, Letto<BriefingLetto>(errore = rete), null, StatoAzione(), VersoHome({}, {}, {}, {}, {}, {}, nessuna, {}, {}, {}), { _, _ -> }, {}, oggi,
    ) {}

    private val schermate: Map<String, @Composable () -> Unit> = mapOf(
        "Home" to { Casa(vecchia) },
        "Home da soli" to { Casa(vecchia.copy(dati = dati.copy(famiglia = dati.famiglia!!.copy(membri = dati.famiglia!!.membri.take(1))))) },
        "Calendario, mese" to { Calendario(Vista.MESE) },
        "Calendario, agenda" to { Calendario(Vista.AGENDA) },
        "Da pagare" to { Pagamenti(VistaPagamenti.DA_PAGARE) },
        "Pagati" to { Pagamenti(VistaPagamenti.PAGATI) },
        "Spese" to { Pagamenti(VistaPagamenti.SPESE) },
        "Archivio" to { Archivio(vecchia) },
        "Archivio, famiglia non riletta" to { Archivio(nonRiletta) },
        "Novità" to { ArchivioNovitaContenuto(vecchia, manca.copy(filtro = FiltroContenuti(autoreId = giulia.id, aggiuntiDal = oggi)), oggi, {}, {}, {}, {}) },
        "Persona" to { Sezione(Raccolta.Persona(giulia.id)) },
        "Persona con molte aree" to { Sezione(Raccolta.Persona(giulia.id), molteAree) },
        "Area" to { Sezione(Raccolta.DiArea("area-casa")) },
        "Note" to { Sezione(Raccolta.Note) },
        "Da verificare" to { Sezione(Raccolta.DaVerificare) },
        "Ricerca" to { RicercaContenuto(TextFieldState("luce"), FiltriRicerca(), vecchia, manca, {}, {}, {}, {}, {}) },
        "Cestino" to { CestinoContenuto(vecchia, manca, StatoAzione(), {}, {}, {}, {}, {}, {}) },
    )

    /** Tra le barre del telefono, e sopra quella dell'app: conta ciò che si vede appena aperta. */
    @Test
    fun `F-HOM-04 se si vede qualcosa di prima, un avviso si vede senza scorrere`() {
        var quale by mutableStateOf("Home")
        compose.mostra(scala) {
            Column(Modifier.padding(top = 24.dp, bottom = 48.dp)) {
                Box(Modifier.weight(1f)) { key(quale) { schermate.getValue(quale)() } }
                Barra(Scheda.HOME, {}, {})
            }
        }
        val senza = schermate.keys.filterNot {
            quale = it
            compose.waitForIdle()
            compose.onAllNodes(hasText("Sei offline", substring = true) or hasText("Non riesco a leggere i dati"), useUnmergedTree = true)
                .fetchSemanticsNodes().any { nodo -> nodo.boundsInRoot.height >= nodo.size.height - 1 } // Intero, non solo un pezzo.
        }
        assertEquals(emptyList<String>(), senza)
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "scala {0}")
        fun scale() = listOf(1f, 2f)
    }
}
