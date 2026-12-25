package app.foresta.famiglia.pagamenti

import androidx.annotation.StringRes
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
import app.foresta.contratto.models.DatiPagato
import app.foresta.contratto.models.Famiglia
import app.foresta.contratto.models.ModificaPagamento
import app.foresta.contratto.models.NuovoPagamento
import app.foresta.contratto.models.Pagamento
import app.foresta.contratto.models.StatoPagamento
import app.foresta.dati.FiltroVoci
import app.foresta.dati.Foresta
import app.foresta.dati.Lettura
import app.foresta.dati.Turno
import app.foresta.design.componenti.CampoTesto
import app.foresta.design.componenti.Filtri
import app.foresta.famiglia.R
import app.foresta.famiglia.calendario.PaginaModulo
import app.foresta.famiglia.comuni.Avviso
import app.foresta.famiglia.comuni.CampoData
import app.foresta.famiglia.comuni.Etichetta
import app.foresta.famiglia.comuni.ModelloModulo
import app.foresta.famiglia.comuni.Nota
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.comuni.Pillola
import app.foresta.famiglia.comuni.PilloleMultiple
import app.foresta.famiglia.comuni.SceltaPersone
import app.foresta.famiglia.comuni.Unione
import app.foresta.famiglia.comuni.cambiato
import app.foresta.famiglia.comuni.centesimiDa
import app.foresta.famiglia.comuni.cifre
import app.foresta.famiglia.comuni.oggiARoma
import app.foresta.famiglia.comuni.pulito
import app.foresta.famiglia.comuni.statoDi
import java.time.LocalDate
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable

/** @property pagato con [pagatoDa] e [pagatoIl]: per uno nuovo si sceglie, per gli altri si cambia dal dettaglio. */
@Serializable
data class ModuloPagamento(
    val causale: String = "",
    val fornitore: String = "",
    val importo: String = "",
    @Contextual val scadenza: LocalDate? = null,
    @Contextual val periodoDa: LocalDate? = null,
    @Contextual val periodoA: LocalDate? = null,
    val area: String?,
    val persone: Set<String> = emptySet(),
    val pagato: Boolean = false,
    val pagatoDa: String? = null,
    @Contextual val pagatoIl: LocalDate? = null,
)

fun moduloDi(p: Pagamento) = ModuloPagamento(
    p.causale.orEmpty(), p.fornitore.orEmpty(), cifre(p.importoCentesimi), p.scadenza, p.periodoDa, p.periodoA, p.areaId, p.personeIds,
    p.stato == StatoPagamento.pagato, p.pagatoDa?.membroId, p.pagatoIl,
)

data class ErroriPagamento(
    @param:StringRes val causale: Int? = null,
    @param:StringRes val fornitore: Int? = null,
    @param:StringRes val importo: Int? = null,
    @param:StringRes val periodo: Int? = null,
    @param:StringRes val area: Int? = null,
    @param:StringRes val pagatoIl: Int? = null,
)

private const val IMPORTO_MASSIMO = 100_000_000_000

/** Stessi limiti del contratto. */
fun erroriDi(m: ModuloPagamento, oggi: LocalDate): ErroriPagamento {
    val centesimi = centesimiDa(m.importo)
    return ErroriPagamento(
        causale = when {
            m.causale.isBlank() && m.fornitore.isBlank() -> R.string.errore_causale
            m.causale.trim().length > 200 -> R.string.errore_200
            else -> null
        },
        fornitore = R.string.errore_200.takeIf { m.fornitore.trim().length > 200 },
        importo = when {
            centesimi == null -> R.string.errore_importo
            centesimi !in 1..IMPORTO_MASSIMO -> R.string.errore_importo_limite
            else -> null
        },
        periodo = R.string.errore_periodo.takeIf { m.periodoDa != null && m.periodoA != null && m.periodoA < m.periodoDa },
        area = R.string.errore_area.takeIf { m.area == null },
        pagatoIl = when {
            !m.pagato -> null
            m.pagatoIl == null -> R.string.errore_giorno
            m.pagatoIl > oggi -> R.string.errore_futuro
            else -> null
        },
    )
}

