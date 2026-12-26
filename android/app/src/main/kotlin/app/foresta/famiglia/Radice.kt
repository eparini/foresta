package app.foresta.famiglia

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import app.foresta.contratto.models.InvitoRicevuto
import app.foresta.contratto.models.TipoVoce
import app.foresta.dati.ErroreForesta
import app.foresta.dati.FiltroContenuti
import app.foresta.dati.FiltroVoci
import app.foresta.dati.Foresta
import app.foresta.dati.Lettura
import app.foresta.dati.StatoSessione
import app.foresta.design.Colori
import app.foresta.famiglia.accesso.Accesso
import app.foresta.famiglia.accesso.AccessoGoogle
import app.foresta.famiglia.accesso.AccessoModello
import app.foresta.famiglia.accesso.Attesa
import app.foresta.famiglia.accesso.CreaFamiglia
import app.foresta.famiglia.accesso.CreaFamigliaModello
import app.foresta.famiglia.accesso.Invito
import app.foresta.famiglia.accesso.InvitoModello
import app.foresta.famiglia.accesso.esciDaForesta
import app.foresta.famiglia.archivio.Archivio
import app.foresta.famiglia.archivio.ArchivioNovita
import app.foresta.famiglia.archivio.InArrivoModello
import app.foresta.famiglia.archivio.Raccolta
import app.foresta.famiglia.archivio.Ricerca
import app.foresta.famiglia.archivio.RicercaModello
import app.foresta.famiglia.archivio.Sezione
import app.foresta.famiglia.archivio.VersoArchivio
import app.foresta.famiglia.archivio.filtroDi
import app.foresta.famiglia.aree.Area
import app.foresta.famiglia.aree.AreaModello
import app.foresta.famiglia.aree.Aree
import app.foresta.famiglia.aree.AreeModello
import app.foresta.famiglia.chat.Chat
import app.foresta.famiglia.chat.ChatModello
import app.foresta.famiglia.chat.Cronologia
import app.foresta.famiglia.chat.CronologiaModello
import app.foresta.famiglia.comuni.AnnullaEliminazione
import app.foresta.famiglia.comuni.AzioneTesto
import app.foresta.famiglia.comuni.Barra
import app.foresta.famiglia.comuni.DatiMancanti
import app.foresta.famiglia.comuni.FinestraAvviso
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.comuni.Pagina
import app.foresta.famiglia.comuni.Scheda
import app.foresta.famiglia.comuni.lontanoDaiBordi
import app.foresta.famiglia.contenuti.Cestino
import app.foresta.famiglia.contenuti.CestinoModello
import app.foresta.famiglia.contenuti.Correggi
import app.foresta.famiglia.contenuti.CorreggiModello
import app.foresta.famiglia.contenuti.Dettaglio
import app.foresta.famiglia.contenuti.DettaglioModello
import app.foresta.famiglia.contenuti.ElencoModello
import app.foresta.famiglia.audio.AscoltoModello
import app.foresta.famiglia.blocco.Bloccata
import app.foresta.famiglia.contenuti.FilePronto
import app.foresta.famiglia.contenuti.NotaModello
import app.foresta.famiglia.contenuti.Riletture
import app.foresta.famiglia.contenuti.ScriviNota
import app.foresta.famiglia.contenuti.Uso
import app.foresta.famiglia.contenuti.VerificaModello
import app.foresta.famiglia.liste.Liste
import app.foresta.famiglia.liste.ListeModello
import app.foresta.famiglia.membri.InvitoMandato
import app.foresta.famiglia.membri.InvitoMandatoModello
import app.foresta.famiglia.membri.Membro
import app.foresta.famiglia.membri.MembroModello
import app.foresta.famiglia.membri.NuovoMembro
import app.foresta.famiglia.membri.NuovoMembroModello
import app.foresta.famiglia.notifiche.Meta
import app.foresta.famiglia.nucleo.Aggiungi
import app.foresta.famiglia.nucleo.AggiungiModello
import app.foresta.famiglia.nucleo.BriefingModello
import app.foresta.famiglia.nucleo.Gruppo
import app.foresta.famiglia.nucleo.Home
import app.foresta.famiglia.nucleo.Esporta
import app.foresta.famiglia.nucleo.EsportaModello
import app.foresta.famiglia.nucleo.Impostazioni
import app.foresta.famiglia.nucleo.ImpostazioniModello
import app.foresta.famiglia.nucleo.VersoHome
import app.foresta.famiglia.nucleo.inSospeso
import app.foresta.famiglia.proposte.ProposteModello
import app.foresta.famiglia.registrazione.NoteVocali
import app.foresta.famiglia.registrazione.Registra
import app.foresta.famiglia.registrazione.RigaSegno
import app.foresta.famiglia.registrazione.segno
import app.foresta.famiglia.visore.Visore
import app.foresta.famiglia.visore.VisoreModello
import java.time.LocalDate
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** Che cosa può fare chi ha aperto l'app. */
sealed interface StatoRadice {
    /** Lettura iniziale, in corso o fallita. */
    data class Avvio(val lettura: Lettura) : StatoRadice
    data class Fuori(val scaduta: Boolean, val famigliaEliminata: Boolean = false) : StatoRadice
    data class Invitato(val invito: InvitoRicevuto, val email: String) : StatoRadice
    data class PuoCreare(val utenteId: String) : StatoRadice
    data class SenzaInvito(val email: String) : StatoRadice
    data class Dentro(val membroId: String) : StatoRadice
}

