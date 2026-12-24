package app.foresta.famiglia.accesso

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.foresta.contratto.models.NuovaFamiglia
import app.foresta.contratto.models.NuovaFamiglia.AreeIniziali
import app.foresta.dati.Foresta
import app.foresta.design.ColorePersona
import app.foresta.design.Colori
import app.foresta.design.Forme
import app.foresta.design.Stili
import app.foresta.design.componenti.Avatar
import app.foresta.design.componenti.CampoTesto
import app.foresta.design.componenti.Pulsante
import app.foresta.design.componenti.SceltaColore
import app.foresta.design.componenti.SchedaElenco
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.Avviso
import app.foresta.famiglia.comuni.ChiaveCreazione
import app.foresta.famiglia.comuni.DialogoConferma
import app.foresta.famiglia.comuni.Etichetta
import app.foresta.famiglia.comuni.ModelloAzioni
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.comuni.Nota
import app.foresta.famiglia.comuni.Pagina
import app.foresta.famiglia.comuni.Pillola
import app.foresta.famiglia.comuni.PilloleMultiple
import app.foresta.famiglia.comuni.PulsanteLargo
import app.foresta.famiglia.comuni.RigaApribile
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.comuni.statoDi
import app.foresta.famiglia.comuni.TitoloSezione
import app.foresta.famiglia.comuni.campo
import app.foresta.famiglia.comuni.contratto
import app.foresta.famiglia.comuni.erroreNome
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** @property chiedeNome vero quando manca il proprio nome e si è provato a creare. */
data class ModuloFamiglia(
    val colore: ColorePersona = ColorePersona.BOSCO,
    val aree: Set<AreeIniziali> = AreeIniziali.entries.toSet(),
    @param:StringRes val erroreNome: Int? = null,
    val chiedeNome: Boolean = false,
)

/** F-NUC-02, F-NUC-04, F-NUC-10. */
class CreaFamigliaModello(
    private val foresta: Foresta,
    operazioni: Operazioni,
    private val google: AccessoGoogle,
    private val salvato: SavedStateHandle,
    nomeProposto: String?,
) : ModelloAzioni(operazioni) {
    val nome = salvato.campo("nome")
    val nomeMembro = salvato.campo("nomeMembro", nomeProposto.orEmpty())
    private val chiave = ChiaveCreazione(salvato)
    private val _modulo = MutableStateFlow(
        ModuloFamiglia(
            colore = salvato.get<String>("colore")?.let(ColorePersona::valueOf) ?: ColorePersona.BOSCO,
            aree = salvato.get<ArrayList<String>>("aree")?.map(AreeIniziali::valueOf)?.toSet()
                ?: AreeIniziali.entries.toSet(),
        ),
    )
    val modulo: StateFlow<ModuloFamiglia> = _modulo

    fun scegliColore(colore: ColorePersona) {
        salvato["colore"] = colore.name
        _modulo.value = _modulo.value.copy(colore = colore)
    }

    fun cambiaArea(area: AreeIniziali, tieni: Boolean) {
        val aree = if (tieni) _modulo.value.aree + area else _modulo.value.aree - area
        salvato["aree"] = ArrayList(aree.map { it.name })
        _modulo.value = _modulo.value.copy(aree = aree)
    }

    fun chiediNome(chiede: Boolean) {
        _modulo.value = _modulo.value.copy(chiedeNome = chiede)
    }

    fun crea() {
        val errore = erroreNome(nome.text.toString())
        val senzaNome = errore == null && erroreNome(nomeMembro.text.toString()) != null
        _modulo.value = _modulo.value.copy(erroreNome = errore, chiedeNome = senzaNome)
        if (errore != null || senzaNome) return
        val corpo = NuovaFamiglia(
            nome = nome.text.trim().toString(),
            nomeMembro = nomeMembro.text.trim().toString(),
            colore = _modulo.value.colore.contratto,
            // Sempre nello stesso ordine: a parità di scelte la richiesta ripetuta è identica.
            areeIniziali = AreeIniziali.entries.filter { it in _modulo.value.aree }.toSet(),
        )
        esegui(rimedio = ::segnalaRifiuto) { mio ->
            foresta.creaFamiglia(mio, chiave.per(corpo), corpo)
            chiave.usata()
        }
    }

    fun cambiaAccount() = esegui(chiudeSessione = true) { mio -> esciDaForesta(mio, foresta, google) }
}

