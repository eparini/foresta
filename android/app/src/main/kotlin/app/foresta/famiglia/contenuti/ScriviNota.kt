package app.foresta.famiglia.contenuti

import android.content.ClipboardManager
import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.foresta.contratto.models.Famiglia
import app.foresta.contratto.models.NuovaNota
import app.foresta.contratto.models.NuovoContenuto
import app.foresta.contratto.models.Origine
import app.foresta.dati.Foresta
import app.foresta.dati.FormatoJson
import app.foresta.dati.Lettura
import app.foresta.design.componenti.Pulsante
import app.foresta.design.componenti.StilePulsante
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.Avviso
import app.foresta.famiglia.comuni.CampoLungo
import app.foresta.famiglia.comuni.ModelloAzioni
import app.foresta.famiglia.comuni.Nota
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.comuni.Pagina
import app.foresta.famiglia.comuni.PulsanteLargo
import app.foresta.famiglia.comuni.SceltaAree
import app.foresta.famiglia.comuni.SceltaPersone
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.comuni.TitoloSezione
import app.foresta.famiglia.comuni.statoDi
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable

@Serializable
data class TestoNota(
    val testo: String = "",
    val persone: Set<String> = emptySet(),
    val aree: Set<String> = emptySet(),
    val incollata: Boolean = false,
)

/** Ciò che è già partito: per ripeterlo con la stessa chiave deve essere identico, data compresa. */
@Serializable
private data class Spedizione(val nota: TestoNota, val chiave: String, @Contextual val quando: OffsetDateTime)

@Serializable
private data class BozzaNota(val nota: TestoNota, val spedita: Spedizione? = null)

/** @property salvate quante note sono arrivate: la schermata si chiude quando cresce. */
data class StatoNota(
    val pronta: Boolean = false,
    val persone: Set<String> = emptySet(),
    val aree: Set<String> = emptySet(),
    val salvate: Int = 0,
)

/**
 * F-ACQ-04, F-ACQ-05. Uno solo per sessione, e non uno per schermata: chi torna indietro mentre la
 * nota parte e poi riapre ritrova quella, non una copia da inviare di nuovo.
 *
 * Il testo sta anche in una bozza cifrata, finché non è arrivato. Non passa mai dallo stato salvato
 * di Android, che non lo è.
 */
class NotaModello(private val foresta: Foresta, operazioni: Operazioni, private val bozze: Bozze) : ModelloAzioni(operazioni) {
    val testo = TextFieldState()
    private val _stato = MutableStateFlow(StatoNota())
    val stato: StateFlow<StatoNota> = _stato.asStateFlow()
    private val nome = "nota-" + foresta.lettura.value.dati?.io?.utenteId.orEmpty()
    private var incollata = false
    private var spedita: Spedizione? = null

    init {
        viewModelScope.launch {
            bozze.leggi(nome)?.let {
                try {
                    FormatoJson.decodeFromString(BozzaNota.serializer(), it)
                } catch (_: IllegalArgumentException) {
                    null // Scritta da una versione diversa dell'app.
                }
            }?.let {
                spedita = it.spedita
                mostra(it.nota)
            }
            _stato.update { it.copy(pronta = true) }
        }
    }

    private fun mostra(nota: TestoNota) {
        testo.setTextAndPlaceCursorAtEnd(nota.testo)
        incollata = nota.incollata
        _stato.update { it.copy(persone = nota.persone, aree = nota.aree) }
    }

    private fun attuale(): TestoNota {
        val famiglia = foresta.lettura.value.dati?.famiglia
        // Chi è stato rimosso intanto non si vede più tra le scelte, e il server lo rifiuterebbe.
        val persone = famiglia?.membri.orEmpty().map { it.id }.toSet()
        val aree = famiglia?.aree.orEmpty().filter { !it.archiviata }.map { it.id }.toSet()
        return TestoNota(testo.text.toString(), _stato.value.persone intersect persone, _stato.value.aree intersect aree, incollata)
    }

    fun scegliPersone(persone: Set<String>) = _stato.update { it.copy(persone = persone) }

    fun scegliAree(aree: Set<String>) = _stato.update { it.copy(aree = aree) }

    /** Dopo ciò che è già scritto: gli appunti non cancellano una bozza. */
    fun incolla(appunti: String?) {
        if (appunti.isNullOrBlank()) return avvisa(R.string.appunti_vuoti)
        avvisa(null)
        val scritto = testo.text.toString()
        if (scritto.isBlank()) incollata = true
        testo.setTextAndPlaceCursorAtEnd(if (scritto.isBlank()) appunti else scritto.trimEnd() + "\n\n" + appunti)
    }

