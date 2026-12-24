package app.foresta.famiglia.membri

import android.util.Patterns
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.foresta.contratto.models.NuovoInvito
import app.foresta.dati.Foresta
import app.foresta.dati.Lettura
import app.foresta.dati.Turno
import app.foresta.design.ColorePersona
import app.foresta.design.componenti.CampoTesto
import app.foresta.design.componenti.RiquadroScelta
import app.foresta.design.componenti.SceltaColore
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.Avviso
import app.foresta.famiglia.comuni.ChiaveCreazione
import app.foresta.famiglia.comuni.Etichetta
import app.foresta.famiglia.comuni.ModelloAzioni
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.comuni.Nota
import app.foresta.famiglia.comuni.Pagina
import app.foresta.famiglia.comuni.PulsanteLargo
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.comuni.statoDi
import app.foresta.famiglia.comuni.campo
import app.foresta.famiglia.comuni.contratto
import app.foresta.famiglia.comuni.erroreNome
import app.foresta.famiglia.comuni.erroreSoprannomi
import app.foresta.famiglia.comuni.soprannomiDa
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class ModuloMembro(
    val usaApp: Boolean = true,
    val colore: ColorePersona = ColorePersona.GERMOGLIO,
    @param:StringRes val erroreNome: Int? = null,
    @param:StringRes val erroreEmail: Int? = null,
    @param:StringRes val erroreSoprannomi: Int? = null,
) {
    val valido get() = erroreNome == null && erroreEmail == null && erroreSoprannomi == null
}

sealed interface EsitoMembro {
    data object Aggiunto : EsitoMembro
    data class Invitato(val invitoId: String) : EsitoMembro
}

/** F-IMP-03, F-NUC-05, F-NUC-06. Con [membroId] collega un account a chi c'è già: F-NUC-07. */
class NuovoMembroModello(
    private val foresta: Foresta,
    operazioni: Operazioni,
    private val salvato: SavedStateHandle,
    val membroId: String?,
) : ModelloAzioni(operazioni) {
    val nome = salvato.campo("nome")

    /** Non si salva: lo stato della schermata finisce in chiaro sul disco. */
    val email = TextFieldState()
    val soprannomi = salvato.campo("soprannomi")
    private val chiave = ChiaveCreazione(salvato)

    private val _modulo = MutableStateFlow(
        ModuloMembro(
            usaApp = salvato["usaApp"] ?: true,
            colore = salvato.get<String>("colore")?.let(ColorePersona::valueOf) ?: ColorePersona.GERMOGLIO,
        ),
    )
    val modulo: StateFlow<ModuloMembro> = _modulo
    private val _esito = MutableStateFlow<EsitoMembro?>(null)
    val esito: StateFlow<EsitoMembro?> = _esito

    fun scegliUso(usaApp: Boolean) {
        salvato["usaApp"] = usaApp
        _modulo.value = ModuloMembro(usaApp, _modulo.value.colore)
        avvisa(null)
    }

    fun scegliColore(colore: ColorePersona) {
        salvato["colore"] = colore.name
        _modulo.value = _modulo.value.copy(colore = colore)
    }

    fun conferma() {
        val invita = membroId != null || _modulo.value.usaApp
        val indirizzo = email.text.trim().toString()
        val altriNomi = soprannomiDa(soprannomi.text.toString())
        val modulo = _modulo.value.copy(
            erroreNome = if (membroId == null) erroreNome(nome.text.toString()) else null,
            erroreEmail = R.string.errore_email.takeIf { invita && !Patterns.EMAIL_ADDRESS.matcher(indirizzo).matches() },
            erroreSoprannomi = if (invita) null else erroreSoprannomi(altriNomi),
        )
        _modulo.value = modulo
        if (!modulo.valido) return
        esegui { mio ->
            _esito.value = if (invita) invita(mio, indirizzo) else aggiungi(mio, altriNomi)
            chiave.usata()
        }
    }

    private suspend fun invita(mio: Turno, indirizzo: String): EsitoMembro {
        val corpo = if (membroId != null) {
            NuovoInvito(email = indirizzo, membroId = membroId)
        } else {
            NuovoInvito(email = indirizzo, nome = nomeScritto, colore = _modulo.value.colore.contratto)
        }
        return EsitoMembro.Invitato(foresta.creaInvito(mio, chiave.per(corpo), corpo).id)
    }

    private suspend fun aggiungi(mio: Turno, altriNomi: List<String>): EsitoMembro {
        val corpo = app.foresta.contratto.models.NuovoMembro(nomeScritto, _modulo.value.colore.contratto, altriNomi)
        foresta.creaMembro(mio, chiave.per(corpo), corpo)
        return EsitoMembro.Aggiunto
    }

    private val nomeScritto get() = nome.text.trim().toString()
}

