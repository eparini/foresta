package app.foresta.famiglia.nucleo

import android.app.Activity
import android.content.IntentSender
import android.net.Uri
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.foresta.contratto.models.Origine
import app.foresta.contratto.models.StatoContenuto
import app.foresta.dati.Caricamenti
import app.foresta.dati.ErroreForesta
import app.foresta.dati.EsitoCopia
import app.foresta.dati.Fermo
import app.foresta.dati.FileInCarico
import app.foresta.dati.FormatoFile
import app.foresta.dati.Lettura
import app.foresta.dati.Mancanti
import app.foresta.dati.Sorgente
import app.foresta.dati.StatoCaricamento
import app.foresta.dati.StatoSessione
import app.foresta.dati.Turno
import app.foresta.dati.Utente
import app.foresta.dati.nuovoUlid
import app.foresta.design.Colori
import app.foresta.design.Forme
import app.foresta.design.IconaVoce
import app.foresta.design.Icone
import app.foresta.design.Stili
import app.foresta.design.componenti.Divisorio
import app.foresta.design.componenti.IconaSuFondo
import app.foresta.design.componenti.SchedaElenco
import app.foresta.famiglia.Dipendenze
import app.foresta.famiglia.R
import app.foresta.famiglia.caricamento.AzioniCarico
import app.foresta.famiglia.caricamento.AzioniScanner
import app.foresta.famiglia.caricamento.EsitoScansione
import app.foresta.famiglia.caricamento.FinestraScanner
import app.foresta.famiglia.caricamento.MostraAvanzamento
import app.foresta.famiglia.caricamento.Notifiche
import app.foresta.famiglia.caricamento.PERMESSO_NOTIFICHE
import app.foresta.famiglia.caricamento.Preparazione
import app.foresta.famiglia.caricamento.MotivoFerma
import app.foresta.famiglia.caricamento.RigaCarico
import app.foresta.famiglia.caricamento.RigaFerma
import app.foresta.famiglia.caricamento.RigaIlleggibili
import app.foresta.famiglia.caricamento.RigaPersi
import app.foresta.famiglia.caricamento.RigaRifiutata
import app.foresta.famiglia.caricamento.Rifiutato
import app.foresta.famiglia.caricamento.ScansioneFerma
import app.foresta.famiglia.caricamento.StatoScanner
import app.foresta.famiglia.caricamento.accettabili
import app.foresta.famiglia.caricamento.aggiungiDa
import app.foresta.famiglia.caricamento.chiediNotifiche
import app.foresta.famiglia.caricamento.rifiutato
import app.foresta.famiglia.comuni.Nota
import app.foresta.famiglia.comuni.Pagina
import app.foresta.famiglia.comuni.SCALA_A_CAPO
import app.foresta.famiglia.comuni.TitoloSezione
import app.foresta.famiglia.contenuti.ElencoModello
import app.foresta.famiglia.contenuti.RigaContenuto
import app.foresta.famiglia.contenuti.StatoElenco
import app.foresta.famiglia.contenuti.statoElenco
import java.io.File
import java.time.LocalDate
import java.time.OffsetDateTime
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * @property file quelli in coda: di un file caricato si vede già il contenuto.
 * @property copio quanti file scelti si stanno ancora copiando.
 */
data class StatoAggiungi(
    val file: List<FileInCarico> = emptyList(),
    val fermo: Fermo? = null,
    val copio: Int = 0,
    val rifiutati: List<Rifiutato> = emptyList(),
    val oltre: Boolean = false,
    val scanner: StatoScanner = StatoScanner.FERMO,
    val ferme: List<ScansioneFerma> = emptyList(),
    val mancanti: Mancanti = Mancanti(),
)

