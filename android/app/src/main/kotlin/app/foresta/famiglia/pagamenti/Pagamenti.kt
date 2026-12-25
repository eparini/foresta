package app.foresta.famiglia.pagamenti

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.foresta.contratto.models.Famiglia
import app.foresta.contratto.models.Pagamento
import app.foresta.contratto.models.PaginaPagamenti
import app.foresta.contratto.models.Riepilogo
import app.foresta.contratto.models.StatoPagamento
import app.foresta.contratto.models.TotalePeriodo
import app.foresta.dati.FiltroVoci
import app.foresta.dati.Foresta
import app.foresta.dati.Lettura
import app.foresta.dati.giorni
import app.foresta.design.Colori
import app.foresta.design.IconaVoce
import app.foresta.design.Icone
import app.foresta.design.Stili
import app.foresta.design.componenti.Azione
import app.foresta.design.componenti.Divisorio
import app.foresta.design.componenti.Filtri
import app.foresta.design.componenti.IconaSuFondo
import app.foresta.design.componenti.PulsanteIcona
import app.foresta.design.componenti.Riga
import app.foresta.design.componenti.SchedaAzione
import app.foresta.design.componenti.SchedaElenco
import app.foresta.design.componenti.StatoVuoto
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.AzioneSottolineata
import app.foresta.famiglia.comuni.DatiMancanti
import app.foresta.famiglia.comuni.DatiNonAggiornati
import app.foresta.famiglia.comuni.FiltroPersoneAree
import app.foresta.famiglia.comuni.Letto
import app.foresta.famiglia.comuni.Lettore
import app.foresta.famiglia.comuni.LocalOggi
import app.foresta.famiglia.comuni.NonAggiornati
import app.foresta.famiglia.comuni.Nota
import app.foresta.famiglia.comuni.PaginaElenco
import app.foresta.famiglia.comuni.PulsanteLargo
import app.foresta.famiglia.comuni.TitoloSezione
import app.foresta.famiglia.comuni.blocco
import app.foresta.famiglia.comuni.data
import app.foresta.famiglia.comuni.filtroVoci
import app.foresta.famiglia.comuni.giornoVicino
import app.foresta.famiglia.comuni.iconaArea
import app.foresta.famiglia.comuni.importo
import app.foresta.famiglia.comuni.importoLetto
import app.foresta.famiglia.comuni.nome
import app.foresta.famiglia.comuni.oggiARoma
import app.foresta.famiglia.comuni.scadenzaDetta
import app.foresta.famiglia.comuni.statoLetto
import app.foresta.famiglia.comuni.urgente
import app.foresta.famiglia.contenuti.ParteScheda
import app.foresta.famiglia.proposte.Proposta
import app.foresta.famiglia.proposte.Proposte
import app.foresta.famiglia.proposte.ProposteModello
import app.foresta.famiglia.proposte.VersoProposte
import java.time.LocalDate
import java.time.Month
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class VistaPagamenti { DA_PAGARE, PAGATI, SPESE }

/** @property mese quello dei pagati; il suo anno è quello delle spese. */
data class SceltePagamenti(val vista: VistaPagamenti, val mese: YearMonth, val filtro: FiltroVoci = FiltroVoci())

/** Ciò che il server ha risposto per una vista. I totali sono tutti suoi (F-PAG-08). */
sealed interface DatiPagamenti {
    data class DaPagare(val pagina: PaginaPagamenti, val proposte: List<Pagamento>) : DatiPagamenti
    data class Pagati(val pagina: PaginaPagamenti) : DatiPagamenti
    data class Spese(val riepilogo: Riepilogo) : DatiPagamenti
}

