package app.foresta.famiglia.calendario

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.foresta.contratto.models.Famiglia
import app.foresta.contratto.models.StatoPagamento
import app.foresta.contratto.models.TipoVoce
import app.foresta.contratto.models.VoceCalendario
import app.foresta.dati.FiltroVoci
import app.foresta.dati.Foresta
import app.foresta.dati.Lettura
import app.foresta.dati.giorni
import app.foresta.design.Colori
import app.foresta.design.Icone
import app.foresta.design.Stili
import app.foresta.design.componenti.Azione
import app.foresta.design.componenti.Divisorio
import app.foresta.design.componenti.Filtri
import app.foresta.design.componenti.MeseCalendario
import app.foresta.design.componenti.PulsanteIcona
import app.foresta.design.componenti.Riga
import app.foresta.design.componenti.StatoVuoto
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.Annunciato
import app.foresta.famiglia.comuni.DatiMancanti
import app.foresta.famiglia.comuni.DatiNonAggiornati
import app.foresta.famiglia.comuni.FiltroPersoneAree
import app.foresta.famiglia.comuni.Letto
import app.foresta.famiglia.comuni.Lettore
import app.foresta.famiglia.comuni.LocalOggi
import app.foresta.famiglia.comuni.NonAggiornati
import app.foresta.famiglia.comuni.PaginaElenco
import app.foresta.famiglia.comuni.PulsanteLargo
import app.foresta.famiglia.comuni.TitoloConAzione
import app.foresta.famiglia.comuni.TitoloSezione
import app.foresta.famiglia.comuni.blocco
import app.foresta.famiglia.comuni.filtroVoci
import app.foresta.famiglia.comuni.giornoIntero
import app.foresta.famiglia.comuni.giornoVicino
import app.foresta.famiglia.comuni.importo
import app.foresta.famiglia.comuni.importoLetto
import app.foresta.famiglia.comuni.nomeStato
import app.foresta.famiglia.comuni.nomiPersone
import app.foresta.famiglia.comuni.oggiARoma
import app.foresta.famiglia.comuni.oggiCheCambia
import app.foresta.famiglia.comuni.oraDetta
import app.foresta.famiglia.comuni.scadenzaDetta
import app.foresta.famiglia.comuni.statoLetto
import app.foresta.famiglia.comuni.urgente
import app.foresta.famiglia.contenuti.ParteScheda
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class Vista { MESE, AGENDA }

/**
 * Che cosa si sta guardando.
 *
 * @property scelto il giorno toccato: il suo mese è quello che si vede.
 * @property da oggi a Roma.
 * @property mesi quanti ne mostra l'agenda, da [da].
 */
data class ScelteCalendario(
    val vista: Vista,
    val scelto: LocalDate,
    val da: LocalDate,
    val tipo: TipoVoce? = null,
    val filtro: FiltroVoci = FiltroVoci(),
    val mesi: Int = MESI_AGENDA,
) {
    val mese: YearMonth get() = YearMonth.from(scelto)

    /** I giorni da chiedere al server, compresi. */
    val giorni: Pair<LocalDate, LocalDate>
        get() = if (vista == Vista.MESE) mese.giorni else da to da.plusMonths(mesi.toLong()).minusDays(1)

    val puoAllungare get() = mesi < MESI_MASSIMI
}

private const val MESI_AGENDA = 3

/** Il server ne accetta 400 giorni. */
private const val MESI_MASSIMI = 12

