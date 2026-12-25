package app.foresta.famiglia.contenuti

import androidx.annotation.StringRes
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.foresta.contratto.models.CampoAzzerabile
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Contenuto
import app.foresta.contratto.models.DomandaVerifica
import app.foresta.contratto.models.Famiglia
import app.foresta.contratto.models.ModificaContenuto
import app.foresta.contratto.models.TipoDocumento
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Foresta
import app.foresta.dati.FormatoJson
import app.foresta.dati.Lettura
import app.foresta.design.componenti.CampoTesto
import app.foresta.design.componenti.Filtri
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.Avviso
import app.foresta.famiglia.comuni.CampoData
import app.foresta.famiglia.comuni.CampoLungo
import app.foresta.famiglia.comuni.DatiMancanti
import app.foresta.famiglia.comuni.Etichetta
import app.foresta.famiglia.comuni.ModelloAzioni
import app.foresta.famiglia.comuni.Nota
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.comuni.Pagina
import app.foresta.famiglia.comuni.Pillola
import app.foresta.famiglia.comuni.PilloleMultiple
import app.foresta.famiglia.comuni.PulsanteLargo
import app.foresta.famiglia.comuni.SceltaAree
import app.foresta.famiglia.comuni.SceltaPersone
import app.foresta.famiglia.comuni.TitoloSezione
import app.foresta.famiglia.comuni.campo
import app.foresta.famiglia.comuni.centesimiDa
import app.foresta.famiglia.comuni.cifre
import app.foresta.famiglia.comuni.statoDi
import java.time.LocalDate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable

/** Ciò che si può correggere, come lo si vede: testi vuoti se il dato manca. */
@Serializable
data class ModuloCorreggi(
    val titolo: String,
    val testo: String,
    val riassunto: String,
    val fornitore: String,
    val importo: String,
    @Contextual val tipo: TipoDocumento?,
    val persone: Set<String>,
    val aree: Set<String>,
    @Contextual val dataDocumento: LocalDate?,
    @Contextual val scadenza: LocalDate?,
    @Contextual val periodoDa: LocalDate?,
    @Contextual val periodoA: LocalDate?,
    /** Il [valore] che va bene com'è, per il campo in dubbio. Se il valore cambia, la conferma non vale più. */
    val confermato: String? = null,
)

/** I campi su cui il server può fare una domanda (`CampoVerifica` nel contratto), con i nomi di [ModificaContenuto]. */
enum class CampoInDubbio(val nome: String) {
    PERSONE(ModificaContenuto::personeIds.name),
    AREE(ModificaContenuto::areeIds.name),
    DATA_DOCUMENTO(ModificaContenuto::dataDocumento.name),
    IMPORTO(ModificaContenuto::importoCentesimi.name),
    SCADENZA(ModificaContenuto::scadenza.name),
}

/** Nullo se non c'è una domanda, o se riguarda un campo che questa versione dell'app non conosce. */
fun campoDi(domanda: DomandaVerifica?) = domanda?.let { d -> CampoInDubbio.entries.find { it.nome == d.campo } }

/** Il valore di [campo] in una forma che si può confrontare. */
fun ModuloCorreggi.valore(campo: CampoInDubbio): String = "${campo.nome}=" + when (campo) {
    CampoInDubbio.PERSONE -> persone.sorted().joinToString()
    CampoInDubbio.AREE -> aree.sorted().joinToString()
    CampoInDubbio.DATA_DOCUMENTO -> dataDocumento
    CampoInDubbio.IMPORTO -> centesimiDa(importo) ?: importo.trim()
    CampoInDubbio.SCADENZA -> scadenza
}

/** La persona ha deciso [campo], anche se il valore è quello di prima. Conta solo se è quello [inDubbio]. */
fun ModuloCorreggi.deciso(campo: CampoInDubbio, inDubbio: CampoInDubbio?) =
    if (campo == inDubbio) copy(confermato = valore(campo)) else this

fun moduloDi(contenuto: Contenuto) = ModuloCorreggi(
    titolo = contenuto.titolo,
    testo = contenuto.testo.orEmpty(),
    riassunto = contenuto.riassunto.orEmpty(),
    fornitore = contenuto.datiEstratti.fornitore.orEmpty(),
    importo = contenuto.datiEstratti.importoCentesimi?.let(::cifre).orEmpty(),
    tipo = contenuto.tipoDocumento,
    persone = contenuto.personeIds,
    aree = contenuto.areeIds,
    dataDocumento = contenuto.dataDocumento,
    scadenza = contenuto.datiEstratti.scadenza,
    periodoDa = contenuto.datiEstratti.periodoDa,
    periodoA = contenuto.datiEstratti.periodoA,
)

