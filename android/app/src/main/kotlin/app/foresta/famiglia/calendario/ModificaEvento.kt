package app.foresta.famiglia.calendario

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Evento
import app.foresta.contratto.models.Famiglia
import app.foresta.contratto.models.ModificaEvento
import app.foresta.contratto.models.NuovoEvento
import app.foresta.contratto.models.Ripetizione
import app.foresta.contratto.models.TipoEvento
import app.foresta.dati.Foresta
import app.foresta.dati.Lettura
import app.foresta.dati.Turno
import app.foresta.design.componenti.CampoTesto
import app.foresta.design.componenti.Filtri
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.Avviso
import app.foresta.famiglia.comuni.CampoData
import app.foresta.famiglia.comuni.DatiMancanti
import app.foresta.famiglia.comuni.Etichetta
import app.foresta.famiglia.comuni.ModelloModulo
import app.foresta.famiglia.comuni.Nota
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.comuni.Pagina
import app.foresta.famiglia.comuni.PulsanteLargo
import app.foresta.famiglia.comuni.SceltaAree
import app.foresta.famiglia.comuni.SceltaPersone
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.comuni.StatoModulo
import app.foresta.famiglia.comuni.Unione
import app.foresta.famiglia.comuni.cambiato
import app.foresta.famiglia.comuni.oraDa
import app.foresta.famiglia.comuni.oraDetta
import app.foresta.famiglia.comuni.pulito
import app.foresta.famiglia.comuni.statoDi
import app.foresta.famiglia.membri.NonCePiu
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable

/** Un evento come lo si scrive: ore vuote se dura tutto il giorno. */
@Serializable
data class ModuloEvento(
    val titolo: String = "",
    @Contextual val tipo: TipoEvento = TipoEvento.evento,
    @Contextual val giorno: LocalDate?,
    val ora: String = "",
    @Contextual val giornoFine: LocalDate? = null,
    val oraFine: String = "",
    val ogni: Ripetizione.Ogni? = null,
    @Contextual val finoAl: LocalDate? = null,
    val persone: Set<String> = emptySet(),
    val aree: Set<String> = emptySet(),
) {
    /** Un evento che finisce lo stesso giorno non ha bisogno di dirlo. */
    val ultimo get() = giornoFine?.takeIf { it != giorno }
    val ripetizione get() = ogni?.let { Ripetizione(it, finoAl) }
}

fun moduloDi(e: Evento) = ModuloEvento(
    e.titolo, e.tipo, e.giorno, e.ora?.let(::oraDetta).orEmpty(), e.giornoFine, e.oraFine?.let(::oraDetta).orEmpty(),
    e.ripetizione?.ogni, e.ripetizione?.finoAl, e.personeIds, e.areeIds,
)

data class ErroriEvento(
    @param:StringRes val titolo: Int? = null,
    @param:StringRes val giorno: Int? = null,
    @param:StringRes val ora: Int? = null,
    @param:StringRes val giornoFine: Int? = null,
    @param:StringRes val oraFine: Int? = null,
    @param:StringRes val finoAl: Int? = null,
)

/** Stessi limiti del contratto. */
fun erroriDi(m: ModuloEvento): ErroriEvento {
    val ora = oraDa(m.ora)
    val oraFine = oraDa(m.oraFine)
    val giorno = m.giorno
    return ErroriEvento(
        titolo = when (m.titolo.trim().length) {
            0 -> R.string.errore_titolo_vuoto
            in 1..200 -> null
            else -> R.string.errore_200
        },
        giorno = R.string.errore_giorno.takeIf { giorno == null || giorno.year !in 1900..2200 },
        ora = R.string.errore_ora.takeIf { m.ora.isNotBlank() && ora == null },
        giornoFine = when {
            giorno == null || m.giornoFine == null -> null
            m.giornoFine < giorno -> R.string.errore_periodo
            m.ogni != null && ChronoUnit.DAYS.between(giorno, m.giornoFine) >= m.ogni.giorni -> R.string.errore_ripetizione
            else -> null
        },
        oraFine = when {
            m.oraFine.isBlank() -> null
            oraFine == null -> R.string.errore_ora
            m.ora.isBlank() -> R.string.errore_ora_inizio
            m.ultimo == null && ora != null && oraFine < ora -> R.string.errore_periodo
            else -> null
        },
        finoAl = R.string.errore_periodo.takeIf { giorno != null && m.ogni != null && m.finoAl != null && m.finoAl < giorno },
    )
}

/** I giorni sicuri tra una ricorrenza e la seguente: i mesi non sono uguali. */
private val Ripetizione.Ogni.giorni get() = when (this) {
    Ripetizione.Ogni.settimana -> 7
    Ripetizione.Ogni.mese -> 28
    Ripetizione.Ogni.anno -> 365
}

