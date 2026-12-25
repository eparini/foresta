package app.foresta.famiglia.registrazione

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.foresta.design.Colori
import app.foresta.design.Forme
import app.foresta.design.Icone
import app.foresta.design.Stili
import app.foresta.design.componenti.AzioneDistruttiva
import app.foresta.design.componenti.Divisorio
import app.foresta.design.componenti.Pulsante
import app.foresta.design.componenti.SchedaElenco
import app.foresta.design.componenti.StilePulsante
import app.foresta.famiglia.R
import app.foresta.famiglia.audio.PulsanteTondo
import app.foresta.famiglia.caricamento.PERMESSO_NOTIFICHE
import app.foresta.famiglia.caricamento.RigaFerma
import app.foresta.famiglia.caricamento.ScansioneFerma
import app.foresta.famiglia.caricamento.ScansioniFerme
import app.foresta.famiglia.caricamento.notificheChiesteRegistrando
import app.foresta.famiglia.caricamento.notificheDaChiedereRegistrando
import app.foresta.famiglia.comuni.AzioneTesto
import app.foresta.famiglia.comuni.DialogoConferma
import app.foresta.famiglia.comuni.Pagina
import app.foresta.famiglia.comuni.PulsanteLargo
import app.foresta.famiglia.comuni.TitoloSezione
import app.foresta.famiglia.comuni.tempo
import app.foresta.famiglia.comuni.tempoLetto

/** Il permesso del microfono: Android non dice se è negato per sempre, solo se conviene spiegarlo ancora. */
enum class PermessoMicrofono { DATO, NEGATO, NEGATO_PER_SEMPRE }

/** @property tocca il pulsante tondo: comincia, mette in pausa o riprende. */
class AzioniRegistra(
    val tocca: () -> Unit,
    val salva: () -> Unit,
    val butta: () -> Unit,
    val impostazioni: () -> Unit,
    val salvaFerma: (ScansioneFerma) -> Unit,
    val buttaFerma: (ScansioneFerma) -> Unit,
)

/**
 * F-ACQ-06.
 *
 * @param inizia dal tocco in Aggiungi: si comincia subito, una volta sola. Da una notifica, o se Android
 * ha ricreato l'app, il microfono non si accende da solo.
 */
@Composable
fun Registra(note: NoteVocali, ferme: ScansioniFerme, inizia: Boolean, indietro: () -> Unit, salvata: () -> Unit) {
    val nota by note.nota.collectAsStateWithLifecycle()
    val errore by note.errore.collectAsStateWithLifecycle()
    val mie by ferme.mie.collectAsStateWithLifecycle(emptyList())
    val contesto = LocalContext.current
    val attivita = LocalActivity.current
    var permesso by rememberSaveable { mutableStateOf(PermessoMicrofono.DATO) }
    var spiega by rememberSaveable { mutableStateOf(false) }
    // Chi le nega registra lo stesso.
    val notifiche = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { note.inizia() }
    val parti = { if (contesto.notificheDaChiedereRegistrando()) spiega = true else note.inizia() }
    val chiedi = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { dato ->
        permesso = when {
            dato -> PermessoMicrofono.DATO
            attivita != null && ActivityCompat.shouldShowRequestPermissionRationale(attivita, Manifest.permission.RECORD_AUDIO) -> PermessoMicrofono.NEGATO
            else -> PermessoMicrofono.NEGATO_PER_SEMPRE
        }
        if (dato) parti()
    }
    val comincia = { if (contesto.puoAscoltare()) parti() else chiedi.launch(Manifest.permission.RECORD_AUDIO) }
    var cominciata by rememberSaveable { mutableStateOf(!inizia) }
    LaunchedEffect(Unit) {
        note.letto()
        if (!cominciata) {
            cominciata = true
            comincia()
        }
    }
    // Può essere stato dato nelle impostazioni.
    LifecycleResumeEffect(Unit) {
        if (contesto.puoAscoltare()) permesso = PermessoMicrofono.DATO
        onPauseOrDispose {}
    }
    // Chi torna indietro non sta più parlando a Foresta: la nota aspetta in Aggiungi.
    val esci = {
        note.pausa()
        indietro()
    }
    BackHandler(onBack = esci)
    RegistraContenuto(
        nota,
        errore,
        permesso,
        mie.filter { it.vocale },
        esci,
        AzioniRegistra(
            tocca = {
                when (nota?.fase) {
                    null -> comincia()
                    Fase.ASCOLTA -> note.pausa()
                    Fase.PAUSA -> note.riprendi()
                    Fase.FINITA -> Unit
                }
            },
            salva = {
                if (note.salva()) salvata()
            },
            butta = {
                note.butta()
                indietro()
            },
            impostazioni = contesto::apriImpostazioni,
            salvaFerma = note::salvaFerma,
            buttaFerma = note::buttaFerma,
        ),
    )
    if (spiega) {
        FinestraNotifiche(
            continua = {
                spiega = false
                contesto.notificheChiesteRegistrando()
                notifiche.launch(PERMESSO_NOTIFICHE)
            },
            nonOra = {
                spiega = false
                contesto.notificheChiesteRegistrando()
                note.inizia()
            },
            chiudi = { spiega = false },
        )
    }
}