/**
 * F-CAT-05: solo i campi toccati, perché ogni campo inviato vale come corretto da una persona. Quello in
 * dubbio si invia uguale a prima solo se è stato confermato. Nullo se non c'è nulla da inviare.
 */
fun correzione(base: Contenuto, modulo: ModuloCorreggi): ModificaContenuto? {
    val prima = moduloDi(base)
    val confermato = campoDi(base.domandaVerifica)?.takeIf { modulo.confermato == modulo.valore(it) }
    val vuoti = mutableSetOf<CampoAzzerabile>()
    fun <T : Any> nuovo(attuale: T?, vecchio: T?, azzera: CampoAzzerabile? = null, chiesto: Boolean = false): T? {
        if (attuale == vecchio && !chiesto) return null
        if (attuale == null && azzera != null) vuoti += azzera
        return attuale
    }
    fun String.pulito() = trim().ifEmpty { null }
    val modifica = ModificaContenuto(
        titolo = nuovo(modulo.titolo.pulito(), prima.titolo),
        tipoDocumento = nuovo(modulo.tipo, prima.tipo),
        riassunto = nuovo(modulo.riassunto.pulito(), prima.riassunto.pulito(), CampoAzzerabile.riassunto),
        personeIds = nuovo(modulo.persone, prima.persone, chiesto = confermato == CampoInDubbio.PERSONE),
        areeIds = nuovo(modulo.aree, prima.aree, chiesto = confermato == CampoInDubbio.AREE),
        dataDocumento = nuovo(
            modulo.dataDocumento, prima.dataDocumento, CampoAzzerabile.dataDocumento, confermato == CampoInDubbio.DATA_DOCUMENTO,
        ),
        fornitore = nuovo(modulo.fornitore.pulito(), prima.fornitore.pulito(), CampoAzzerabile.fornitore),
        importoCentesimi = nuovo(
            centesimiDa(modulo.importo),
            base.datiEstratti.importoCentesimi,
            CampoAzzerabile.importoCentesimi,
            confermato == CampoInDubbio.IMPORTO,
        ),
        scadenza = nuovo(modulo.scadenza, prima.scadenza, CampoAzzerabile.scadenza, confermato == CampoInDubbio.SCADENZA),
        periodoDa = nuovo(modulo.periodoDa, prima.periodoDa, CampoAzzerabile.periodoDa),
        periodoA = nuovo(modulo.periodoA, prima.periodoA, CampoAzzerabile.periodoA),
        testo = nuovo(modulo.testo, prima.testo).takeIf { base.testo != null },
    )
    return modifica.copy(campiDaAzzerare = vuoti.ifEmpty { null }).takeIf { it != ModificaContenuto() }
}

/**
 * Ciò che la persona ha cambiato resta, il resto prende i valori di [nuovo].
 *
 * @param inDubbio il campo della domanda di adesso: se la persona l'aveva già cambiato l'ha deciso, anche
 * se intanto il server è arrivato allo stesso valore.
 */
fun ModuloCorreggi.riportatoSu(vecchio: ModuloCorreggi, nuovo: ModuloCorreggi, inDubbio: CampoInDubbio?): ModuloCorreggi {
    fun <T> scelto(campo: ModuloCorreggi.() -> T) = if (campo() == vecchio.campo()) nuovo.campo() else campo()
    return ModuloCorreggi(
        scelto { titolo },
        scelto { testo },
        scelto { riassunto },
        scelto { fornitore },
        scelto { importo },
        scelto { tipo },
        scelto { persone },
        scelto { aree },
        scelto { dataDocumento },
        scelto { scadenza },
        scelto { periodoDa },
        scelto { periodoA },
        confermato,
    ).let { if (inDubbio != null && valore(inDubbio) != vecchio.valore(inDubbio)) it.deciso(inDubbio, inDubbio) else it }
}