/** Solo i campi cambiati: due persone possono cambiare cose diverse. Nulla se non c'è nulla da inviare. */
fun modificaDi(base: Evento, m: ModuloEvento): ModificaEvento? {
    val vuoti = mutableSetOf<ModificaEvento.CampiDaAzzerare>()
    fun <T : Any> nuovo(attuale: T?, vecchio: T?, campo: ModificaEvento.CampiDaAzzerare) = cambiato(attuale, vecchio) { vuoti += campo }
    val modifica = ModificaEvento(
        titolo = cambiato(m.titolo.pulito(), base.titolo),
        tipo = cambiato(m.tipo, base.tipo),
        giorno = cambiato(m.giorno, base.giorno),
        ora = nuovo(oraDa(m.ora), base.ora, ModificaEvento.CampiDaAzzerare.ora),
        giornoFine = nuovo(m.ultimo, base.giornoFine?.takeIf { it != base.giorno }, ModificaEvento.CampiDaAzzerare.giornoFine),
        oraFine = nuovo(oraDa(m.oraFine), base.oraFine, ModificaEvento.CampiDaAzzerare.oraFine),
        ripetizione = nuovo(m.ripetizione, base.ripetizione, ModificaEvento.CampiDaAzzerare.ripetizione),
        personeIds = cambiato(m.persone, base.personeIds),
        areeIds = cambiato(m.aree, base.areeIds),
    )
    return modifica.copy(campiDaAzzerare = vuoti.ifEmpty { null }).takeIf { it != ModificaEvento() }
}

/** F-CAL-02, F-CAL-04. @param id nullo per un evento nuovo, che parte da [giorno]. */
class ModificaEventoModello(
    private val foresta: Foresta,
    operazioni: Operazioni,
    salvato: SavedStateHandle,
    private val id: String?,
    private val giorno: LocalDate?,
) : ModelloModulo<Evento, ModuloEvento, ErroriEvento>(
    foresta, operazioni, salvato, id == null, ErroriEvento(), Evento.serializer(), ModuloEvento.serializer(),
) {
    val titolo = TextFieldState()
    val ora = TextFieldState()
    val oraFine = TextFieldState()

    init {
        carica()
    }

    override fun conTesti(modulo: ModuloEvento) = modulo.copy(titolo = titolo.scritto, ora = ora.scritto, oraFine = oraFine.scritto)

    override fun scriviTesti(modulo: ModuloEvento) {
        titolo.scrivi(modulo.titolo)
        ora.scrivi(modulo.ora)
        oraFine.scrivi(modulo.oraFine)
    }

    override fun vuoto() = ModuloEvento(giorno = giorno)
    override fun moduloDi(base: Evento) = app.foresta.famiglia.calendario.moduloDi(base)
    override fun convalida(modulo: ModuloEvento) = erroriDi(modulo)

    override fun unisci(mio: ModuloEvento, vecchio: ModuloEvento, nuovo: ModuloEvento) = Unione(mio, vecchio, nuovo).run {
        ModuloEvento(
            di { titolo }, di { tipo }, di { giorno }, di { ora }, di { giornoFine }, di { oraFine }, di { ogni }, di { finoAl },
            di { persone }, di { aree },
        )
    }

    override suspend fun leggi(mio: Turno) = foresta.voci.evento(mio, id!!)

    override suspend fun crea(mio: Turno, modulo: ModuloEvento) {
        val nuovo = NuovoEvento(
            titolo = modulo.titolo.trim(),
            giorno = modulo.giorno!!,
            tipo = modulo.tipo,
            ora = oraDa(modulo.ora),
            giornoFine = modulo.ultimo,
            oraFine = oraDa(modulo.oraFine),
            ripetizione = modulo.ripetizione,
            personeIds = modulo.persone,
            areeIds = modulo.aree,
        )
        foresta.voci.creaEvento(mio, chiave.per(nuovo), nuovo)
    }

    override suspend fun modifica(mio: Turno, base: Evento, modulo: ModuloEvento) {
        modificaDi(base, modulo)?.let { foresta.voci.modificaEvento(mio, base.id, base.etag, it) }
    }
}

@Composable
fun ModificaEvento(modello: ModificaEventoModello, lettura: Lettura, indietro: () -> Unit) {
    val azione by statoDi(modello)
    val stato by modello.stato.collectAsStateWithLifecycle()
    LaunchedEffect(stato.concluso) { if (stato.concluso) indietro() }
    PaginaModulo(stato, azione, lettura, R.string.nuovo_evento, R.string.modifica_evento, indietro, modello::carica, modello::salva) { modulo, famiglia ->
        CampiEvento(modello, stato.base, modulo, stato.errori, famiglia, azione.inCorso)
    }
}