/** F-PAG-07, F-PAG-08, F-PAG-10. @param filtro di chi o di quale area, se si arriva da una sezione. */
class PagamentiModello(
    private val foresta: Foresta,
    private val salvato: SavedStateHandle,
    filtro: FiltroVoci,
    private val oggi: () -> LocalDate = ::oggiARoma,
) : ViewModel() {
    private val _scelte = MutableStateFlow(
        SceltePagamenti(
            salvato.get<String>("vista")?.let(VistaPagamenti::valueOf) ?: VistaPagamenti.DA_PAGARE,
            salvato.get<String>("mese")?.let(YearMonth::parse) ?: YearMonth.from(oggi()),
            if (salvato.contains("vista")) salvato.filtroVoci else filtro,
        ),
    )
    val scelte: StateFlow<SceltePagamenti> = _scelte.asStateFlow()
    private val mio = foresta.turno
    private var quanti = PAGINA

    val dati = Lettore(viewModelScope, foresta, foresta.voci.cambiamenti, foresta.contenuti.cambiamenti) {
        val s = _scelte.value
        when (s.vista) {
            VistaPagamenti.DA_PAGARE -> DatiPagamenti.DaPagare(
                pagina(StatoPagamento.da_pagare, s.filtro),
                foresta.voci.pagamenti(mio, StatoPagamento.proposto, s.filtro, limite = PAGINA_MASSIMA).voci,
            )
            VistaPagamenti.PAGATI -> s.mese.giorni.let { (dal, al) -> DatiPagamenti.Pagati(pagina(StatoPagamento.pagato, s.filtro, dal, al)) }
            VistaPagamenti.SPESE -> DatiPagamenti.Spese(foresta.voci.riepilogo(mio, s.mese.year, s.filtro))
        }
    }

    /** Tutto ciò che si vede, anche se sono più pagine. Totale e numero sono sempre di tutti. */
    private suspend fun pagina(stato: StatoPagamento, filtro: FiltroVoci, dal: LocalDate? = null, al: LocalDate? = null): PaginaPagamenti {
        val voci = mutableListOf<Pagamento>()
        var cursore: String? = null
        while (true) {
            val letta = foresta.voci.pagamenti(mio, stato, filtro, dal, al, cursore, if (quanti > PAGINA) PAGINA_MASSIMA else PAGINA)
            voci += letta.voci
            cursore = letta.cursoreSuccessivo
            if (cursore == null || voci.size >= quanti) return letta.copy(voci = voci.distinctBy { it.id })
        }
    }

    fun vista(vista: VistaPagamenti) = cambia { copy(vista = vista) }
    fun mese(mese: YearMonth) = cambia { copy(vista = VistaPagamenti.PAGATI, mese = mese) }
    fun anno(anno: Int) = cambia { copy(mese = mese.withYear(anno)) }
    fun filtra(filtro: FiltroVoci) = cambia { copy(filtro = filtro) }

    fun altri() {
        quanti += PAGINA_MASSIMA
        dati.aggiorna()
    }

    private fun cambia(cambia: SceltePagamenti.() -> SceltePagamenti) {
        val dopo = _scelte.value.cambia()
        if (dopo == _scelte.value) return
        _scelte.value = dopo
        salvato["vista"] = dopo.vista.name
        salvato["mese"] = dopo.mese.toString()
        salvato.filtroVoci = dopo.filtro
        quanti = PAGINA
        dati.daCapo()
    }

    private companion object {
        const val PAGINA = 30
        const val PAGINA_MASSIMA = 100
    }
}

class VersoPagamenti(val pagamento: (String) -> Unit, val nuovo: (FiltroVoci) -> Unit, val proposte: VersoProposte)

class AzioniPagamenti(
    val vista: (VistaPagamenti) -> Unit,
    val mese: (YearMonth) -> Unit,
    val anno: (Int) -> Unit,
    val filtra: (FiltroVoci) -> Unit,
    val altri: () -> Unit,
    val riprova: () -> Unit,
)

@Composable
fun Pagamenti(modello: PagamentiModello, proposte: ProposteModello, lettura: Lettura, indietro: () -> Unit, vai: VersoPagamenti) {
    val scelte by modello.scelte.collectAsStateWithLifecycle()
    val letto by statoLetto(modello.dati)
    PagamentiContenuto(
        lettura,
        scelte,
        letto,
        AzioniPagamenti(modello::vista, modello::mese, modello::anno, modello::filtra, modello::altri, modello.dati::aggiorna),
        indietro,
        vai,
    ) { elenco -> Proposte(proposte, elenco, lettura.dati?.io?.membroId, vai.proposte) }
}

