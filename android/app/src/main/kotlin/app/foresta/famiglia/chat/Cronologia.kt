package app.foresta.famiglia.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.foresta.contratto.models.Conversazione
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Foresta
import app.foresta.design.componenti.AzioneDistruttiva
import app.foresta.design.componenti.Divisorio
import app.foresta.design.componenti.Riga
import app.foresta.design.componenti.RigaErrore
import app.foresta.design.componenti.StatoVuoto
import app.foresta.design.componenti.StilePulsante
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.Avviso
import app.foresta.famiglia.comuni.DatiMancanti
import app.foresta.famiglia.comuni.DialogoConferma
import app.foresta.famiglia.comuni.ModelloAzioni
import app.foresta.famiglia.comuni.NonAggiornati
import app.foresta.famiglia.comuni.Nota
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.comuni.PaginaElenco
import app.foresta.famiglia.comuni.PulsanteLargo
import app.foresta.famiglia.comuni.SCALA_A_CAPO
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.comuni.TitoloSezione
import app.foresta.famiglia.comuni.blocco
import app.foresta.famiglia.comuni.giorno
import app.foresta.famiglia.comuni.giornoDetto
import app.foresta.famiglia.comuni.statoDi
import app.foresta.famiglia.comuni.testoDi
import app.foresta.famiglia.contenuti.ParteScheda
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** @property voci nulle finché non si è letto nulla. */
data class StatoCronologia(
    val voci: List<Conversazione>? = null,
    val cursore: String? = null,
    val inCorso: Boolean = false,
    val errore: ErroreForesta? = null,
    val erroreAltre: ErroreForesta? = null,
    val letteAlle: Instant? = null,
)

/** F-CHA-03: solo le conversazioni di chi usa l'app. */
class CronologiaModello(
    private val foresta: Foresta,
    operazioni: Operazioni,
    private val orologio: Clock = Clock.systemUTC(),
) : ModelloAzioni(operazioni) {
    private val _stato = MutableStateFlow(StatoCronologia())
    val stato: StateFlow<StatoCronologia> = _stato.asStateFlow()
    private val mio = foresta.turno
    private var lavoro: Job? = null

    init {
        viewModelScope.launch {
            foresta.conversazioni.eliminate.collect { id -> _stato.update { it.copy(voci = it.voci?.filter { v -> v.id != id }) } }
        }
    }

    /** Riparte dalla prima pagina: è quella con le conversazioni appena usate. */
    fun aggiorna() {
        lavoro?.cancel()
        _stato.update { it.copy(inCorso = true, erroreAltre = null) }
        lavoro = viewModelScope.launch {
            try {
                val letta = foresta.conversazioni.elenca(mio)
                _stato.value = StatoCronologia(letta.elementi, letta.cursore, letteAlle = orologio.instant())
            } catch (e: ErroreForesta) {
                _stato.update { it.copy(inCorso = false, errore = e) }
            }
        }
    }

    fun altre() {
        val cursore = _stato.value.cursore ?: return
        if (lavoro?.isActive == true) return
        _stato.update { it.copy(erroreAltre = null) }
        lavoro = viewModelScope.launch {
            try {
                val letta = foresta.conversazioni.elenca(mio, cursore)
                _stato.update { it.copy(voci = (it.voci.orEmpty() + letta.elementi).distinctBy { v -> v.id }, cursore = letta.cursore) }
            } catch (e: ErroreForesta) {
                _stato.update { it.copy(erroreAltre = e) }
            }
        }
    }

    fun elimina(id: String) = esegui { mio -> foresta.conversazioni.elimina(mio, id) }
}

@Composable
fun Cronologia(modello: CronologiaModello, chat: ChatModello, indietro: () -> Unit) {
    LifecycleResumeEffect(modello) {
        modello.aggiorna()
        onPauseOrDispose {}
    }
    val stato by modello.stato.collectAsStateWithLifecycle()
    val azione by statoDi(modello)
    val sospese by chat.sospese.collectAsStateWithLifecycle()
    CronologiaContenuto(
        stato,
        azione,
        indietro,
        apri = {
            chat.apri(it)
            indietro()
        },
        nuova = {
            chat.nuova()
            indietro()
        },
        modello::elimina,
        modello::aggiorna,
        modello::altre,
        sospese = sospese,
        apriSospesa = {
            chat.apriSospesa(it)
            indietro()
        },
        scarta = chat::scarta,
    )
}

