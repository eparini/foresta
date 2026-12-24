package app.foresta.famiglia

import android.content.Intent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import app.foresta.contratto.models.InvitoRicevuto
import app.foresta.dati.Foresta
import app.foresta.dati.Lettura
import app.foresta.dati.StatoSessione
import app.foresta.famiglia.accesso.Accesso
import app.foresta.famiglia.accesso.AccessoModello
import app.foresta.famiglia.accesso.Attesa
import app.foresta.famiglia.accesso.CreaFamiglia
import app.foresta.famiglia.accesso.CreaFamigliaModello
import app.foresta.famiglia.accesso.Invito
import app.foresta.famiglia.accesso.InvitoModello
import app.foresta.famiglia.aree.Area
import app.foresta.famiglia.aree.AreaModello
import app.foresta.famiglia.aree.Aree
import app.foresta.famiglia.aree.AreeModello
import app.foresta.famiglia.comuni.DatiMancanti
import app.foresta.famiglia.comuni.Pagina
import app.foresta.famiglia.membri.InvitoMandato
import app.foresta.famiglia.membri.InvitoMandatoModello
import app.foresta.famiglia.membri.Membro
import app.foresta.famiglia.membri.MembroModello
import app.foresta.famiglia.membri.NuovoMembro
import app.foresta.famiglia.membri.NuovoMembroModello
import app.foresta.famiglia.nucleo.Home
import app.foresta.famiglia.nucleo.Impostazioni
import app.foresta.famiglia.nucleo.ImpostazioniModello
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** Che cosa può fare chi ha aperto l'app. */
sealed interface StatoRadice {
    /** Lettura iniziale, in corso o fallita. */
    data class Avvio(val lettura: Lettura) : StatoRadice
    data class Fuori(val scaduta: Boolean) : StatoRadice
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
        sessione is StatoSessione.Assente -> StatoRadice.Fuori(sessione.scaduta)
        io == null -> StatoRadice.Avvio(lettura)
        membroId != null -> StatoRadice.Dentro(membroId)
        io.invitiRicevuti.isNotEmpty() -> StatoRadice.Invitato(io.invitiRicevuti.first(), io.email)
        io.puoCreareFamiglia -> StatoRadice.PuoCreare(io.utenteId)
        else -> StatoRadice.SenzaInvito(io.email)
    }
}

class RadiceModello(private val foresta: Foresta) : ViewModel() {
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

    fun aggiornaSeVecchi() {
        viewModelScope.launch { foresta.aggiorna(seVecchi = true) }
    }
}

@Composable
fun Radice(dipendenze: Dipendenze) {
    val foresta = dipendenze.foresta
    val google = dipendenze.google
    val radice = viewModel { RadiceModello(foresta) }
    val stato by radice.stato.collectAsStateWithLifecycle()
    // Ogni passo ha i suoi modelli: si cancellano quando il passo finisce, insieme ai dati che contengono.
    when (val s = stato) {
        is StatoRadice.Avvio -> Pagina(stringResource(R.string.app_name), indietro = null) {
            DatiMancanti(s.lettura, radice::riprova)
        }
        is StatoRadice.Fuori -> Passo("fuori") {
            Accesso(viewModel { AccessoModello(foresta, google) { radice.nomeDaGoogle = it } }, s.scaduta)
        }
        is StatoRadice.Invitato -> Passo(s.invito.id) {
            Invito(viewModel { InvitoModello(foresta, google) }, s.invito, s.email)
        }
        is StatoRadice.PuoCreare -> Passo(s.utenteId) {
            CreaFamiglia(
                viewModel { CreaFamigliaModello(foresta, google, createSavedStateHandle(), radice.nomeDaGoogle) },
            )
        }
        is StatoRadice.SenzaInvito -> Passo("attesa") {
            Attesa(viewModel { InvitoModello(foresta, google) }, s.email)
        }
        is StatoRadice.Dentro -> Passo(s.membroId) { Dentro(dipendenze, radice::aggiornaSeVecchi) }
    }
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

private const val DURATA = 200

@Composable
private fun Dentro(dipendenze: Dipendenze, aggiorna: () -> Unit) {
    val foresta = dipendenze.foresta
    val navigazione = rememberNavController()
    val voce by navigazione.currentBackStackEntryAsState()
    LifecycleResumeEffect(voce?.id) {
        aggiorna()
        onPauseOrDispose {}
    }
    val lettura by foresta.lettura.collectAsStateWithLifecycle()
    val contesto = LocalContext.current
    // Due tocchi veloci non devono togliere anche la home né aprire due volte la stessa schermata.
    val indietro: () -> Unit = { if (navigazione.previousBackStackEntry != null) navigazione.popBackStack() }
    fun apri(rotta: Any) = navigazione.navigate(rotta) { launchSingleTop = true }

    NavHost(
        navigazione,
        startDestination = RottaHome,
        enterTransition = { fadeIn(tween(DURATA)) },
        exitTransition = { fadeOut(tween(DURATA)) },
    ) {
        composable<RottaHome> {
            Home(lettura, { apri(RottaImpostazioni) }, { apri(RottaNuovoMembro()) })
        }
        composable<RottaImpostazioni> {
            Impostazioni(
                viewModel { ImpostazioniModello(foresta, dipendenze.google) },
                lettura,
                indietro = indietro,
                apriMembro = { apri(RottaMembro(it)) },
                apriInvito = { apri(RottaInvito(it)) },
                aggiungi = { apri(RottaNuovoMembro()) },
                apriAree = { apri(RottaAree) },
            )
        }
        composable<RottaNuovoMembro> { voce ->
            val membroId = voce.toRoute<RottaNuovoMembro>().membroId
            NuovoMembro(
                viewModel { NuovoMembroModello(foresta, createSavedStateHandle(), membroId) },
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
                viewModel { MembroModello(foresta, createSavedStateHandle(), id) },
                lettura,
                id,
                indietro,
                collega = { apri(RottaNuovoMembro(id)) },
                apriInvito = { apri(RottaInvito(it)) },
            )
        }
        composable<RottaInvito> { voce ->
            val id = voce.toRoute<RottaInvito>().id
            InvitoMandato(viewModel { InvitoMandatoModello(foresta, id) }, lettura, id, indietro) { testo ->
                val invio = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, testo)
                contesto.startActivity(Intent.createChooser(invio, null))
            }
        }
        composable<RottaAree> {
            Aree(
                viewModel { AreeModello(foresta) },
                lettura,
                indietro,
                apri = { apri(RottaArea(it)) },
                aggiungi = { apri(RottaArea()) },
            )
        }
        composable<RottaArea> { voce ->
            val id = voce.toRoute<RottaArea>().id
            Area(viewModel { AreaModello(foresta, createSavedStateHandle(), id) }, lettura, indietro)
        }
    }
}
