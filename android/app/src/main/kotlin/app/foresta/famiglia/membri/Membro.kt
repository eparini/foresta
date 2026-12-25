package app.foresta.famiglia.membri

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Membro
import app.foresta.contratto.models.ModificaMembro
import app.foresta.contratto.models.Ruolo
import app.foresta.dati.Dati
import app.foresta.dati.Foresta
import app.foresta.dati.FormatoJson
import app.foresta.dati.Lettura
import app.foresta.design.ColorePersona
import app.foresta.design.Colori
import app.foresta.design.Forme
import app.foresta.design.IconaVoce
import app.foresta.design.componenti.AzioneDistruttiva
import app.foresta.design.componenti.CampoTesto
import app.foresta.design.componenti.IconaSuFondo
import app.foresta.design.componenti.RiquadroScelta
import app.foresta.design.componenti.SceltaColore
import app.foresta.design.componenti.SchedaElenco
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.AvatarGrande
import app.foresta.famiglia.comuni.Avviso
import app.foresta.famiglia.comuni.DialogoConferma
import app.foresta.famiglia.comuni.Etichetta
import app.foresta.famiglia.comuni.ModelloAzioni
import app.foresta.famiglia.comuni.Nota
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.comuni.Pagina
import app.foresta.famiglia.comuni.PulsanteLargo
import app.foresta.famiglia.comuni.RigaApribile
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.comuni.TestiRiga
import app.foresta.famiglia.comuni.campo
import app.foresta.famiglia.comuni.contratto
import app.foresta.famiglia.comuni.erroreNome
import app.foresta.famiglia.comuni.erroreSoprannomi
import app.foresta.famiglia.comuni.persona
import app.foresta.famiglia.comuni.scadenza
import app.foresta.famiglia.comuni.soprannomiDa
import app.foresta.famiglia.comuni.statoDi
import app.foresta.famiglia.comuni.ultimoValore
import app.foresta.famiglia.nucleo.InSospeso
import app.foresta.famiglia.nucleo.testoUscita
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class ModuloScheda(
    val colore: ColorePersona,
    val ruolo: Ruolo?,
    @param:StringRes val erroreNome: Int? = null,
    @param:StringRes val erroreSoprannomi: Int? = null,
)

/**
 * F-IMP-04, F-NUC-12. Si inviano solo i campi cambiati rispetto a [base], la versione da cui si è
 * partiti. Su un 412 la base diventa quella riletta: ciò che la persona ha scritto resta, il resto
 * si aggiorna.
 */