/** Solo i campi cambiati. Nulla se non c'è nulla da inviare. */
fun modificaDi(base: Pagamento, m: ModuloPagamento): ModificaPagamento? {
    val vuoti = mutableSetOf<ModificaPagamento.CampiDaAzzerare>()
    fun <T : Any> nuovo(attuale: T?, vecchio: T?, campo: ModificaPagamento.CampiDaAzzerare) = cambiato(attuale, vecchio) { vuoti += campo }
    val pagato = base.stato == StatoPagamento.pagato
    val modifica = ModificaPagamento(
        fornitore = nuovo(m.fornitore.pulito(), base.fornitore, ModificaPagamento.CampiDaAzzerare.fornitore),
        causale = nuovo(m.causale.pulito(), base.causale, ModificaPagamento.CampiDaAzzerare.causale),
        importoCentesimi = cambiato(centesimiDa(m.importo), base.importoCentesimi),
        scadenza = nuovo(m.scadenza, base.scadenza, ModificaPagamento.CampiDaAzzerare.scadenza),
        periodoDa = nuovo(m.periodoDa, base.periodoDa, ModificaPagamento.CampiDaAzzerare.periodoDa),
        periodoA = nuovo(m.periodoA, base.periodoA, ModificaPagamento.CampiDaAzzerare.periodoA),
        areaId = cambiato(m.area, base.areaId),
        personeIds = cambiato(m.persone, base.personeIds),
        pagatoDa = cambiato(m.pagatoDa, base.pagatoDa?.membroId).takeIf { pagato },
        pagatoIl = cambiato(m.pagatoIl, base.pagatoIl).takeIf { pagato },
    )
    return modifica.copy(campiDaAzzerare = vuoti.ifEmpty { null }).takeIf { it != ModificaPagamento() }
}

/** F-PAG-01, F-PAG-04. @param id nullo per un pagamento scritto a mano, che parte da [filtro]. */
class ModificaPagamentoModello(
    private val foresta: Foresta,
    operazioni: Operazioni,
    salvato: SavedStateHandle,
    private val id: String?,
    private val filtro: FiltroVoci = FiltroVoci(),
    private val oggi: () -> LocalDate = ::oggiARoma,
) : ModelloModulo<Pagamento, ModuloPagamento, ErroriPagamento>(
    foresta, operazioni, salvato, id == null, ErroriPagamento(), Pagamento.serializer(), ModuloPagamento.serializer(),
) {
    val causale = TextFieldState()
    val fornitore = TextFieldState()
    val importo = TextFieldState()

    init {
        carica()
    }

    override fun conTesti(modulo: ModuloPagamento) = modulo.copy(causale = causale.scritto, fornitore = fornitore.scritto, importo = importo.scritto)

    override fun scriviTesti(modulo: ModuloPagamento) {
        causale.scrivi(modulo.causale)
        fornitore.scrivi(modulo.fornitore)
        importo.scrivi(modulo.importo)
    }

    /** Un'area archiviata si può guardare, ma non prende pagamenti nuovi. */
    override fun vuoto() = ModuloPagamento(area = filtro.areaId?.takeIf(::attiva), persone = setOfNotNull(filtro.membroId))

    private fun attiva(area: String) = foresta.lettura.value.dati?.famiglia?.aree?.any { it.id == area && !it.archiviata } != false

    override fun moduloDi(base: Pagamento) = app.foresta.famiglia.pagamenti.moduloDi(base)
    override fun convalida(modulo: ModuloPagamento) = erroriDi(modulo, oggi())

    fun pagato(pagato: Boolean) = cambia {
        copy(pagato = pagato, pagatoDa = pagatoDa ?: foresta.lettura.value.dati?.io?.membroId, pagatoIl = pagatoIl ?: oggi())
    }

    override fun unisci(mio: ModuloPagamento, vecchio: ModuloPagamento, nuovo: ModuloPagamento) = Unione(mio, vecchio, nuovo).run {
        ModuloPagamento(
            di { causale }, di { fornitore }, di { importo }, di { scadenza }, di { periodoDa }, di { periodoA }, di { area }, di { persone },
            nuovo.pagato, di { pagatoDa }, di { pagatoIl },
        )
    }

    override suspend fun leggi(mio: Turno) = foresta.voci.pagamento(mio, id!!)

    override suspend fun crea(mio: Turno, modulo: ModuloPagamento) {
        val nuovo = NuovoPagamento(
            importoCentesimi = centesimiDa(modulo.importo)!!,
            areaId = modulo.area!!,
            fornitore = modulo.fornitore.pulito(),
            causale = modulo.causale.pulito(),
            scadenza = modulo.scadenza,
            periodoDa = modulo.periodoDa,
            periodoA = modulo.periodoA,
            personeIds = modulo.persone,
            pagato = DatiPagato(modulo.pagatoDa, modulo.pagatoIl).takeIf { modulo.pagato },
        )
        foresta.voci.creaPagamento(mio, chiave.per(nuovo), nuovo)
    }

    override suspend fun modifica(mio: Turno, base: Pagamento, modulo: ModuloPagamento) {
        modificaDi(base, modulo)?.let { foresta.voci.modificaPagamento(mio, base.id, base.etag, it) }
    }
}

