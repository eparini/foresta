package app.foresta.design.componenti

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.foresta.design.ColorePersona
import app.foresta.design.Colori
import app.foresta.design.Forme
import app.foresta.design.Stili

private val Pillola = RoundedCornerShape(percent = 50)

enum class StilePulsante(internal val fondo: Color, internal val testo: Color) {
    /** Solo per aggiungere e confermare: DESIGN.md, regola 2. */
    AZIONE(Colori.sole, Colori.bosco),
    PRINCIPALE(Colori.bosco, Colori.carta),
    CHIARO(Colori.carta, Colori.bosco),
    SU_SCURO(Colori.boscoMedio, Colori.carta),
}

/** Il pulsante può essere alto 44 dp, l'area toccabile è sempre almeno 48. */
@Composable
fun Pulsante(
    testo: String,
    premi: () -> Unit,
    modifier: Modifier = Modifier,
    stile: StilePulsante = StilePulsante.PRINCIPALE,
    abilitato: Boolean = true,
    icona: ImageVector? = null,
) {
    val colore = if (abilitato) stile.testo else Colori.muschio
    Row(
        modifier
            .minimumInteractiveComponentSize()
            .clip(Pillola)
            .background(if (abilitato) stile.fondo else Colori.linea)
            .clickable(enabled = abilitato, role = Role.Button, onClick = premi)
            .heightIn(min = 44.dp)
            .padding(horizontal = 18.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Il testo dice già tutto: l'icona non si legge.
        if (icona != null) Icon(icona, null, Modifier.size(22.dp), tint = colore)
        Text(testo, style = Stili.voce, color = colore, textAlign = TextAlign.Center)
    }
}

/** Testo bacca senza fondo. Chi la usa chiede sempre conferma. */
@Composable
fun AzioneDistruttiva(testo: String, premi: () -> Unit, modifier: Modifier = Modifier, abilitata: Boolean = true) {
    Box(
        modifier
            .clip(Pillola)
            .clickable(enabled = abilitata, role = Role.Button, onClick = premi)
            .heightIn(min = 48.dp)
            .padding(horizontal = 18.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(testo, style = Stili.voce, color = if (abilitata) Colori.bacca else Colori.muschio, textAlign = TextAlign.Center)
    }
}

@Composable
fun PulsanteIcona(
    icona: ImageVector,
    descrizione: String,
    premi: () -> Unit,
    modifier: Modifier = Modifier,
    fondo: Color = Color.Transparent,
) {
    Box(
        modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(fondo)
            .clickable(role = Role.Button, onClick = premi),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icona, contentDescription = descrizione, tint = Colori.bosco)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Filtri(voci: List<String>, scelta: Int, scegli: (Int) -> Unit, modifier: Modifier = Modifier, abilitati: Boolean = true) {
    FlowRow(
        modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        voci.forEachIndexed { indice, voce ->
            val attiva = indice == scelta
            Box(
                Modifier
                    .minimumInteractiveComponentSize()
                    .clip(Pillola)
                    .background(if (attiva) Colori.bosco else Colori.carta)
                    .selectable(attiva, abilitati, Role.RadioButton) { scegli(indice) }
                    .heightIn(min = 44.dp)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(voce, style = Stili.voce, color = if (attiva) Colori.carta else Colori.bosco)
            }
        }
    }
}

/** Uno dei riquadri di una scelta esclusiva. Il gruppo va in un contenitore con `selectableGroup`. */
@Composable
fun RiquadroScelta(
    titolo: String,
    spiegazione: String,
    scelto: Boolean,
    scegli: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .clip(Forme.scheda)
            .background(if (scelto) Colori.bosco else Colori.carta)
            .selectable(scelto, role = Role.RadioButton, onClick = scegli)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(titolo, style = Stili.voce, color = if (scelto) Colori.carta else Colori.bosco)
        Text(spiegazione, style = Stili.dettaglio, color = if (scelto) Colori.nebbia else Colori.muschio)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SceltaColore(scelto: ColorePersona, scegli: (ColorePersona) -> Unit, modifier: Modifier = Modifier) {
    FlowRow(
        modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ColorePersona.entries.forEach { colore ->
            Box(
                Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(colore.fondo)
                    .border(4.dp, if (colore == scelto) Colori.felce else Colori.carta, CircleShape)
                    .selectable(colore == scelto, role = Role.RadioButton) { scegli(colore) }
                    .semantics { contentDescription = colore.nome },
            )
        }
    }
}
