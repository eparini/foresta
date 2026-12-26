package app.foresta.famiglia.contenuti

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.foresta.contratto.apis.ContenutiApi.VarianteLeggiUrlFile
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Contenuto
import app.foresta.contratto.models.ErroreElaborazione
import app.foresta.contratto.models.Famiglia
import app.foresta.contratto.models.Pagamento
import app.foresta.contratto.models.StatoContenuto
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Foresta
import app.foresta.dati.FormatoFile
import app.foresta.dati.Lettura
import app.foresta.dati.documento
import app.foresta.design.Colori
import app.foresta.design.Forme
import app.foresta.design.Stili
import app.foresta.design.componenti.Azione
import app.foresta.design.componenti.AzioneDistruttiva
import app.foresta.design.componenti.Divisorio
import app.foresta.design.componenti.Pulsante
import app.foresta.design.componenti.Riga
import app.foresta.design.componenti.RigaErrore
import app.foresta.design.componenti.SchedaElenco
import app.foresta.design.componenti.StilePulsante
import app.foresta.famiglia.R
import app.foresta.famiglia.audio.AscoltoModello
import app.foresta.famiglia.audio.Audio
import app.foresta.famiglia.comuni.Avviso
import app.foresta.famiglia.comuni.DatiMancanti
import app.foresta.famiglia.comuni.DialogoConferma
import app.foresta.famiglia.comuni.Eliminato
import app.foresta.famiglia.comuni.ModelloAzioni
import app.foresta.famiglia.comuni.NonAggiornati
import app.foresta.famiglia.comuni.Nota
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.comuni.Pagina
import app.foresta.famiglia.comuni.Pillola
import app.foresta.famiglia.comuni.PilloleMultiple
import app.foresta.famiglia.comuni.PulsanteLargo
import app.foresta.famiglia.comuni.RigaDato
import app.foresta.famiglia.comuni.SCALA_A_CAPO
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.comuni.TitoloConAzione
import app.foresta.famiglia.comuni.data
import app.foresta.famiglia.comuni.giorno
import app.foresta.famiglia.comuni.giornoDetto
import app.foresta.famiglia.comuni.importo
import app.foresta.famiglia.comuni.importoLetto
import app.foresta.famiglia.comuni.periodo
import app.foresta.famiglia.comuni.scadenza
import app.foresta.famiglia.comuni.statoDi
import app.foresta.famiglia.membri.NonCePiu
import app.foresta.famiglia.proposte.Proposta
import app.foresta.famiglia.proposte.Proposte
import app.foresta.famiglia.proposte.ProposteModello
import app.foresta.famiglia.proposte.VersoProposte
import java.io.InputStream
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class Uso { APRI, CONDIVIDI }

/** Un file da passare a un'altra app. */
class FilePronto(val indirizzo: Uri, val mime: String, val uso: Uso)

/** @property errore dell'ultima lettura: con [contenuto] presente è quello di prima. */
data class StatoDettaglio(
    val contenuto: Contenuto? = null,
    val inCorso: Boolean = false,
    val errore: ErroreForesta? = null,
    val lettoAlle: Instant? = null,
    val anteprima: ImageBitmap? = null,
    val pronto: FilePronto? = null,
    val concluso: Boolean = false,
) {
    /** Cancellato per sempre, magari da un altro telefono. */
    val sparito get() = (errore as? ErroreForesta.Rifiutato)?.codice == CodiceErrore.non_trovato
}