class MembroModello(
    private val foresta: Foresta,
    operazioni: Operazioni,
    private val salvato: SavedStateHandle,
    private val id: String,
) : ModelloAzioni(operazioni) {
    private var base: Membro? =
        salvato.get<String>("base")?.let { FormatoJson.decodeFromString(Membro.serializer(), it) } ?: attuale()
        set(valore) {
            field = valore
            if (valore != null) salvato["base"] = FormatoJson.encodeToString(Membro.serializer(), valore)
        }

    val nome = salvato.campo("nome", base?.nome.orEmpty())
    val soprannomi = salvato.campo("soprannomi", base?.soprannomi.orEmpty().joinToString())
    private val _modulo = MutableStateFlow(
        ModuloScheda(
            salvato.get<String>("colore")?.let(ColorePersona::valueOf) ?: (base?.colore?.persona ?: ColorePersona.BOSCO),
            salvato.get<String>("ruolo")?.let(Ruolo::valueOf) ?: base?.ruolo,
        ),
    )
    val modulo: StateFlow<ModuloScheda> = _modulo
    private val _concluso = MutableStateFlow(false)
    val concluso: StateFlow<Boolean> = _concluso

    init {
        base = base // Anche nello stato salvato.
    }

    private fun attuale() = foresta.lettura.value.dati?.famiglia?.membri?.find { it.id == id }

    fun scegliColore(colore: ColorePersona) {
        salvato["colore"] = colore.name
        _modulo.value = _modulo.value.copy(colore = colore)
    }

    fun scegliRuolo(ruolo: Ruolo) {
        salvato["ruolo"] = ruolo.name
        _modulo.value = _modulo.value.copy(ruolo = ruolo)
    }

    fun salva() {
        val partenza = base ?: return
        val altriNomi = soprannomiDa(soprannomi.text.toString())
        val modulo = _modulo.value.copy(
            erroreNome = erroreNome(nome.text.toString()),
            erroreSoprannomi = erroreSoprannomi(altriNomi),
        )
        _modulo.value = modulo
        if (modulo.erroreNome != null || modulo.erroreSoprannomi != null) return
        val modifica = ModificaMembro(
            nome = nome.text.trim().toString().takeIf { it != partenza.nome },
            soprannomi = altriNomi.takeIf { it != partenza.soprannomi },
            colore = modulo.colore.contratto.takeIf { it != partenza.colore },
            ruolo = modulo.ruolo.takeIf { it != partenza.ruolo },
        )
        if (modifica == ModificaMembro()) {
            _concluso.value = true
            return
        }
        esegui(
            rimedio = { e ->
                if (e.codice == CodiceErrore.versione_superata) riparti(partenza)
                false // L'avviso serve comunque.
            },
        ) { mio ->
            foresta.modificaMembro(mio, id, partenza.etag, modifica)
            _concluso.value = true
        }
    }

    /** Il deposito ha già riletto il nucleo. */
    private fun riparti(vecchia: Membro) {
        val nuova = attuale() ?: return
        if (nome.text.trim().toString() == vecchia.nome) nome.setTextAndPlaceCursorAtEnd(nuova.nome)
        if (soprannomiDa(soprannomi.text.toString()) == vecchia.soprannomi) {
            soprannomi.setTextAndPlaceCursorAtEnd(nuova.soprannomi.joinToString())
        }
        if (_modulo.value.colore == vecchia.colore.persona) scegliColore(nuova.colore.persona)
        if (_modulo.value.ruolo == vecchia.ruolo) nuova.ruolo?.let(::scegliRuolo)
        base = nuova
    }

    fun rimuovi() {
        val seStesso = id == foresta.lettura.value.dati?.io?.membroId
        esegui(chiudeSessione = seStesso) { mio ->
            foresta.rimuoviMembro(mio, id)
            // La sessione è già chiusa: senza dirlo sembrerebbe un errore.
            if (seStesso) segnala(R.string.uscito_testo, R.string.uscito_titolo)
            _concluso.value = true
        }
    }
}

@Composable
fun Membro(
    modello: MembroModello,
    lettura: Lettura,
    id: String,
    indietro: () -> Unit,
    collega: () -> Unit,
    apriInvito: (String) -> Unit,
    inSospeso: Flow<InSospeso>,
) {
    val azione by statoDi(modello)
    val modulo by modello.modulo.collectAsStateWithLifecycle()
    val concluso by modello.concluso.collectAsStateWithLifecycle()
    LaunchedEffect(concluso) { if (concluso) indietro() }
    val suoi by inSospeso.collectAsStateWithLifecycle(InSospeso())
    val dati = lettura.dati
    val membro = dati?.famiglia?.membri?.find { it.id == id }
    val ultimo = ultimoValore(membro)
    val mostrato = if (azione.inCorso || concluso) ultimo else membro
    if (dati != null && mostrato != null) {
        MembroContenuto(
            mostrato,
            dati,
            modello.nome,
            modello.soprannomi,
            modulo,
            azione,
            indietro,
            modello::scegliColore,
            modello::scegliRuolo,
            collega,
            apriInvito,
            modello::rimuovi,
            modello::salva,
            suoi,
        )
    } else {
        NonCePiu(indietro)
    }
}