/** Un modulo con "Salva" in fondo, o ciò che manca per mostrarlo. */
@Composable
fun <B : Any, M : Any, E : Any> PaginaModulo(
    stato: StatoModulo<B, M, E>,
    azione: StatoAzione,
    lettura: Lettura,
    @StringRes nuovo: Int,
    @StringRes modifica: Int,
    indietro: () -> Unit,
    riprova: () -> Unit,
    salva: () -> Unit,
    campi: @Composable ColumnScope.(M, Famiglia) -> Unit,
) {
    val modulo = stato.modulo
    val famiglia = lettura.dati?.famiglia
    val titolo = stringResource(if (modulo != null && stato.base == null) nuovo else modifica)
    when {
        stato.errore?.codice == CodiceErrore.non_trovato -> NonCePiu(indietro)
        modulo == null || famiglia == null -> Pagina(titolo, indietro) { DatiMancanti(stato.errore, inCorso = false, riprova) }
        else -> Pagina(
            titolo,
            indietro,
            piede = {
                Avviso(azione.avviso)
                PulsanteLargo(stringResource(R.string.salva), salva, abilitato = !azione.inCorso)
            },
        ) { campi(modulo, famiglia) }
    }
}

@Composable
private fun CampiEvento(
    modello: ModificaEventoModello,
    base: Evento?,
    modulo: ModuloEvento,
    errori: ErroriEvento,
    famiglia: Famiglia,
    bloccati: Boolean,
) {
    @Composable
    fun testo(errore: Int?) = errore?.let { stringResource(it) }
    CampoTesto(stringResource(R.string.titolo), modello.titolo, errore = testo(errori.titolo), unaRiga = false, tastiera = Frasi, bloccato = bloccati)
    val tipi = listOf(TipoEvento.evento to R.string.evento, TipoEvento.scadenza to R.string.scadenza, TipoEvento.promemoria to R.string.promemoria)
    Etichetta(stringResource(R.string.tipo))
    Filtri(tipi.map { stringResource(it.second) }, tipi.indexOfFirst { it.first == modulo.tipo }, { modello.cambia { copy(tipo = tipi[it].first) } }, abilitati = !bloccati)
    CampoData(stringResource(R.string.giorno), modulo.giorno, { modello.cambia { copy(giorno = it) } }, bloccato = bloccati)
    Avviso(errori.giorno)
    CampoTesto(
        stringResource(R.string.ora), modello.ora,
        aiuto = stringResource(R.string.ora_aiuto), errore = testo(errori.ora), tastiera = Ore, esempio = stringResource(R.string.ora_esempio), bloccato = bloccati,
    )
    CampoData(stringResource(R.string.giorno_fine), modulo.giornoFine, { modello.cambia { copy(giornoFine = it) } }, bloccato = bloccati)
    Avviso(errori.giornoFine)
    CampoTesto(stringResource(R.string.ora_fine), modello.oraFine, errore = testo(errori.oraFine), tastiera = Ore, bloccato = bloccati)
    val ripetizioni = listOf(
        null to R.string.non_si_ripete,
        Ripetizione.Ogni.settimana to R.string.ogni_settimana,
        Ripetizione.Ogni.mese to R.string.ogni_mese,
        Ripetizione.Ogni.anno to R.string.ogni_anno,
    )
    Etichetta(stringResource(R.string.si_ripete))
    Filtri(
        ripetizioni.map { stringResource(it.second) },
        ripetizioni.indexOfFirst { it.first == modulo.ogni },
        { modello.cambia { copy(ogni = ripetizioni[it].first) } },
        abilitati = !bloccati,
    )
    if (modulo.ogni != null) {
        CampoData(stringResource(R.string.ripeti_fino_al), modulo.finoAl, { modello.cambia { copy(finoAl = it) } }, bloccato = bloccati)
        Avviso(errori.finoAl)
    }
    if (base?.ripetizione != null) Nota(stringResource(R.string.tutte_le_ricorrenze))
    Etichetta(stringResource(R.string.persone))
    SceltaPersone(famiglia, modulo.persone, { modello.cambia { copy(persone = it) } }, abilitata = !bloccati)
    Nota(stringResource(R.string.persone_vuoto))
    Etichetta(stringResource(R.string.aree))
    SceltaAree(famiglia, modulo.aree, { modello.cambia { copy(aree = it) } }, prima = base?.areeIds.orEmpty(), abilitata = !bloccati)
}

private val Frasi = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)
private val Ore = KeyboardOptions(keyboardType = KeyboardType.Decimal)