/** Prima della prima registrazione, dopo il permesso del microfono. Chi la chiude senza scegliere non comincia. */
@Composable
fun FinestraNotifiche(continua: () -> Unit, nonOra: () -> Unit, chiudi: () -> Unit) = AlertDialog(
    onDismissRequest = chiudi,
    confirmButton = { Pulsante(stringResource(R.string.continua), continua, stile = StilePulsante.AZIONE) },
    dismissButton = { Pulsante(stringResource(R.string.non_ora), nonOra) },
    title = { Text(stringResource(R.string.registra_avviso), Modifier.semantics { heading() }, style = Stili.titoloDecisione) },
    text = {
        Text(stringResource(R.string.registra_avviso_testo), Modifier.verticalScroll(rememberScrollState()), style = Stili.testo, color = Colori.bosco)
    },
    shape = Forme.scheda,
    containerColor = Colori.carta,
)

/** Che cosa dire della nota da un'altra schermata. Nullo se è in pausa perché l'ha chiesto la persona, o se non c'è. */
@get:StringRes
val NotaInCorso?.segno: Int?
    get() = when {
        this == null -> null
        fase == Fase.ASCOLTA -> R.string.registra_notifica
        fase == Fase.FINITA -> R.string.registra_da_salvare
        interruzione != null -> R.string.registra_notifica_pausa
        else -> null
    }

/** F-ACQ-06: mentre si registra un segno è sempre visibile, in qualunque schermata. */
@Composable
fun RigaSegno(@StringRes segno: Int, torna: () -> Unit) = Row(
    Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp, vertical = 8.dp)
        .clip(Forme.scheda)
        .background(Colori.foglia)
        .clickable(role = Role.Button, onClick = torna)
        .heightIn(min = 48.dp)
        .padding(horizontal = 16.dp, vertical = 8.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Icon(Icone.voce, null, tint = Colori.bosco)
    Text(stringResource(segno), Modifier.weight(1f), style = Stili.voce, color = Colori.bosco)
}

@Composable
fun RegistraContenuto(
    nota: NotaInCorso?,
    errore: NonRegistrata?,
    permesso: PermessoMicrofono,
    ferme: List<ScansioneFerma>,
    indietro: () -> Unit,
    azioni: AzioniRegistra,
) {
    var chiede by rememberSaveable { mutableStateOf(false) }
    Pagina(
        stringResource(R.string.nota_vocale),
        indietro,
        piede = nota?.let {
            {
                PulsanteLargo(stringResource(R.string.salva), azioni.salva)
                AzioneDistruttiva(
                    stringResource(R.string.butta_via),
                    { if (it.secondi > 0) chiede = true else azioni.butta() },
                    Modifier.fillMaxWidth(),
                )
            }
        },
    ) {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val secondi = nota?.secondi ?: 0
            val letto = tempoLetto(secondi)
            // Già enorme: oltre non ci starebbe "59:59".
            val misura = with(LocalDensity.current) { (72.dp * fontScale.coerceAtMost(SCALA_TEMPO)).toSp() }
            Text(
                tempo(secondi),
                Modifier.semantics { contentDescription = letto },
                style = Stili.numero.copy(fontSize = misura, lineHeight = misura),
                maxLines = 1,
            )
            Barre(nota)
            Text(
                stato(nota, errore, permesso),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = Stili.testo.copy(fontSize = 18.sp, lineHeight = 24.sp),
                textAlign = TextAlign.Center,
            )
            if (nota?.fase != Fase.FINITA) {
                val descrizione = when (nota?.fase) {
                    Fase.ASCOLTA -> R.string.audio_pausa
                    Fase.PAUSA -> R.string.registra_riprendi
                    else -> R.string.registra_comincia
                }
                PulsanteTondo(nota?.fase == Fase.ASCOLTA, stringResource(descrizione), 96.dp, azioni.tocca)
            }
            if (nota == null && permesso == PermessoMicrofono.NEGATO_PER_SEMPRE) {
                Pulsante(stringResource(R.string.apri_impostazioni), azioni.impostazioni)
            }
            if (nota?.interruzione == Interruzione.NASCOSTA) AzioneTesto(stringResource(R.string.apri_impostazioni), azioni.impostazioni)
        }
        Text(
            stringResource(R.string.registra_frase),
            Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            style = Stili.dettaglio,
            color = Colori.muschio,
            textAlign = TextAlign.Center,
        )
        if (ferme.isNotEmpty()) {
            TitoloSezione(stringResource(R.string.registra_ferme))
            SchedaElenco {
                ferme.forEachIndexed { indice, ferma ->
                    if (indice > 0) Divisorio()
                    RigaFerma(ferma, azioni.salvaFerma, azioni.buttaFerma)
                }
            }
        }
    }
    if (chiede && nota != null) ConfermaButta(azioni.butta) { chiede = false }
}

