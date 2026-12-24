package app.foresta.dati

import app.foresta.contratto.apis.AccessoApi
import app.foresta.contratto.apis.AreeApi
import app.foresta.contratto.apis.ContenutiApi
import app.foresta.contratto.apis.FamigliaApi
import app.foresta.contratto.apis.InvitiApi
import app.foresta.contratto.models.Area
import app.foresta.contratto.models.Conteggi
import app.foresta.contratto.models.Famiglia
import app.foresta.contratto.models.Invito
import app.foresta.contratto.models.Io
import app.foresta.contratto.models.Membro
import app.foresta.contratto.models.ModificaArea
import app.foresta.contratto.models.ModificaMembro
import app.foresta.contratto.models.NuovaArea
import app.foresta.contratto.models.NuovaFamiglia
import app.foresta.contratto.models.NuovoInvito
import app.foresta.contratto.models.NuovoMembro
import app.foresta.contratto.models.OrdineAree
import app.foresta.contratto.models.RefreshToken
import app.foresta.contratto.models.Ruolo
import java.io.IOException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.create

/** @property conteggi assenti se l'API non li dà: chi li mostra ne fa a meno. */
data class Dati(val io: Io, val famiglia: Famiglia?, val conteggi: Conteggi?, val lettiAlle: Instant) {
    val amministratore get() = io.ruolo == Ruolo.amministratore
    val mioMembro get() = famiglia?.membri?.find { it.id == io.membroId }

    /** F-NUC-09: a questa persona non si può togliere il ruolo né l'appartenenza. */
    fun unicoAmministratore(membroId: String) =
        famiglia?.membri?.filter { it.ruolo == Ruolo.amministratore }?.singleOrNull()?.id == membroId

    fun invitoDi(membroId: String) = famiglia?.inviti?.find { it.membroId == membroId }
}

/** [errore] riguarda l'ultima lettura: con [dati] presenti sono quelli di prima. */
data class Lettura(val dati: Dati? = null, val inCorso: Boolean = false, val errore: ErroreForesta? = null)

/**
 * Accesso ai dati di Foresta: sessione, profilo, nucleo. Tiene una copia in memoria di ciò che ha
 * letto. Ogni funzione che fallisce lancia [ErroreForesta].
 */
