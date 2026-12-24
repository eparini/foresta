package app.foresta.famiglia.caricamento

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.foresta.dati.FormatoFile
import app.foresta.dati.StatoCaricamento
import app.foresta.design.Colori
import app.foresta.design.Forme
import app.foresta.design.Icone
import app.foresta.design.IconaVoce
import app.foresta.design.Stili
import app.foresta.design.componenti.Azione
import app.foresta.design.componenti.Divisorio
import app.foresta.design.componenti.RigheInCaricamento
import app.foresta.design.componenti.SchedaElenco
import app.foresta.design.componenti.StilePulsante
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.Avviso
import app.foresta.famiglia.comuni.PulsanteLargo
import app.foresta.famiglia.comuni.SCALA_A_CAPO

/** F-ACQ-11, F-ACQ-12. L'app di origine la oscura la finestra. Un tocco fuori dal foglio chiude, come "Chiudi". */
@Composable
fun PannelloCondividi(
    stato: StatoCondividi,
    aggiungi: () -> Unit,
    chiudi: () -> Unit,
    apriForesta: () -> Unit,
    azioni: AzioniCarico,
) = Box(
    Modifier
        .fillMaxSize()
        .pointerInput(chiudi) { detectTapGestures { chiudi() } }
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
        .padding(top = 16.dp),
    contentAlignment = Alignment.BottomCenter,
) {
    val impedimento = stato.impedimento
    val chiudiTutto = Azione(stringResource(R.string.chiudi), chiudi)
    val annulla = Azione(stringResource(R.string.annulla), chiudi)
    val apri = Azione(stringResource(R.string.apri_foresta), apriForesta)
    when {
        impedimento != null -> Foglio(stringResource(impedimento.titolo)) {
            Testo(stringResource(impedimento.testo))
            Comandi(apri.takeIf { impedimento.apriForesta }, chiudiTutto)
        }
        stato.preparo -> Foglio(stringResource(R.string.condividi_titolo)) {
            RigheInCaricamento(2)
            Testo(stringResource(R.string.condividi_preparo))
            Comandi(null, annulla)
        }
        stato.concluso -> Fatto(stato, apri, chiudiTutto)
        stato.confermato -> InCorso(stato, azioni, chiudiTutto)
        stato.file.isEmpty() -> Foglio(stringResource(R.string.condividi_nulla)) {
            Elenco(stato, azioni)
            Comandi(null, chiudiTutto)
        }
        else -> Anteprima(stato, azioni, aggiungi, annulla)
    }
}

@Composable
private fun Anteprima(stato: StatoCondividi, azioni: AzioniCarico, aggiungi: () -> Unit, annulla: Azione) =
    Foglio(stringResource(R.string.condividi_titolo)) {
        Elenco(stato, azioni)
        if (stato.testoScartato) Testo(stringResource(R.string.condividi_senza_testo))
        if (stato.oltre > 0) Testo(stringResource(R.string.condividi_troppi, FormatoFile.FILE_MASSIMI))
        Testo(stringResource(R.string.condividi_riconosco))
        Avviso(stato.errore)
        val quanti = stato.file.size
        val testo = if (stato.soloNote) stringResource(R.string.aggiungi_nota) else pluralStringResource(R.plurals.aggiungi_file, quanti, quanti)
        Comandi(Azione(testo, aggiungi), annulla)
    }

@Composable
private fun InCorso(stato: StatoCondividi, azioni: AzioniCarico, chiudi: Azione) {
    val inCorso = stato.file.any { it.stato == StatoCaricamento.IN_ATTESA || it.stato == StatoCaricamento.PREPARATO }
    Foglio(stringResource(if (inCorso) R.string.condividi_carico else R.string.condividi_scegli)) {
        Elenco(stato.copy(rifiutati = emptyList()), azioni)
        if (inCorso) Testo(stringResource(R.string.condividi_chiudi_pure))
        Comandi(null, chiudi)
    }
}

@Composable
private fun Fatto(stato: StatoCondividi, apri: Azione, chiudi: Azione) {
    val quanti = stato.file.size
    val titolo = if (stato.soloNote) stringResource(R.string.aggiunta_nota) else pluralStringResource(R.plurals.aggiunti_file, quanti, quanti)
    Foglio(titolo, spunta = true) {
        Testo(
            stringResource(
                when {
                    stato.file.none { it.siLegge } -> R.string.condividi_fatto_senza_testo
                    quanti == 1 -> R.string.condividi_fatto_uno
                    else -> R.string.condividi_fatto
                },
            ),
        )
        Comandi(apri, chiudi)
    }
}

private val StatoCondividi.soloNote get() = file.all { it.nota }

/** Fino a 30 file: scorrono, e i comandi restano sempre in vista. */
@Composable
private fun ColumnScope.Elenco(stato: StatoCondividi, azioni: AzioniCarico) =
    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
        SchedaElenco {
            stato.file.forEachIndexed { indice, file ->
                if (indice > 0) Divisorio()
                RigaCarico(file, stato.fermo, azioni)
            }
            stato.rifiutati.forEachIndexed { indice, rifiutato ->
                if (indice > 0 || stato.file.isNotEmpty()) Divisorio()
                RigaRifiutata(rifiutato)
            }
        }
    }

@Composable
fun RigaRifiutata(rifiutato: Rifiutato) =
    RigaFile(IconaVoce.DOCUMENTO, rifiutato.nome) { Dettaglio(motivoDi(rifiutato), errore = true) }

/** Come `FoglioCondivisione` del design, che non ha posto per la spunta né per la barra di Android. */
@Composable
private fun Foglio(titolo: String, spunta: Boolean = false, contenuto: @Composable ColumnScope.() -> Unit) = Column(
    Modifier
        .widthIn(max = 600.dp)
        .fillMaxWidth()
        .clip(Forme.foglio)
        .background(Colori.radura)
        // Un tocco sul foglio non deve chiuderlo. A ogni passo TalkBack dice il titolo nuovo.
        .pointerInput(Unit) { detectTapGestures {} }
        .semantics { paneTitle = titolo }
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
        .padding(horizontal = 16.dp, vertical = 20.dp),
    verticalArrangement = Arrangement.spacedBy(14.dp),
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        if (spunta) {
            Box(Modifier.size(52.dp).clip(CircleShape).background(Colori.felce), contentAlignment = Alignment.Center) {
                Icon(Icone.spunta, null, Modifier.size(36.dp), tint = Colori.carta)
            }
        }
        Text(titolo, Modifier.padding(horizontal = 4.dp).semantics { heading() }, style = Stili.titoloDecisione)
    }
    contenuto()
}

@Composable
private fun Testo(testo: String) = Text(testo, Modifier.padding(horizontal = 4.dp), style = Stili.dettaglio, color = Colori.muschio)

/** Affiancati finché il testo ci sta (DESIGN 8). `sole` solo per aggiungere e nell'ultimo passo. */
@Composable
private fun Comandi(principale: Azione?, altro: Azione) {
    if (principale == null) {
        PulsanteLargo(altro.testo, altro.premi, stile = StilePulsante.CHIARO)
    } else if (LocalDensity.current.fontScale >= SCALA_A_CAPO) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PulsanteLargo(principale.testo, principale.premi)
            PulsanteLargo(altro.testo, altro.premi, stile = StilePulsante.CHIARO)
        }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PulsanteLargo(principale.testo, principale.premi, Modifier.weight(1.6f))
            PulsanteLargo(altro.testo, altro.premi, Modifier.weight(1f), StilePulsante.CHIARO)
        }
    }
}
