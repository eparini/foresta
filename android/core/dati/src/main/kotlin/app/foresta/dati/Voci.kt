package app.foresta.dati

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
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import retrofit2.Response

/** Di chi e di quale area: vale per calendario, pagamenti e riepiloghi. I filtri si sommano. */
data class FiltroVoci(val membroId: String? = null, val areaId: String? = null)

/**
 * Eventi e pagamenti del nucleo, proposte comprese (F-CAL, F-PAG, F-HOM-05). Non ne tiene copia: li
 * conserva chi li mostra. Un pagamento con una scadenza è anche in calendario, quindi c'è un solo
 * avviso per tutti.
 *
 * Una modifica di cui si perde la risposta si può ripetere: il server riconosce la stessa decisione.
 */
class Voci internal constructor(private val foresta: Foresta) {
    private val _cambiamenti = MutableSharedFlow<Unit>(extraBufferCapacity = 64)

    /** Qualcosa è cambiato da questo telefono, o si è scoperto che era cambiato altrove: chi mostra voci rilegge. */
    val cambiamenti: SharedFlow<Unit> = _cambiamenti.asSharedFlow()

    /** F-CAL-01. Estremi compresi, al massimo 400 giorni. */
    suspend fun calendario(
        mio: Turno,
        dal: LocalDate,
        al: LocalDate,
        tipo: TipoVoce? = null,
        filtro: FiltroVoci = FiltroVoci(),
    ): List<VoceCalendario> =
        foresta.leggiInSessione(mio) { calendario.leggiCalendario(dal, al, tipo, filtro.membroId, filtro.areaId) }.voci

    suspend fun evento(mio: Turno, id: String): Evento = foresta.leggiInSessione(mio) { calendario.leggiEvento(id) }

    /** F-CAL-02. A parità di [chiave] il corpo deve essere identico. */
    suspend fun creaEvento(mio: Turno, chiave: String, corpo: NuovoEvento): Evento =
        cambia(mio) { foresta.crea(mio) { calendario.creaEvento(chiave, corpo) } }

    suspend fun modificaEvento(mio: Turno, id: String, etag: String, corpo: ModificaEvento): Evento =
        chiedi(mio) { calendario.modificaEvento(id, etag, corpo) }

    /** F-ELI-01. Si annulla con [ripristinaEvento]. */
    suspend fun eliminaEvento(mio: Turno, id: String): Unit = chiedi(mio) { calendario.eliminaEvento(id) }

    suspend fun ripristinaEvento(mio: Turno, id: String): Evento = chiedi(mio) { calendario.ripristinaEvento(id) }

    suspend fun confermaEvento(mio: Turno, id: String, etag: String): Evento = chiedi(mio) { calendario.confermaEvento(id, etag) }

    suspend fun scartaEvento(mio: Turno, id: String, etag: String): Evento = chiedi(mio) { calendario.scartaEvento(id, etag) }

    suspend fun riproponiEvento(mio: Turno, id: String, etag: String): Evento = chiedi(mio) { calendario.riproponiEvento(id, etag) }

    /** F-PAG-10. [dal] e [al] guardano `pagatoIl` per i pagati, altrimenti la scadenza. */
    suspend fun pagamenti(
        mio: Turno,
        stato: StatoPagamento,
        filtro: FiltroVoci = FiltroVoci(),
        dal: LocalDate? = null,
        al: LocalDate? = null,
        cursore: String? = null,
        limite: Int = 30,
    ): PaginaPagamenti = foresta.leggiInSessione(mio) {
        pagamenti.elencaPagamenti(stato, dal, al, filtro.membroId, filtro.areaId, cursore = cursore, limite = limite)
    }

    /** F-PAG-07, F-PAG-08. Tutti i totali vengono da qui. */
    suspend fun riepilogo(mio: Turno, anno: Int, filtro: FiltroVoci = FiltroVoci()): Riepilogo =
        foresta.leggiInSessione(mio) { pagamenti.riepilogaPagamenti(anno, membroId = filtro.membroId, areaId = filtro.areaId) }

