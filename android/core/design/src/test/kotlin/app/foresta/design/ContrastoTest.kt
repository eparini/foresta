package app.foresta.design

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

/** DESIGN.md, sezione 8: contrasto minimo 4,5:1. */
class ContrastoTest {
    private fun contrasto(a: Color, b: Color): Float {
        val (chiaro, scuro) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (chiaro + 0.05f) / (scuro + 0.05f)
    }

    @Test
    fun `i testi si leggono sui fondi previsti`() {
        val coppie = with(Colori) {
            listOf(
                bosco to radura, bosco to carta, bosco to sole, bosco to alba, bosco to foglia, bosco to esito,
                muschio to radura, muschio to carta, bacca to carta, bacca to radura, bacca to petalo,
                carta to bosco, carta to boscoMedio, nebbia to bosco, carta to felce, muschio to linea,
            )
        } + ColorePersona.entries.map { it.testo to it.fondo }
        coppie.forEach { (testo, fondo) ->
            assertTrue("$testo su $fondo: ${contrasto(testo, fondo)}", contrasto(testo, fondo) >= 4.5f)
        }
    }
}