data class ErroriCorreggi(
    @param:StringRes val titolo: Int? = null,
    @param:StringRes val testo: Int? = null,
    @param:StringRes val riassunto: Int? = null,
    @param:StringRes val fornitore: Int? = null,
    @param:StringRes val importo: Int? = null,
    @param:StringRes val periodo: Int? = null,
)

/** Stessi limiti del contratto. */
fun erroriDi(modulo: ModuloCorreggi, nota: Boolean) = ErroriCorreggi(
    titolo = when (modulo.titolo.trim().length) {
        0 -> R.string.errore_titolo_vuoto
        in 1..200 -> null
        else -> R.string.errore_200
    },
    testo = if (nota) erroreNota(modulo.testo) else null,
    riassunto = R.string.errore_1000.takeIf { modulo.riassunto.trim().length > 1_000 },
    fornitore = R.string.errore_200.takeIf { modulo.fornitore.trim().length > 200 },
    importo = R.string.errore_importo.takeIf { modulo.importo.isNotBlank() && centesimiDa(modulo.importo) == null },
    periodo = R.string.errore_periodo.takeIf {
        modulo.periodoDa != null && modulo.periodoA != null && modulo.periodoA < modulo.periodoDa
    },
)

@Serializable
private data class BozzaCorreggi(val base: Contenuto, val modulo: ModuloCorreggi)

/** @property base la versione da cui si è partiti, nulla finché non si è letta. */
data class StatoCorreggi(
    val base: Contenuto? = null,
    val modulo: ModuloCorreggi? = null,
    val errore: ErroreForesta? = null,
    val errori: ErroriCorreggi = ErroriCorreggi(),
    val concluso: Boolean = false,
)

/** F-CAT-05. I testi stanno nei campi, il resto in [StatoCorreggi.modulo]. */
class CorreggiModello(
    private val foresta: Foresta,
    operazioni: Operazioni,
    private val bozze: Bozze,
    private val id: String,
) : ModelloAzioni(operazioni) {
    val titolo = TextFieldState()
    val testo = TextFieldState()
    val riassunto = TextFieldState()
    val fornitore = TextFieldState()
    val importo = TextFieldState()
    private val _stato = MutableStateFlow(StatoCorreggi())
    val stato: StateFlow<StatoCorreggi> = _stato.asStateFlow()

    /** Resta sul telefono solo finché la schermata è aperta: serve se Android chiude l'app. */
    private val bozza = TipoBozza.CORREGGI.di(foresta.lettura.value.dati?.io?.utenteId.orEmpty())

    init {
        carica()
    }

    fun carica() {
        val mio = foresta.turno
        viewModelScope.launch {
            _stato.update { it.copy(errore = null) }
            val salvata = bozze.leggi(bozza)?.let {
                try {
                    FormatoJson.decodeFromString(BozzaCorreggi.serializer(), it)
                } catch (_: IllegalArgumentException) {
                    null // Scritta da una versione diversa dell'app.
                }
            }?.takeIf { it.base.id == id }
            try {
                val base = salvata?.base ?: foresta.contenuti.leggi(mio, id)
                riempi(base, salvata?.modulo ?: moduloDi(base))
            } catch (e: ErroreForesta) {
                _stato.update { it.copy(errore = e) }
            }
        }
    }

    private fun riempi(base: Contenuto, modulo: ModuloCorreggi) {
        titolo.setTextAndPlaceCursorAtEnd(modulo.titolo)
        testo.setTextAndPlaceCursorAtEnd(modulo.testo)
        riassunto.setTextAndPlaceCursorAtEnd(modulo.riassunto)
        fornitore.setTextAndPlaceCursorAtEnd(modulo.fornitore)
        importo.setTextAndPlaceCursorAtEnd(modulo.importo)
        _stato.update { it.copy(base = base, modulo = modulo) }
    }

    fun cambia(cambia: ModuloCorreggi.() -> ModuloCorreggi) = _stato.update { it.copy(modulo = it.modulo?.cambia()) }

    private fun attuale() = _stato.value.modulo?.copy(
        titolo = titolo.text.toString(),
        testo = testo.text.toString(),
        riassunto = riassunto.text.toString(),
        fornitore = fornitore.text.toString(),
        importo = importo.text.toString(),
    )

    fun conserva() {
        val base = _stato.value.base ?: return
        val modulo = attuale() ?: return
        if (_stato.value.concluso) return
        val uguale = modulo == moduloDi(base)
        bozze.scrivi(bozza, if (uguale) null else FormatoJson.encodeToString(BozzaCorreggi.serializer(), BozzaCorreggi(base, modulo)))
    }

    fun salva() {
        val base = _stato.value.base ?: return
        val modulo = attuale() ?: return
        val errori = erroriDi(modulo, nota = base.testo != null)
        _stato.update { it.copy(errori = errori) }
        if (errori != ErroriCorreggi()) return
        val modifica = correzione(base, modulo)
        if (modifica == null) {
            concludi()
            return
        }
        esegui { mio ->
            try {
                foresta.contenuti.modifica(mio, id, base.etag, modifica)
            } catch (e: ErroreForesta.Rifiutato) {
                if (e.codice == CodiceErrore.versione_superata) {
                    val nuova = foresta.contenuti.leggi(mio, id)
                    attuale()?.let { riempi(nuova, it.riportatoSu(moduloDi(base), moduloDi(nuova), campoDi(nuova.domandaVerifica))) }
                }
                throw e
            }
            concludi()
        }
    }

    private fun concludi() {
        bozze.scrivi(bozza, null)
        _stato.update { it.copy(concluso = true) }
    }

    /** Chi torna indietro rinuncia. Con un salvataggio in corso no: se fallisce il testo si ritrova qui. */
    override fun onCleared() {
        if (!azione.value.inCorso) bozze.scrivi(bozza, null)
    }
}