class Foresta(
    private val indirizzo: String,
    deposito: DepositoToken,
    private val orologio: Clock = Clock.systemUTC(),
    client: OkHttpClient = OkHttpClient(),
) {
    private val _lettura = MutableStateFlow(Lettura())
    val lettura: StateFlow<Lettura> = _lettura.asStateFlow()

    // Il server può impiegare 10 secondi ad avviarsi (SPEC 12).
    private val clientBase = client.newBuilder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val formato = FormatoJson.asConverterFactory("application/json".toMediaType())
    private fun retrofit(client: OkHttpClient) =
        Retrofit.Builder().baseUrl(indirizzo).client(client).addConverterFactory(formato).build()

    /**
     * Una operazione alla volta: una lettura lenta non deve cancellare una modifica più recente.
     * Cambia a ogni chiusura della sessione: ciò che era in corso non deve toccare la seguente né
     * farla aspettare.
     */
    @Volatile
    private var turno = Mutex()
    private val sessione = GestoreSessione(retrofit(clientBase).create(), deposito) {
        turno = Mutex()
        _lettura.value = Lettura()
    }

    /** Le sessioni da chiudere sul server dopo l'uscita da questo telefono. */
    private val congedi = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Una coda propria: le richieste ferme ad aspettare un rinnovo non devono togliergli il posto.
    private val autenticato = retrofit(
        clientBase.newBuilder().dispatcher(Dispatcher()).addInterceptor(sessione).authenticator(sessione).build(),
    )
    private val accesso = autenticato.create<AccessoApi>()
    private val famiglie = autenticato.create<FamigliaApi>()
    private val inviti = autenticato.create<InvitiApi>()
    private val aree = autenticato.create<AreeApi>()
    private val contenuti = autenticato.create<ContenutiApi>()

    val statoSessione: StateFlow<StatoSessione> get() = sessione.stato

    suspend fun avvia() = withContext(Dispatchers.IO) { sessione.leggiDeposito() }

    suspend fun accedi(idToken: String) = withContext(Dispatchers.IO) { sessione.accedi(idToken) }

    /** Immediato: la sessione sul server si chiude dopo e, senza rete, scadrà da sola. */
    suspend fun esci() {
        val tolte = withContext(NonCancellable + Dispatchers.IO) { sessione.chiudi(scaduta = false) } ?: return
        congedi.launch {
            try {
                sessione.congeda(tolte) { accesso, refresh -> con(accesso).esci(RefreshToken(refresh)).code() }
            } catch (_: IOException) {
                // Vedi sopra.
            } catch (_: IllegalArgumentException) {
                // Risposta illeggibile: come senza rete.
            }
        }
    }

    /** Il client di una sessione già tolta da [sessione]. */
    private fun con(accesso: String): AccessoApi = retrofit(
        clientBase.newBuilder().addInterceptor {
            it.proceed(it.request().newBuilder().header("Authorization", "Bearer $accesso").build())
        }.build(),
    ).create()

    /**
     * L'esito, anche negativo, è in [lettura].
     *
     * @param seVecchi non rilegge ciò che è stato letto da meno di mezzo minuto.
     */
    suspend fun aggiorna(seVecchi: Boolean = false) {
        val attuale = _lettura.value
        val recenti = attuale.errore == null &&
            attuale.dati?.lettiAlle?.isAfter(orologio.instant() - Duration.ofSeconds(30)) == true
        if (seVecchi && recenti) return
        try {
            aTurno { rileggi(it, conConteggi = true) }
        } catch (_: ErroreForesta) {
            // Già in `lettura`.
        }
    }

    suspend fun creaFamiglia(chiave: String, corpo: NuovaFamiglia) = aTurno {
        chiamaERileggi(it) { famiglie.creaFamiglia(chiave, corpo) }
        rileggi(it, conConteggi = true) // Serve il proprio profilo aggiornato. Se manca la rete, ripetere con la stessa chiave è sicuro.
    }

    suspend fun accettaInvito(id: String) = aTurno {
        chiamaERileggi(it) { inviti.accettaInvito(id) }
        rileggi(it, conConteggi = true)
    }

    suspend fun rifiutaInvito(id: String) = aTurno {
        chiamaERileggi(it) { inviti.rifiutaInvito(id) }
        rileggi(it)
    }

    suspend fun creaMembro(chiave: String, corpo: NuovoMembro): Membro =
        cambia({ famiglie.creaMembro(chiave, corpo) }) { copy(membri = membri.con(it, Membro::id)) }

    suspend fun modificaMembro(id: String, etag: String, corpo: ModificaMembro): Membro =
        cambia({ famiglie.modificaMembro(id, etag, corpo) }) { copy(membri = membri.con(it, Membro::id)) }

    /** Chi rimuove sé stesso esce anche dall'app: il server ha già revocato la sessione. */
    suspend fun rimuoviMembro(id: String) {
        if (id == lettura.value.dati?.io?.membroId) {
            aTurno {
                chiamaERileggi(it) { famiglie.rimuoviMembro(id) }
                withContext(NonCancellable + Dispatchers.IO) { sessione.chiudi(scaduta = false) }
            }
        } else {
            cambia({ famiglie.rimuoviMembro(id) }) { copy(membri = membri.filter { m -> m.id != id }) }
        }
    }

    suspend fun creaInvito(chiave: String, corpo: NuovoInvito): Invito =
        cambia({ inviti.creaInvito(chiave, corpo) }) { copy(inviti = inviti.con(it, Invito::id)) }

    suspend fun revocaInvito(id: String): Unit =
        cambia({ inviti.revocaInvito(id) }) { copy(inviti = inviti.filter { i -> i.id != id }) }

    suspend fun creaArea(chiave: String, corpo: NuovaArea): Area =
        cambia({ aree.creaArea(chiave, corpo) }) { copy(aree = aree.con(it, Area::id)) }

    suspend fun modificaArea(id: String, etag: String, corpo: ModificaArea): Area =
        cambia({ aree.modificaArea(id, etag, corpo) }) { copy(aree = aree.con(it, Area::id)) }

    /** @param ids tutte le aree attive, nell'ordine voluto. */
    suspend fun ordinaAree(ids: List<String>): List<Area> =
        cambia({ aree.ordinaAree(OrdineAree(ids.toSet())) }) { copy(aree = it) }

    /**
     * Applica la risposta alla copia locale e poi rilegge: una modifica può cambiare anche altre
     * risorse, e i loro etag. Se la rilettura fallisce la modifica è comunque riuscita.
     */
    private suspend fun <T> cambia(chiamata: suspend () -> Response<T>, applica: Famiglia.(T) -> Famiglia): T =
        aTurno { mio ->
            val esito = chiamaERileggi(mio, chiamata)
            pubblica(mio) { copy(dati = dati?.copy(famiglia = dati.famiglia?.applica(esito))) }
            try {
                rileggi(mio)
            } catch (_: ErroreForesta) {
                // Già in `lettura`.
            }
            esito
        }

    /** Se intanto la sessione è finita, l'operazione non passa a quella di chi è entrato dopo. */
    private suspend fun <T> aTurno(operazione: suspend (Mutex) -> T): T {
        val mio = turno
        return mio.withLock {
            richiedi(mio)
            operazione(mio)
        }
    }

    private fun richiedi(mio: Mutex) {
        if (turno !== mio) throw ErroreForesta.SessioneFinita()
    }

    private fun pubblica(mio: Mutex, cambia: Lettura.() -> Lettura) =
        _lettura.update { if (turno === mio) it.cambia() else it }

    /** Un rifiuto dice spesso che la copia locale è vecchia (412, 404, 409, 410): si rilegge subito. */
    private suspend fun <T> chiamaERileggi(mio: Mutex, chiamata: suspend () -> Response<T>): T = try {
        chiama(chiamata)
    } catch (e: ErroreForesta.Rifiutato) {
        if (e.stato in 403..412) {
            try {
                rileggi(mio)
            } catch (_: ErroreForesta) {
                // Conta l'errore di partenza.
            }
        }
        throw e
    }

    private suspend fun rileggi(mio: Mutex, conConteggi: Boolean = false) {
        richiedi(mio)
        // Senza dati un nuovo tentativo mostra il caricamento; con i dati resta l'avviso di prima.
        pubblica(mio) { copy(inCorso = true, errore = errore.takeIf { dati != null }) }
        try {
            val io = chiama { accesso.leggiIo() }
            val famiglia = if (io.membroId == null) null else chiama { famiglie.leggiFamiglia() }
            val conteggi = if (conConteggi && famiglia != null) leggiConteggi() else _lettura.value.dati?.conteggi
            pubblica(mio) { Lettura(Dati(io, famiglia, conteggi, orologio.instant())) }
        } catch (e: ErroreForesta) {
            pubblica(mio) { copy(errore = e) }
            throw e
        } finally {
            pubblica(mio) { copy(inCorso = false) }
        }
    }

    private suspend fun leggiConteggi(): Conteggi? = try {
        chiama { contenuti.leggiConteggi() }
    } catch (_: ErroreForesta) {
        null
    }
}

private fun <T> List<T>.con(elemento: T, id: (T) -> String): List<T> =
    if (any { id(it) == id(elemento) }) map { if (id(it) == id(elemento)) elemento else it } else this + elemento