/** F-NUC-02: prima gli inviti, poi la creazione se è permessa. */
fun statoRadice(sessione: StatoSessione, lettura: Lettura): StatoRadice {
    val io = lettura.dati?.io
    val membroId = io?.membroId
    return when {
        sessione is StatoSessione.Assente -> StatoRadice.Fuori(sessione.scaduta, sessione.famigliaEliminata)
        io == null -> StatoRadice.Avvio(lettura)
        membroId != null -> StatoRadice.Dentro(membroId)
        io.invitiRicevuti.isNotEmpty() -> StatoRadice.Invitato(io.invitiRicevuti.first(), io.email)
        io.puoCreareFamiglia -> StatoRadice.PuoCreare(io.utenteId)
        else -> StatoRadice.SenzaInvito(io.email)
    }
}

/**
 * F-SIC-01. Fuori non c'è nulla da proteggere. [stato] arriva un attimo dopo [sessione]: se la sessione finisce
 * da bloccata, finché mostra ancora la famiglia resta coperto.
 */
internal fun protetta(chiuso: Boolean, sessione: StatoSessione, stato: StatoRadice) = chiuso && when (stato) {
    is StatoRadice.Avvio, is StatoRadice.Fuori -> sessione == StatoSessione.Aperta
    else -> true
}

class RadiceModello(
    private val foresta: Foresta,
    private val operazioni: Operazioni,
    private val google: AccessoGoogle,
) : ViewModel() {
    val stato: StateFlow<StatoRadice> = combine(foresta.statoSessione, foresta.lettura, ::statoRadice)
        .stateIn(viewModelScope, SharingStarted.Eagerly, statoRadice(foresta.statoSessione.value, foresta.lettura.value))

    /** Proposta per chi crea la famiglia: non si salva. */
    var nomeDaGoogle: String? = null

    init {
        viewModelScope.launch { foresta.avvia() }
        viewModelScope.launch {
            foresta.statoSessione.collectLatest { if (it == StatoSessione.Aperta) foresta.aggiorna(seVecchi = true) }
        }
    }

    fun riprova() {
        viewModelScope.launch { foresta.aggiorna() }
    }

    fun cambiaAccount() {
        val mio = foresta.turno
        operazioni.ambito.launch { esciDaForesta(mio, foresta, google) }
    }

    fun aggiornaSeVecchi(): Job = viewModelScope.launch { foresta.aggiorna(seVecchi = true) }

    private var riprove: Job? = null

    /** Finché l'app è davanti e manca la rete si riprova da soli: senza, "Sei offline" resterebbe fino alla prossima schermata. */
    fun davanti(davanti: Boolean) {
        riprove?.cancel()
        if (!davanti) return
        riprove = viewModelScope.launch {
            launch { foresta.ritorni.collect { aggiornaSeVecchi() } }
            while (true) {
                foresta.lettura.first { it.errore is ErroreForesta.ReteAssente }
                var attesa = Riletture.ATTESA_MINIMA
                while (foresta.lettura.value.errore is ErroreForesta.ReteAssente) {
                    delay(attesa)
                    attesa = minOf(attesa * 2, Riletture.ATTESA_MASSIMA)
                    aggiornaSeVecchi().join() // Se intanto si esce dall'app, la lettura in corso arriva in fondo.
                }
            }
        }
    }
}

