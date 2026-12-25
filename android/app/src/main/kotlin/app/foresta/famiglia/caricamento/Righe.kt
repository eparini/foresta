package app.foresta.famiglia.caricamento

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.foresta.dati.CausaCaricamento
import app.foresta.dati.Fermo
import app.foresta.dati.FileInCarico
import app.foresta.dati.FormatoFile
import app.foresta.dati.StatoCaricamento
import app.foresta.dati.riprovabile
import app.foresta.design.Colori
import app.foresta.design.IconaVoce
import app.foresta.design.Stili
import app.foresta.design.componenti.AzioneDistruttiva
import app.foresta.design.componenti.IconaSuFondo
import app.foresta.design.componenti.Pulsante
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.DialogoConferma
import app.foresta.famiglia.registrazione.ConfermaButta
import java.util.Locale
import kotlin.math.roundToInt

private const val KILO = 1024L
private const val MEGA = KILO * KILO

/** "240 KB", "1,8 MB". I limiti di F-ACQ-03 sono in queste unità. */
fun misura(byte: Long): String =
    if (byte < MEGA) "${maxOf(1, (byte / KILO.toDouble()).roundToInt())} KB" else "${mega(byte)} MB"

private fun mega(byte: Long) = String.format(Locale.ITALIAN, "%.1f", byte / MEGA.toDouble())

/** "1,1 di 1,8 MB". */
@Composable
private fun caricati(inviati: Long, byte: Long) =
    stringResource(R.string.caricati_di, if (byte >= MEGA) mega(inviati) else misura(inviati), misura(byte))

@Composable
fun tipoDi(file: FileInCarico): String = when {
    file.nota -> stringResource(R.string.nota_tipo)
    FormatoFile.immagine(file.mime) -> stringResource(R.string.foto_tipo)
    FormatoFile.audio(file.mime) -> stringResource(R.string.audio_tipo)
    else -> FormatoFile.nome(file.mime)
        ?: file.nome.substringAfterLast('.', "").takeIf { it.length in 2..5 }?.uppercase()
        ?: stringResource(R.string.file_tipo)
}

/** Vero se il server ne leggerà il testo (F-ACQ-02). */
val FileInCarico.siLegge get() = nota || FormatoFile.testoRicercabile(mime)

/** Ciò che la persona può fare con un file in coda. */
class AzioniCarico(
    /** F-ACQ-10. */
    val apri: (FileInCarico) -> Unit,
    val aggiungiComunque: (FileInCarico) -> Unit,
    val riprova: () -> Unit,
    val togli: (FileInCarico) -> Unit,
)

@StringRes
private fun causa(causa: CausaCaricamento?) = when (causa) {
    CausaCaricamento.TROPPO_GRANDE -> R.string.carico_troppo_grande
    CausaCaricamento.NON_ACCETTATO -> R.string.carico_non_accettato
    CausaCaricamento.COPIA_ROVINATA -> R.string.carico_rovinato
    CausaCaricamento.SERVIZIO, null -> R.string.carico_fallito
}

/** F-ACQ-12. Un file dal momento in cui è stato copiato. */
@Composable
fun RigaCarico(file: FileInCarico, fermo: Fermo?, azioni: AzioniCarico) =
    RigaFile(file.icona, file.nome.ifEmpty { stringResource(R.string.testo_condiviso) }, comandi = {
        when (file.stato) {
            StatoCaricamento.DOPPIONE -> Comandi {
                if (file.esistenteId != null) Pulsante(stringResource(R.string.apri_esistente), { azioni.apri(file) })
                Pulsante(stringResource(R.string.aggiungi_comunque), { azioni.aggiungiComunque(file) })
                AzioneDistruttiva(stringResource(R.string.togli_file), { azioni.togli(file) })
            }
            StatoCaricamento.FALLITO -> Comandi {
                if (file.causa.riprovabile) Pulsante(stringResource(R.string.riprova), azioni.riprova)
                AzioneDistruttiva(stringResource(R.string.togli_file), { azioni.togli(file) })
            }
            else -> Unit
        }
    }) {
        when (file.stato) {
            StatoCaricamento.PREPARATO -> {
                Dettaglio(stringResource(R.string.tipo_e_misura, tipoDi(file), misura(file.byte)))
                if (!file.siLegge) Dettaglio(stringResource(R.string.senza_lettura))
            }
            StatoCaricamento.IN_ATTESA -> Barra(
                file.inviati.toFloat() / file.byte,
                when {
                    file.inviati > 0 -> caricati(file.inviati, file.byte)
                    fermo == Fermo.RETE -> stringResource(R.string.carico_senza_rete)
                    fermo == Fermo.SERVIZIO -> stringResource(R.string.carico_riprovo)
                    else -> stringResource(R.string.carico_in_attesa)
                },
            )
            StatoCaricamento.CARICATO -> Barra(1f, stringResource(R.string.caricato))
            StatoCaricamento.DOPPIONE -> Dettaglio(stringResource(R.string.carico_doppione))
            StatoCaricamento.FALLITO -> Dettaglio(stringResource(causa(file.causa)), errore = true)
        }
    }