/** F-SEZ-04. */
class DettaglioModello(
    private val foresta: Foresta,
    private val operazioni: Operazioni,
    private val file: FileAperti,
    private val id: String,
) : ModelloAzioni(operazioni) {
    private val _stato = MutableStateFlow(StatoDettaglio())
    val stato: StateFlow<StatoDettaglio> = _stato.asStateFlow()

    /** Quello di chi ha aperto la schermata, che non gli sopravvive. */
    private val mio = foresta.turno
    private var lavoro: Job? = null
    private var anteprima: Job? = null
    private val riletture = Riletture(viewModelScope, foresta.ritorni, ::aggiorna)

    init {
        viewModelScope.launch {
            foresta.contenuti.cambiamenti.collect { cambiamento ->
                if (cambiamento.id != null && cambiamento.id != id) return@collect
                cambiamento.dopo?.let(::mostra)
                riletture.cambiato()
            }
        }
        // Gli elementi collegati fanno parte del contenuto (F-SEZ-04).
        viewModelScope.launch { foresta.voci.cambiamenti.collect { riletture.cambiato() } }
    }

    fun visibile(davanti: Boolean) = riletture.davanti(davanti, inCorso = lavoro?.isActive == true, aspetta = aspetta())

    fun aggiorna() {
        if (_stato.value.concluso) return
        lavoro?.cancel()
        riletture.iniziata()
        _stato.update { it.copy(inCorso = true, errore = it.errore.takeIf { _ -> it.contenuto != null }) }
        lavoro = viewModelScope.launch {
            foresta.lettura.value.errore?.let { if (it is ErroreForesta.ReteAssente) ricorda(it) } // Si sa già che manca la rete: non si aspetta.
            try {
                mostra(foresta.contenuti.leggi(mio, id))
                _stato.update { it.copy(inCorso = false, errore = null, lettoAlle = Instant.now()) }
            } catch (e: ErroreForesta) {
                ricorda(e)
                _stato.update { it.copy(inCorso = false, errore = e) }
            }
            riletture.finita(riuscita = _stato.value.errore == null, aspetta = aspetta())
        }
    }

    /** Se il server non risponde si vede com'era l'ultima volta, anche a processo chiuso. */
    private suspend fun ricorda(motivo: ErroreForesta) {
        if (_stato.value.contenuto != null) return
        val ricordato = foresta.dallaCopia(motivo) { foresta.contenuti.leggi(mio, id) } ?: return
        _stato.update { it.copy(contenuto = ricordato.dati, errore = motivo, lettoAlle = ricordato.alle) }
    }

    private fun aspetta() = _stato.value.contenuto?.let { inLettura(it.stato, it.elaborazione) } == true ||
        _stato.value.errore is ErroreForesta.ReteAssente

    private fun mostra(contenuto: Contenuto) {
        _stato.update { it.copy(contenuto = contenuto) }
        if (!contenuto.haAnteprima || _stato.value.anteprima != null || anteprima?.isActive == true) return
        anteprima = viewModelScope.launch {
            try {
                val immagine = foresta.contenuti.scarica(mio, id, VarianteLeggiUrlFile.anteprima, ::immagine)
                _stato.update { it.copy(anteprima = immagine) }
            } catch (_: ErroreForesta) {
                // Resta l'icona: il documento si può comunque aprire.
            }
        }
    }

    fun rispondi(opzioneId: String) {
        val contenuto = _stato.value.contenuto ?: return
        val domanda = contenuto.domandaVerifica ?: return
        esegui { foresta.contenuti.modifica(it, id, contenuto.etag, risposta(domanda, opzioneId)) }
    }

    fun riprova() = esegui { foresta.contenuti.riprova(it, id) }

    fun ripristina() = esegui { foresta.contenuti.ripristina(it, id) }

    fun segnaPagato(pagamento: Pagamento) = esegui { foresta.voci.segnaPagato(it, pagamento.id, pagamento.etag) }

    /** @param collegati anche gli eventi e i pagamenti confermati nati da qui (F-ELI-04). */
    fun elimina(collegati: Boolean = false) {
        // Un invio in corso non passa dal cestino: non c'è nulla da ripristinare.
        val nelCestino = _stato.value.contenuto?.stato != StatoContenuto.in_caricamento
        esegui { mio ->
            foresta.contenuti.elimina(mio, id, collegati)
            if (nelCestino) operazioni.eliminato(Eliminato(Eliminato.Tipo.CONTENUTO, id))
            _stato.update { it.copy(concluso = true) }
        }
    }

    fun prepara(uso: Uso) {
        val documento = _stato.value.contenuto?.documento ?: return
        esegui(continua = false) { mio ->
            val indirizzo = file.copia(foresta, mio, id, documento)
            _stato.update { it.copy(pronto = FilePronto(indirizzo, documento.mime, uso)) }
        }
    }

    fun passato(riuscito: Boolean) {
        _stato.update { it.copy(pronto = null) }
        if (!riuscito) avvisa(R.string.nessuna_app)
    }
}