@Composable
fun Radice(dipendenze: Dipendenze, coperta: () -> Unit = {}) {
    val foresta = dipendenze.foresta
    val google = dipendenze.google
    val operazioni = dipendenze.operazioni
    val radice = viewModel { RadiceModello(foresta, operazioni, google) }
    val stato by radice.stato.collectAsStateWithLifecycle()
    // Senza aspettare il ciclo di vita: tornando davanti deve sapersi prima di disegnare.
    val chiuso by dipendenze.blocco.chiuso.collectAsState()
    val sessione by foresta.statoSessione.collectAsState()
    val protetta = protetta(chiuso, sessione, stato)
    SideEffect { if (chiuso) coperta() }
    // Ogni passo ha i suoi modelli: si cancellano quando il passo finisce, insieme ai dati che contengono.
    when (val s = stato) {
        is StatoRadice.Avvio -> Protetto(dipendenze, protetta) { Avvio(s.lettura, radice::riprova, radice::cambiaAccount) }
        is StatoRadice.Fuori -> Passo("fuori") {
            Accesso(viewModel { AccessoModello(foresta, operazioni, google) { radice.nomeDaGoogle = it } }, s.scaduta, s.famigliaEliminata)
        }
        is StatoRadice.Invitato -> Passo(s.invito.id) {
            Protetto(dipendenze, protetta) { Invito(viewModel { InvitoModello(foresta, operazioni, google) }, s.invito, s.email) }
        }
        is StatoRadice.PuoCreare -> Passo(s.utenteId) {
            Protetto(dipendenze, protetta) {
                CreaFamiglia(
                    viewModel { CreaFamigliaModello(foresta, operazioni, google, createSavedStateHandle(), radice.nomeDaGoogle) },
                )
            }
        }
        is StatoRadice.SenzaInvito -> Passo("attesa") {
            Protetto(dipendenze, protetta) { Attesa(viewModel { InvitoModello(foresta, operazioni, google) }, s.email) }
        }
        is StatoRadice.Dentro -> Passo(s.membroId) { Protetto(dipendenze, protetta) { Dentro(dipendenze, radice) } }
    }
    val avvisi by operazioni.avvisi.collectAsStateWithLifecycle()
    if (!protetta) avvisi.firstOrNull()?.let { avviso -> FinestraAvviso(avviso) { operazioni.letto(avviso) } }
}

/**
 * F-SIC-01. Da bloccata la schermata non c'è: non resta nulla sotto, né una finestra di dialogo né un testo per
 * TalkBack. Ciò che si stava scrivendo torna come girando il telefono: i modelli sono del [Passo], che resta.
 */
@Composable
private fun Protetto(dipendenze: Dipendenze, chiusa: Boolean, contenuto: @Composable () -> Unit) {
    val stati = rememberSaveableStateHolder()
    if (chiusa) {
        val segno by segnoDi(dipendenze.noteVocali)
        Bloccata(dipendenze.blocco, segno) { dipendenze.verso.value = Verso.Registra }
    } else {
        stati.SaveableStateProvider("aperta", contenuto)
    }
}

@Composable
private fun segnoDi(note: NoteVocali): State<Int?> {
    val (segni, primo) = remember(note) { note.nota.map { it.segno }.distinctUntilChanged() to note.nota.value.segno }
    return segni.collectAsStateWithLifecycle(primo)
}

@Composable
fun Avvio(lettura: Lettura, riprova: () -> Unit, cambiaAccount: () -> Unit) = Pagina(
    stringResource(R.string.app_name),
    indietro = null,
    piede = {
        // Un account sbagliato o disattivato non deve chiudere fuori dall'app.
        if (lettura.errore != null && !lettura.inCorso) {
            AzioneTesto(stringResource(R.string.cambia_account), cambiaAccount)
        }
    },
) {
    DatiMancanti(lettura, riprova)
}

