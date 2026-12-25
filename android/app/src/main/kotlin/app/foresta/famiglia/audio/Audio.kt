package app.foresta.famiglia.audio

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.foresta.contratto.models.Battuta
import app.foresta.contratto.models.Contenuto
import app.foresta.contratto.models.FileContenuto
import app.foresta.contratto.models.StatoContenuto
import app.foresta.contratto.models.Trascrizione
import app.foresta.dati.documento
import app.foresta.design.Colori
import app.foresta.design.Forme
import app.foresta.design.Stili
import app.foresta.design.componenti.Pulsante
import app.foresta.design.componenti.Riga
import app.foresta.design.componenti.SchedaElenco
import app.foresta.design.componenti.StilePulsante
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.DatiMancanti
import app.foresta.famiglia.comuni.Letto
import app.foresta.famiglia.comuni.Nota
import app.foresta.famiglia.comuni.PulsanteLargo
import app.foresta.famiglia.comuni.TitoloSezione
import app.foresta.famiglia.comuni.statoLetto
import app.foresta.famiglia.comuni.tempo
import app.foresta.famiglia.comuni.tempoLetto

/** I comandi dell'ascolto. Le posizioni sono in millesimi di secondo. */
class AzioniAscolto(
    val suona: () -> Unit,
    val pausa: () -> Unit,
    val vai: (Int) -> Unit,
    val sposta: (Int) -> Unit,
    val ascoltaDa: (Int) -> Unit,
)

/**
 * L'ascolto di un audio e la sua trascrizione, nel dettaglio (F-ACQ-06, F-SEZ-04).
 *
 * @param mostraPunto arrivando da una fonte che dice il minuto si va alla battuta, senza far partire l'audio.
 * @param trascrivi chiede la trascrizione. Nullo se un'altra azione è in corso.
 */
@Composable
fun Audio(modello: AscoltoModello, contenuto: Contenuto, mostraPunto: Boolean, trascrivi: (() -> Unit)?) {
    val documento = contenuto.documento ?: return
    val stato by modello.stato.collectAsStateWithLifecycle()
    val attivita = LocalActivity.current
    LifecycleStartEffect(modello) {
        // Android 17 non lascia suonare un'app che non si vede. La rotazione invece non interrompe.
        onStopOrDispose { if (attivita?.isChangingConfigurations != true) modello.pausa() }
    }
    val vista = LocalView.current
    DisposableEffect(stato.ascolto) {
        vista.keepScreenOn = stato.ascolto == Ascolto.SUONA
        onDispose { vista.keepScreenOn = false }
    }
    val azioni = AzioniAscolto(
        suona = { modello.suona(documento) },
        pausa = modello::pausa,
        vai = modello::vai,
        sposta = modello::sposta,
        ascoltaDa = { modello.ascoltaDa(it, documento) },
    )
    LettoreContenuto(stato, documento, azioni)
    when {
        documento.trascrivibile && contenuto.stato == StatoContenuto.pronto -> DaTrascrivere(trascrivi)
        contenuto.stato == StatoContenuto.pronto || contenuto.stato == StatoContenuto.da_verificare -> {
            val letta by statoLetto(modello.trascrizione)
            TrascrizioneContenuto(letta, modello.trascrizione::aggiorna, stato, mostraPunto, azioni.ascoltaDa)
        }
    }
}

@Composable
fun LettoreContenuto(stato: StatoAscolto, documento: FileContenuto, azioni: AzioniAscolto) {
    val durata = stato.durata ?: documento.durataSecondi?.let { it * 1_000 }
    var trascinato by remember { mutableStateOf<Float?>(null) }
    val posizione = trascinato?.toInt() ?: stato.posizione
    Column(
        Modifier.fillMaxWidth().clip(Forme.scheda).background(Colori.foglia).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (durata != null && durata > 0) {
            val nome = stringResource(R.string.audio_punto)
            val punto = stringResource(R.string.audio_punto_di, tempoLetto(posizione / 1_000), tempoLetto(durata / 1_000))
            Slider(
                value = posizione.coerceAtMost(durata).toFloat(),
                onValueChange = { trascinato = it },
                modifier = Modifier.semantics {
                    contentDescription = nome
                    stateDescription = punto
                },
                onValueChangeFinished = {
                    trascinato?.let { azioni.vai(it.toInt()) }
                    trascinato = null
                },
                valueRange = 0f..durata.toFloat(),
                colors = SliderDefaults.colors(thumbColor = Colori.bosco, activeTrackColor = Colori.felce, inactiveTrackColor = Colori.carta),
            )
        }
        // La barra lo dice già a TalkBack.
        Row(Modifier.fillMaxWidth().clearAndSetSemantics {}, Arrangement.SpaceBetween) {
            Text(tempo(posizione / 1_000), style = Stili.dettaglio)
            if (durata != null) Text(tempo(durata / 1_000), style = Stili.dettaglio)
        }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
            Salto(-DIECI, R.string.audio_indietro, R.string.audio_indietro_letto, azioni.sposta)
            val attivo = stato.ascolto != Ascolto.FERMO
            PulsanteTondo(
                attivo,
                stringResource(if (attivo) R.string.audio_pausa else R.string.audio_ascolta),
                64.dp,
                if (attivo) azioni.pausa else azioni.suona,
            )
            Salto(DIECI, R.string.audio_avanti, R.string.audio_avanti_letto, azioni.sposta)
        }
        val avviso = if (stato.ascolto == Ascolto.PREPARO) R.string.audio_preparo else stato.avviso
        if (avviso != null) {
            Text(
                stringResource(avviso),
                Modifier.fillMaxWidth().padding(top = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
                style = Stili.dettaglio,
            )
        }
    }
}

