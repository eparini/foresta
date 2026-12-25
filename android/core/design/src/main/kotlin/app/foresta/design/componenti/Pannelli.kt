package app.foresta.design.componenti

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.foresta.design.Colori
import app.foresta.design.Forme
import app.foresta.design.Stili

class Azione(val testo: String, val premi: () -> Unit)

/**
 * Una decisione da prendere. Una alla volta per schermata: DESIGN.md, regola 3.
 *
 * @param nota ciò che conviene controllare prima di decidere.
 * @param abilitato falso mentre la scelta, o un'altra azione, è in corso.
 * @param pronta falso se per [azione] manca ancora qualcosa: le alternative restano.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PannelloDecisione(
    origine: String,
    titolo: String,
    azione: Azione,
    modifier: Modifier = Modifier,
    alternative: List<Azione> = emptyList(),
    abilitato: Boolean = true,
    nota: String? = null,
    pronta: Boolean = true,
) {
    Column(
        modifier.fillMaxWidth().clip(Forme.scheda).background(Colori.bosco).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(origine, style = Stili.dettaglio, color = Colori.nebbia)
            Text(titolo, Modifier.semantics { heading() }, style = Stili.titoloDecisione, color = Colori.carta)
            if (nota != null) Text(nota, style = Stili.dettaglio, color = Colori.carta)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Con il testo grande sta su una riga sua: accanto a un altro andrebbe a capo a ogni parola.
            val largo = if (LocalDensity.current.fontScale >= SCALA_A_CAPO) Modifier.fillMaxWidth() else Modifier.weight(1f)
            Pulsante(azione.testo, azione.premi, largo, StilePulsante.AZIONE, abilitato && pronta)
            alternative.forEach { Pulsante(it.testo, it.premi, stile = StilePulsante.SU_SCURO, abilitato = abilitato) }
        }
    }
}

/** Prende il posto del pannello dopo la scelta. TalkBack lo annuncia. */
@Composable
fun RigaEsito(testo: String, annulla: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(Forme.scheda)
            .background(Colori.esito)
            .padding(start = 16.dp, top = 8.dp, end = 10.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(testo, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, style = Stili.voce)
        Pulsante("Annulla", annulla, stile = StilePulsante.CHIARO)
    }
}

@Composable
fun Avanzamento(frazione: Float, testo: String, modifier: Modifier = Modifier) {
    Column(modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        LinearProgressIndicator(
            progress = { frazione },
            modifier = Modifier.fillMaxWidth().height(8.dp).clip(CircleShape),
            color = Colori.felce,
            trackColor = Colori.linea,
            gapSize = 0.dp,
            drawStopIndicator = {},
        )
        Text(testo, style = Stili.dettaglio, color = Colori.muschio)
    }
}

/** Sotto la fascia superiore: "Sei offline. Dati aggiornati alle 14.20". */
@Composable
fun RigaOffline(testo: String, modifier: Modifier = Modifier) {
    Text(
        testo,
        modifier
            .fillMaxWidth()
            .background(Colori.foglia)
            .padding(horizontal = 20.dp, vertical = 10.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        style = Stili.dettaglio,
    )
}

@Composable
fun RigaErrore(titolo: String, causa: String, riprova: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 64.dp).padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
            Text(titolo, style = Stili.voce)
            TestoStretto(causa, Stili.dettaglio, colore = Colori.bacca)
        }
        Pulsante("Riprova", riprova)
    }
}

@Composable
fun StatoVuoto(frase: String, modifier: Modifier = Modifier, azione: Azione? = null) {
    Column(
        modifier.fillMaxWidth().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(frase, color = Colori.muschio)
        if (azione != null) Pulsante(azione.testo, azione.premi, stile = StilePulsante.AZIONE)
    }
}

@Composable
fun DomandaChat(testo: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Text(
            testo,
            Modifier
                .widthIn(max = 280.dp)
                .clip(RoundedCornerShape(22.dp, 22.dp, 6.dp, 22.dp))
                .background(Colori.bosco)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            color = Colori.carta,
        )
    }
}

/** Dato principale in grande, poi spiegazione, fonti ed eventuali schede azione. */
@Composable
fun RispostaChat(
    spiegazione: String,
    modifier: Modifier = Modifier,
    dato: String? = null,
    altro: @Composable ColumnScope.() -> Unit = {},
) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp, 22.dp, 22.dp, 6.dp))
            .background(Colori.carta)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (dato != null) Text(dato, style = Stili.numero)
        Text(spiegazione)
        altro()
    }
}

@Composable
fun SchedaAzione(titolo: String, dettaglio: String, azione: Azione, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(Forme.campo)
            .background(Colori.foglia)
            .padding(start = 14.dp, top = 8.dp, end = 8.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
            Text(titolo, style = Stili.voce)
            Text(dettaglio, style = Stili.dettaglio)
        }
        Pulsante(azione.testo, azione.premi, stile = StilePulsante.CHIARO)
    }
}

/** Contenuto del foglio di condivisione. L'oscuramento e l'apertura spettano a chi lo ospita. */
@Composable
fun FoglioCondivisione(titolo: String, modifier: Modifier = Modifier, contenuto: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().clip(Forme.foglio).background(Colori.radura).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(titolo, Modifier.semantics { heading() }, style = Stili.titoloDecisione)
        contenuto()
        Spacer(Modifier.height(4.dp))
    }
}