@Composable
private fun Passo(chiave: String, contenuto: @Composable () -> Unit) = key(chiave) {
    CompositionLocalProvider(LocalViewModelStoreOwner provides rememberViewModelStoreOwner(), content = contenuto)
}

// Non `private`: la serializzazione cerca il campo INSTANCE per riflessione.
@Serializable
internal data object RottaHome

@Serializable
internal data object RottaImpostazioni

/** [membroId] se si collega un account a chi c'è già. */
@Serializable
internal data class RottaNuovoMembro(val membroId: String? = null)

@Serializable
internal data class RottaMembro(val id: String)

@Serializable
internal data class RottaInvito(val id: String)

@Serializable
internal data object RottaAree

/** Senza [id] l'area è nuova. */
@Serializable
internal data class RottaArea(val id: String? = null)

@Serializable
internal data object RottaArchivio

/** @property id la lista da aprire, se si arriva da altrove. Può essere anche `lista-spesa`. */
@Serializable
internal data class RottaListe(val id: String? = null)

/** L'Archivio con le sole novità di una persona (F-HOM-02). @property dal `YYYY-MM-DD`. */
@Serializable
internal data class RottaNovita(val autoreId: String, val dal: String)

@Serializable
internal data object RottaRicerca

/** Una sola delle quattro: vedi [Raccolta]. */
@Serializable
internal data class RottaSezione(
    val membroId: String? = null,
    val areaId: String? = null,
    val note: Boolean = false,
    val daVerificare: Boolean = false,
) {
    val raccolta get() = when {
        membroId != null -> Raccolta.Persona(membroId)
        areaId != null -> Raccolta.DiArea(areaId)
        note -> Raccolta.Note
        else -> Raccolta.DaVerificare
    }
}

/** I contenuti di una notifica (F-NOT-03). */
@Serializable
internal data class RottaGruppo(val notificaId: String)

/** [pagina] da 1, o [secondo] di un audio, se si arriva da una fonte che lo dice (F-CHA-02). */
@Serializable
internal data class RottaContenuto(val id: String, val pagina: Int? = null, val secondo: Int? = null)

@Serializable
internal data class RottaVisore(val id: String, val pagina: Int? = null)

@Serializable
internal data class RottaCorreggi(val id: String)

@Serializable
internal data object RottaAggiungi

/** @property inizia si comincia subito a registrare: solo dal tocco di chi vuole farlo. */
@Serializable
internal data class RottaRegistra(val inizia: Boolean = false)

@Serializable
internal data class RottaNota(val incolla: Boolean = false)

@Serializable
internal data object RottaCestino

@Serializable
internal data object RottaEsporta

/** @property parla dal pulsante della voce: si comincia ascoltando. */
@Serializable
internal data class RottaChat(val parla: Boolean = false)

@Serializable
internal data object RottaCronologia

private const val DURATA = 200