/** Una nota buttata via non passa dal cestino: non si ritrova. */
@Composable
fun ConfermaButta(butta: () -> Unit, chiudi: () -> Unit) = DialogoConferma(
    stringResource(R.string.butta_titolo),
    stringResource(R.string.butta_testo),
    stringResource(R.string.butta_via),
    confermabile = true,
    confermato = butta,
    chiudi = chiudi,
)

@Composable
private fun stato(nota: NotaInCorso?, errore: NonRegistrata?, permesso: PermessoMicrofono): String {
    val restano = nota?.restano
    return when {
        nota == null -> stringResource(
            when {
                permesso != PermessoMicrofono.DATO -> R.string.registra_senza_permesso
                errore == NonRegistrata.MICROFONO -> R.string.registra_microfono_chiuso
                errore == NonRegistrata.SPAZIO -> R.string.registra_senza_spazio
                errore == NonRegistrata.VUOTA -> R.string.registra_vuota
                else -> R.string.registra_pronto
            },
        )
        nota.interruzione != null -> stringResource(
            when (nota.interruzione) {
                Interruzione.MICROFONO_OCCUPATO -> R.string.registra_occupato
                Interruzione.NASCOSTA -> R.string.registra_nascosta
                Interruzione.DETTATURA -> R.string.registra_dettatura
                Interruzione.LIMITE -> R.string.registra_limite
                Interruzione.SPAZIO -> R.string.registra_spazio
                Interruzione.GUASTO -> R.string.registra_guasto
            },
        )
        nota.fase == Fase.PAUSA -> stringResource(R.string.registra_in_pausa)
        restano != null -> pluralStringResource(R.plurals.registra_restano, restano, restano)
        else -> stringResource(R.string.registra_ascolto)
    }
}

/** DESIGN, `Registra`: 28 barre da 6 dp. Quelle ancora senza voce sono più chiare. */
@Composable
private fun Barre(nota: NotaInCorso?) = Row(
    Modifier.height(90.dp).clearAndSetSemantics {},
    horizontalArrangement = Arrangement.spacedBy(5.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    val livelli = nota?.livelli.orEmpty()
    repeat(NoteVocali.BARRE) {
        val livello = livelli.getOrNull(it)
        Box(
            Modifier.width(6.dp).height(BARRA_MINIMA + (BARRA_MASSIMA - BARRA_MINIMA) * (livello ?: 0f).coerceIn(0f, 1f))
                .background(if (livello == null || nota?.fase != Fase.ASCOLTA) BARRA_SPENTA else Colori.felce, CircleShape),
        )
    }
}

private fun Context.puoAscoltare() =
    ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

private fun Context.apriImpostazioni() =
    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))

private const val SCALA_TEMPO = 1.4f
private val BARRA_MINIMA = 6.dp
private val BARRA_MASSIMA = 84.dp

/** Dalla schermata disegnata: il design system non ha ancora questo colore. */
private val BARRA_SPENTA = Color(0xFFB9CDB0)
