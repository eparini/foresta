package app.foresta.dati

import app.foresta.contratto.apis.ContenutiApi.VarianteLeggiUrlFile
import app.foresta.contratto.models.Categoria
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Contenuto
import app.foresta.contratto.models.FileContenuto
import app.foresta.contratto.models.ModificaContenuto
import app.foresta.contratto.models.NuovoContenuto
import app.foresta.contratto.models.PaginaContenuti
import app.foresta.contratto.models.StatoContenuto
import app.foresta.contratto.models.TipoDocumento
import app.foresta.contratto.models.Trascrizione
import java.io.IOException
import java.io.InputStream
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response as RispostaHttp
import retrofit2.Response

/** F-SEZ-03. I filtri si sommano. */
data class FiltroContenuti(
    val testo: String? = null,
    val categoria: Categoria? = null,
    val tipoDocumento: TipoDocumento? = null,
    val membroId: String? = null,
    val areaId: String? = null,
    val stati: List<StatoContenuto> = emptyList(),
    val dal: LocalDate? = null,
    val al: LocalDate? = null,
    val cestino: Boolean = false,
    /** Solo quelli di una notifica ricevuta (F-NOT-03). */
    val notificaId: String? = null,
    val autoreId: String? = null,
    /** Il giorno in cui sono stati aggiunti, a Roma. [dal] guarda invece la data del documento. */
    val aggiuntiDal: LocalDate? = null,
)

/**
 * Qualcosa è cambiato da questo telefono: chi mostra contenuti rilegge.
 *
 * @property id nullo se può essere cambiato qualunque contenuto.
 * @property dopo il contenuto aggiornato. Nullo se è stato tolto, o se non si sa.
 * @property inRisposta l'ha fatto la chat mentre rispondeva: la sua conversazione lo mostra già.
 */
class Cambiamento(val id: String?, val dopo: Contenuto? = null, val inRisposta: Boolean = false)

/** Il generatore non riconosce il tipo di questo campo: vedi [FormatoJson]. */
val Contenuto.documento: FileContenuto? get() = file as FileContenuto?

/**
 * I contenuti del nucleo. Le ultime letture restano sul telefono, i file no: vedi [Foresta.dallaCopia].
 * Le modifiche passano dal turno di [Foresta], con le stesse regole su conflitti ed esiti incerti.
 */
