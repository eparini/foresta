package app.foresta.famiglia.nucleo

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Esportazione
import app.foresta.contratto.models.StatoEsportazione
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Foresta
import app.foresta.design.componenti.StilePulsante
import app.foresta.famiglia.R
import app.foresta.famiglia.caricamento.Barra
import app.foresta.famiglia.caricamento.caricati
import app.foresta.famiglia.caricamento.misura
import app.foresta.famiglia.comuni.Avviso
import app.foresta.famiglia.comuni.ChiaveCreazione
import app.foresta.famiglia.comuni.DatiMancanti
import app.foresta.famiglia.comuni.ModelloAzioni
import app.foresta.famiglia.comuni.NonAggiornati
import app.foresta.famiglia.comuni.Nota
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.comuni.Pagina
import app.foresta.famiglia.comuni.PulsanteLargo
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.comuni.TitoloSezione
import app.foresta.famiglia.comuni.giorno
import app.foresta.famiglia.comuni.momento
import app.foresta.famiglia.comuni.scadenza
import app.foresta.famiglia.comuni.statoDi
import app.foresta.famiglia.contenuti.FileAperti
import app.foresta.famiglia.contenuti.FilePronto
import app.foresta.famiglia.contenuti.Riletture
import app.foresta.famiglia.contenuti.Uso
import java.time.Instant
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * @property esportazione l'ultima chiesta da questo telefono. Nulla se non ce n'è.
 * @property lettaAlle nullo finché non si sa se ce n'è una.
 * @property scaricati i byte dello ZIP già arrivati, mentre si scarica.
 */
data class StatoEsporta(
    val esportazione: Esportazione? = null,
    val lettaAlle: Instant? = null,
    val inCorso: Boolean = false,
    val errore: ErroreForesta? = null,
    val scaricati: Long? = null,
    val pronto: FilePronto? = null,
    val salvata: Boolean = false,
)

/** F-ESP-01. */
class EsportaModello(
    private val foresta: Foresta,
    operazioni: Operazioni,
    private val file: FileAperti,
    salvato: SavedStateHandle,
) : ModelloAzioni(operazioni) {
    private val _stato = MutableStateFlow(StatoEsporta())
    val stato: StateFlow<StatoEsporta> = _stato.asStateFlow()

    /** Quello di chi ha aperto la schermata, che non gli sopravvive. */
    private val mio = foresta.turno
    private val chiave = ChiaveCreazione(salvato)
    private var lavoro: Job? = null
    private val riletture = Riletture(viewModelScope, foresta.ritorni, ::aggiorna)

    fun visibile(davanti: Boolean) = riletture.davanti(davanti, inCorso = lavoro?.isActive == true, aspetta = aspetta())

    fun aggiorna() {
        lavoro?.cancel()
        riletture.iniziata()
        _stato.update { it.copy(inCorso = true) }
        lavoro = viewModelScope.launch {
            try {
                val ultima = foresta.esportazioni.ultima(mio)
                _stato.update { it.copy(esportazione = ultima, lettaAlle = Instant.now(), inCorso = false, errore = null) }
            } catch (e: ErroreForesta) {
                _stato.update { it.copy(inCorso = false, errore = e) }
            }
            riletture.finita(riuscita = _stato.value.errore == null, aspetta = aspetta())
        }
    }

    private fun aspetta() =
        _stato.value.esportazione?.stato == StatoEsportazione.in_preparazione || _stato.value.errore is ErroreForesta.ReteAssente

    fun prepara() = esegui(continua = false) { mio ->
        val nuova = foresta.esportazioni.crea(mio, chiave.per(StatoEsportazione.in_preparazione))
        chiave.usata()
        _stato.update { it.copy(esportazione = nuova, lettaAlle = Instant.now(), errore = null, salvata = false) }
        riletture.cambiato()
    }

    /** @param dove il documento appena creato da chi ha scelto la cartella. Se non va a buon fine si elimina. */
    fun salva(dove: Uri) = scarica { id, progresso ->
        file.salvaEsportazione(foresta, mio, id, dove, progresso)
        _stato.update { it.copy(salvata = true) }
    }

    fun condividi() = scarica { id, progresso ->
        val indirizzo = file.copiaEsportazione(foresta, mio, id, nome(), progresso)
        _stato.update { it.copy(pronto = FilePronto(indirizzo, MIME_ZIP, Uso.CONDIVIDI)) }
    }

    /** "Foresta 2026-12-25.zip": senza il nome della famiglia, che resterebbe in giro tra i file. */
    fun nome() = "Foresta ${_stato.value.esportazione?.creataIl?.giorno() ?: ""}".trim() + ".zip"

    private fun scarica(blocco: suspend (String, (Long) -> Unit) -> Unit) = esegui(continua = false, rimedio = ::nonCePiu) { mio ->
        _stato.update { it.copy(scaricati = 0, salvata = false) }
        try {
            // Scegliendo la cartella Android può aver chiuso l'app: la schermata non l'ha ancora riletta.
            val id = _stato.value.esportazione?.id ?: foresta.esportazioni.ultima(mio)?.id
                ?: throw ErroreForesta.Rifiutato(404, CodiceErrore.non_trovato)
            blocco(id) { byte ->
                _stato.update { if (byte - (it.scaricati ?: 0) >= PASSO) it.copy(scaricati = byte) else it }
            }
        } finally {
            _stato.update { it.copy(scaricati = null) }
        }
    }

    /** Se è scaduta intanto, o l'indirizzo non vale più, lo dice la rilettura. */
    private fun nonCePiu(errore: ErroreForesta): Boolean {
        if (errore is ErroreForesta.Rifiutato) riletture.cambiato()
        return false
    }

    fun passato(riuscito: Boolean) {
        _stato.update { it.copy(pronto = null) }
        if (!riuscito) avvisa(R.string.nessuna_app)
    }

    override fun testo(errore: ErroreForesta) = when {
        errore is ErroreForesta.Rifiutato && errore.codice == CodiceErrore.non_trovato -> R.string.esporta_non_ce_piu
        errore is ErroreForesta.Rifiutato && errore.codice == CodiceErrore.errore_interno -> R.string.esporta_non_scaricata
        else -> super.testo(errore)
    }

    private companion object {
        /** Ogni quanti byte la barra avanza. */
        const val PASSO = 256L * 1024
    }
}