@Composable
fun CronologiaContenuto(
    stato: StatoCronologia,
    azione: StatoAzione,
    indietro: () -> Unit,
    apri: (String) -> Unit,
    nuova: () -> Unit,
    elimina: (String) -> Unit,
    riprova: () -> Unit,
    altre: () -> Unit,
    oggi: LocalDate = LocalDate.now(),
    sospese: List<DomandaSospesa> = emptyList(),
    apriSospesa: (String) -> Unit = {},
    scarta: (String) -> Unit = {},
) {
    var scelta by rememberSaveable { mutableStateOf<String?>(null) }
    var daScartare by rememberSaveable { mutableStateOf<String?>(null) }
    PaginaElenco(
        stringResource(R.string.cronologia_titolo),
        indietro,
        avviso = { NonAggiornati(stato.errore, stato.letteAlle) },
        piede = {
            Avviso(azione.avviso, Modifier.fillMaxWidth())
            PulsanteLargo(stringResource(R.string.cronologia_nuova), nuova, stile = StilePulsante.AZIONE)
        },
    ) {
        // Prima di tutto e anche senza rete: stanno solo su questo telefono.
        if (sospese.isNotEmpty()) {
            blocco("sospese") { TitoloSezione(stringResource(R.string.cronologia_sospese)) }
            items(sospese.size, key = { "sospesa-" + sospese[it].chiave }) { indice ->
                val sospesa = sospese[indice]
                ParteScheda(prima = indice == 0, ultima = indice == sospese.lastIndex) {
                    if (indice > 0) Divisorio()
                    VoceCronologia(
                        sospesa.testo,
                        stringResource(R.string.cronologia_sospesa_testo),
                        abilitata = true,
                        { apriSospesa(sospesa.chiave) },
                        { daScartare = sospesa.chiave },
                    )
                }
            }
        }
        val voci = stato.voci
        if (voci == null) {
            blocco("attesa") { DatiMancanti(stato.errore, stato.inCorso, riprova) }
            return@PaginaElenco
        }
        if (voci.isEmpty()) {
            if (sospese.isEmpty()) blocco("vuota") { StatoVuoto(stringResource(R.string.cronologia_vuota)) }
            return@PaginaElenco
        }
        blocco("nota") { Nota(stringResource(R.string.cronologia_personale)) }
        items(voci.size, key = { voci[it].id }) { indice ->
            val voce = voci[indice]
            ParteScheda(prima = indice == 0, ultima = indice == voci.lastIndex) {
                if (indice > 0) Divisorio()
                VoceCronologia(
                    voce.titolo ?: stringResource(R.string.cronologia_senza_titolo),
                    giornoDetto(voce.aggiornataIl.giorno(), oggi),
                    abilitata = !azione.inCorso,
                    { apri(voce.id) },
                    { scelta = voce.id },
                )
            }
        }
        if (stato.cursore != null) {
            blocco("altre") {
                if (stato.erroreAltre != null) {
                    RigaErrore(stringResource(R.string.errore_lettura), stringResource(testoDi(stato.erroreAltre) ?: R.string.errore_server), altre)
                } else {
                    LaunchedEffect(stato.cursore, stato.inCorso) { altre() }
                    Nota(stringResource(R.string.carico_altre))
                }
            }
        }
    }
    scelta?.let { id ->
        DialogoConferma(
            stringResource(R.string.cronologia_elimina),
            stringResource(R.string.cronologia_elimina_testo),
            stringResource(R.string.elimina),
            confermabile = !azione.inCorso,
            confermato = { elimina(id) },
            chiudi = { scelta = null },
        )
    }
    daScartare?.let { chiave ->
        DialogoConferma(
            stringResource(R.string.cronologia_sospesa_elimina),
            stringResource(R.string.cronologia_sospesa_elimina_testo),
            stringResource(R.string.elimina),
            confermabile = true,
            confermato = { scarta(chiave) },
            chiudi = { daScartare = null },
        )
    }
}

@Composable
private fun VoceCronologia(titolo: String, dettaglio: String, abilitata: Boolean, apri: () -> Unit, elimina: () -> Unit) {
    val riga = @Composable { modifier: Modifier ->
        Riga(titolo, modifier.semantics { role = Role.Button }, dettaglio = dettaglio, premi = apri)
    }
    // "Elimina" da solo, ripetuto a ogni riga, a TalkBack non direbbe che cosa.
    val descrizione = stringResource(R.string.cronologia_elimina_voce, titolo)
    val togli = @Composable {
        AzioneDistruttiva(stringResource(R.string.elimina), elimina, Modifier.semantics { contentDescription = descrizione }, abilitata)
    }
    if (LocalDensity.current.fontScale >= SCALA_A_CAPO) {
        Column {
            riga(Modifier)
            togli()
        }
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { riga(Modifier) }
            togli()
        }
    }
}