class Contenuti internal constructor(
    private val foresta: Foresta,
    /** Senza il token di accesso: gli URL dei file sono già firmati e non sono dell'API. */
    private val client: OkHttpClient,
) {
    private val _cambiamenti = MutableSharedFlow<Cambiamento>(extraBufferCapacity = 64)
    val cambiamenti: SharedFlow<Cambiamento> = _cambiamenti.asSharedFlow()

    suspend fun elenca(
        mio: Turno,
        filtro: FiltroContenuti,
        cursore: String? = null,
        limite: Int = 30,
    ): PaginaContenuti {
        val chiedi: suspend Api.() -> Response<PaginaContenuti> = { elenco(filtro, cursore, limite) }
        // Una ricerca si rifà, e cestino e notifiche senza rete non servono. Le pagine dopo la prima si chiedono di nuovo.
        val passeggero = filtro.testo != null || filtro.cestino || filtro.notificaId != null || cursore != null
        if (!passeggero) {
            return foresta.leggiEConserva(mio, Risposta(Risposta.Tipo.CONTENUTI, "elenco", filtro), PaginaContenuti.serializer(), chiamata = chiedi)
        }
        return foresta.leggiInSessione(mio, chiedi).also { pagina ->
            // Eliminati, magari da un altro telefono: qui non ne resta nulla.
            if (filtro.cestino && pagina.voci.isNotEmpty()) foresta.dimentica(mio, pagina.voci.mapTo(mutableSetOf()) { it.id })
        }
    }

    private suspend fun Api.elenco(filtro: FiltroContenuti, cursore: String?, limite: Int) =
        contenuti.elencaContenuti(
            testo = filtro.testo,
            categoria = filtro.categoria,
            tipoDocumento = filtro.tipoDocumento,
            membroId = filtro.membroId,
            areaId = filtro.areaId,
            stato = filtro.stati,
            dal = filtro.dal,
            al = filtro.al,
            cestino = filtro.cestino,
            notificaId = filtro.notificaId,
            autoreId = filtro.autoreId,
            aggiuntiDal = filtro.aggiuntiDal,
            cursore = cursore,
            limite = limite,
        )

    suspend fun leggi(mio: Turno, id: String): Contenuto =
        foresta.leggiEConserva(mio, Risposta(Risposta.Tipo.CONTENUTI, "contenuto", id), Contenuto.serializer(), { it.eliminatoIl == null }) {
            contenuti.leggiContenuto(id)
        }

    /** F-ACQ-06. `non_trovato` se non è un audio, o se non è ancora stato trascritto. */
    suspend fun trascrizione(mio: Turno, id: String): Trascrizione =
        foresta.leggiEConserva(mio, Risposta(Risposta.Tipo.CONTENUTI, "trascrizione", id), Trascrizione.serializer()) {
            contenuti.leggiTrascrizione(id)
        }

    /** Da chiudere. */
    fun aPezzi(mio: Turno, id: String, file: FileContenuto) = FileRemoto(foresta, client, mio, id, file.byte)

    /** F-ACQ-04, F-ACQ-05. A parità di [chiave] il corpo deve essere identico, `dataRiferimento` compresa. */
    suspend fun creaNota(mio: Turno, chiave: String, corpo: NuovoContenuto): Contenuto =
        avvisando(mio, null, { Cambiamento(it.id, it) }) { foresta.crea(mio) { contenuti.creaContenuto(chiave, corpo) }.contenuto }

    /** F-CAT-05, F-CAT-03. */
    suspend fun modifica(mio: Turno, id: String, etag: String, corpo: ModificaContenuto): Contenuto =
        cambia(mio, id, { Cambiamento(id, it) }) { contenuti.modificaContenuto(id, etag, corpo) }

    /** F-CAT-06. Anche per trascrivere un audio che non lo era ancora (F-ACQ-06). */
    suspend fun riprova(mio: Turno, id: String): Contenuto = cambia(mio, id, { Cambiamento(id, it) }) { contenuti.riprovaElaborazione(id) }

    /** F-ELI-02. Con [collegati] anche gli eventi e i pagamenti confermati nati da qui; il ripristino li riporta (F-ELI-04). */
    suspend fun elimina(mio: Turno, id: String, collegati: Boolean = false): Unit =
        eliminando(id) { cambia(mio, id, { Cambiamento(id) }) { cestino.eliminaContenuto(id, collegati) } }

    /** [Caricamenti] non deve ricreare ciò che si sta togliendo. */
    internal var eliminando: suspend (id: String, elimina: suspend () -> Unit) -> Unit = { _, elimina -> elimina() }

    suspend fun ripristina(mio: Turno, id: String): Contenuto = cambia(mio, id, { Cambiamento(id, it) }) { cestino.ripristinaContenuto(id) }

    /** F-ELI-05. */
    suspend fun svuotaCestino(mio: Turno): Unit = cambia(mio, null, { Cambiamento(null) }) { cestino.svuotaCestino() }

    /**
     * Legge un file dal suo indirizzo firmato, che vale pochi minuti: se ne chiede uno ogni volta e
     * non esce da qui.
     */
    suspend fun <T> scarica(
        mio: Turno,
        id: String,
        variante: VarianteLeggiUrlFile = VarianteLeggiUrlFile.originale,
        leggi: (InputStream) -> T,
    ): T {
        val indirizzo = foresta.leggiInSessione(mio) { contenuti.leggiUrlFile(id, variante) }.url
        return withContext(Dispatchers.IO) {
            try {
                client.newCall(Request.Builder().url(indirizzo.toString()).build()).annullabile { risposta ->
                    if (!risposta.isSuccessful) throw ErroreForesta.Rifiutato(risposta.code, CodiceErrore.errore_interno)
                    leggi(risposta.body.byteStream())
                }
            } catch (e: IOException) {
                throw ErroreForesta.ReteAssente(e)
            } catch (e: IllegalArgumentException) {
                throw ErroreForesta.Imprevisto(e)
            }
        }
    }

    private suspend fun <T> cambia(
        mio: Turno,
        id: String?,
        cambiamento: (T) -> Cambiamento,
        chiamata: suspend Api.() -> Response<T>,
    ): T = avvisando(mio, id, cambiamento) { foresta.chiamaERileggi(mio, chiamata) }

    /**
     * Anche un rifiuto o una risposta persa dicono che ciò che si vede può essere vecchio. Chi mostra contenuti rilegge
     * solo dopo che le copie superate sono sparite: altrimenti sparirebbe anche ciò che ha appena riletto.
     *
     * @param id il contenuto che cambia. Nullo se è nuovo, o se non è uno solo.
     */
    private suspend fun <T> avvisando(mio: Turno, id: String?, cambiamento: (T) -> Cambiamento, modifica: suspend () -> T): T {
        var superate = id
        var avviso = Cambiamento(null)
        try {
            return foresta.cambia(mio, conConteggi = true) {
                modifica().also {
                    foresta.richiedi(mio)
                    avviso = cambiamento(it)
                }
            }
        } catch (e: ErroreForesta) {
            if (e.senzaEffetto && e !is ErroreForesta.Rifiutato) superate = null // Mai partita: ciò che si era letto vale ancora.
            throw e
        } finally {
            try {
                // Un contenuto porta con sé eventi e pagamenti, e un elenco del calendario non dice da dove vengono.
                superate?.let { foresta.dimentica(mio, setOf(it), Risposta.Tipo.VOCI, briefing = true) }
            } finally {
                // Se intanto è entrato qualcun altro, non deve sapere cosa ha fatto chi c'era prima.
                if (foresta.turno === mio) _cambiamenti.tryEmit(avviso)
            }
        }
    }

    /** Un'azione della chat può averne creato o corretto uno qualsiasi (F-CHA-04). */
    internal fun forseCambiati(mio: Turno, inRisposta: Boolean = false) {
        if (foresta.turno === mio) _cambiamenti.tryEmit(Cambiamento(null, inRisposta = inRisposta))
    }

    /** Se intanto è entrato qualcun altro, non deve sapere cosa ha fatto chi c'era prima. */
    internal fun annuncia(mio: Turno, cambiamento: Cambiamento) {
        foresta.richiedi(mio)
        _cambiamenti.tryEmit(cambiamento)
    }
}

/** Bloccante, ma chi se ne va non continua a trasferire. */
internal suspend fun <T> Call.annullabile(leggi: (RispostaHttp) -> T): T = coroutineScope {
    val guardia = launch {
        try {
            awaitCancellation()
        } finally {
            this@annullabile.cancel()
        }
    }
    execute().use(leggi).also { guardia.cancel() }
}
