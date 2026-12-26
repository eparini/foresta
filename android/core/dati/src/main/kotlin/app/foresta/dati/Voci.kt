package app.foresta.dati

import app.foresta.contratto.models.Calendario
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.CollegaRicevuta
import app.foresta.contratto.models.ConfermaPagamento
import app.foresta.contratto.models.DatiPagato
import app.foresta.contratto.models.Evento
import app.foresta.contratto.models.ModificaEvento
import app.foresta.contratto.models.ModificaPagamento
import app.foresta.contratto.models.NuovoEvento
import app.foresta.contratto.models.NuovoPagamento
import app.foresta.contratto.models.Pagamento
import app.foresta.contratto.models.PaginaPagamenti
import app.foresta.contratto.models.Riepilogo
import app.foresta.contratto.models.StatoPagamento
import app.foresta.contratto.models.TipoVoce
import app.foresta.contratto.models.VoceCalendario
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import retrofit2.Response

/** Di chi e di quale area: vale per calendario, pagamenti e riepiloghi. I filtri si sommano. */
data class FiltroVoci(val membroId: String? = null, val areaId: String? = null)

/**
 * Eventi e pagamenti del nucleo, proposte comprese (F-CAL, F-PAG, F-HOM-05). Le ultime letture restano sul
 * telefono: vedi [Foresta.dallaCopia]. Un pagamento con una scadenza è anche in calendario, quindi c'è un solo
 * avviso per tutti.
 *
 * Una modifica di cui si perde la risposta si può ripetere: il server riconosce la stessa decisione.
 */
class Voci internal constructor(private val foresta: Foresta) {
    private val _cambiamenti = MutableSharedFlow<CambiamentoVoci>(extraBufferCapacity = 64)

    /** Qualcosa è cambiato da questo telefono, o si è scoperto che era cambiato altrove: chi mostra voci rilegge. */
    val cambiamenti: SharedFlow<CambiamentoVoci> = _cambiamenti.asSharedFlow()

    /** F-CAL-01. Estremi compresi, al massimo 400 giorni. */
    suspend fun calendario(
        mio: Turno,
        dal: LocalDate,
        al: LocalDate,
        tipo: TipoVoce? = null,
        filtro: FiltroVoci = FiltroVoci(),
    ): List<VoceCalendario> {
        // Un mese è sempre quello. Un'agenda comincia da oggi: domani, senza rete, si riprende quella di oggi.
        val mese = YearMonth.from(dal).takeIf { it.giorni == dal to al }
        val durata = if (mese == null) ChronoUnit.MONTHS.between(dal, al.plusDays(1)) else null
        val risposta = Risposta(Risposta.Tipo.VOCI, "calendario", mese, durata, tipo, filtro.membroId, filtro.areaId)
        return foresta.leggiEConserva(mio, risposta, Calendario.serializer()) {
            calendario.leggiCalendario(dal, al, tipo, filtro.membroId, filtro.areaId)
        }.voci.filter { (it.giornoFine ?: it.giorno) >= dal }
    }

    suspend fun evento(mio: Turno, id: String): Evento =
        foresta.leggiEConserva(mio, Risposta(Risposta.Tipo.VOCI, "evento", id), Evento.serializer(), { it.eliminatoIl == null }) {
            calendario.leggiEvento(id)
        }

    /** F-CAL-02. A parità di [chiave] il corpo deve essere identico. */
    suspend fun creaEvento(mio: Turno, chiave: String, corpo: NuovoEvento): Evento =
        cambia(mio) { foresta.crea(mio) { calendario.creaEvento(chiave, corpo) } }

    suspend fun modificaEvento(mio: Turno, id: String, etag: String, corpo: ModificaEvento): Evento =
        chiedi(mio, id) { calendario.modificaEvento(id, etag, corpo) }

    /** F-ELI-01. Si annulla con [ripristinaEvento]. */
    suspend fun eliminaEvento(mio: Turno, id: String): Unit = chiedi(mio, id) { calendario.eliminaEvento(id) }

    suspend fun ripristinaEvento(mio: Turno, id: String): Evento = chiedi(mio, id) { calendario.ripristinaEvento(id) }

    suspend fun confermaEvento(mio: Turno, id: String, etag: String): Evento = chiedi(mio, id) { calendario.confermaEvento(id, etag) }

    suspend fun scartaEvento(mio: Turno, id: String, etag: String): Evento = chiedi(mio, id) { calendario.scartaEvento(id, etag) }

    suspend fun riproponiEvento(mio: Turno, id: String, etag: String): Evento = chiedi(mio, id) { calendario.riproponiEvento(id, etag) }

    /** F-PAG-10. [dal] e [al] guardano `pagatoIl` per i pagati, altrimenti la scadenza. */
    suspend fun pagamenti(
        mio: Turno,
        stato: StatoPagamento,
        filtro: FiltroVoci = FiltroVoci(),
        dal: LocalDate? = null,
        al: LocalDate? = null,
        cursore: String? = null,
        limite: Int = PAGINA,
    ): PaginaPagamenti = foresta.leggiEConserva(
        mio,
        // Un elenco accorciato non prende il posto di quello intero. Una pagina più lunga sì: comincia allo stesso modo.
        Risposta(Risposta.Tipo.VOCI, "pagamenti", stato, dal, al, filtro.membroId, filtro.areaId, cursore, limite.takeIf { it < PAGINA }),
        PaginaPagamenti.serializer(),
    ) {
        pagamenti.elencaPagamenti(stato, dal, al, filtro.membroId, filtro.areaId, cursore = cursore, limite = limite)
    }

