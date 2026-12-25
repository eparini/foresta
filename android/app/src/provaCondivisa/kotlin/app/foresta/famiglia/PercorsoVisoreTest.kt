package app.foresta.famiglia

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.foresta.dati.Turno
import app.foresta.design.TemaForesta
import app.foresta.famiglia.visore.ApriPagine
import app.foresta.famiglia.visore.ApriSulTelefono
import java.io.File
import kotlinx.coroutines.launch
import mockwebserver3.MockResponse
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Come [PercorsoArchivioTest], per il visore. Sull'emulatore il PDF è vero e lo legge il processo isolato. */
@RunWith(AndroidJUnit4::class)
class PercorsoVisoreTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()
    private val backend = BackendFinto().conFamiglia()
    private val visore get() = File(compose.activity.cacheDir, "visore")

    @After
    fun chiudi() = backend.close()

    private fun apri(): Dipendenze {
        val pagine: ApriPagine = if (conRobolectric) PagineFinte() else ApriSulTelefono(compose.activity.application)
        if (!conRobolectric) {
            val pdf = pdfInventato(3)
            backend.file = { MockResponse.Builder().body(Buffer().write(pdf)).build() }
        }
        val dipendenze = backend.segui(Dipendenze(
            backend.foresta(DepositoFinto("refresh")), GoogleFinto(), BozzeFinte(), compose.activity.application, pagine = pagine,
        ))
        compose.activity.mostraSempre { TemaForesta { Radice(dipendenze) } }
        aspetta(hasText("Ciao, Ema"))
        return dipendenze
    }

    private fun quanti(cerca: SemanticsMatcher) = compose.onAllNodes(cerca).fetchSemanticsNodes().size
    private fun aspetta(cerca: SemanticsMatcher) = compose.waitUntil(20_000) { quanti(cerca) > 0 }
    private fun tocca(cerca: SemanticsMatcher) {
        val comando = cerca and hasClickAction() and isEnabled()
        aspetta(comando)
        compose.onAllNodes(comando)[0].performClick()
    }

    @Test
    fun dalDettaglioAlVisoreEIndietro() { // F-SEZ-04
        backend.contenuti.aggiungi("Circolare della scuola")
        apri()
        tocca(hasText("Archivio"))
        tocca(hasText("Circolare della scuola"))
        tocca(hasText("Apri il PDF"))
        aspetta(hasText("Pagina 1 di 3"))
        aspetta(hasContentDescription("Pagina 1 di 3. ", substring = true) and !hasContentDescription("Attendi", substring = true))
        assertEquals(1, visore.fileDentro().size)
        tocca(hasContentDescription("Ingrandisci"))
        aspetta(hasContentDescription("Riduci"))
        tocca(hasContentDescription("Indietro"))
        aspetta(hasText("Apri il PDF"))
        compose.waitUntil(20_000) { visore.fileDentro().isEmpty() }
    }

    @Test
    fun dallaFonteAllaPaginaGiusta() { // F-CHA-02
        val id = backend.contenuti.aggiungi("Circolare della scuola").id
        val dipendenze = apri()
        val mio: Turno = dipendenze.foresta.turno
        dipendenze.verso.value = Verso.Contenuto(mio, id, pagina = 2)
        aspetta(hasText("Pagina 2 di 3"))
        // Indietro si torna al dettaglio, che non riapre il visore.
        tocca(hasContentDescription("Indietro"))
        aspetta(hasText("Cosa ho letto"))
        compose.waitForIdle()
        assertEquals(0, quanti(hasText("Pagina 2 di 3")))
    }

    @Test
    fun chiEsceNonLasciaIlFile() { // F-SEZ-04
        backend.contenuti.aggiungi("Circolare della scuola")
        val dipendenze = apri()
        tocca(hasText("Archivio"))
        tocca(hasText("Circolare della scuola"))
        tocca(hasText("Apri il PDF"))
        aspetta(hasText("Pagina 1 di 3"))
        dipendenze.operazioni.ambito.launch { dipendenze.foresta.esci(dipendenze.foresta.turno) }
        aspetta(hasText("Accedi con Google"))
        compose.waitUntil(20_000) { visore.fileDentro().isEmpty() }
    }
}