@Composable
fun CreaFamiglia(modello: CreaFamigliaModello) {
    val stato by statoDi(modello)
    val modulo by modello.modulo.collectAsStateWithLifecycle()
    CreaFamigliaContenuto(
        modello.nome,
        modello.nomeMembro,
        modulo,
        stato,
        modello::scegliColore,
        modello::cambiaArea,
        modello::chiediNome,
        modello::crea,
        modello::cambiaAccount,
    )
}

@Composable
fun CreaFamigliaContenuto(
    nome: TextFieldState,
    nomeMembro: TextFieldState,
    modulo: ModuloFamiglia,
    stato: StatoAzione,
    scegliColore: (ColorePersona) -> Unit,
    cambiaArea: (AreeIniziali, Boolean) -> Unit,
    chiediNome: (Boolean) -> Unit,
    crea: () -> Unit,
    cambiaAccount: () -> Unit,
) {
    var esce by rememberSaveable { mutableStateOf(false) }
    Pagina(
        stringResource(R.string.crea_titolo),
        indietro = { esce = true },
        piede = {
            Avviso(stato.avviso)
            PulsanteLargo(stringResource(R.string.crea_titolo), crea, abilitato = !stato.inCorso)
        },
    ) {
        CampoTesto(
            stringResource(R.string.crea_nome),
            nome,
            esempio = stringResource(R.string.crea_nome_esempio),
            errore = modulo.erroreNome?.let { stringResource(it) },
        )
        TitoloSezione(stringResource(R.string.crea_membri))
        SchedaElenco {
            val mio = nomeMembro.text.toString()
            RigaApribile(
                mio.ifBlank { stringResource(R.string.crea_tu_senza_nome) },
                dettaglio = stringResource(if (mio.isBlank()) R.string.crea_tu_tocca else R.string.crea_tu),
                premi = { chiediNome(true) },
            ) { Avatar(mio, modulo.colore) }
        }
        Nota(stringResource(R.string.crea_altri))
        TitoloSezione(stringResource(R.string.crea_aree))
        PilloleMultiple(
            AreeIniziali.entries.map { area ->
                Pillola(stringResource(area.nome), area in modulo.aree) { cambiaArea(area, it) }
            },
        )
        Nota(stringResource(R.string.crea_aree_altro))
    }
    if (modulo.chiedeNome) ChiSei(nomeMembro, modulo.colore, scegliColore) { chiediNome(false) }
    if (esce) {
        DialogoConferma(
            stringResource(R.string.esci_titolo),
            stringResource(R.string.esci_testo),
            stringResource(R.string.esci),
            !stato.inCorso,
            cambiaAccount,
        ) { esce = false }
    }
}

/** Nome e colore di chi crea. */
@Composable
private fun ChiSei(nome: TextFieldState, colore: ColorePersona, scegli: (ColorePersona) -> Unit, chiudi: () -> Unit) {
    var errore by rememberSaveable { mutableStateOf<Int?>(null) }
    AlertDialog(
        onDismissRequest = chiudi,
        confirmButton = {
            Pulsante(stringResource(R.string.crea_tu_fatto), {
                errore = erroreNome(nome.text.toString())
                if (errore == null) chiudi()
            })
        },
        title = {
            Text(stringResource(R.string.crea_tu_titolo), Modifier.semantics { heading() }, style = Stili.titoloDecisione)
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                CampoTesto(stringResource(R.string.nome), nome, errore = errore?.let { stringResource(it) })
                Etichetta(stringResource(R.string.colore))
                SceltaColore(colore, scegli)
            }
        },
        shape = Forme.scheda,
        containerColor = Colori.radura,
        textContentColor = Colori.bosco,
    )
}

@get:StringRes
private val AreeIniziali.nome
    get() = when (this) {
        AreeIniziali.areaMinusCasa -> R.string.area_casa
        AreeIniziali.areaMinusAuto -> R.string.area_auto
        AreeIniziali.areaMinusSalute -> R.string.area_salute
        AreeIniziali.areaMinusScuola -> R.string.area_scuola
        AreeIniziali.areaMinusRedditi -> R.string.area_redditi
        AreeIniziali.areaMinusBollette -> R.string.area_bollette
    }