/** F-ACQ-02, F-ACQ-14. Qui chi sceglie un file ha già detto di aggiungerlo. */
class AggiungiModello(
    private val dipendenze: Dipendenze,
    private val salvato: SavedStateHandle,
) : ViewModel() {
    private val foresta = dipendenze.foresta
    private val coda = dipendenze.caricamenti
    private val ferme = dipendenze.scansioniFerme
    private val _stato = MutableStateFlow(StatoAggiungi())
    val stato: StateFlow<StatoAggiungi> = combine(_stato, coda.file, coda.coda, ferme.mie, coda.mancanti) { stato, file, coda, ferme, mancanti ->
        stato.copy(
            file = file.filter { it.stato != StatoCaricamento.CARICATO && it.stato != StatoCaricamento.PREPARATO }.reversed(),
            fermo = coda.fermo,
            ferme = ferme,
            mancanti = mancanti,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, _stato.value)

    /** La copia arriva in fondo anche se si torna indietro. Ogni file parte appena è al sicuro. */
    fun scelti(indirizzi: List<Uri>) {
        if (indirizzi.isEmpty()) return
        val buoni = dipendenze.contesto.accettabili(indirizzi)
        val file = buoni.take(FormatoFile.FILE_MASSIMI)
        _stato.update { it.copy(copio = it.copio + file.size, rifiutati = emptyList(), oltre = buoni.size > file.size) }
        val lottoId = nuovoUlid()
        nellaCoda { mio ->
            var restano = file.size
            try {
                file.forEach { indirizzo ->
                    val no = aggiungiDa(dipendenze.contesto, mio, lottoId, Origine.file, indirizzo)
                    restano--
                    _stato.update { it.copy(copio = it.copio - 1, rifiutati = it.rifiutati + listOfNotNull(no)) }
                }
            } finally {
                _stato.update { it.copy(copio = it.copio - restano) }
            }
        }
    }

    fun aggiungiComunque(file: FileInCarico) = nellaCoda { aggiungiComunque(it, file.id) }
    fun riprova() = nellaCoda { riprova(it) }
    fun eliminaIlleggibili() = nellaCoda { eliminaIlleggibili() }
    fun chiudiPersi() = nellaCoda { dimenticaPersi() }
    fun togli(file: FileInCarico) = nellaCoda { togli(it, file.id) }

    /** Chi ha toccato Scansiona, finché lo scanner non ha finito. */
    private var richiesta: Pair<Turno, Utente>? = null

    /** F-ACQ-07. */
    fun scansiona() {
        if (_stato.value.scanner != StatoScanner.FERMO) return
        val utente = foresta.utente.value ?: return mostra(StatoScanner.NON_RIUSCITO)
        richiesta = foresta.turno to utente
        mostra(if (dipendenze.avvisoScanner.letto(utente.utenteId)) StatoScanner.APRO else StatoScanner.AVVISO)
    }

    fun continuaScansione() {
        val (_, utente) = richiesta ?: return chiudiScanner()
        if (_stato.value.scanner != StatoScanner.AVVISO) return
        dipendenze.avvisoScanner.segnaLetto(utente.utenteId)
        mostra(StatoScanner.APRO)
    }

    fun chiudiScanner() = mostra(StatoScanner.FERMO)

    private fun mostra(scanner: StatoScanner) = _stato.update { it.copy(scanner = scanner) }

    /** Con [StatoScanner.APRO]. Si può interrompere e ripetere, per esempio se lo schermo ruota. */
    suspend fun apriScanner(attivita: Activity, avvia: (IntentSender) -> Unit) {
        val (mio, utente) = richiesta ?: return chiudiScanner()
        val preparazione = withTimeoutOrNull(ATTESA_SCANNER) { dipendenze.scanner.prepara(attivita) } ?: Preparazione.NonPronto
        when (preparazione) {
            is Preparazione.Pronto -> {
                chiudiScanner()
                if (foresta.turno !== mio || foresta.utente.value != utente) return
                // Android può chiudere l'app con lo scanner davanti: al rientro resta solo questo.
                salvato[UTENTE] = utente.utenteId
                salvato[FAMIGLIA] = utente.famigliaId
                avvia(preparazione.apri)
            }
            Preparazione.NonSupportato -> mostra(StatoScanner.NON_SUPPORTATO)
            Preparazione.NonPronto -> mostra(StatoScanner.NON_PRONTO)
            Preparazione.NonRiuscita -> mostra(StatoScanner.NON_RIUSCITO)
        }
    }

    /** @return vero se c'è un PDF da aggiungere. */
    fun scansionato(risultato: ActivityResult): Boolean {
        val mio = richiesta?.first
        val utenteId = salvato.remove<String>(UTENTE)
        val famigliaId = salvato.remove<String>(FAMIGLIA)
        richiesta = null
        val esito = dipendenze.scanner.esito(risultato)
        if (esito is EsitoScansione.Pdf) {
            val nome = dipendenze.contesto.getString(R.string.scansione_nome, LocalDate.now(dipendenze.orologioLocale()))
            if (utenteId == null || famigliaId == null) { // Non si sa di chi è.
                dipendenze.operazioni.ambito.launch { dipendenze.scanner.elimina(esito.file) }
                return false
            }
            accoda(ferme.prendi(esito.file, nome, Utente(utenteId, famigliaId)), mio)
            return true
        }
        if (esito == EsitoScansione.NonRiuscita) mostra(StatoScanner.NON_RIUSCITO)
        dipendenze.operazioni.ambito.launch {
            dipendenze.scanner.svuota()
            if (esito == EsitoScansione.Annullata && !dipendenze.scanner.pronto() && _stato.value.scanner == StatoScanner.FERMO) {
                mostra(StatoScanner.NON_PRONTO)
            }
        }
        return false
    }

    /** Arriva in fondo anche se si torna indietro. Il PDF si elimina solo se è in coda, o se riprovare non servirebbe. */
    private fun accoda(scansione: ScansioneFerma, mio: Turno?) {
        _stato.update { it.copy(copio = it.copio + 1, rifiutati = emptyList(), oltre = false) }
        dipendenze.operazioni.ambito.launch {
            var ferma: MotivoFerma? = MotivoFerma.INTERROTTA
            try {
                val suo = turnoDi(mio, scansione.utente) ?: return@launch
                val pdf = scansione.pdf
                // Un passo solo: o è in coda, o il PDF è ancora qui, anche se Android chiude l'app a metà.
                val esito = coda.aggiungi(suo, nuovoUlid(), Origine.scanner, Sorgente(scansione.nome, "application/pdf", pdf) { pdf.inputStream() })
                ferma = when {
                    esito == EsitoCopia.SenzaSpazio -> MotivoFerma.SPAZIO
                    esito == EsitoCopia.NonProtetto -> MotivoFerma.PROTEZIONE
                    esito == EsitoCopia.NonLeggibile && pdf.exists() -> MotivoFerma.INTERROTTA
                    else -> null
                }
                if (ferma == null) {
                    _stato.update { it.copy(rifiutati = it.rifiutati + listOfNotNull(esito.rifiutato(scansione.nome, R.string.scansione_illeggibile))) }
                }
            } catch (_: ErroreForesta) {
                // Chi ha scansionato non è più dentro: la ritrova se rientra.
            } finally {
                withContext(NonCancellable) { ferma?.let { ferme.tieni(scansione, it) } ?: ferme.elimina(scansione) }
                _stato.update { it.copy(copio = it.copio - 1) }
            }
        }
    }

    /** Senza rifare la scansione. */
    fun riprovaScansione(ferma: ScansioneFerma) {
        if (ferme.riprendi(ferma)) accoda(ferma, foresta.turno)
    }

    fun togliScansione(ferma: ScansioneFerma) {
        dipendenze.operazioni.ambito.launch { ferme.togli(ferma) }
    }

    /**
     * @param mio nullo se intanto Android ha chiuso l'app: allora vale quello di adesso.
     * @return nullo se dentro non c'è più [utente], in quel nucleo.
     */
    private suspend fun turnoDi(mio: Turno?, utente: Utente): Turno? {
        foresta.avvia()
        val turno = mio ?: foresta.turno
        if (foresta.statoSessione.value != StatoSessione.Aperta) return null
        if (foresta.utente.value == null) foresta.aggiorna()
        return turno.takeIf { foresta.turno === it && foresta.utente.value == utente }
    }

    /** Con il turno del tocco. */
    private fun nellaCoda(azione: suspend Caricamenti.(Turno) -> Unit) {
        val mio = foresta.turno
        dipendenze.operazioni.ambito.launch {
            try {
                coda.azione(mio)
            } catch (_: ErroreForesta.SessioneFinita) {
                // Si torna all'accesso, che lo spiega.
            }
        }
    }

    private companion object {
        const val UTENTE = "scansioneUtente"
        const val FAMIGLIA = "scansioneFamiglia"

        /** Oltre, Play Services non risponde: meglio proporre altro che restare fermi. */
        val ATTESA_SCANNER = 15.seconds
    }
}

/** La registrazione (F-ACQ-06) compare quando funziona. */
@Composable
fun Aggiungi(
    modello: AggiungiModello,
    notifiche: Notifiche,
    voci: ElencoModello,
    lettura: Lettura,
    indietro: () -> Unit,
    scrivi: () -> Unit,
    incolla: () -> Unit,
    apri: (String) -> Unit,
) {
    val elenco by statoElenco(voci)
    val stato by modello.stato.collectAsStateWithLifecycle()
    val contesto = LocalContext.current
    MostraAvanzamento(notifiche)
    val permesso = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val scelta = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { scelti ->
        modello.scelti(scelti)
        if (scelti.isNotEmpty() && contesto.chiediNotifiche()) permesso.launch(PERMESSO_NOTIFICHE)
    }
    val apriScanner = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { risultato ->
        if (modello.scansionato(risultato) && contesto.chiediNotifiche()) permesso.launch(PERMESSO_NOTIFICHE)
    }
    val attivita = LocalActivity.current
    LaunchedEffect(stato.scanner, attivita) {
        if (stato.scanner == StatoScanner.APRO && attivita != null) {
            modello.apriScanner(attivita) { apriScanner.launch(IntentSenderRequest.Builder(it).build()) }
        }
    }
    AggiungiContenuto(
        lettura,
        elenco,
        stato,
        indietro,
        scegli = { scelta.launch(arrayOf("*/*")) },
        scrivi,
        incolla,
        apri,
        AzioniCarico(
            apri = { file ->
                file.esistenteId?.let(apri)
                modello.togli(file)
            },
            aggiungiComunque = modello::aggiungiComunque,
            riprova = modello::riprova,
            togli = modello::togli,
        ),
        AzioniScanner(
            modello::scansiona,
            modello::continuaScansione,
            modello::chiudiScanner,
            riprova = modello::riprovaScansione,
            togli = modello::togliScansione,
        ),
        modello::chiudiPersi,
        modello::eliminaIlleggibili,
    )
}

@Composable
fun AggiungiContenuto(
    lettura: Lettura,
    elenco: StatoElenco,
    stato: StatoAggiungi,
    indietro: () -> Unit,
    scegli: () -> Unit,
    scrivi: () -> Unit,
    incolla: () -> Unit,
    apri: (String) -> Unit,
    azioni: AzioniCarico,
    scanner: AzioniScanner,
    chiudiPersi: () -> Unit = {},
    eliminaIlleggibili: () -> Unit = {},
) {
    val dati = lettura.dati ?: return
    val famiglia = dati.famiglia ?: return
    // F-ACQ-14. Il contratto non filtra per autore: si guarda tra gli ultimi arrivi.
    val ieri = OffsetDateTime.now().minusDays(1)
    val inCoda = stato.file.mapNotNull { it.contenutoId }.toSet()
    val aggiunti = elenco.voci.orEmpty()
        .filter { it.creatoDa.membroId == dati.io.membroId && it.creatoIl.isAfter(ieri) }
        .filter { it.stato != StatoContenuto.in_caricamento || it.id !in inCoda } // La coda ne sa di più.
        .take(APPENA_AGGIUNTI)
    FinestraScanner(stato.scanner, scanner, scegli)
    Pagina(stringResource(R.string.aggiungi), indietro, lettura = lettura) {
        RiquadroScanner(stato.scanner == StatoScanner.APRO, scanner.scansiona)
        Riquadro(IconaVoce.IMMAGINE, stringResource(R.string.foto_o_file), scegli)
        val nota: @Composable (Modifier) -> Unit = { Riquadro(IconaVoce.NOTE, stringResource(R.string.scrivi_nota), scrivi, it) }
        val appunti: @Composable (Modifier) -> Unit = { Riquadro(IconaVoce.DOCUMENTO, stringResource(R.string.incolla), incolla, it) }
        if (LocalDensity.current.fontScale >= SCALA_A_CAPO) {
            nota(Modifier)
            appunti(Modifier)
        } else {
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                nota(Modifier.weight(1f).fillMaxHeight())
                appunti(Modifier.weight(1f).fillMaxHeight())
            }
        }
        Nota(stringResource(R.string.aggiungi_suggerimento))
        if (stato.copio > 0) Nota(stringResource(R.string.condividi_preparo))
        if (stato.oltre) Nota(stringResource(R.string.scelti_troppi, FormatoFile.FILE_MASSIMI))
        val righe = buildList<@Composable () -> Unit> {
            if (stato.mancanti.persi) add { RigaPersi(chiudiPersi) }
            if (stato.mancanti.illeggibili) add { RigaIlleggibili(eliminaIlleggibili) }
            stato.rifiutati.forEach { add { RigaRifiutata(it) } }
            stato.ferme.forEach { add { RigaFerma(it, scanner.riprova, scanner.togli) } }
            stato.file.forEach { add { RigaCarico(it, stato.fermo, azioni) } }
            aggiunti.forEach { add { RigaContenuto(it, famiglia, { apri(it.id) }) } }
        }
        if (righe.isEmpty()) return@Pagina
        TitoloSezione(stringResource(R.string.appena_aggiunti))
        SchedaElenco {
            righe.forEachIndexed { indice, riga ->
                if (indice > 0) Divisorio()
                riga()
            }
        }
    }
}