@Composable
fun NuovoMembro(
    modello: NuovoMembroModello,
    lettura: Lettura,
    indietro: () -> Unit,
    invitato: (String) -> Unit,
) {
    val azione by statoDi(modello)
    val modulo by modello.modulo.collectAsStateWithLifecycle()
    val esito by modello.esito.collectAsStateWithLifecycle()
    LaunchedEffect(esito) {
        when (val e = esito) {
            is EsitoMembro.Invitato -> invitato(e.invitoId)
            EsitoMembro.Aggiunto -> indietro()
            null -> Unit
        }
    }
    val daCollegare = lettura.dati?.famiglia?.membri?.find { it.id == modello.membroId }
    if (modello.membroId != null) {
        CollegaContenuto(daCollegare?.nome.orEmpty(), modello.email, modulo, azione, indietro, modello::conferma)
    } else {
        NuovoMembroContenuto(
            modello.nome,
            modello.email,
            modello.soprannomi,
            modulo,
            azione,
            indietro,
            modello::scegliUso,
            modello::scegliColore,
            modello::conferma,
        )
    }
}

@Composable
fun NuovoMembroContenuto(
    nome: TextFieldState,
    email: TextFieldState,
    soprannomi: TextFieldState,
    modulo: ModuloMembro,
    azione: StatoAzione,
    indietro: () -> Unit,
    scegliUso: (Boolean) -> Unit,
    scegliColore: (ColorePersona) -> Unit,
    conferma: () -> Unit,
) = Pagina(
    stringResource(R.string.nuovo_membro),
    indietro,
    piede = {
        Avviso(azione.avviso)
        PulsanteLargo(
            stringResource(if (modulo.usaApp) R.string.prepara_invito else R.string.aggiungi_alla_famiglia),
            conferma,
            abilitato = !azione.inCorso,
        )
    },
) {
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        RiquadroScelta(
            stringResource(R.string.usera_app),
            stringResource(R.string.usera_app_testo),
            modulo.usaApp,
            { scegliUso(true) },
            Modifier.fillMaxWidth(),
        )
        RiquadroScelta(
            stringResource(R.string.non_usera_app),
            stringResource(R.string.non_usera_app_testo),
            !modulo.usaApp,
            { scegliUso(false) },
            Modifier.fillMaxWidth(),
        )
    }
    CampoTesto(
        stringResource(R.string.nome),
        nome,
        esempio = stringResource(R.string.nome_esempio),
        errore = modulo.erroreNome?.let { stringResource(it) },
        tastiera = TastieraNomi,
    )
    if (modulo.usaApp) CampoEmail(email, modulo.erroreEmail) else CampoSoprannomi(soprannomi, modulo.erroreSoprannomi)
    Etichetta(stringResource(R.string.colore))
    SceltaColore(modulo.colore, scegliColore)
}

@Composable
fun CollegaContenuto(
    nome: String,
    email: TextFieldState,
    modulo: ModuloMembro,
    azione: StatoAzione,
    indietro: () -> Unit,
    conferma: () -> Unit,
) = Pagina(
    stringResource(R.string.collega_titolo),
    indietro,
    piede = {
        Avviso(azione.avviso)
        PulsanteLargo(stringResource(R.string.prepara_invito), conferma, abilitato = !azione.inCorso)
    },
) {
    Nota(stringResource(R.string.collega_testo, nome))
    CampoEmail(email, modulo.erroreEmail)
}

internal val TastieraNomi = KeyboardOptions(capitalization = KeyboardCapitalization.Words)

@Composable
private fun CampoEmail(email: TextFieldState, @StringRes errore: Int?) = CampoTesto(
    stringResource(R.string.email_google),
    email,
    aiuto = stringResource(R.string.email_aiuto),
    errore = errore?.let { stringResource(it) },
    tastiera = KeyboardOptions(keyboardType = KeyboardType.Email),
    esempio = stringResource(R.string.email_esempio),
)

@Composable
internal fun CampoSoprannomi(soprannomi: TextFieldState, @StringRes errore: Int?) = CampoTesto(
    stringResource(R.string.soprannomi),
    soprannomi,
    aiuto = stringResource(R.string.soprannomi_aiuto),
    errore = errore?.let { stringResource(it) },
    tastiera = TastieraNomi,
    esempio = stringResource(R.string.soprannomi_esempio),
)
