package app.foresta.design.componenti

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.foresta.design.Colori
import app.foresta.design.Forme
import app.foresta.design.Icone
import app.foresta.design.Stili

/**
 * Etichetta sempre visibile sopra il campo. [esempio] si vede finché è vuoto, [errore] prende il posto di [aiuto].
 *
 * @param bloccato si legge ma non si cambia, come mentre lo si sta inviando.
 */
@Composable
fun CampoTesto(
    etichetta: String,
    stato: TextFieldState,
    modifier: Modifier = Modifier,
    aiuto: String? = null,
    errore: String? = null,
    unaRiga: Boolean = true,
    tastiera: KeyboardOptions = KeyboardOptions.Default,
    esempio: String? = null,
    bloccato: Boolean = false,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        BasicTextField(
            stato,
            Modifier.fillMaxWidth().semantics { if (errore != null) error(errore) },
            readOnly = bloccato,
            textStyle = Stili.testo.copy(color = if (bloccato) Colori.muschio else Colori.bosco),
            lineLimits = if (unaRiga) TextFieldLineLimits.SingleLine else TextFieldLineLimits.Default,
            keyboardOptions = tastiera,
            cursorBrush = SolidColor(Colori.bosco),
            decorator = { interno ->
                // L'etichetta sta nel campo: TalkBack legge insieme etichetta e testo scritto.
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(etichetta, Modifier.padding(horizontal = 4.dp), style = Stili.voce)
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .clip(Forme.campo)
                            .background(Colori.carta)
                            .heightIn(min = 52.dp)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (esempio != null && stato.text.isEmpty()) {
                            Text(esempio, style = Stili.testo, color = Colori.muschio)
                        }
                        interno()
                    }
                }
            },
        )
        val nota = errore ?: aiuto
        if (nota != null) {
            Text(
                nota,
                Modifier.padding(horizontal = 4.dp),
                style = Stili.dettaglio,
                color = if (errore != null) Colori.bacca else Colori.muschio,
            )
        }
    }
}

/**
 * Campo della chat nella home: apre la conversazione, non si scrive qui.
 *
 * @param parla nullo se il telefono non sa ascoltare: il microfono non c'è.
 */
@Composable
fun CampoChat(suggerimento: String, apri: () -> Unit, parla: (() -> Unit)?, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(CircleShape)
            .background(Colori.carta)
            .heightIn(min = 56.dp)
            .padding(end = if (parla == null) 0.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .weight(1f)
                .clickable(role = Role.Button, onClickLabel = "Chiedi a Foresta", onClick = apri)
                .heightIn(min = 56.dp)
                .padding(start = 20.dp, top = 8.dp, end = 8.dp, bottom = 8.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(suggerimento, color = Colori.muschio)
        }
        if (parla != null) PulsanteIcona(Icone.voce, "Parla", parla, fondo = Colori.foglia)
    }
}