@Composable
private fun Salto(millesimi: Int, testo: Int, letto: Int, sposta: (Int) -> Unit) {
    val descrizione = stringResource(letto)
    Pulsante(stringResource(testo), { sposta(millesimi) }, Modifier.semantics { contentDescription = descrizione }, StilePulsante.CHIARO)
}

/** Trascrivere costa: per un audio arrivato prima lo decide la persona. */
@Composable
fun DaTrascrivere(trascrivi: (() -> Unit)?) {
    SchedaElenco { Riga(stringResource(R.string.da_trascrivere), dettaglio = stringResource(R.string.da_trascrivere_testo)) }
    PulsanteLargo(stringResource(R.string.trascrivi), { trascrivi?.invoke() }, abilitato = trascrivi != null)
}

/** @param mostraPunto porta sullo schermo la battuta da cui si arriva, una volta sola. */
@Composable
fun TrascrizioneContenuto(
    letta: Letto<Trascrizione>,
    rileggi: () -> Unit,
    stato: StatoAscolto,
    mostraPunto: Boolean,
    ascoltaDa: (Int) -> Unit,
) {
    TitoloSezione(stringResource(R.string.trascrizione))
    val battute = letta.dati?.battute
    when {
        battute == null -> if (letta.sparito) Nota(stringResource(R.string.trascrizione_assente)) else DatiMancanti(letta.errore, letta.inCorso || letta.errore == null, rileggi)
        battute.isEmpty() -> Nota(stringResource(R.string.trascrizione_vuota))
        else -> Battute(battute, stato, mostraPunto, ascoltaDa)
    }
}

@Composable
private fun Battute(battute: List<Battuta>, stato: StatoAscolto, mostraPunto: Boolean, ascoltaDa: (Int) -> Unit) {
    val corrente = inCorso(battute, stato)
    // Un'ora di voce sono centinaia di battute: tutte insieme rallenterebbero la schermata.
    var quante by rememberSaveable { mutableIntStateOf(PER_VOLTA + if (mostraPunto) maxOf(corrente, 0) else 0) }
    var daMostrare by rememberSaveable { mutableStateOf(mostraPunto) }
    val punto = remember { BringIntoViewRequester() }
    LaunchedEffect(Unit) {
        if (daMostrare && corrente >= 0) punto.bringIntoView()
        daMostrare = false
    }
    SchedaElenco {
        battute.take(quante).forEachIndexed { indice, battuta ->
            val attiva = indice == corrente
            val letto = stringResource(R.string.battuta_letta, tempoLetto(battuta.inizioSecondi), battuta.testo)
            Row(
                Modifier.fillMaxWidth()
                    .then(if (attiva) Modifier.bringIntoViewRequester(punto) else Modifier)
                    .clip(Forme.campo)
                    .background(if (attiva) Colori.foglia else Colori.carta)
                    .selectable(attiva, role = Role.Button) { ascoltaDa(battuta.inizioSecondi) }
                    .clearAndSetSemantics {
                        contentDescription = letto
                    }
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(tempo(battuta.inizioSecondi), Modifier.widthIn(min = 40.dp), style = Stili.dettaglio, color = if (attiva) Colori.bosco else Colori.muschio)
                Text(battuta.testo, Modifier.weight(1f))
            }
        }
    }
    if (battute.size > quante) {
        Pulsante(stringResource(R.string.mostra_altre), { quante += PER_VOLTA }, stile = StilePulsante.CHIARO)
    }
}

/** L'indice della battuta che si sta ascoltando, -1 se non si è ancora cominciato. */
internal fun inCorso(battute: List<Battuta>, stato: StatoAscolto): Int =
    if (stato.posizione == 0 && stato.ascolto == Ascolto.FERMO) -1 else battute.indexOfLast { it.inizioSecondi * 1_000 <= stato.posizione }

private const val DIECI = 10_000
private const val PER_VOLTA = 100