@Composable
fun PagamentiContenuto(
    lettura: Lettura,
    scelte: SceltePagamenti,
    letto: Letto<DatiPagamenti>,
    fai: AzioniPagamenti,
    indietro: () -> Unit,
    vai: VersoPagamenti,
    proposte: @Composable (List<Proposta>) -> Unit,
) {
    val famiglia = lettura.dati?.famiglia ?: return
    PaginaElenco(
        stringResource(R.string.pagamenti),
        indietro,
        avviso = { if (letto.errore != null) NonAggiornati(letto.errore, letto.alle) else DatiNonAggiornati(lettura) },
    ) {
        blocco("viste") {
            Filtri(
                listOf(stringResource(R.string.da_pagare), stringResource(R.string.pagati), stringResource(R.string.spese)),
                scelte.vista.ordinal,
                { fai.vista(VistaPagamenti.entries[it]) },
            )
        }
        blocco("filtro") { FiltroPersoneAree(famiglia, scelte.filtro, fai.filtra) }
        when (scelte.vista) {
            VistaPagamenti.DA_PAGARE -> Unit
            VistaPagamenti.PAGATI -> blocco("mese") { SceltaMese(scelte.mese, fai.mese) }
            VistaPagamenti.SPESE -> blocco("anno") { SceltaAnno(scelte.mese.year, fai.anno) }
        }
        when (val dati = letto.dati) {
            null -> blocco("attesa") { DatiMancanti(letto.errore, letto.inCorso, fai.riprova) }
            is DatiPagamenti.DaPagare -> {
                daPagare(dati.pagina, famiglia, scelte.filtro, fai, vai, letto.inCorso)
                blocco("proposte") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (dati.proposte.isNotEmpty()) TitoloSezione(stringResource(R.string.da_confermare))
                        proposte(dati.proposte.map(Proposta::DiPagamento))
                    }
                }
            }
            is DatiPagamenti.Pagati -> {
                blocco("totale") { Totale(dati.pagina.totaleCentesimi, quanti(dati.pagina.numero), dati.pagina.altreValute) }
                if (dati.pagina.voci.isEmpty()) blocco("vuoto") { StatoVuoto(stringResource(R.string.niente_pagato)) }
                righe(dati.pagina, famiglia, fai, vai, letto.inCorso)
            }
            is DatiPagamenti.Spese -> spese(dati.riepilogo, famiglia, fai)
        }
    }
}

private fun LazyListScope.daPagare(
    pagina: PaginaPagamenti,
    famiglia: Famiglia,
    filtro: FiltroVoci,
    fai: AzioniPagamenti,
    vai: VersoPagamenti,
    inCorso: Boolean,
) {
    blocco("totale") {
        val oggi = LocalOggi.current()
        // Sono in ordine di scadenza, e senza scadenza vanno in fondo.
        val entro = pagina.voci.lastOrNull()?.scadenza?.takeIf { pagina.cursoreSuccessivo == null && it >= oggi }
        val quanti = entro?.let { pluralStringResource(R.plurals.pagamenti_entro, pagina.numero, pagina.numero, giornoVicino(it, oggi)) }
            ?: quanti(pagina.numero)
        Column(Modifier.fillMaxWidth()) {
            Totale(pagina.totaleCentesimi, quanti, pagina.altreValute)
            AzioneSottolineata(Azione(stringResource(R.string.nuovo_pagamento)) { vai.nuovo(filtro) }, Modifier.align(Alignment.End))
        }
    }
    if (pagina.voci.isEmpty()) blocco("vuoto") { StatoVuoto(stringResource(R.string.niente_da_pagare)) }
    righe(pagina, famiglia, fai, vai, inCorso)
}