@Composable
fun Correggi(modello: CorreggiModello, lettura: Lettura, indietro: () -> Unit) {
    val azione by statoDi(modello)
    LifecycleResumeEffect(modello) { onPauseOrDispose { modello.conserva() } }
    val stato by modello.stato.collectAsStateWithLifecycle()
    LaunchedEffect(stato.concluso) { if (stato.concluso) indietro() }
    val base = stato.base
    val modulo = stato.modulo
    val famiglia = lettura.dati?.famiglia
    if (base == null || modulo == null || famiglia == null) {
        Pagina(stringResource(R.string.correggi), indietro) { DatiMancanti(stato.errore, inCorso = false, modello::carica) }
        return
    }
    Pagina(
        stringResource(R.string.correggi),
        indietro,
        piede = {
            Avviso(azione.avviso)
            PulsanteLargo(stringResource(R.string.salva), modello::salva, abilitato = !azione.inCorso)
        },
    ) { CorreggiCampi(modello, base, modulo, stato.errori, famiglia, bloccati = azione.inCorso) }
}

private enum class Campo { TITOLO, TESTO, TIPO, PERSONE, AREE, FORNITORE, IMPORTO, SCADENZA, PERIODO, DATA_DOCUMENTO, RIASSUNTO }

/** @param bloccati mentre si salva non si cambia: ciò che si vede è ciò che arriva. */
@Composable
internal fun CorreggiCampi(
    modello: CorreggiModello,
    base: Contenuto,
    modulo: ModuloCorreggi,
    errori: ErroriCorreggi,
    famiglia: Famiglia,
    bloccati: Boolean = false,
) {
    val inDubbio = campoDi(base.domandaVerifica)
    val chiesto = when (inDubbio) {
        CampoInDubbio.PERSONE -> Campo.PERSONE
        CampoInDubbio.AREE -> Campo.AREE
        CampoInDubbio.DATA_DOCUMENTO -> Campo.DATA_DOCUMENTO
        CampoInDubbio.IMPORTO -> Campo.IMPORTO
        CampoInDubbio.SCADENZA -> Campo.SCADENZA
        null -> null
    }
    val nota = base.testo != null
    base.domandaVerifica?.let { TitoloSezione(it.domanda) }
    // Prima il campo della domanda: è il motivo per cui si è qui.
    (listOfNotNull(chiesto) + (Campo.entries - setOfNotNull(chiesto))).forEach { campo ->
        when (campo) {
            Campo.TITOLO -> CampoTesto(
                stringResource(R.string.titolo),
                modello.titolo,
                errore = errori.titolo?.let { stringResource(it) },
                unaRiga = false,
                tastiera = Frasi,
                bloccato = bloccati,
            )
            Campo.TESTO -> if (nota) {
                CampoLungo(stringResource(R.string.testo), modello.testo, errore = errori.testo?.let { stringResource(it) }, bloccato = bloccati)
            }
            Campo.TIPO -> if (!nota) SceltaTipo(modulo.tipo, abilitata = !bloccati) { modello.cambia { copy(tipo = it) } }
            Campo.PERSONE -> {
                Etichetta(stringResource(R.string.persone))
                SceltaPersone(famiglia, modulo.persone, { modello.cambia { copy(persone = it) } }, abilitata = !bloccati)
                Nota(stringResource(R.string.persone_vuoto))
            }
            Campo.AREE -> {
                Etichetta(stringResource(R.string.aree))
                SceltaAree(famiglia, modulo.aree, { modello.cambia { copy(aree = it) } }, prima = base.areeIds, abilitata = !bloccati)
            }
            Campo.FORNITORE -> CampoTesto(
                stringResource(R.string.fornitore),
                modello.fornitore,
                errore = errori.fornitore?.let { stringResource(it) },
                tastiera = Frasi,
                bloccato = bloccati,
            )
            Campo.IMPORTO -> CampoTesto(
                stringResource(R.string.importo),
                modello.importo,
                errore = errori.importo?.let { stringResource(it) },
                tastiera = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                esempio = stringResource(R.string.importo_esempio),
                bloccato = bloccati,
            )
            Campo.SCADENZA -> CampoData(
                stringResource(R.string.scadenza),
                modulo.scadenza,
                { modello.cambia { copy(scadenza = it).deciso(CampoInDubbio.SCADENZA, inDubbio) } },
                bloccato = bloccati,
            )
            Campo.PERIODO -> {
                CampoData(stringResource(R.string.inizio_periodo), modulo.periodoDa, { modello.cambia { copy(periodoDa = it) } }, bloccato = bloccati)
                CampoData(stringResource(R.string.fine_periodo), modulo.periodoA, { modello.cambia { copy(periodoA = it) } }, bloccato = bloccati)
                Avviso(errori.periodo)
            }
            Campo.DATA_DOCUMENTO -> CampoData(
                stringResource(R.string.data_documento),
                modulo.dataDocumento,
                { modello.cambia { copy(dataDocumento = it).deciso(CampoInDubbio.DATA_DOCUMENTO, inDubbio) } },
                bloccato = bloccati,
            )
            Campo.RIASSUNTO -> CampoLungo(
                stringResource(R.string.riassunto),
                modello.riassunto,
                errore = errori.riassunto?.let { stringResource(it) },
                righe = 96.dp,
                bloccato = bloccati,
            )
        }
        if (inDubbio != null && campo == chiesto) {
            Conferma(modulo.copy(importo = modello.importo.text.toString()), moduloDi(base), inDubbio, abilitata = !bloccati) { confermato ->
                modello.cambia { copy(confermato = confermato) }
            }
        }
    }
}