@Composable
private fun Dentro(dipendenze: Dipendenze, radice: RadiceModello) {
    val foresta = dipendenze.foresta
    val navigazione = rememberNavController()
    val voce by navigazione.currentBackStackEntryAsState()
    LifecycleResumeEffect(voce?.id) {
        radice.aggiornaSeVecchi()
        onPauseOrDispose {}
    }
    LifecycleResumeEffect(radice) {
        radice.davanti(true)
        onPauseOrDispose { radice.davanti(false) }
    }
    val lettura by foresta.lettura.collectAsStateWithLifecycle()
    val contesto = LocalContext.current
    // Due tocchi veloci non devono togliere anche la home né aprire due volte la stessa schermata.
    val indietro: () -> Unit = { if (navigazione.previousBackStackEntry != null) navigazione.popBackStack() }
    fun apri(rotta: Any) = navigazione.apri(rotta)
    fun apriContenuto(id: String, pagina: Int? = null) = apri(RottaContenuto(id, pagina))
    fun apriVoce(tipo: TipoVoce, id: String, giorno: LocalDate) = when (tipo) {
        TipoVoce.evento -> versoCalendario(::apri).evento(id, giorno)
        TipoVoce.pagamento -> versoCalendario(::apri).pagamento(id)
    }
    // Uno per sessione: vedi la sua descrizione.
    val nota = viewModel { NotaModello(foresta, dipendenze.operazioni, dipendenze.bozze) }
    val chat = viewModel { ChatModello(foresta, dipendenze.bozze) }

    val verso by dipendenze.verso.collectAsStateWithLifecycle()
    LaunchedEffect(verso, voce == null) {
        if (voce == null) return@LaunchedEffect // Il grafo non è ancora pronto.
        val dove = verso ?: return@LaunchedEffect
        dipendenze.verso.value = null
        when (dove) {
            is Verso.Aggiungi -> apri(RottaAggiungi)
            is Verso.Registra -> if (voce?.destination?.hasRoute<RottaRegistra>() != true) apri(RottaRegistra())
            is Verso.Contenuto -> if (dove.mio === foresta.turno) apriContenuto(dove.id, dove.pagina)
            is Verso.Notifica -> if (dove.membroId == foresta.lettura.value.dati?.io?.membroId) when (val meta = dove.meta) {
                Meta.Home -> navigazione.popBackStack<RottaHome>(inclusive = false)
                is Meta.Contenuto -> apriContenuto(meta.id)
                is Meta.Gruppo -> apri(RottaGruppo(meta.notificaId))
                is Meta.Voce -> apriVoce(meta.tipo, meta.id, meta.giorno)
            }
        }
    }

    ConBarra(dipendenze, navigazione, voce?.destination) {
        NavHost(
            navigazione,
            startDestination = RottaHome,
            enterTransition = { fadeIn(tween(DURATA)) },
            exitTransition = { fadeOut(tween(DURATA)) },
        ) {
            composable<RottaHome> {
                Home(
                    viewModel { BriefingModello(foresta) },
                    viewModel { VerificaModello(foresta, dipendenze.operazioni) },
                    viewModel { ProposteModello(foresta, dipendenze.operazioni) },
                    lettura,
                    VersoHome(
                        impostazioni = { apri(RottaImpostazioni) },
                        aggiungiMembro = { apri(RottaNuovoMembro()) },
                        contenuto = ::apriContenuto,
                        correggi = { apri(RottaCorreggi(it)) },
                        daVerificare = { apri(RottaSezione(daVerificare = true)) },
                        voce = { apriVoce(it.tipo, it.id, it.giorno) },
                        proposte = versoProposte(::apri, ::apriContenuto),
                        novita = { apri(RottaNovita(it.autore.membroId, it.dal.toString())) },
                        chiedi = { apri(RottaChat()) },
                        parla = { apri(RottaChat(parla = true)) }.takeIf { dipendenze.voce.disponibile() },
                    ),
                )
            }
            composable<RottaArchivio> {
                Archivio(
                    viewModel { ElencoModello(foresta, FiltroContenuti()) },
                    lettura,
                    VersoArchivio(
                        cerca = { apri(RottaRicerca) },
                        gestisci = { apri(RottaImpostazioni) },
                        persona = { apri(RottaSezione(membroId = it)) },
                        area = { apri(RottaSezione(areaId = it)) },
                        note = { apri(RottaSezione(note = true)) },
                        contenuto = ::apriContenuto,
                        aggiungi = { apri(RottaAggiungi) },
                        pagamenti = { apri(RottaPagamenti()) },
                    ),
                )
            }
            composable<RottaListe> { voce ->
                Liste(
                    viewModel { ListeModello(foresta, dipendenze.operazioni, createSavedStateHandle(), voce.toRoute<RottaListe>().id) },
                    dipendenze.voce,
                    dipendenze.avvisoVoce,
                    lettura.dati?.io?.utenteId.orEmpty(),
                )
            }
            composable<RottaNovita> { voce ->
                val (autoreId, dal) = voce.toRoute<RottaNovita>()
                val filtro = FiltroContenuti(autoreId = autoreId, aggiuntiDal = LocalDate.parse(dal))
                ArchivioNovita(
                    viewModel { ElencoModello(foresta, filtro) },
                    lettura,
                    togli = { navigazione.scheda(RottaArchivio) },
                    ::apriContenuto,
                )
            }
            composable<RottaSezione> { voce ->
                val rotta = voce.toRoute<RottaSezione>()
                Sezione(
                    rotta.raccolta,
                    viewModel { ElencoModello(foresta, filtroDi(rotta.raccolta)) },
                    lettura,
                    indietro,
                    ::apriContenuto,
                    aggiungi = { apri(RottaAggiungi) },
                    modifica = { apri(rotta.membroId?.let(::RottaMembro) ?: RottaArea(rotta.areaId)) },
                    arrivo = viewModel { InArrivoModello(foresta, FiltroVoci(rotta.membroId, rotta.areaId)) },
                    versoArrivo = versoCalendario(::apri),
                    pagamenti = { apri(RottaPagamenti(rotta.membroId, rotta.areaId)) },
                )
            }
            composable<RottaGruppo> { voce ->
                val filtro = FiltroContenuti(notificaId = voce.toRoute<RottaGruppo>().notificaId)
                Gruppo(viewModel { ElencoModello(foresta, filtro) }, lettura, indietro, ::apriContenuto)
            }
            composable<RottaRicerca> {
                Ricerca(
                    viewModel { RicercaModello(createSavedStateHandle()) },
                    viewModel(key = "trovati") { ElencoModello(foresta, filtro = null) },
                    lettura,
                    indietro,
                    ::apriContenuto,
                )
            }
            composable<RottaContenuto> { voce ->
                val (id, pagina, secondo) = voce.toRoute<RottaContenuto>()
                Dettaglio(
                    viewModel { DettaglioModello(foresta, dipendenze.operazioni, dipendenze.file, id) },
                    lettura,
                    indietro,
                    correggi = { apri(RottaCorreggi(id)) },
                    passa = contesto::passa,
                    condividiTesto = contesto::condividi,
                    subito = pagina != null,
                    mostra = { apri(RottaVisore(id, pagina)) },
                    proposte = viewModel { ProposteModello(foresta, dipendenze.operazioni) },
                    versoProposte = versoProposte(::apri, contenuto = null),
                    ascolto = viewModel { AscoltoModello(foresta, dipendenze.audio, id, secondo) },
                    secondo = secondo,
                )
            }
            composable<RottaVisore> { voce ->
                val (id, pagina) = voce.toRoute<RottaVisore>()
                Visore(
                    viewModel { VisoreModello(foresta, dipendenze.operazioni, dipendenze.file, dipendenze.pagine, id, pagina) },
                    indietro,
                    contesto::passa,
                )
            }
            composable<RottaCorreggi> { voce ->
                val id = voce.toRoute<RottaCorreggi>().id
                Correggi(viewModel { CorreggiModello(foresta, dipendenze.operazioni, dipendenze.bozze, id) }, lettura, indietro)
            }
            composable<RottaAggiungi> {
                Aggiungi(
                    viewModel { AggiungiModello(dipendenze, createSavedStateHandle()) },
                    dipendenze.notifiche,
                    viewModel { ElencoModello(foresta, FiltroContenuti()) },
                    lettura,
                    dipendenze.noteVocali.nota,
                    indietro,
                    registra = { apri(RottaRegistra(inizia = true)) },
                    scrivi = { apri(RottaNota()) },
                    incolla = { apri(RottaNota(incolla = true)) },
                    apri = ::apriContenuto,
                )
            }
            composable<RottaRegistra> { voce ->
                Registra(
                    dipendenze.noteVocali,
                    dipendenze.scansioniFerme,
                    voce.toRoute<RottaRegistra>().inizia,
                    indietro,
                    salvata = {
                        // Da una notifica Aggiungi può non esserci: è lì che si vede la nota partire.
                        navigazione.navigate(RottaAggiungi) {
                            popUpTo<RottaRegistra> { inclusive = true }
                            launchSingleTop = true
                        }
                    },
                )
            }
            composable<RottaNota> { voce ->
                ScriviNota(nota, lettura, voce.toRoute<RottaNota>().incolla, indietro)
            }
            composable<RottaChat> { voce ->
                Chat(
                    chat,
                    dipendenze.voce,
                    dipendenze.avvisoVoce,
                    lettura,
                    voce.toRoute<RottaChat>().parla,
                    indietro,
                    cronologia = { apri(RottaCronologia) },
                    fonte = { apri(RottaContenuto(it.contenutoId, it.pagina, it.secondo)) },
                    apriVoce = { apri(rottaDi(it)) },
                    risultato = { azione -> rottaDi(azione)?.let { { apri(it) } } },
                )
            }
            composable<RottaCronologia> {
                Cronologia(viewModel { CronologiaModello(foresta, dipendenze.operazioni) }, chat, indietro)
            }
            tempoEDenaro(dipendenze, ::apri, indietro, ::apriContenuto)
            composable<RottaCestino> {
                Cestino(
                    viewModel { CestinoModello(foresta, dipendenze.operazioni) },
                    viewModel { ElencoModello(foresta, FiltroContenuti(cestino = true)) },
                    lettura,
                    indietro,
                    ::apriContenuto,
                )
            }
            composable<RottaImpostazioni> {
                Impostazioni(
                    viewModel { ImpostazioniModello(foresta, dipendenze.operazioni, dipendenze.google, dipendenze.caricamenti, dipendenze.noteVocali.daSalvare) },
                    lettura,
                    indietro = indietro,
                    apriMembro = { apri(RottaMembro(it)) },
                    apriInvito = { apri(RottaInvito(it)) },
                    aggiungi = { apri(RottaNuovoMembro()) },
                    apriAree = { apri(RottaAree) },
                    apriCestino = { apri(RottaCestino) },
                    apriEsporta = { apri(RottaEsporta) },
                )
            }
            composable<RottaEsporta> {
                Esporta(
                    viewModel { EsportaModello(foresta, dipendenze.operazioni, dipendenze.file, createSavedStateHandle()) },
                    indietro,
                    contesto::passa,
                )
            }
            composable<RottaNuovoMembro> { voce ->
                val membroId = voce.toRoute<RottaNuovoMembro>().membroId
                NuovoMembro(
                    viewModel { NuovoMembroModello(foresta, dipendenze.operazioni, createSavedStateHandle(), membroId) },
                    lettura,
                    indietro,
                    invitato = {
                        navigazione.navigate(RottaInvito(it)) { popUpTo<RottaNuovoMembro> { inclusive = true } }
                    },
                )
            }
            composable<RottaMembro> { voce ->
                val id = voce.toRoute<RottaMembro>().id
                Membro(
                    viewModel { MembroModello(foresta, dipendenze.operazioni, createSavedStateHandle(), id) },
                    lettura,
                    id,
                    indietro,
                    collega = { apri(RottaNuovoMembro(id)) },
                    apriInvito = { apri(RottaInvito(it)) },
                    inSospeso = remember { inSospeso(dipendenze.caricamenti, foresta, dipendenze.noteVocali.daSalvare) },
                )
            }
            composable<RottaInvito> { voce ->
                val id = voce.toRoute<RottaInvito>().id
                InvitoMandato(viewModel { InvitoMandatoModello(foresta, dipendenze.operazioni, id) }, lettura, id, indietro, contesto::condividi)
            }
            composable<RottaAree> {
                Aree(
                    viewModel { AreeModello(foresta, dipendenze.operazioni) },
                    lettura,
                    indietro,
                    apri = { apri(RottaArea(it)) },
                    aggiungi = { apri(RottaArea()) },
                )
            }
            composable<RottaArea> { voce ->
                val id = voce.toRoute<RottaArea>().id
                Area(viewModel { AreaModello(foresta, dipendenze.operazioni, createSavedStateHandle(), id) }, lettura, indietro)
            }
        }
    }
}

