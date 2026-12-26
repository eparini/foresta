package app.foresta.design.componenti

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import app.foresta.design.ColorePersona
import app.foresta.design.Colori
import app.foresta.design.Forme
import app.foresta.design.IconaVoce
import app.foresta.design.Icone
import app.foresta.design.Stili

/** Oltre questa scala il valore va a capo sotto il titolo: DESIGN.md, sezione 8. */
internal const val SCALA_A_CAPO = 1.5f

@Composable
fun SchedaElenco(modifier: Modifier = Modifier, contenuto: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(Forme.scheda)
            .background(Colori.carta)
            .padding(horizontal = 16.dp, vertical = 4.dp),
        content = contenuto,
    )
}

@Composable
fun Divisorio() = HorizontalDivider(color = Colori.linea)

/**
 * Riga di un elenco, letta da TalkBack come un unico elemento.
 *
 * @param lettura frase per TalkBack, per esempio "Bolletta della luce, scade lunedì 28, 84 euro e
 * 30". Senza, si leggono i testi in ordine.
 */
@Composable
fun Riga(
    titolo: String,
    modifier: Modifier = Modifier,
    dettaglio: String? = null,
    valore: String? = null,
    urgente: Boolean = false,
    lettura: String? = null,
    premi: (() -> Unit)? = null,
    inizio: @Composable (() -> Unit)? = null,
) {
    val aCapo = LocalDensity.current.fontScale >= SCALA_A_CAPO
    val semantica = if (lettura == null) {
        Modifier.semantics(mergeDescendants = true) {}
    } else {
        Modifier.clearAndSetSemantics { contentDescription = lettura }
    }
    // Clic e lettura stanno sullo stesso nodo, altrimenti TalkBack trova due elementi.
    Row(
        modifier
            .fillMaxWidth()
            .then(if (premi == null) Modifier else Modifier.clickable(role = Role.Button, onClick = premi))
            .then(semantica)
            .heightIn(min = 64.dp)
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        inizio?.invoke()
        Column(Modifier.weight(1f)) {
            Text(titolo, style = Stili.voce)
            if (dettaglio != null) {
                Text(
                    dettaglio,
                    style = if (urgente) Stili.dettaglio.copy(fontWeight = Stili.voce.fontWeight) else Stili.dettaglio,
                    color = if (urgente) Colori.bacca else Colori.muschio,
                )
            }
            if (valore != null && aCapo) Text(valore, style = Stili.importo)
        }
        if (valore != null && !aCapo) Text(valore, style = Stili.importo, softWrap = false)
    }
}

@Composable
fun IconaSuFondo(icona: IconaVoce, modifier: Modifier = Modifier) {
    Box(modifier.size(40.dp).clip(Forme.icona).background(icona.fondo)) {
        Icon(icona.immagine, contentDescription = null, tint = icona.tinta)
    }
}

/** Iniziale della persona. Con una foto, chi chiama disegna la foto con la stessa misura. */
@Composable
fun Avatar(nome: String, colore: ColorePersona, modifier: Modifier = Modifier) {
    Box(
        modifier.size(44.dp).clip(CircleShape).background(colore.fondo).clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Text(nome.trim().take(1).uppercase(), style = Stili.voce, color = colore.testo)
    }
}

/** Voce di una lista. Quelle spuntate vanno in fondo: l'ordine spetta a chi chiama. */
@Composable
fun VoceLista(
    testo: String,
    spuntata: Boolean,
    cambia: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    quantita: String? = null,
) {
    Row(
        modifier
            .fillMaxWidth()
            .toggleable(spuntata, role = Role.Checkbox, onValueChange = cambia)
            .heightIn(min = 58.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(28.dp)
                .clip(Forme.casella)
                .background(if (spuntata) Colori.felce else Colori.carta)
                .border(2.dp, if (spuntata) Colori.felce else Colori.muschio, Forme.casella),
            contentAlignment = Alignment.Center,
        ) {
            if (spuntata) Icon(Icone.spunta, null, Modifier.size(20.dp), tint = Colori.carta)
        }
        Text(
            testo,
            Modifier.weight(1f),
            color = if (spuntata) Colori.muschio else Colori.bosco,
            textDecoration = if (spuntata) TextDecoration.LineThrough else null,
        )
        if (quantita != null) Text(quantita, style = Stili.dettaglio, color = Colori.muschio)
    }
}

/** Sagome al posto delle righe durante il caricamento. */
@Composable
fun RigheInCaricamento(quante: Int, modifier: Modifier = Modifier) {
    SchedaElenco(modifier.clearAndSetSemantics { contentDescription = "Caricamento" }) {
        repeat(quante) { indice ->
            if (indice > 0) Divisorio()
            Row(
                Modifier.height(64.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(40.dp).clip(Forme.icona).background(Colori.linea))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(180.dp, 14.dp).clip(CircleShape).background(Colori.linea))
                    Box(Modifier.size(110.dp, 10.dp).clip(CircleShape).background(Colori.linea))
                }
            }
        }
    }
}