const val MIME_ZIP = "application/zip"

class AzioniEsporta(val prepara: () -> Unit = {}, val salva: () -> Unit = {}, val condividi: () -> Unit = {}, val riprova: () -> Unit = {})

@Composable
fun Esporta(modello: EsportaModello, indietro: () -> Unit, passa: (FilePronto) -> Boolean) {
    val azione by statoDi(modello)
    val stato by modello.stato.collectAsStateWithLifecycle()
    LifecycleResumeEffect(modello) {
        modello.visibile(true)
        onPauseOrDispose { modello.visibile(false) }
    }
    LaunchedEffect(stato.pronto) { stato.pronto?.let { modello.passato(passa(it)) } }
    val scegli = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(MIME_ZIP)) { dove -> dove?.let(modello::salva) }
    EsportaContenuto(
        stato,
        azione,
        indietro,
        AzioniEsporta(modello::prepara, { scegli.launch(modello.nome()) }, modello::condividi, modello::aggiorna),
    )
}

@Composable
fun EsportaContenuto(stato: StatoEsporta, azione: StatoAzione, indietro: () -> Unit, azioni: AzioniEsporta) {
    val esportazione = stato.esportazione
    val nota = stato.lettaAlle != null
    val pronta = esportazione?.stato == StatoEsportazione.pronta
    Pagina(
        stringResource(R.string.esporta),
        indietro,
        piede = {
            Avviso(azione.avviso)
            if (pronta) {
                PulsanteLargo(stringResource(R.string.esporta_scarica), azioni.salva, abilitato = !azione.inCorso)
                PulsanteLargo(stringResource(R.string.esporta_condividi), azioni.condividi, stile = StilePulsante.PRINCIPALE, abilitato = !azione.inCorso)
            } else if (nota && esportazione?.stato != StatoEsportazione.in_preparazione) {
                val testo = if (esportazione == null) R.string.esporta_prepara else R.string.esporta_di_nuovo
                PulsanteLargo(stringResource(testo), azioni.prepara, abilitato = !azione.inCorso)
            }
        },
    ) {
        NonAggiornati(stato.errore, stato.lettaAlle)
        if (!nota) {
            DatiMancanti(stato.errore, stato.inCorso || stato.errore == null, azioni.riprova, righe = 2)
            return@Pagina
        }
        when (esportazione?.stato) {
            null -> {
                Nota(stringResource(R.string.esporta_cosa))
                Nota(stringResource(R.string.esporta_fuori))
                Nota(stringResource(R.string.esporta_attenzione))
            }
            StatoEsportazione.in_preparazione -> {
                TitoloSezione(stringResource(R.string.esporta_in_preparazione))
                Nota(stringResource(R.string.esporta_in_preparazione_testo, momento(esportazione.creataIl.toInstant())))
            }
            StatoEsportazione.pronta -> Pronta(esportazione, stato)
            StatoEsportazione.errore -> {
                TitoloSezione(stringResource(R.string.esporta_errore))
                Nota(stringResource(R.string.esporta_errore_testo))
            }
            StatoEsportazione.scaduta -> {
                TitoloSezione(stringResource(R.string.esporta_scaduta))
                Nota(stringResource(R.string.esporta_scaduta_testo))
            }
        }
    }
}

@Composable
private fun Pronta(esportazione: Esportazione, stato: StatoEsporta) {
    TitoloSezione(stringResource(R.string.esporta_pronta))
    Nota(
        listOfNotNull(
            stringResource(R.string.esporta_creata, momento(esportazione.creataIl.toInstant())),
            esportazione.dimensioneByte?.let { stringResource(R.string.esporta_pesa, misura(it)) },
            esportazione.scadeIl?.let { stringResource(R.string.esporta_scade, scadenza(it)) },
        ).joinToString(" "),
    )
    esportazione.fileMancanti?.takeIf { it > 0 }?.let { Nota(pluralStringResource(R.plurals.esporta_mancanti, it, it)) }
    val byte = esportazione.dimensioneByte
    when {
        stato.scaricati != null -> {
            if (byte != null && byte > 0) {
                Barra((stato.scaricati.toFloat() / byte).coerceIn(0f, 1f), caricati(stato.scaricati, byte))
            } else {
                Nota(stringResource(R.string.esporta_scarico))
            }
            Nota(stringResource(R.string.esporta_resta))
        }
        stato.salvata -> Nota(stringResource(R.string.esporta_salvata))
    }
    Nota(stringResource(R.string.esporta_attenzione))
}