/** F-CAL-01. */
class CalendarioModello(
    private val foresta: Foresta,
    private val salvato: SavedStateHandle,
    oggi: () -> LocalDate = ::oggiARoma,
) : ViewModel() {
    private val _scelte = MutableStateFlow(
        ScelteCalendario(
            vista = salvato.get<String>("vista")?.let(Vista::valueOf) ?: Vista.MESE,
            scelto = salvato.get<String>("scelto")?.let(LocalDate::parse) ?: oggi(),
            da = oggi(),
            tipo = salvato.get<String>("tipo")?.let(TipoVoce::valueOf),
            filtro = salvato.filtroVoci,
        ),
    )
    val scelte: StateFlow<ScelteCalendario> = _scelte.asStateFlow()

    /** Quello di chi ha aperto la schermata, che non gli sopravvive. */
    private val mio = foresta.turno

    // Un contenuto eliminato o ripristinato può portare con sé i suoi eventi.
    val voci = Lettore(viewModelScope, foresta, foresta.voci.cambiamenti, foresta.contenuti.cambiamenti) {
        val s = _scelte.value
        val (dal, al) = s.giorni
        foresta.voci.calendario(mio, dal, al, s.tipo, s.filtro)
    }

    fun vista(vista: Vista) = cambia { copy(vista = vista, mesi = MESI_AGENDA) }
    fun tipo(tipo: TipoVoce?) = cambia { copy(tipo = tipo) }
    fun filtra(filtro: FiltroVoci) = cambia { copy(filtro = filtro) }
    fun giorno(giorno: LocalDate) = cambia { copy(scelto = giorno) }

    /** Il mese di oggi si apre su oggi, gli altri sul primo. */
    fun mese(mese: YearMonth) = giorno(_scelte.value.da.takeIf { YearMonth.from(it) == mese } ?: mese.atDay(1))

    /** È passata la mezzanotte: l'elenco comincia da [oggi], e chi guardava oggi continua a guardarlo. */
    fun giornoNuovo(oggi: LocalDate) {
        val prima = _scelte.value
        if (oggi == prima.da) return
        cambia { copy(da = oggi, scelto = if (scelto == prima.da) oggi else scelto) }
        if (prima.giorni == _scelte.value.giorni) voci.aggiorna() // Una scadenza di ieri adesso è in ritardo.
    }

    fun altri() {
        if (!_scelte.value.puoAllungare) return
        _scelte.update { it.copy(mesi = it.mesi + MESI_AGENDA) }
        voci.aggiorna() // Ciò che c'è resta, si aggiunge il seguito.
    }

    private fun cambia(cambia: ScelteCalendario.() -> ScelteCalendario) {
        val prima = _scelte.value
        val dopo = prima.cambia()
        _scelte.value = dopo
        salvato["vista"] = dopo.vista.name
        salvato["scelto"] = dopo.scelto.toString()
        salvato["tipo"] = dopo.tipo?.name
        salvato.filtroVoci = dopo.filtro
        if (prima.giorni != dopo.giorni || prima.tipo != dopo.tipo || prima.filtro != dopo.filtro) voci.daCapo()
    }
}

/** Dove porta il calendario. */
class VersoCalendario(val evento: (id: String, giorno: LocalDate) -> Unit, val pagamento: (String) -> Unit, val nuovo: (LocalDate) -> Unit) {
    fun apri(voce: VoceCalendario) = if (voce.tipo == TipoVoce.evento) evento(voce.id, voce.giorno) else pagamento(voce.id)
}

/** Che cosa si può cambiare. */
class AzioniCalendario(
    val vista: (Vista) -> Unit,
    val tipo: (TipoVoce?) -> Unit,
    val filtra: (FiltroVoci) -> Unit,
    val giorno: (LocalDate) -> Unit,
    val mese: (YearMonth) -> Unit,
    val altri: () -> Unit,
    val riprova: () -> Unit,
)

@Composable
fun Calendario(modello: CalendarioModello, lettura: Lettura, vai: VersoCalendario) {
    val scelte by modello.scelte.collectAsStateWithLifecycle()
    val voci by statoLetto(modello.voci)
    val oggi = oggiCheCambia()
    LaunchedEffect(modello, oggi) { modello.giornoNuovo(oggi) }
    CompositionLocalProvider(LocalOggi provides remember(oggi) { { oggi } }) {
        CalendarioContenuto(
            lettura,
            scelte,
            voci,
            AzioniCalendario(modello::vista, modello::tipo, modello::filtra, modello::giorno, modello::mese, modello::altri, modello.voci::aggiorna),
            vai,
        )
    }
}

private val MeseAnno = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ITALIAN)