private fun LazyListScope.righe(pagina: PaginaPagamenti, famiglia: Famiglia, fai: AzioniPagamenti, vai: VersoPagamenti, inCorso: Boolean) {
    itemsIndexed(pagina.voci, key = { _, p -> p.id }) { indice, pagamento ->
        ParteScheda(prima = indice == 0, ultima = indice == pagina.voci.lastIndex) {
            if (indice > 0) Divisorio()
            RigaPagamento(pagamento, famiglia) { vai.pagamento(pagamento.id) }
        }
    }
    if (pagina.cursoreSuccessivo != null) {
        blocco("altri") { PulsanteLargo(stringResource(R.string.mostra_altri), fai.altri, abilitato = !inCorso) }
    }
}

@Composable
private fun quanti(numero: Int) = pluralStringResource(R.plurals.quanti_pagamenti, numero, numero)

/** La somma del server in grande, quanti sono e che cosa non comprende. */
@Composable
private fun Totale(centesimi: Long, spiegazione: String, altreValute: Int) = Column(
    Modifier.padding(horizontal = 4.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, // Cambia con i filtri.
) {
    val letto = importoLetto(centesimi, null)
    Text(importo(centesimi, null), Modifier.clearAndSetSemantics { contentDescription = letto }, style = Stili.numero)
    Text(spiegazione, color = Colori.muschio)
    if (altreValute > 0) Text(pluralStringResource(R.plurals.altre_valute, altreValute, altreValute), style = Stili.dettaglio)
}

@Composable
fun RigaPagamento(pagamento: Pagamento, famiglia: Famiglia, apri: () -> Unit) {
    val oggi = LocalOggi.current()
    val dettaglio = situazione(pagamento)
    Riga(
        pagamento.nome,
        Modifier.semantics { role = Role.Button },
        dettaglio = dettaglio,
        valore = importo(pagamento.importoCentesimi, pagamento.valuta),
        urgente = pagamento.stato == StatoPagamento.da_pagare && urgente(pagamento.scadenza, pagamento.inRitardo, oggi),
        lettura = listOf(pagamento.nome, dettaglio, importoLetto(pagamento.importoCentesimi, pagamento.valuta)).joinToString(),
        premi = apri,
    ) { IconaSuFondo(iconaArea(famiglia, setOf(pagamento.areaId)) ?: IconaVoce.REDDITI) }
}

/** "Scade lunedì 28 dicembre", "Pagato da Ema, 3 dicembre", "Da confermare". */
@Composable
fun situazione(pagamento: Pagamento): String {
    val oggi = LocalOggi.current()
    return when (pagamento.stato) {
        StatoPagamento.da_pagare -> scadenzaDetta(pagamento.scadenza, pagamento.inRitardo, oggi)
        StatoPagamento.pagato -> {
            val chi = stringResource(R.string.pagato_da, pagamento.pagatoDa?.nome ?: stringResource(R.string.qualcuno))
            pagamento.pagatoIl?.let { stringResource(R.string.pagato_il, chi, data(it, oggi)) } ?: chi
        }
        StatoPagamento.proposto -> stringResource(R.string.da_confermare)
        StatoPagamento.scartato -> stringResource(if (pagamento.abbinatoA != null) R.string.abbinato else R.string.scartato)
    }
}

private val MeseAnno = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ITALIAN)

/** @param dopo nullo se è già l'ultimo che ha senso guardare. */
@Composable
private fun Scorri(testo: String, prima: Pair<Int, () -> Unit>, dopo: Pair<Int, () -> Unit>?) =
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        PulsanteIcona(Icone.indietro, stringResource(prima.first), prima.second, fondo = Colori.carta)
        TitoloSezione(testo, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
        if (dopo == null) Spacer(Modifier.size(48.dp)) else PulsanteIcona(Icone.avanti, stringResource(dopo.first), dopo.second, fondo = Colori.carta)
    }

@Composable
private fun SceltaMese(mese: YearMonth, scegli: (YearMonth) -> Unit) {
    val dopo = mese.plusMonths(1).takeIf { it <= YearMonth.from(LocalOggi.current()) }
    Scorri(
        mese.format(MeseAnno).replaceFirstChar(Char::uppercase),
        R.string.mese_precedente to { scegli(mese.minusMonths(1)) },
        dopo?.let { R.string.mese_seguente to { scegli(it) } },
    )
}