/** DESIGN, `Aggiungi`: il primo comando, 92 dp su `sole`. */
@Composable
private fun RiquadroScanner(apro: Boolean, premi: () -> Unit) = Row(
    Modifier
        .fillMaxWidth()
        .clip(Forme.scheda)
        .background(Colori.sole)
        .clickable(enabled = !apro, role = Role.Button, onClick = premi)
        .heightIn(min = 92.dp)
        .padding(horizontal = 20.dp, vertical = 12.dp),
    horizontalArrangement = Arrangement.spacedBy(16.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Icon(Icone.scansiona, null, tint = Colori.bosco)
    Column(Modifier.weight(1f)) {
        Text(stringResource(R.string.scansiona), style = Stili.titoloDecisione)
        Text(
            stringResource(if (apro) R.string.scansiona_apro else R.string.scansiona_pagine),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = Stili.testo,
        )
    }
}

/** DESIGN, `Aggiungi`: 64 dp, più alto se il testo va a capo. */
@Composable
private fun Riquadro(icona: IconaVoce, testo: String, premi: () -> Unit, modifier: Modifier = Modifier) = Row(
    modifier
        .fillMaxWidth()
        .clip(Forme.scheda)
        .background(Colori.carta)
        .clickable(role = Role.Button, onClick = premi)
        .heightIn(min = 64.dp)
        .padding(horizontal = 14.dp, vertical = 8.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    IconaSuFondo(icona)
    Text(testo, style = Stili.voce)
}

private const val APPENA_AGGIUNTI = 5