/** Grande quanto serve sullo schermo, anche se il file è enorme. */
private fun immagine(dati: InputStream): ImageBitmap? {
    val byte = dati.readBytes()
    val misure = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(byte, 0, byte.size, misure)
    val opzioni = BitmapFactory.Options().apply {
        inSampleSize = 1
        while (maxOf(misure.outWidth, misure.outHeight) / inSampleSize > 1_000) inSampleSize *= 2
    }
    return BitmapFactory.decodeByteArray(byte, 0, byte.size, opzioni)?.asImageBitmap()
}

/**
 * @param subito arrivando da una fonte che dice la pagina, il visore si apre da sé (F-CHA-02).
 * @param mostra apre il visore, per i file che sa mostrare.
 * @param secondo di un audio, se si arriva da una fonte che lo dice: si apre lì, senza suonare.
 */
@Composable
fun Dettaglio(
    modello: DettaglioModello,
    lettura: Lettura,
    indietro: () -> Unit,
    correggi: () -> Unit,
    passa: (FilePronto) -> Boolean,
    condividiTesto: (String) -> Unit,
    subito: Boolean = false,
    mostra: () -> Unit,
    proposte: ProposteModello,
    versoProposte: VersoProposte,
    ascolto: AscoltoModello,
    secondo: Int? = null,
) {
    val azione by statoDi(modello)
    LifecycleResumeEffect(modello) {
        modello.visibile(true)
        onPauseOrDispose { modello.visibile(false) }
    }
    val stato by modello.stato.collectAsStateWithLifecycle()
    LaunchedEffect(stato.concluso) { if (stato.concluso) indietro() }
    LaunchedEffect(stato.pronto) { stato.pronto?.let { modello.passato(passa(it)) } }
    val famiglia = lettura.dati?.famiglia
    val contenuto = stato.contenuto
    val mostrabile = contenuto?.documento?.let { FormatoFile.mostrabile(it.mime) } == true
    var daMostrare by rememberSaveable { mutableStateOf(subito) }
    LaunchedEffect(contenuto != null) {
        if (contenuto == null || !daMostrare) return@LaunchedEffect
        daMostrare = false // Chi torna indietro resta nel dettaglio.
        if (mostrabile && contenuto.eliminatoIl == null && contenuto.stato != StatoContenuto.in_caricamento) mostra()
    }
    if (stato.sparito) {
        NonCePiu(indietro)
    } else if (famiglia == null || contenuto == null) {
        Pagina(stringResource(R.string.app_name), indietro) {
            DatiMancanti(stato.errore, stato.inCorso || stato.errore == null, modello::aggiorna)
        }
    } else {
        DettaglioContenuto(
            contenuto,
            stato.anteprima,
            famiglia,
            azione,
            indietro,
            correggi,
            modello::rispondi,
            modello::riprova,
            modello::ripristina,
            modello::elimina,
            usa = { uso ->
                when {
                    contenuto.testo != null -> condividiTesto(contenuto.testo.orEmpty())
                    uso == Uso.APRI && mostrabile -> mostra()
                    else -> modello.prepara(uso)
                }
            },
            avviso = { NonAggiornati(stato.errore, stato.lettoAlle) },
            audio = { Audio(ascolto, contenuto, mostraPunto = secondo != null, trascrivi = modello::riprova.takeUnless { azione.inCorso }) },
            collegati = AzioniCollegati(
                evento = { id -> contenuto.collegati.eventi.find { it.id == id }?.let { versoProposte.apri?.invoke(Proposta.DiEvento(it)) } },
                pagamento = { id -> contenuto.collegati.pagamenti.find { it.id == id }?.let { versoProposte.apri?.invoke(Proposta.DiPagamento(it)) } },
                segnaPagato = modello::segnaPagato,
                proposte = { Proposte(proposte, it, lettura.dati?.io?.membroId, versoProposte) },
            ),
        )
    }
}