/** Sotto le schermate principali c'è la barra; sotto tutte, per qualche secondo, "Annulla" dopo un'eliminazione, e il segno di una registrazione. */
@Composable
private fun ConBarra(
    dipendenze: Dipendenze,
    navigazione: NavHostController,
    attuale: NavDestination?,
    schermata: @Composable () -> Unit,
) {
    val operazioni = dipendenze.operazioni
    val eliminato by operazioni.eliminato.collectAsStateWithLifecycle()
    // Non ha una schermata sua: un errore si vede in una finestra.
    val annulla = viewModel(key = "annulla") { CestinoModello(dipendenze.foresta, operazioni).also { it.davanti(false) } }
    val scheda = when {
        attuale == null || attuale.hasRoute<RottaHome>() -> Scheda.HOME
        attuale.hasRoute<RottaCalendario>() -> Scheda.CALENDARIO
        attuale.hasRoute<RottaArchivio>() || attuale.hasRoute<RottaNovita>() || attuale.hasRoute<RottaSezione>() -> Scheda.ARCHIVIO
        attuale.hasRoute<RottaListe>() -> Scheda.LISTE
        else -> null
    }
    // Aggiungendo una voce dopo l'altra lo spazio sopra la tastiera serve alla lista: resta solo il segno.
    val scrive = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val conBarra = scheda != null && !scrive || attuale?.hasRoute<RottaAggiungi>() == true
    val segno by segnoDi(dipendenze.noteVocali)
    val registra = segno.takeIf { attuale?.hasRoute<RottaRegistra>() != true }
    val conPiede = conBarra || eliminato != null || registra != null
    val sotto = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)
    Column(Modifier.fillMaxSize().background(Colori.radura)) {
        Box(Modifier.weight(1f).then(if (conPiede) Modifier.consumeWindowInsets(sotto) else Modifier)) {
            schermata()
        }
        if (conPiede) {
            Column(Modifier.lontanoDaiBordi().windowInsetsPadding(sotto)) {
                if (registra != null) RigaSegno(registra) { navigazione.apri(RottaRegistra()) }
                AnnullaEliminazione(
                    eliminato,
                    annulla = {
                        operazioni.eliminato(null)
                        annulla.ripristina(it)
                    },
                    scaduto = { operazioni.eliminato(null) },
                )
                if (conBarra) {
                    Barra(
                        scheda,
                        vai = {
                            when (it) {
                                Scheda.HOME -> navigazione.popBackStack<RottaHome>(inclusive = false)
                                Scheda.CALENDARIO -> navigazione.scheda(RottaCalendario)
                                Scheda.ARCHIVIO -> navigazione.scheda(RottaArchivio)
                                Scheda.LISTE -> navigazione.scheda(RottaListe())
                            }
                        },
                        aggiungi = { navigazione.navigate(RottaAggiungi) { launchSingleTop = true } },
                    )
                }
            }
        }
    }
}

