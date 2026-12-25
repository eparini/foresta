package app.foresta.famiglia.nucleo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import app.foresta.dati.Lettura
import app.foresta.design.componenti.StatoVuoto
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.PaginaElenco
import app.foresta.famiglia.contenuti.ElencoModello
import app.foresta.famiglia.contenuti.ElencoNonAggiornato
import app.foresta.famiglia.contenuti.RigaContenuto
import app.foresta.famiglia.contenuti.StatoElenco
import app.foresta.famiglia.contenuti.statoElenco
import app.foresta.famiglia.contenuti.voci

/** F-NOT-03: i contenuti di una notifica. */
@Composable
fun Gruppo(modello: ElencoModello, lettura: Lettura, indietro: () -> Unit, apri: (String) -> Unit) {
    val elenco by statoElenco(modello)
    GruppoContenuto(elenco, lettura, indietro, apri, modello::aggiorna, modello::altre)
}

@Composable
fun GruppoContenuto(
    elenco: StatoElenco,
    lettura: Lettura,
    indietro: () -> Unit,
    apri: (String) -> Unit,
    riprova: () -> Unit,
    altre: () -> Unit,
) {
    val famiglia = lettura.dati?.famiglia ?: return
    PaginaElenco(stringResource(R.string.nuovi_contenuti), indietro, avviso = { ElencoNonAggiornato(lettura, elenco) }) {
        voci(elenco, riprova, altre, vuoto = { StatoVuoto(stringResource(R.string.gruppo_vuoto)) }) { voce ->
            RigaContenuto(voce, famiglia, { apri(voce.id) })
        }
    }
}