@Composable
fun DettaglioContenuto(
    contenuto: Contenuto,
    anteprima: ImageBitmap?,
    famiglia: Famiglia,
    azione: StatoAzione,
    indietro: () -> Unit,
    correggi: () -> Unit,
    rispondi: (String) -> Unit,
    riprova: () -> Unit,
    ripristina: () -> Unit,
    elimina: (Boolean) -> Unit,
    usa: (Uso) -> Unit,
    avviso: @Composable () -> Unit = {},
    audio: @Composable () -> Unit = {},
    collegati: AzioniCollegati = AzioniCollegati(),
) {
    var chiede by rememberSaveable { mutableStateOf(false) }
    var ancheCollegati by rememberSaveable { mutableStateOf(false) }
    val eliminato = contenuto.eliminatoIl != null
    val caricato = contenuto.stato != StatoContenuto.in_caricamento
    Pagina(
        contenuto.titolo,
        indietro,
        avviso = avviso,
        piede = {
            Avviso(azione.avviso)
            when {
                eliminato -> PulsanteLargo(stringResource(R.string.ripristina), ripristina, abilitato = !azione.inCorso)
                contenuto.testo != null || caricato && contenuto.documento != null -> Comandi(contenuto, azione, usa)
            }
        },
    ) {
        Situazione(contenuto, azione, rispondi, correggi, riprova)
        if (contenuto.elaborazione.incompleta) {
            SchedaElenco { Riga(stringResource(R.string.incompleta), dettaglio = stringResource(R.string.incompleta_testo)) }
        }
        // Una decisione per schermata: prima la domanda sul contenuto.
        if (!eliminato && contenuto.stato != StatoContenuto.da_verificare) Decisioni(contenuto, azione, collegati)
        Presentazione(contenuto, anteprima, famiglia)
        if (!eliminato && caricato && contenuto.documento?.let { FormatoFile.audio(it.mime) } == true) audio()
        contenuto.testo?.let { testo ->
            SelectionContainer {
                Text(testo, Modifier.fillMaxWidth().clip(Forme.scheda).background(Colori.carta).padding(16.dp))
            }
        }
        if (caricato) DatiLetti(contenuto, correggi.takeUnless { eliminato })
        ElementiCollegati(contenuto, famiglia, collegati)
        if (!eliminato) {
            AzioneDistruttiva(
                stringResource(if (caricato) R.string.sposta_nel_cestino else R.string.annulla_invio),
                { ancheCollegati = false; chiede = true },
                Modifier.fillMaxWidth(),
            )
        }
    }
    if (chiede) {
        val nati = NatiDaQui(contenuto)
        DialogoConferma(
            stringResource(if (caricato) R.string.elimina_titolo else R.string.annulla_invio_titolo),
            stringResource(if (caricato) R.string.elimina_testo else R.string.annulla_invio_testo),
            stringResource(if (caricato) R.string.sposta_nel_cestino else R.string.annulla_invio),
            !azione.inCorso,
            { elimina(ancheCollegati && !nati.nessuno) },
            scelta = if (nati.nessuno) null else { { PilloleMultiple(listOf(Pillola(anche(nati), ancheCollegati) { ancheCollegati = it })) } },
        ) { chiede = false }
    }
}