    suspend fun pagamento(mio: Turno, id: String): Pagamento = foresta.leggiInSessione(mio) { pagamenti.leggiPagamento(id) }

    suspend fun creaPagamento(mio: Turno, chiave: String, corpo: NuovoPagamento): Pagamento =
        cambia(mio) { foresta.crea(mio) { pagamenti.creaPagamento(chiave, corpo) } }

    suspend fun modificaPagamento(mio: Turno, id: String, etag: String, corpo: ModificaPagamento): Pagamento =
        chiedi(mio) { pagamenti.modificaPagamento(id, etag, corpo) }

    suspend fun eliminaPagamento(mio: Turno, id: String): Unit = chiedi(mio) { pagamenti.eliminaPagamento(id) }

    suspend fun ripristinaPagamento(mio: Turno, id: String): Pagamento = chiedi(mio) { pagamenti.ripristinaPagamento(id) }

    /**
     * F-PAG-02, F-PAG-05. Con `abbina` la risposta è l'altro pagamento, quello che riceve la ricevuta.
     *
     * @param abbinaA solo con `abbina`: il pagamento che la persona ha visto.
     */
    suspend fun confermaPagamento(mio: Turno, id: String, etag: String, esito: ConfermaPagamento.Esito, abbinaA: String? = null): Pagamento =
        chiedi(mio) { pagamenti.confermaPagamento(id, etag, ConfermaPagamento(esito, abbinaA)) }

    suspend fun scartaPagamento(mio: Turno, id: String, etag: String): Pagamento = chiedi(mio) { pagamenti.scartaPagamento(id, etag) }

    suspend fun riproponiPagamento(mio: Turno, id: String, etag: String): Pagamento =
        chiedi(mio) { pagamenti.riproponiPagamento(id, etag) }

    /** F-PAG-04. Chi e quando li mette il server: chi chiama e oggi a Roma. */
    suspend fun segnaPagato(mio: Turno, id: String, etag: String): Pagamento =
        chiedi(mio) { pagamenti.segnaPagato(id, etag, DatiPagato()) }

    suspend fun segnaDaPagare(mio: Turno, id: String, etag: String): Pagamento = chiedi(mio) { pagamenti.segnaDaPagare(id, etag) }

    /** F-PAG-05. */
    suspend fun collegaRicevuta(mio: Turno, id: String, etag: String, contenutoId: String): Pagamento =
        chiedi(mio) { pagamenti.collegaRicevuta(id, etag, CollegaRicevuta(contenutoId)) }

    suspend fun scollegaRicevuta(mio: Turno, id: String, etag: String): Pagamento =
        chiedi(mio) { pagamenti.scollegaRicevuta(id, etag) }

    private suspend fun <T> chiedi(mio: Turno, chiamata: suspend Api.() -> Response<T>): T =
        cambia(mio) { foresta.chiamaERileggi(mio, chiamata) }

    /** Un'azione della chat può averne creata o cambiata una qualsiasi (F-CHA-04). */
    internal fun forseCambiate(mio: Turno) {
        if (foresta.turno === mio) _cambiamenti.tryEmit(Unit)
    }

    /** Anche un rifiuto o una risposta persa dicono che ciò che si vede può essere vecchio. */
    private suspend fun <T> cambia(mio: Turno, modifica: suspend () -> T): T {
        try {
            return foresta.aTurno(mio, modifica).also { foresta.richiedi(mio) }
        } finally {
            if (foresta.turno === mio) _cambiamenti.tryEmit(Unit)
        }
    }
}

/** Il primo e l'ultimo giorno, compresi. */
val YearMonth.giorni: Pair<LocalDate, LocalDate> get() = atDay(1) to atEndOfMonth()

/** Qualcun altro ha già deciso su questa proposta, e in un altro modo. */
val ErroreForesta.giaDeciso get() = codice == CodiceErrore.gia_deciso