private fun nome(mese: YearMonth) = mese.format(MeseAnno).replaceFirstChar(Char::uppercase)

@Composable
fun CalendarioContenuto(
    lettura: Lettura,
    scelte: ScelteCalendario,
    letto: Letto<List<VoceCalendario>>,
    fai: AzioniCalendario,
    vai: VersoCalendario,
) {
    val famiglia = lettura.dati?.famiglia ?: return
    val oggi = LocalOggi.current()
    val inMese = scelte.vista == Vista.MESE
    val voci = letto.dati
    PaginaElenco(
        if (inMese) nome(scelte.mese) else stringResource(R.string.calendario),
        null,
        azioni = {
            if (inMese) {
                PulsanteIcona(Icone.indietro, stringResource(R.string.mese_precedente), { fai.mese(scelte.mese.minusMonths(1)) }, fondo = Colori.carta)
                PulsanteIcona(Icone.avanti, stringResource(R.string.mese_seguente), { fai.mese(scelte.mese.plusMonths(1)) }, fondo = Colori.carta)
            }
        },
        avviso = { if (letto.errore != null) NonAggiornati(letto.errore, letto.alle) else DatiNonAggiornati(lettura) },
    ) {
        blocco("vista") {
            Filtri(listOf(stringResource(R.string.vista_mese), stringResource(R.string.vista_agenda)), scelte.vista.ordinal, { fai.vista(Vista.entries[it]) })
        }
        if (inMese) {
            blocco("mese") {
                MeseCalendario(scelte.mese, scelte.scelto, oggi, giorniOccupati(voci.orEmpty(), scelte.mese), fai.giorno)
            }
        }
        blocco("tipo") {
            val tipi = listOf(null, TipoVoce.evento, TipoVoce.pagamento)
            Filtri(
                listOf(stringResource(R.string.tutto), stringResource(R.string.eventi), stringResource(R.string.pagamenti)),
                tipi.indexOf(scelte.tipo),
                { fai.tipo(tipi[it]) },
            )
        }
        blocco("filtro") { FiltroPersoneAree(famiglia, scelte.filtro, fai.filtra) }
        blocco("titolo") {
            val da = if (inMese) scelte.scelto else oggi
            Annunciato { // Il giorno si sceglie più su, nel mese.
                TitoloConAzione(
                    stringResource(R.string.da_giorno, if (da == oggi) stringResource(R.string.oggi) else giornoIntero(da, oggi)),
                    Azione(stringResource(R.string.nuovo_evento)) { vai.nuovo(da) },
                )
            }
        }
        if (voci == null) {
            blocco("attesa") { DatiMancanti(letto.errore, letto.inCorso, fai.riprova) }
            return@PaginaElenco
        }
        val daQui = if (inMese) voci.filter { it.ultimoGiorno >= scelte.scelto } else voci
        if (daQui.isEmpty()) {
            blocco("vuoto") { Annunciato(Modifier.fillMaxWidth()) { Vuoto(scelte, vai) } }
        } else {
            // Nella vista mese il mese è uno: basta il titolo che c'è già.
            daQui.groupBy { YearMonth.from(maxOf(it.giorno, scelte.giorni.first)) }.forEach { (mese, sue) ->
                if (!inMese) blocco("mese-$mese") { TitoloSezione(nome(mese)) }
                righe(sue, famiglia, vai)
            }
        }
        if (!inMese && scelte.puoAllungare) {
            blocco("altri") { PulsanteLargo(stringResource(R.string.mostra_altri_mesi), fai.altri, abilitato = !letto.inCorso) }
        }
    }
}

private fun LazyListScope.righe(voci: List<VoceCalendario>, famiglia: Famiglia, vai: VersoCalendario) =
    // Una ricorrenza ha lo stesso identificativo ogni volta.
    itemsIndexed(voci, key = { _, v -> "${v.tipo}-${v.id}-${v.giorno}" }) { indice, voce ->
        ParteScheda(prima = indice == 0, ultima = indice == voci.lastIndex) {
            if (indice > 0) Divisorio()
            RigaCalendario(voce, famiglia) { vai.apri(voce) }
        }
    }