/** Ciò che c'è da sapere o da decidere adesso, prima del resto. */
@Composable
private fun Situazione(contenuto: Contenuto, azione: StatoAzione, rispondi: (String) -> Unit, correggi: () -> Unit, riprova: () -> Unit) {
    when {
        contenuto.eliminatoIl != null -> SchedaElenco {
            Riga(
                stringResource(R.string.nel_cestino),
                dettaglio = contenuto.cancellazioneIl?.let { stringResource(R.string.cancello, scadenza(it)) },
            )
        }
        contenuto.stato == StatoContenuto.da_verificare ->
            PannelloVerifica(contenuto.sintesi(), azione, rispondi, correggi, apri = null)
        // Riprovare darebbe lo stesso risultato.
        contenuto.stato == StatoContenuto.errore && contenuto.elaborazione.errore == ErroreElaborazione.audio_troppo_lungo -> SchedaElenco {
            Riga(stringResource(R.string.lettura_fallita), dettaglio = stringResource(R.string.causa_audio_lungo))
        }
        contenuto.stato == StatoContenuto.errore -> SchedaElenco {
            RigaErrore(stringResource(R.string.lettura_fallita), stringResource(causa(contenuto.elaborazione.errore)), riprova)
        }
        else -> statoLettura(contenuto.stato, contenuto.elaborazione, contenuto.categoria)?.let {
            SchedaElenco { Riga(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        }
    }
}

@Composable
private fun Presentazione(contenuto: Contenuto, anteprima: ImageBitmap?, famiglia: Famiglia) {
    val persone = famiglia.membri.filter { it.id in contenuto.personeIds }.map { it.nome }
    // Il contratto dà solo l'identificativo: di chi è stato rimosso qui non si conosce più il nome.
    val rimosse = contenuto.personeIds.size - persone.size
    val etichette = persone + listOfNotNull(stringResource(R.string.persona_rimossa).takeIf { rimosse > 0 }) +
        famiglia.aree.filter { it.id in contenuto.areeIds }.map { it.nome }
    val testi: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            contenuto.riassunto?.let { Text(it) }
            if (etichette.isNotEmpty()) Etichette(etichette)
            Text(
                stringResource(R.string.aggiunto_da, contenuto.creatoDa.nome, giornoDetto(contenuto.creatoIl.giorno())),
                style = Stili.dettaglio,
                color = Colori.muschio,
            )
            if (contenuto.stato == StatoContenuto.pronto && contenuto.documento?.run { !testoRicercabile && !trascrivibile } == true) {
                Text(stringResource(R.string.non_ricercabile), style = Stili.dettaglio, color = Colori.muschio)
            }
        }
    }
    if (anteprima == null) return testi()
    val immagine: @Composable () -> Unit = {
        Image(
            anteprima,
            stringResource(R.string.anteprima),
            Modifier.size(104.dp, 138.dp).clip(Forme.campo).background(Colori.carta),
            contentScale = ContentScale.Crop,
        )
    }
    if (LocalDensity.current.fontScale >= SCALA_A_CAPO) {
        immagine()
        testi()
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            immagine()
            testi()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Etichette(nomi: List<String>) = FlowRow(
    Modifier.semantics(mergeDescendants = true) {},
    horizontalArrangement = Arrangement.spacedBy(6.dp),
    verticalArrangement = Arrangement.spacedBy(6.dp),
) {
    nomi.forEach {
        Text(it, Modifier.clip(CircleShape).background(Colori.foglia).padding(horizontal = 14.dp, vertical = 6.dp), style = Stili.voce)
    }
}

/** @param correggi nullo se ora non si può correggere. */
@Composable
private fun DatiLetti(contenuto: Contenuto, correggi: (() -> Unit)?) {
    val dati = contenuto.datiEstratti
    val oggi = LocalDate.now()
    val righe = buildList {
        contenuto.tipoDocumento?.let { add(Triple(R.string.tipo, stringResource(it.nome), null)) }
        dati.fornitore?.let { add(Triple(R.string.fornitore, it, null)) }
        dati.importoCentesimi?.let { add(Triple(R.string.importo, importo(it, dati.valuta), importoLetto(it, dati.valuta))) }
        dati.scadenza?.let { add(Triple(R.string.scadenza, giornoDetto(it, oggi), null)) }
        periodo(dati.periodoDa, dati.periodoA, oggi)?.let { add(Triple(R.string.periodo, it, null)) }
        contenuto.dataDocumento?.let { add(Triple(R.string.data_documento, data(it, oggi), null)) }
    }
    TitoloConAzione(
        stringResource(if (contenuto.testo == null) R.string.cosa_ho_letto else R.string.dati_nota),
        correggi?.let { Azione(stringResource(R.string.correggi), it) },
    )
    if (righe.isEmpty()) {
        Nota(stringResource(if (inLettura(contenuto.stato, contenuto.elaborazione)) R.string.ancora_nessun_dato else R.string.nessun_dato))
        return
    }
    SchedaElenco {
        righe.forEachIndexed { indice, (nome, valore, letto) ->
            if (indice > 0) Divisorio()
            RigaDato(stringResource(nome), valore, letto)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Comandi(contenuto: Contenuto, azione: StatoAzione, usa: (Uso) -> Unit) =
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (contenuto.testo == null) {
            val pdf = contenuto.documento?.mime == "application/pdf"
            val testo = when {
                azione.inCorso -> R.string.attendi
                pdf -> R.string.apri_pdf
                else -> R.string.apri_file
            }
            Pulsante(stringResource(testo), { usa(Uso.APRI) }, Modifier.weight(1f), abilitato = !azione.inCorso)
        }
        Pulsante(
            stringResource(R.string.condividi),
            { usa(Uso.CONDIVIDI) },
            if (contenuto.testo == null) Modifier else Modifier.weight(1f),
            StilePulsante.CHIARO,
            abilitato = !azione.inCorso,
        )
    }