@Composable
fun MembroContenuto(
    membro: Membro,
    dati: Dati,
    nome: TextFieldState,
    soprannomi: TextFieldState,
    modulo: ModuloScheda,
    azione: StatoAzione,
    indietro: () -> Unit,
    scegliColore: (ColorePersona) -> Unit,
    scegliRuolo: (Ruolo) -> Unit,
    collega: () -> Unit,
    apriInvito: (String) -> Unit,
    rimuovi: () -> Unit,
    salva: () -> Unit,
    inSospeso: InSospeso = InSospeso(),
) {
    var chiede by rememberSaveable { mutableStateOf(false) }
    val contenuti = dati.conteggi?.let { it.perMembro[membro.id] ?: 0 }
    val unico = dati.unicoAmministratore(membro.id)
    Pagina(
        membro.nome,
        indietro,
        piede = {
            Avviso(azione.avviso)
            PulsanteLargo(stringResource(R.string.salva), salva, abilitato = !azione.inCorso)
        },
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(Forme.scheda)
                .background(Colori.carta)
                .semantics(mergeDescendants = true) {}
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AvatarGrande(membro.nome, modulo.colore)
            TestiRiga(
                stringResource(
                    when {
                        !membro.haAccount -> R.string.membro_senza_account
                        membro.ruolo == Ruolo.amministratore -> R.string.membro_amministratore
                        else -> R.string.membro_usa_app
                    },
                ),
                contenuti?.let { pluralStringResource(R.plurals.contenuti, it, it) },
                Modifier.weight(1f),
            )
        }
        CampoTesto(
            stringResource(R.string.nome),
            nome,
            errore = modulo.erroreNome?.let { stringResource(it) },
            tastiera = TastieraNomi,
        )
        CampoSoprannomi(soprannomi, modulo.erroreSoprannomi)
        Etichetta(stringResource(R.string.colore))
        SceltaColore(modulo.colore, scegliColore)
        if (dati.amministratore) {
            if (membro.haAccount) SceltaRuolo(modulo.ruolo, unico, scegliRuolo)
            if (!membro.haAccount) Collegamento(dati, membro, collega, apriInvito)
            if (!unico) {
                AzioneDistruttiva(stringResource(R.string.rimuovi), { chiede = true }, Modifier.fillMaxWidth())
            }
        }
    }
    if (chiede) {
        DialogoConferma(
            stringResource(R.string.rimuovi_titolo, membro.nome),
            when {
                membro.id == dati.io.membroId -> testoUscita(stringResource(R.string.rimuovi_te), inSospeso, lascia = true)
                membro.haAccount -> stringResource(R.string.rimuovi_con_account)
                contenuti == null -> stringResource(R.string.rimuovi_senza_account)
                else -> pluralStringResource(R.plurals.rimuovi_senza_account_numero, contenuti, contenuti)
            },
            stringResource(R.string.rimuovi),
            !azione.inCorso,
            rimuovi,
        ) { chiede = false }
    }
}

/** F-NUC-09, F-NUC-12. */
@Composable
private fun SceltaRuolo(ruolo: Ruolo?, unico: Boolean, scegli: (Ruolo) -> Unit) {
    Etichetta(stringResource(R.string.ruolo))
    if (unico) {
        Nota(stringResource(R.string.ruolo_unico))
        return
    }
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        RiquadroScelta(
            stringResource(R.string.ruolo_amministratore),
            stringResource(R.string.ruolo_amministratore_testo),
            ruolo == Ruolo.amministratore,
            { scegli(Ruolo.amministratore) },
            Modifier.fillMaxWidth(),
        )
        RiquadroScelta(
            stringResource(R.string.ruolo_membro),
            stringResource(R.string.ruolo_membro_testo),
            ruolo == Ruolo.membro,
            { scegli(Ruolo.membro) },
            Modifier.fillMaxWidth(),
        )
    }
}

/** F-NUC-07: collega un account, o mostra l'invito già mandato. */
@Composable
private fun Collegamento(dati: Dati, membro: Membro, collega: () -> Unit, apriInvito: (String) -> Unit) {
    val invito = dati.invitoDi(membro.id)
    SchedaElenco {
        if (invito == null) {
            RigaApribile(
                stringResource(R.string.collega_account),
                dettaglio = stringResource(R.string.collega_account_testo),
                premi = collega,
            ) { IconaSuFondo(IconaVoce.NOTE) }
        } else {
            RigaApribile(
                stringResource(R.string.invito_per, membro.nome),
                dettaglio = stringResource(R.string.stato_invito, scadenza(invito.scadeIl)),
                premi = { apriInvito(invito.id) },
            ) { IconaSuFondo(IconaVoce.NOTE) }
        }
    }
}