@Composable
private fun SceltaAnno(anno: Int, scegli: (Int) -> Unit) = Scorri(
    anno.toString(),
    R.string.anno_precedente to { scegli(anno - 1) },
    (anno + 1).takeIf { it <= LocalOggi.current().year }?.let { R.string.anno_seguente to { scegli(it) } },
)

private fun LazyListScope.spese(r: Riepilogo, famiglia: Famiglia, fai: AzioniPagamenti) {
    blocco("totale") {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Totale(r.periodo.totaleCentesimi, quanti(r.periodo.numero), r.altreValute)
            Nota(confronto(r.precedente.totaleCentesimi, r.precedente))
        }
    }
    if (r.proposte.numero > 0) {
        blocco("proposte") {
            SchedaAzione(
                pluralStringResource(R.plurals.proposte_nel_totale, r.proposte.numero, r.proposte.numero),
                pluralStringResource(R.plurals.proposte_nel_totale_testo, r.proposte.numero, importo(r.proposte.totaleCentesimi, null)),
                Azione(stringResource(R.string.guarda)) { fai.vista(VistaPagamenti.DA_PAGARE) },
            )
        }
    }
    if (r.periodo.numero == 0 && r.perArea.isEmpty()) {
        blocco("vuoto") { StatoVuoto(stringResource(R.string.nessuna_spesa)) }
        return
    }
    gruppo("area", R.string.per_area, r.perArea) { voce ->
        val area = famiglia.aree.find { it.id == voce.areaId }
        RigaSpesa(area?.nome ?: stringResource(R.string.area_tolta), voce.totaleCentesimi, confronto(voce.precedenteCentesimi, r.precedente)) {
            IconaSuFondo(iconaArea(famiglia, setOf(voce.areaId)) ?: IconaVoce.ALTRO)
        }
    }
    gruppo("fornitore", R.string.per_fornitore, r.perFornitore) { voce ->
        RigaSpesa(voce.fornitore ?: stringResource(R.string.senza_fornitore), voce.totaleCentesimi, confronto(voce.precedenteCentesimi, r.precedente))
    }
    gruppo("mesi", R.string.per_mese, r.perMese) { voce ->
        val nome = Month.of(voce.mese).getDisplayName(TextStyle.FULL_STANDALONE, Locale.ITALIAN).replaceFirstChar(Char::uppercase)
        RigaSpesa(nome, voce.totaleCentesimi, null, apri = { fai.mese(YearMonth.of(r.periodo.dal.year, voce.mese)) })
    }
}

private fun <T> LazyListScope.gruppo(chiave: String, titolo: Int, voci: List<T>, riga: @Composable (T) -> Unit) {
    if (voci.isEmpty()) return
    blocco(chiave) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TitoloSezione(stringResource(titolo))
            SchedaElenco {
                voci.forEachIndexed { indice, voce ->
                    if (indice > 0) Divisorio()
                    riga(voce)
                }
            }
        }
    }
}

@Composable
private fun RigaSpesa(nome: String, centesimi: Long, dettaglio: String?, apri: (() -> Unit)? = null, inizio: @Composable (() -> Unit)? = null) = Riga(
    nome,
    if (apri == null) Modifier else Modifier.semantics { role = Role.Button },
    dettaglio = dettaglio,
    valore = importo(centesimi, null),
    lettura = listOfNotNull(nome, importoLetto(centesimi, null), dettaglio).joinToString(),
    premi = apri,
    inizio = inizio,
)

/** Dice sempre con che cosa si confronta: con l'anno in corso è solo la stessa parte dell'anno prima (F-PAG-07). */
@Composable
private fun confronto(centesimi: Long, precedente: TotalePeriodo): String {
    val anno = precedente.dal.year
    val intero = precedente.al == LocalDate.of(anno, 12, 31)
    return if (centesimi == 0L) {
        stringResource(if (intero) R.string.confronto_anno_vuoto else R.string.confronto_periodo_vuoto, anno)
    } else {
        stringResource(if (intero) R.string.confronto_anno else R.string.confronto_periodo, importo(centesimi, null), anno)
    }
}
