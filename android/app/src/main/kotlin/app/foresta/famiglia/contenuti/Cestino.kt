package app.foresta.famiglia.contenuti

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.foresta.contratto.models.ContenutoSintesi
import app.foresta.dati.Foresta
import app.foresta.dati.Lettura
import app.foresta.design.Colori
import app.foresta.design.Stili
import app.foresta.design.componenti.AzioneDistruttiva
import app.foresta.design.componenti.StatoVuoto
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.Avviso
import app.foresta.famiglia.comuni.DialogoConferma
import app.foresta.famiglia.comuni.Eliminato
import app.foresta.famiglia.comuni.ModelloAzioni
import app.foresta.famiglia.comuni.Nota
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.comuni.PaginaElenco
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.comuni.TestiRiga
import app.foresta.famiglia.comuni.blocco
import app.foresta.famiglia.comuni.giorno
import app.foresta.famiglia.comuni.statoDi
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** F-ELI-02, F-ELI-05. */
class CestinoModello(private val foresta: Foresta, private val operazioni: Operazioni) : ModelloAzioni(operazioni) {
    fun ripristina(id: String) = ripristina(Eliminato(Eliminato.Tipo.CONTENUTO, id))

    fun ripristina(eliminato: Eliminato) = esegui { mio ->
        when (eliminato.tipo) {
            Eliminato.Tipo.CONTENUTO -> foresta.contenuti.ripristina(mio, eliminato.id)
            Eliminato.Tipo.EVENTO -> foresta.voci.ripristinaEvento(mio, eliminato.id)
            Eliminato.Tipo.PAGAMENTO -> foresta.voci.ripristinaPagamento(mio, eliminato.id)
            Eliminato.Tipo.LISTA, Eliminato.Tipo.VOCE, Eliminato.Tipo.SPUNTATE -> eliminato.annulla?.invoke()
        }
        if (operazioni.eliminato.value == eliminato) operazioni.eliminato(null)
    }

    fun svuota() = esegui { mio ->
        foresta.contenuti.svuotaCestino(mio)
        operazioni.eliminato(null)
    }
}

@Composable
fun Cestino(modello: CestinoModello, voci: ElencoModello, lettura: Lettura, indietro: () -> Unit, apri: (String) -> Unit) {
    val azione by statoDi(modello)
    val elenco by statoElenco(voci)
    CestinoContenuto(lettura, elenco, azione, indietro, apri, modello::ripristina, modello::svuota, voci::aggiorna, voci::altre)
}

@Composable
fun CestinoContenuto(
    lettura: Lettura,
    elenco: StatoElenco,
    azione: StatoAzione,
    indietro: () -> Unit,
    apri: (String) -> Unit,
    ripristina: (String) -> Unit,
    svuota: () -> Unit,
    riprova: () -> Unit,
    altre: () -> Unit,
) {
    var chiede by rememberSaveable { mutableStateOf(false) }
    val io = lettura.dati?.io ?: return
    PaginaElenco(
        stringResource(R.string.cestino),
        indietro,
        avviso = { ElencoNonAggiornato(lettura, elenco) },
        piede = {
            Avviso(azione.avviso)
            if (!elenco.voci.isNullOrEmpty()) {
                AzioneDistruttiva(stringResource(R.string.svuota_cestino), { chiede = true }, Modifier.fillMaxWidth())
            }
        },
    ) {
        blocco("spiegazione") { Nota(stringResource(R.string.cestino_testo)) }
        voci(elenco, riprova, altre, vuoto = { StatoVuoto(stringResource(R.string.cestino_vuoto)) }) { voce ->
            RigaCestino(voce, mio = voce.eliminatoDa?.membroId == io.membroId, azione, { apri(voce.id) }) { ripristina(voce.id) }
        }
    }
    if (chiede) {
        DialogoConferma(
            stringResource(R.string.svuota_titolo),
            stringResource(R.string.svuota_testo),
            stringResource(R.string.svuota_cestino),
            !azione.inCorso,
            svuota,
        ) { chiede = false }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RigaCestino(voce: ContenutoSintesi, mio: Boolean, azione: StatoAzione, apri: () -> Unit, ripristina: () -> Unit) = FlowRow(
    Modifier.fillMaxWidth().padding(vertical = 8.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    itemVerticalAlignment = Alignment.CenterVertically,
) {
    val oggi = LocalDate.now()
    val giorni = voce.cancellazioneIl?.let { ChronoUnit.DAYS.between(oggi, it.giorno()).toInt().coerceAtLeast(0) } ?: 0
    val restano = pluralStringResource(R.plurals.giorni_rimasti, giorni, giorni)
    val ripristinaVoce = stringResource(R.string.ripristina_voce, voce.titolo)
    TestiRiga(
        voce.titolo,
        if (mio) {
            stringResource(R.string.eliminato_da_te, restano)
        } else {
            stringResource(R.string.eliminato_da, voce.eliminatoDa?.nome.orEmpty(), restano)
        },
        Modifier
            .weight(1f)
            .widthIn(min = 150.dp)
            .clickable(role = Role.Button, onClick = apri)
            .semantics(mergeDescendants = true) {}
            .heightIn(min = 48.dp),
    )
    PulsanteFoglia(stringResource(R.string.ripristina), ripristinaVoce, ripristina, abilitato = !azione.inCorso)
}

/** Su `carta` il pulsante chiaro non si vedrebbe. */
@Composable
private fun PulsanteFoglia(testo: String, descrizione: String, premi: () -> Unit, abilitato: Boolean) = Box(
    Modifier
        .minimumInteractiveComponentSize()
        .clip(CircleShape)
        .background(if (abilitato) Colori.foglia else Colori.linea)
        .clickable(enabled = abilitato, role = Role.Button, onClick = premi)
        .semantics { contentDescription = descrizione }
        .heightIn(min = 44.dp)
        .padding(horizontal = 18.dp, vertical = 8.dp),
    contentAlignment = Alignment.Center,
) {
    Text(testo, Modifier.clearAndSetSemantics {}, style = Stili.voce, color = if (abilitato) Colori.bosco else Colori.muschio)
}