@Composable
fun ModificaPagamento(modello: ModificaPagamentoModello, lettura: Lettura, indietro: () -> Unit) {
    val azione by statoDi(modello)
    val stato by modello.stato.collectAsStateWithLifecycle()
    LaunchedEffect(stato.concluso) { if (stato.concluso) indietro() }
    PaginaModulo(stato, azione, lettura, R.string.nuovo_pagamento, R.string.modifica_pagamento, indietro, modello::carica, modello::salva) { modulo, famiglia ->
        CampiPagamento(modello, stato.base, modulo, stato.errori, famiglia, azione.inCorso)
    }
}

@Composable
private fun CampiPagamento(
    modello: ModificaPagamentoModello,
    base: Pagamento?,
    modulo: ModuloPagamento,
    errori: ErroriPagamento,
    famiglia: Famiglia,
    bloccati: Boolean,
) {
    @Composable
    fun testo(errore: Int?) = errore?.let { stringResource(it) }
    val valuta = base?.valuta?.takeIf { it != "EUR" }
    CampoTesto(stringResource(R.string.causale), modello.causale, errore = testo(errori.causale), tastiera = Frasi, bloccato = bloccati)
    CampoTesto(stringResource(R.string.fornitore), modello.fornitore, errore = testo(errori.fornitore), tastiera = Frasi, bloccato = bloccati)
    CampoTesto(
        if (valuta == null) stringResource(R.string.importo) else stringResource(R.string.importo_in, valuta),
        modello.importo,
        errore = testo(errori.importo),
        tastiera = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        esempio = stringResource(R.string.importo_esempio),
        bloccato = bloccati,
    )
    CampoData(stringResource(R.string.scadenza), modulo.scadenza, { modello.cambia { copy(scadenza = it) } }, bloccato = bloccati)
    // Una sola, così i totali non contano due volte.
    val aree = famiglia.aree.filter { !it.archiviata || it.id == base?.areaId }
    Etichetta(stringResource(R.string.area))
    Filtri(aree.map { it.nome }, aree.indexOfFirst { it.id == modulo.area }, { modello.cambia { copy(area = aree[it].id) } }, abilitati = !bloccati)
    Avviso(errori.area)
    Etichetta(stringResource(R.string.persone))
    SceltaPersone(famiglia, modulo.persone, { modello.cambia { copy(persone = it) } }, abilitata = !bloccati)
    Nota(stringResource(R.string.persone_vuoto))
    if (base == null) {
        PilloleMultiple(listOf(Pillola(stringResource(R.string.gia_pagato_domanda), modulo.pagato, modello::pagato)), abilitate = !bloccati)
    }
    if (modulo.pagato) {
        val membri = famiglia.membri
        Etichetta(stringResource(R.string.chi_ha_pagato))
        Filtri(membri.map { it.nome }, membri.indexOfFirst { it.id == modulo.pagatoDa }, { modello.cambia { copy(pagatoDa = membri[it].id) } }, abilitati = !bloccati)
        CampoData(stringResource(R.string.quando_pagato), modulo.pagatoIl, { modello.cambia { copy(pagatoIl = it) } }, bloccato = bloccati)
        Avviso(errori.pagatoIl)
    }
    CampoData(stringResource(R.string.inizio_periodo), modulo.periodoDa, { modello.cambia { copy(periodoDa = it) } }, bloccato = bloccati)
    CampoData(stringResource(R.string.fine_periodo), modulo.periodoA, { modello.cambia { copy(periodoA = it) } }, bloccato = bloccati)
    Avviso(errori.periodo)
}

private val Frasi = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)
