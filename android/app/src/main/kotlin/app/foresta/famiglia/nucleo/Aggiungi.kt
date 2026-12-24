package app.foresta.famiglia.nucleo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import app.foresta.dati.Lettura
import app.foresta.design.IconaVoce
import app.foresta.design.componenti.Divisorio
import app.foresta.design.componenti.IconaSuFondo
import app.foresta.design.componenti.SchedaElenco
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.Pagina
import app.foresta.famiglia.comuni.RigaApribile
import app.foresta.famiglia.comuni.TitoloSezione
import app.foresta.famiglia.contenuti.ElencoModello
import app.foresta.famiglia.contenuti.RigaContenuto
import app.foresta.famiglia.contenuti.StatoElenco
import app.foresta.famiglia.contenuti.statoElenco
import java.time.OffsetDateTime

/** Per ora solo le note (F-ACQ-04, F-ACQ-05): file, scanner e registrazione compaiono quando funzionano. */
@Composable
fun Aggiungi(voci: ElencoModello, lettura: Lettura, indietro: () -> Unit, scrivi: () -> Unit, incolla: () -> Unit, apri: (String) -> Unit) {
    val elenco by statoElenco(voci)
    AggiungiContenuto(lettura, elenco, indietro, scrivi, incolla, apri)
}

@Composable
fun AggiungiContenuto(
    lettura: Lettura,
    elenco: StatoElenco,
    indietro: () -> Unit,
    scrivi: () -> Unit,
    incolla: () -> Unit,
    apri: (String) -> Unit,
) {
    val dati = lettura.dati ?: return
    val famiglia = dati.famiglia ?: return
    // F-ACQ-14. Il contratto non filtra per autore: si guarda tra gli ultimi arrivi.
    val ieri = OffsetDateTime.now().minusDays(1)
    val aggiunti = elenco.voci.orEmpty()
        .filter { it.creatoDa.membroId == dati.io.membroId && it.creatoIl.isAfter(ieri) }.take(APPENA_AGGIUNTI)
    Pagina(stringResource(R.string.aggiungi), indietro, lettura = lettura) {
        SchedaElenco {
            RigaApribile(stringResource(R.string.scrivi_nota), dettaglio = stringResource(R.string.scrivi_nota_testo), premi = scrivi) {
                IconaSuFondo(IconaVoce.NOTE)
            }
            Divisorio()
            RigaApribile(stringResource(R.string.incolla), dettaglio = stringResource(R.string.incolla_testo), premi = incolla) {
                IconaSuFondo(IconaVoce.DOCUMENTO)
            }
        }
        if (aggiunti.isNotEmpty()) {
            TitoloSezione(stringResource(R.string.appena_aggiunti))
            SchedaElenco {
                aggiunti.forEachIndexed { indice, voce ->
                    if (indice > 0) Divisorio()
                    RigaContenuto(voce, famiglia, { apri(voce.id) })
                }
            }
        }
    }
}

private const val APPENA_AGGIUNTI = 5