/** Per dire che il valore in dubbio è giusto com'è, anche se è vuoto. Se è già stato cambiato non serve. */
@Composable
private fun Conferma(modulo: ModuloCorreggi, prima: ModuloCorreggi, campo: CampoInDubbio, abilitata: Boolean, conferma: (String?) -> Unit) {
    val valore = modulo.valore(campo)
    if (valore != prima.valore(campo)) return
    val vuoto = valore == "${campo.nome}=" || valore == "${campo.nome}=null"
    val testo = when {
        !vuoto -> R.string.va_bene_cosi
        campo == CampoInDubbio.PERSONE -> R.string.per_tutta_la_famiglia
        campo == CampoInDubbio.AREE -> R.string.nessuna_area
        campo == CampoInDubbio.IMPORTO -> R.string.nessun_importo
        campo == CampoInDubbio.SCADENZA -> R.string.nessuna_scadenza
        else -> R.string.nessuna_data
    }
    val pillola = Pillola(stringResource(testo), modulo.confermato == valore) { conferma(valore.takeIf { _ -> it }) }
    PilloleMultiple(listOf(pillola), abilitate = abilitata)
}

private val Frasi = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)

@Composable
private fun SceltaTipo(tipo: TipoDocumento?, abilitata: Boolean, scegli: (TipoDocumento) -> Unit) {
    // "Nota" non è un tipo di documento da scegliere: le note lo sono dalla nascita.
    val tipi = TipoDocumento.entries - TipoDocumento.nota
    Etichetta(stringResource(R.string.tipo))
    Filtri(tipi.map { stringResource(it.nome) }, tipi.indexOf(tipo), { scegli(tipi[it]) }, abilitati = abilitata)
}
