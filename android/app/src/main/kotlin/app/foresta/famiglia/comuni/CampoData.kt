package app.foresta.famiglia.comuni

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DatePickerState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.foresta.contratto.models.Famiglia
import app.foresta.design.Colori
import app.foresta.design.Forme
import app.foresta.design.Stili
import app.foresta.design.componenti.CampoTesto
import app.foresta.design.componenti.Pulsante
import app.foresta.design.componenti.StilePulsante
import app.foresta.famiglia.R
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale

/** Una data facoltativa, scelta dal calendario di Android. Ha l'aspetto di un `CampoTesto`. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CampoData(etichetta: String, giorno: LocalDate?, scegli: (LocalDate?) -> Unit, modifier: Modifier = Modifier, bloccato: Boolean = false) {
    var aperto by rememberSaveable { mutableStateOf(false) }
    Column(
        modifier.clip(Forme.campo).clickable(enabled = !bloccato, role = Role.Button) { aperto = true },
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Etichetta(etichetta)
        Box(
            Modifier
                .fillMaxWidth()
                .clip(Forme.campo)
                .background(Colori.carta)
                .heightIn(min = 52.dp)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (giorno == null) {
                Text(stringResource(R.string.nessuna_data), color = Colori.muschio)
            } else {
                Text(data(giorno), color = if (bloccato) Colori.muschio else Colori.bosco)
            }
        }
    }
    if (!aperto) return
    // Il calendario ragiona in UTC: la data scelta non dipende dal fuso del telefono.
    val stato = remember {
        DatePickerState(Locale.ITALIAN, giorno?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli())
    }
    val chiudi = { aperto = false }
    DatePickerDialog(
        onDismissRequest = chiudi,
        confirmButton = {
            Pulsante(
                stringResource(R.string.scegli_data),
                {
                    chiudi()
                    scegli(stato.selectedDateMillis?.let { Instant.ofEpochMilli(it).atOffset(ZoneOffset.UTC).toLocalDate() })
                },
                abilitato = stato.selectedDateMillis != null,
            )
        },
        dismissButton = {
            if (giorno != null) {
                Pulsante(stringResource(R.string.togli_data), { chiudi(); scegli(null) }, stile = StilePulsante.CHIARO)
            }
            Pulsante(stringResource(R.string.annulla), chiudi, stile = StilePulsante.CHIARO)
        },
        shape = Forme.scheda,
    ) { DatePicker(stato) }
}

/**
 * Come `CampoTesto`, per un testo di molte righe: si può toccare ovunque per scrivere.
 *
 * @param righe l'altezza minima. Nulla per l'aspetto di un `CampoTesto`.
 * @param bloccato si legge ma non si cambia, come mentre lo si sta inviando.
 */
@Composable
fun CampoLungo(
    etichetta: String,
    stato: TextFieldState,
    modifier: Modifier = Modifier,
    errore: String? = null,
    righe: Dp? = 220.dp,
    bloccato: Boolean = false,
) =
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        BasicTextField(
            stato,
            Modifier.fillMaxWidth().semantics { if (errore != null) error(errore) },
            readOnly = bloccato,
            textStyle = Stili.testo.copy(color = if (bloccato) Colori.muschio else Colori.bosco),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            cursorBrush = SolidColor(Colori.bosco),
            decorator = { interno ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Etichetta(etichetta)
                    Box(
                        Modifier.fillMaxWidth().clip(if (righe == null) Forme.campo else Forme.scheda).background(Colori.carta)
                            .heightIn(min = righe ?: 52.dp).padding(horizontal = 16.dp, vertical = if (righe == null) 12.dp else 16.dp),
                        contentAlignment = if (righe == null) Alignment.CenterStart else Alignment.TopStart,
                    ) { interno() }
                }
            },
        )
        if (errore != null) {
            Text(errore, Modifier.padding(horizontal = 4.dp), style = Stili.dettaglio, color = Colori.bacca)
        }
    }

/** Un `CampoTesto` che si può bloccare: quello del design non lo prevede. */
@Composable
fun CampoBloccabile(
    etichetta: String,
    stato: TextFieldState,
    bloccato: Boolean,
    errore: String? = null,
    unaRiga: Boolean = true,
    tastiera: KeyboardOptions = KeyboardOptions.Default,
    esempio: String? = null,
) = if (bloccato) {
    CampoLungo(etichetta, stato, errore = errore, righe = null, bloccato = true)
} else {
    CampoTesto(etichetta, stato, errore = errore, unaRiga = unaRiga, tastiera = tastiera, esempio = esempio)
}

/** Persone e aree tra cui scegliere, anche più di una. Vuoto vuol dire tutti, o nessuno in particolare. */
@Composable
fun SceltaPersone(famiglia: Famiglia, scelte: Set<String>, cambia: (Set<String>) -> Unit, abilitata: Boolean = true) = PilloleMultiple(
    famiglia.membri.map { Pillola(it.nome, it.id in scelte) { si -> cambia(if (si) scelte + it.id else scelte - it.id) } },
    abilitate = abilitata,
)

/** Le aree archiviate si vedono solo se sono già [scelte]: il server non ne accetta di nuove. */
@Composable
fun SceltaAree(
    famiglia: Famiglia,
    scelte: Set<String>,
    cambia: (Set<String>) -> Unit,
    prima: Set<String> = emptySet(),
    abilitata: Boolean = true,
) = PilloleMultiple(
    famiglia.aree.filter { !it.archiviata || it.id in prima }
        .map { Pillola(it.nome, it.id in scelte) { si -> cambia(if (si) scelte + it.id else scelte - it.id) } },
    abilitate = abilitata,
)