    /** F-PAG-07, F-PAG-08. Tutti i totali vengono da qui. */
    suspend fun riepilogo(mio: Turno, anno: Int, filtro: FiltroVoci = FiltroVoci()): Riepilogo =
        foresta.leggiEConserva(mio, Risposta(Risposta.Tipo.VOCI, "riepilogo", anno, filtro.membroId, filtro.areaId), Riepilogo.serializer()) {
            pagamenti.riepilogaPagamenti(anno, membroId = filtro.membroId, areaId = filtro.areaId)
        }

    suspend fun pagamento(mio: Turno, id: String): Pagamento =
        foresta.leggiEConserva(mio, Risposta(Risposta.Tipo.VOCI, "pagamento", id), Pagamento.serializer(), { it.eliminatoIl == null }) {
            pagamenti.leggiPagamento(id)
        }

    suspend fun creaPagamento(mio: Turno, chiave: String, corpo: NuovoPagamento): Pagamento =
        cambia(mio) { foresta.crea(mio) { pagamenti.creaPagamento(chiave, corpo) } }

    suspend fun modificaPagamento(mio: Turno, id: String, etag: String, corpo: ModificaPagamento): Pagamento =
        chiedi(mio, id) { pagamenti.modificaPagamento(id, etag, corpo) }

    suspend fun eliminaPagamento(mio: Turno, id: String): Unit = chiedi(mio, id) { pagamenti.eliminaPagamento(id) }

    suspend fun ripristinaPagamento(mio: Turno, id: String): Pagamento = chiedi(mio, id) { pagamenti.ripristinaPagamento(id) }

    /**
     * F-PAG-02, F-PAG-05. Con `abbina` la risposta è l'altro pagamento, quello che riceve la ricevuta.
     *
     * @param abbinaA solo con `abbina`: il pagamento che la persona ha visto.
     */
    suspend fun confermaPagamento(mio: Turno, id: String, etag: String, esito: ConfermaPagamento.Esito, abbinaA: String? = null): Pagamento =
        chiedi(mio, id) { pagamenti.confermaPagamento(id, etag, ConfermaPagamento(esito, abbinaA)) }

    suspend fun scartaPagamento(mio: Turno, id: String, etag: String): Pagamento = chiedi(mio, id) { pagamenti.scartaPagamento(id, etag) }

    suspend fun riproponiPagamento(mio: Turno, id: String, etag: String): Pagamento =
        chiedi(mio, id) { pagamenti.riproponiPagamento(id, etag) }

    /** F-PAG-04. Chi e quando li mette il server: chi chiama e oggi a Roma. */
    suspend fun segnaPagato(mio: Turno, id: String, etag: String): Pagamento =
        chiedi(mio, id) { pagamenti.segnaPagato(id, etag, DatiPagato()) }

    suspend fun segnaDaPagare(mio: Turno, id: String, etag: String): Pagamento = chiedi(mio, id) { pagamenti.segnaDaPagare(id, etag) }

    /** F-PAG-05. */
    suspend fun collegaRicevuta(mio: Turno, id: String, etag: String, contenutoId: String): Pagamento =
        chiedi(mio, id) { pagamenti.collegaRicevuta(id, etag, CollegaRicevuta(contenutoId)) }

    suspend fun scollegaRicevuta(mio: Turno, id: String, etag: String): Pagamento =
        chiedi(mio, id) { pagamenti.scollegaRicevuta(id, etag) }

    private suspend fun <T> chiedi(mio: Turno, id: String, chiamata: suspend Api.() -> Response<T>): T =
        cambia(mio, id) { foresta.chiamaERileggi(mio, chiamata) }

    /** Un'azione della chat può averne creata o cambiata una qualsiasi (F-CHA-04). */
    internal fun forseCambiate(mio: Turno, inRisposta: Boolean = false) {
        if (foresta.turno === mio) _cambiamenti.tryEmit(CambiamentoVoci(inRisposta))
    }

    /**
     * Anche un rifiuto o una risposta persa dicono che ciò che si vede può essere vecchio. Chi mostra voci rilegge solo
     * dopo che le copie superate sono sparite: altrimenti sparirebbe anche ciò che ha appena riletto.
     *
     * @param id la voce che cambia. Nullo se è nuova.
     */
    private suspend fun <T> cambia(mio: Turno, id: String? = null, modifica: suspend () -> T): T {
        var superate = setOfNotNull(id)
        try {
            val esito = foresta.aTurno(mio, modifica)
            if (id != null && esito is Pagamento) superate += esito.id // Con `abbina` è l'altro.
            foresta.richiedi(mio)
            return esito
        } catch (e: ErroreForesta) {
            if (e.senzaEffetto && e !is ErroreForesta.Rifiutato) superate = emptySet() // Mai partita: ciò che si era letto vale ancora.
            throw e
        } finally {
            try {
                if (superate.isNotEmpty()) foresta.dimentica(mio, superate, briefing = true)
            } finally {
                if (foresta.turno === mio) _cambiamenti.tryEmit(CambiamentoVoci())
            }
        }
    }
}

private const val PAGINA = 30

/** @property inRisposta come in [Cambiamento]. */
class CambiamentoVoci(val inRisposta: Boolean = false)

/** Il primo e l'ultimo giorno, compresi. */
val YearMonth.giorni: Pair<LocalDate, LocalDate> get() = atDay(1) to atEndOfMonth()

/** Qualcun altro ha già deciso su questa proposta, e in un altro modo. */
val ErroreForesta.giaDeciso get() = codice == CodiceErrore.gia_deciso