@Composable
private fun Vuoto(scelte: ScelteCalendario, vai: VersoCalendario) {
    val filtrato = scelte.tipo != null || scelte.filtro != FiltroVoci()
    StatoVuoto(
        when {
            filtrato -> stringResource(R.string.niente_con_filtro)
            scelte.vista == Vista.MESE -> stringResource(R.string.mese_vuoto)
            else -> pluralStringResource(R.plurals.agenda_vuota, scelte.mesi, scelte.mesi)
        },
        azione = Azione(stringResource(R.string.nuovo_evento)) { vai.nuovo(scelte.scelto) }.takeIf { !filtrato },
    )
}

val VoceCalendario.ultimoGiorno: LocalDate get() = giornoFine ?: giorno

/** I giorni di [mese] con qualcosa, compresi quelli in mezzo a un evento lungo. */
internal fun giorniOccupati(voci: List<VoceCalendario>, mese: YearMonth): Set<LocalDate> {
    val (primo, ultimo) = mese.giorni
    return voci.flatMap { v ->
        generateSequence(maxOf(v.giorno, primo)) { it.plusDays(1) }.takeWhile { it <= minOf(v.ultimoGiorno, ultimo) }
    }.toSet()
}

@Composable
private fun RigaCalendario(voce: VoceCalendario, famiglia: Famiglia, apri: () -> Unit) {
    val oggi = LocalOggi.current()
    val chi = if (voce.tipo == TipoVoce.evento) {
        nomiPersone(famiglia, voce.personeIds)
    } else if (voce.inRitardo) {
        scadenzaDetta(voce.giorno, true, oggi)
    } else {
        stringResource(nomeStato(voce.statoPagamento ?: StatoPagamento.da_pagare))
    }
    val dettaglio = voce.giornoFine?.takeIf { it > voce.giorno }
        ?.let { stringResource(R.string.fino_a, chi, giornoIntero(it, oggi)) } ?: chi
    RigaVoce(voce, dettaglio, giornoIntero(voce.giorno, oggi), apri) {
        Column(Modifier.widthIn(min = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(voce.giorno.dayOfMonth.toString(), style = Stili.titoloSezione)
            Text(voce.giorno.format(GiornoCorto), style = Stili.dettaglio, color = Colori.muschio)
        }
    }
}

private val GiornoCorto = DateTimeFormatter.ofPattern("EEE", Locale.ITALIAN)

/** Un evento o una scadenza. @param quando per TalkBack: la data, che si vede solo come numero o non si vede. */
@Composable
fun RigaVoce(voce: VoceCalendario, dettaglio: String, quando: String, apri: () -> Unit, inizio: @Composable () -> Unit) {
    val oggi = LocalOggi.current()
    val (importo, valuta) = voce.importoCentesimi to voce.valuta
    val valore = importo?.let { importo(it, valuta) } ?: voce.ora?.let(::oraDetta)
    val letto = importo?.let { importoLetto(it, valuta) } ?: voce.ora?.let { stringResource(R.string.alle_ore, oraDetta(it)) }
    Riga(
        voce.titolo,
        Modifier.semantics { role = Role.Button },
        dettaglio = dettaglio,
        valore = valore,
        urgente = voce.statoPagamento == StatoPagamento.da_pagare && urgente(voce.giorno, voce.inRitardo, oggi),
        lettura = listOfNotNull(voce.titolo, quando, letto, dettaglio).joinToString(),
        premi = apri,
        inizio = inizio,
    )
}

/** Quando, detto accanto a un'icona: "Oggi", "Scade lunedì 28 dicembre". */
@Composable
fun quandoDetto(voce: VoceCalendario): String {
    val oggi = LocalOggi.current()
    return if (voce.tipo == TipoVoce.pagamento) {
        scadenzaDetta(voce.giorno, voce.inRitardo, oggi)
    } else {
        giornoVicino(maxOf(voce.giorno, minOf(oggi, voce.ultimoGiorno)), oggi).replaceFirstChar(Char::uppercase)
    }
}