/**
 * Un doppio tocco non apre due volte la stessa schermata. Un'altra voce dello stesso tipo invece è una schermata
 * nuova: `launchSingleTop` da solo cambierebbe l'identificativo e terrebbe il modello di quella di prima.
 */
private fun NavHostController.apri(rotta: Any) {
    val aperta = try {
        getBackStackEntry(rotta)
    } catch (_: IllegalArgumentException) {
        null // Non è tra quelle aperte.
    }
    navigate(rotta) { launchSingleTop = aperta != null && aperta == currentBackStackEntry }
}

private fun NavHostController.scheda(rotta: Any) = navigate(rotta) {
    popUpTo<RottaHome>()
    launchSingleTop = true
}

private fun Context.condividi(testo: String) {
    val invio = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, testo)
    startActivity(Intent.createChooser(invio, null))
}

/** @return falso se nessuna app sa aprire il file. Il permesso di leggerlo vale solo per quella scelta. */
private fun Context.passa(file: FilePronto): Boolean {
    val invio = when (file.uso) {
        Uso.APRI -> Intent(Intent.ACTION_VIEW).setDataAndType(file.indirizzo, file.mime)
        Uso.CONDIVIDI -> Intent(Intent.ACTION_SEND).setType(file.mime).putExtra(Intent.EXTRA_STREAM, file.indirizzo)
            .apply { clipData = ClipData.newRawUri(null, file.indirizzo) }
    }.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return try {
        startActivity(if (file.uso == Uso.CONDIVIDI) Intent.createChooser(invio, null) else invio)
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}