/** Ciò che si aspettava e non si vede più. Non si sa quali file: non si dice. */
@Composable
fun RigaPersi(chiudi: () -> Unit) = RigaFile(
    IconaVoce.DOCUMENTO,
    stringResource(R.string.file_persi),
    comandi = { Comandi { Pulsante(stringResource(R.string.chiudi), chiudi) } },
) {}

/** Se il guasto del telefono non passa, solo la persona può decidere di rinunciarci. */
@Composable
fun RigaIlleggibili(elimina: () -> Unit) {
    var chiede by rememberSaveable { mutableStateOf(false) }
    RigaFile(
        IconaVoce.DOCUMENTO,
        stringResource(R.string.file_illeggibili),
        comandi = { Comandi { AzioneDistruttiva(stringResource(R.string.elimina), { chiede = true }) } },
    ) { Dettaglio(stringResource(R.string.file_illeggibili_testo)) }
    if (chiede) {
        DialogoConferma(
            stringResource(R.string.elimina_illeggibili),
            stringResource(R.string.elimina_illeggibili_testo),
            stringResource(R.string.elimina),
            confermabile = true,
            confermato = elimina,
            chiudi = { chiede = false },
        )
    }
}

@StringRes
private fun motivo(motivo: MotivoFerma) = when (motivo) {
    MotivoFerma.SPAZIO -> R.string.scansione_ferma
    MotivoFerma.PROTEZIONE -> R.string.scansione_non_protetta
    MotivoFerma.INTERROTTA -> R.string.scansione_interrotta
}

@StringRes
private fun motivoVoce(motivo: MotivoFerma) = when (motivo) {
    MotivoFerma.SPAZIO -> R.string.nota_vocale_ferma
    MotivoFerma.PROTEZIONE -> R.string.nota_vocale_non_protetta
    MotivoFerma.INTERROTTA -> R.string.nota_vocale_interrotta
}

/** F-ACQ-06, F-ACQ-07. Non è ancora in coda, ma non si è perso nulla. */
@Composable
fun RigaFerma(scansione: ScansioneFerma, riprova: (ScansioneFerma) -> Unit, togli: (ScansioneFerma) -> Unit) {
    if (scansione.vocale) return RigaVoceFerma(scansione, { riprova(scansione) }, { togli(scansione) })
    RigaFile(IconaVoce.DOCUMENTO, scansione.nome, comandi = {
        Comandi {
            Pulsante(stringResource(R.string.riprova), { riprova(scansione) })
            AzioneDistruttiva(stringResource(R.string.togli_file), { togli(scansione) })
        }
    }) { Dettaglio(stringResource(if (scansione.alSicuro) motivo(scansione.motivo) else R.string.scansione_non_al_sicuro), errore = true) }
}

/** Una voce non si può rifare uguale: prima di buttarla si chiede. */
@Composable
private fun RigaVoceFerma(nota: ScansioneFerma, salva: () -> Unit, butta: () -> Unit) {
    var chiede by rememberSaveable { mutableStateOf(false) }
    RigaFile(IconaVoce.NOTE, nota.nome, comandi = {
        Comandi {
            Pulsante(stringResource(R.string.salva), salva)
            AzioneDistruttiva(stringResource(R.string.butta_via), { chiede = true })
        }
    }) { Dettaglio(stringResource(motivoVoce(nota.motivo)), errore = true) }
    if (chiede) ConfermaButta(butta) { chiede = false }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Comandi(comandi: @Composable () -> Unit) = FlowRow(
    Modifier.padding(top = 8.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
) { comandi() }

private val FileInCarico.icona
    get() = when {
        nota -> IconaVoce.NOTE
        FormatoFile.immagine(mime) -> IconaVoce.IMMAGINE
        else -> IconaVoce.DOCUMENTO
    }

/** DESIGN, `Condividi2`: come nelle altre righe il dettaglio sta sotto il nome, e la barra chiude. */
@Composable
private fun Barra(frazione: Float, testo: String) {
    Dettaglio(testo)
    LinearProgressIndicator(
        progress = { frazione },
        modifier = Modifier.padding(top = 4.dp).fillMaxWidth().height(8.dp).clip(CircleShape).clearAndSetSemantics {},
        color = Colori.felce,
        trackColor = Colori.linea,
        gapSize = 0.dp,
        drawStopIndicator = {},
    )
}

/** Il nome viene dall'altra app: si vede tutto, anche se va a capo (DESIGN 8). TalkBack legge nome e stato insieme. */
@Composable
fun RigaFile(icona: IconaVoce, nome: String, comandi: @Composable () -> Unit = {}, stato: @Composable () -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 68.dp).padding(vertical = 8.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    IconaSuFondo(icona)
    Column(Modifier.weight(1f)) {
        Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(nome, style = Stili.voce)
            stato()
        }
        comandi()
    }
}

@Composable
fun Dettaglio(testo: String, errore: Boolean = false) =
    Text(testo, style = Stili.dettaglio, color = if (errore) Colori.bacca else Colori.muschio)