    fun conserva() {
        if (_stato.value.pronta) scriviBozza()
    }

    private fun scriviBozza(): Job {
        val nota = attuale()
        val vuota = nota.testo.isBlank() && spedita == null
        return bozze.scrivi(nome, if (vuota) null else FormatoJson.encodeToString(BozzaNota.serializer(), BozzaNota(nota, spedita)))
    }

    fun salva() {
        val nota = attuale()
        erroreNota(nota.testo)?.let { return avvisa(it) }
        esegui {
            val invio = spedita?.takeIf { it.nota == nota }
                ?: Spedizione(nota, UUID.randomUUID().toString(), OffsetDateTime.now(ZoneOffset.UTC))
            spedita = invio
            scriviBozza().join() // Prima di partire: se Android chiude l'app, la chiave è già al sicuro.
            foresta.contenuti.creaNota(
                invio.chiave,
                NuovoContenuto(
                    origine = if (nota.incollata) Origine.incolla else Origine.scritta,
                    dataRiferimento = invio.quando,
                    nota = NuovaNota(nota.testo, nota.persone, nota.aree),
                ),
            )
            spedita = null
            // Se intanto si è scritto altro, resta come nuova bozza.
            if (attuale() == nota) {
                mostra(TestoNota())
                _stato.update { it.copy(salvate = it.salvate + 1) }
            }
            scriviBozza()
        }
    }
}

/** Stessi limiti del contratto. */
@StringRes
fun erroreNota(testo: String): Int? = when {
    testo.isBlank() -> R.string.errore_nota_vuota
    testo.length > 50_000 -> R.string.errore_nota_lunga
    else -> null
}

/** Solo il testo: ciò che è negli appunti può anche essere un file o un'immagine. */
private fun appunti(contesto: Context): String? =
    contesto.getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()

/** @param incolla vero se si è scelto "Incolla": gli appunti si leggono una volta, all'apertura. */
@Composable
fun ScriviNota(modello: NotaModello, lettura: Lettura, incolla: Boolean, indietro: () -> Unit) {
    val azione by statoDi(modello)
    val stato by modello.stato.collectAsStateWithLifecycle()
    val contesto = LocalContext.current
    val salvatePrima = remember { stato.salvate }
    LaunchedEffect(stato.salvate) { if (stato.salvate != salvatePrima) indietro() }
    LifecycleResumeEffect(modello) { onPauseOrDispose { modello.conserva() } }
    // Se Android chiude l'app senza preavviso si perde al massimo l'ultima parola.
    LaunchedEffect(modello, stato.pronta) {
        if (stato.pronta) snapshotFlow { modello.testo.text.toString() }.drop(1).collectLatest { delay(500); modello.conserva() }
    }
    var daIncollare by rememberSaveable { mutableStateOf(incolla) }
    LaunchedEffect(stato.pronta) {
        if (stato.pronta && daIncollare) {
            daIncollare = false
            modello.incolla(appunti(contesto))
        }
    }
    val famiglia = lettura.dati?.famiglia ?: return
    ScriviNotaContenuto(
        modello.testo,
        stato,
        famiglia,
        azione,
        indietro,
        { modello.incolla(appunti(contesto)) },
        modello::scegliPersone,
        modello::scegliAree,
        modello::salva,
    )
}

@Composable
fun ScriviNotaContenuto(
    testo: TextFieldState,
    stato: StatoNota,
    famiglia: Famiglia,
    azione: StatoAzione,
    indietro: () -> Unit,
    incolla: () -> Unit,
    scegliPersone: (Set<String>) -> Unit,
    scegliAree: (Set<String>) -> Unit,
    salva: () -> Unit,
) = Pagina(
    stringResource(R.string.nota),
    indietro,
    piede = {
        Avviso(azione.avviso)
        PulsanteLargo(stringResource(R.string.salva_nota), salva, abilitato = stato.pronta && !azione.inCorso)
    },
) {
    if (!stato.pronta) return@Pagina
    CampoLungo(stringResource(R.string.testo), testo)
    Pulsante(stringResource(R.string.incolla_appunti), incolla, stile = StilePulsante.CHIARO)
    TitoloSezione(stringResource(R.string.riguarda_qualcuno))
    SceltaPersone(famiglia, stato.persone, scegliPersone)
    TitoloSezione(stringResource(R.string.riguarda_area))
    SceltaAree(famiglia, stato.aree, scegliAree)
    Nota(stringResource(R.string.nota_aiuto))
}
