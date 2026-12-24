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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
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
    private fun retrofit(client: Call.Factory) =
        Retrofit.Builder().baseUrl(indirizzo).callFactory(client).addConverterFactory(formato).build()

    /** Cambia a ogni chiusura della sessione: ciò che era in corso non deve toccare la seguente né farla aspettare. */
    @Volatile
    private var turno = Turno()
    private val sessione = GestoreSessione(retrofit(clientBase).create(), deposito) {
        turno = Turno()
        _lettura.value = Lettura()
    }

    /** Ciò che nessuno aspetta: riletture dopo una modifica e sessioni da chiudere sul server dopo l'uscita. */
    private val ambito = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Una coda propria: le richieste ferme ad aspettare un rinnovo non devono togliergli il posto.
    private val clientAutenticato = clientBase.newBuilder().dispatcher(Dispatcher()).authenticator(sessione)
        .addInterceptor(sessione).addInterceptor(Invio.controlla).addNetworkInterceptor(Invio.segna)
        .build()
    private val autenticato = retrofit { clientAutenticato.newCall(sessione.lega(it)) }
    private val accesso = autenticato.create<AccessoApi>()
    private val famiglie = autenticato.create<FamigliaApi>()
    private val inviti = autenticato.create<InvitiApi>()
    private val aree = autenticato.create<AreeApi>()
    private val contenutiApi = autenticato.create<ContenutiApi>()

    val contenuti = Contenuti(this, contenutiApi, autenticato.create(), clientBase)

    val statoSessione: StateFlow<StatoSessione> get() = sessione.stato

    suspend fun avvia() = withContext(Dispatchers.IO) { sessione.leggiDeposito() }

    suspend fun accedi(idToken: String) = withContext(Dispatchers.IO) { sessione.accedi(idToken) }

    /** Immediato: la sessione sul server si chiude dopo e, senza rete, scadrà da sola. */
    suspend fun esci() {
        val tolte = withContext(NonCancellable + Dispatchers.IO) { sessione.chiudi(scaduta = false) } ?: return
        ambito.launch {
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
            rileggi(turno, conConteggi = true)
        } catch (_: ErroreForesta) {
            // Già in `lettura`.
        }
    }

    suspend fun creaFamiglia(chiave: String, corpo: NuovaFamiglia) = aTurno {
        crea(it) { famiglie.creaFamiglia(chiave, corpo) }
        rileggiNelTurno(it, conConteggi = true) // Serve il proprio profilo aggiornato. Se manca la rete, ripetere con la stessa chiave è sicuro.
    }

    suspend fun accettaInvito(id: String) = aTurno {
        chiamaERileggi(it) { inviti.accettaInvito(id) }
        rileggiNelTurno(it, conConteggi = true)
    }

    suspend fun rifiutaInvito(id: String) = aTurno {
        chiamaERileggi(it) { inviti.rifiutaInvito(id) }
        rileggiNelTurno(it)
    }

    suspend fun creaMembro(chiave: String, corpo: NuovoMembro): Membro = cambia { mio ->
        crea(mio) { famiglie.creaMembro(chiave, corpo) }
            .also { applica(mio) { copy(membri = membri.con(it, Membro::id)) } }
    }

    /** @param etag della versione da cui è partito chi modifica. Vale anche se dopo sono cambiate solo cose sue. */
    suspend fun modificaMembro(id: String, etag: String, corpo: ModificaMembro): Membro = cambia { mio ->
        val attuale = mio.etagAttuale(id, etag)
        chiamaERileggi(mio) { famiglie.modificaMembro(id, attuale, corpo) }
            .also { applica(mio, mia = Versione(id, attuale)) { copy(membri = membri.con(it, Membro::id)) } }
    }

    /** Chi rimuove sé stesso esce anche dall'app: il server ha già revocato la sessione. */
    suspend fun rimuoviMembro(id: String) {
        if (id == lettura.value.dati?.io?.membroId) {
            rimuoviSeStesso(id)
        } else {
            cambia { mio ->
                chiamaERileggi(mio) { famiglie.rimuoviMembro(id) }
                applica(mio) {
                    copy(membri = membri.filter { it.id != id }, inviti = inviti.filter { it.membroId != id })
                }
            }
        }
    }

    private suspend fun rimuoviSeStesso(id: String) = aTurno { mio ->
        val mie = sessione.correnti()
        richiedi(mio) // Le credenziali lette sono di questa sessione.
        chiamaERileggi(mio) { famiglie.rimuoviMembro(id) }
        // La risposta può arrivare quando è già entrato qualcun altro: la sua sessione non si tocca.
        withContext(NonCancellable + Dispatchers.IO) { mie?.let { sessione.chiudi(scaduta = false, it) } }
            ?: throw ErroreForesta.SessioneFinita()
    }

    suspend fun creaInvito(chiave: String, corpo: NuovoInvito): Invito = cambia { mio ->
        crea(mio) { inviti.creaInvito(chiave, corpo) }
            .also { applica(mio) { copy(inviti = inviti.con(it, Invito::id)) } }
    }

    suspend fun revocaInvito(id: String): Unit = cambia { mio ->
        chiamaERileggi(mio) { inviti.revocaInvito(id) }
        applica(mio) { copy(inviti = inviti.filter { it.id != id }) }
    }

    suspend fun creaArea(chiave: String, corpo: NuovaArea): Area = cambia { mio ->
        crea(mio) { aree.creaArea(chiave, corpo) }
            .also { applica(mio) { copy(aree = aree.con(it, Area::id)) } }
    }

    /** @param etag come in [modificaMembro]. */
    suspend fun modificaArea(id: String, etag: String, corpo: ModificaArea): Area = cambia { mio ->
        val attuale = mio.etagAttuale(id, etag)
        chiamaERileggi(mio) { aree.modificaArea(id, attuale, corpo) }
            .also { applica(mio, mia = Versione(id, attuale)) { copy(aree = aree.con(it, Area::id)) } }
    }

    /**
     * @param ordine dalle aree com'è il nucleo quando tocca a questa modifica, agli id di tutte quelle
     * attive nell'ordine voluto: così due spostamenti di fila si sommano.
     */
    suspend fun ordinaAree(ordine: (List<Area>) -> List<String>): List<Area> = cambia { mio ->
        val ids = ordine(_lettura.value.dati?.famiglia?.aree.orEmpty())
        chiamaERileggi(mio) { aree.ordinaAree(OrdineAree(ids.toSet())) }.also { applica(mio) { copy(aree = it) } }
    }

    /**
     * Chi modifica applica la risposta alla copia locale. Poi si rilegge, senza farlo aspettare: una
     * modifica può cambiare anche altre risorse, e i loro etag.
     */
    internal suspend fun <T> cambia(conConteggi: Boolean = false, modifica: suspend (Turno) -> T): T {
        val mio = turno
        return aTurno(mio, modifica).also { rileggiDopo(mio, conConteggi) }
    }

    /** Una risposta che arriva dopo la fine della sessione non è di chi è entrato dopo. */
    internal suspend fun <T> leggiInSessione(chiamata: suspend () -> Response<T>): T {
        val mio = turno
        return try {
            chiama(chiamata).also { richiedi(mio) }
        } catch (e: ErroreForesta) {
            richiedi(mio)
            throw e
        }
    }


    /** Se intanto la sessione è finita, l'operazione non passa a quella di chi è entrato dopo. */
    private suspend fun <T> aTurno(mio: Turno = turno, operazione: suspend (Turno) -> T): T = mio.modifiche.withLock {
        richiedi(mio)
        try {
            operazione(mio)
        } finally {
            mio.versione++
        }
    }

    internal fun richiedi(mio: Turno) {
        if (turno !== mio) throw ErroreForesta.SessioneFinita()
    }

    private fun pubblica(mio: Turno, cambia: Lettura.() -> Lettura) =
        _lettura.update { if (turno === mio) it.cambia() else it }

    private fun applica(mio: Turno, mia: Versione? = null, cambia: Famiglia.() -> Famiglia) {
        val prima = _lettura.value.dati?.famiglia ?: return
        val dopo = prima.cambia()
        mio.confronta(prima, dopo, mia)
        pubblica(mio) { copy(dati = dati?.copy(famiglia = dopo)) }
    }

    /** Un rifiuto dice spesso che la copia locale è vecchia (412, 404, 409, 410): si rilegge subito. */
    internal suspend fun <T> chiamaERileggi(mio: Turno, chiamata: suspend () -> Response<T>): T = try {
        chiama(chiamata)
    } catch (e: ErroreForesta.Rifiutato) {
        if (e.stato in 403..412) {
            try {
                rileggiNelTurno(mio)
            } catch (_: ErroreForesta) {
                // Conta l'errore di partenza.
            }
        }
        throw e
    }

    /** Se l'esito è ignoto riprova una volta: [chiamata] porta la stessa `Idempotency-Key`, quindi non crea doppioni. */
    internal suspend fun <T> crea(mio: Turno, chiamata: suspend () -> Response<T>): T = try {
        chiamaERileggi(mio, chiamata)
    } catch (prima: ErroreForesta) {
        if (prima.senzaEffetto && prima !is ErroreForesta.ReteAssente) throw prima
        withContext(Dispatchers.IO) { delay(PAUSA) }
        richiedi(mio)
        try {
            chiamaERileggi(mio, chiamata)
        } catch (dopo: ErroreForesta) {
            // Con la stessa chiave un rifiuto vale anche per il primo tentativo, tranne un 429: non l'ha guardata.
            val chiarito = dopo.senzaEffetto &&
                (prima.senzaEffetto || dopo !is ErroreForesta.ReteAssente && (dopo as? ErroreForesta.Rifiutato)?.stato != 429)
            if (chiarito) throw dopo
            rileggiDopo(mio)
            throw ErroreForesta.EsitoIncerto(dopo)
        }
    }

    private fun rileggiDopo(mio: Turno, conConteggi: Boolean = false) {
        ambito.launch {
            try {
                rileggi(mio, conConteggi)
            } catch (_: ErroreForesta) {
                // Già in `lettura`: si riprova alla prossima schermata.
            }
        }
    }

    /** Non fa aspettare le modifiche: se intanto ce n'è stata una, ciò che ha letto può essere vecchio e rilegge. */
    private suspend fun rileggi(mio: Turno, conConteggi: Boolean = false) = mio.letture.withLock {
        leggendo(mio) {
            do {
                val versione = mio.versione
                val letti = leggi(conConteggi)
                val validi = mio.modifiche.withLock {
                    (versione == mio.versione).also { if (it) sostituisci(mio, letti) }
                }
            } while (!validi)
        }
    }

    /** Per chi ha già il turno. */
    private suspend fun rileggiNelTurno(mio: Turno, conConteggi: Boolean = false) =
        leggendo(mio) { sostituisci(mio, leggi(conConteggi)) }

    private suspend fun leggendo(mio: Turno, lettura: suspend () -> Unit) {
        richiedi(mio)
        // Senza dati un nuovo tentativo mostra il caricamento; con i dati resta l'avviso di prima.
        pubblica(mio) { copy(inCorso = true, errore = errore.takeIf { dati != null }) }
        try {
            lettura()
        } catch (e: ErroreForesta) {
            pubblica(mio) { copy(errore = e) }
            throw e
        } finally {
            pubblica(mio) { copy(inCorso = false) }
        }
    }

    private suspend fun leggi(conConteggi: Boolean): Dati {
        val io = chiama { accesso.leggiIo() }
        val famiglia = if (io.membroId == null) null else chiama { famiglie.leggiFamiglia() }
        val conteggi = if (conConteggi && famiglia != null) leggiConteggi() else _lettura.value.dati?.conteggi
        return Dati(io, famiglia, conteggi, orologio.instant())
    }

    private fun sostituisci(mio: Turno, letti: Dati) {
        mio.confronta(_lettura.value.dati?.famiglia, letti.famiglia)
        pubblica(mio) { Lettura(letti) }
    }

    private suspend fun leggiConteggi(): Conteggi? = try {
        chiama { contenutiApi.leggiConteggi() }
    } catch (_: ErroreForesta) {
        null
    }
}

private const val PAUSA = 1_000L

internal class Versione(val id: String, val etag: String)

/** Il lavoro di una sessione. Tranne [versione] in lettura, si usa solo con [modifiche]. */
internal class Turno {
    /** Una modifica alla volta. */
    val modifiche = Mutex()

    /** Una rilettura alla volta: l'ultima partita è anche l'ultima pubblicata. */
    val letture = Mutex()

    /** Quante modifiche sono finite. */
    @Volatile
    var versione = 0

    /**
     * Per ogni risorsa, gli etag vecchi che valgono come quello attuale: da allora sono cambiate solo
     * cose decise qui, o soltanto l'etag. Se ci ha messo mano qualcun altro l'elenco si svuota, e chi
     * era partito da un etag vecchio riceve il suo 412.
     */
    private val superati = HashMap<String, MutableSet<String>>()
    private val attuali = HashMap<String, String>()

    fun etagAttuale(id: String, etag: String): String = attuali[id]?.takeIf { etag in superati[id].orEmpty() } ?: etag

    /** @param mia la versione che il server ha appena accettato di sostituire con la nostra. */
    fun confronta(prima: Famiglia?, dopo: Famiglia?, mia: Versione? = null) {
        confronta(prima?.membri, dopo?.membri, mia, Membro::id, Membro::etag) { copy(etag = it) }
        confronta(prima?.aree, dopo?.aree, mia, Area::id, Area::etag) { copy(etag = it) }
    }

    private fun <T> confronta(
        prima: List<T>?,
        dopo: List<T>?,
        mia: Versione?,
        id: (T) -> String,
        etag: (T) -> String,
        conEtag: T.(String) -> T,
    ) {
        val vecchie = prima.orEmpty().associateBy(id)
        dopo.orEmpty().forEach { nuova ->
            val vecchia = vecchie[id(nuova)] ?: return@forEach
            if (etag(vecchia) == etag(nuova)) return@forEach
            val nostra = mia != null && mia.id == id(nuova) && mia.etag == etag(vecchia)
            if (nostra || vecchia.conEtag(etag(nuova)) == nuova) {
                superati.getOrPut(id(nuova), ::HashSet) += etag(vecchia)
            } else {
                superati.remove(id(nuova))
            }
            attuali[id(nuova)] = etag(nuova)
        }
    }
}

private fun <T> List<T>.con(elemento: T, id: (T) -> String): List<T> =
    if (any { id(it) == id(elemento) }) map { if (id(it) == id(elemento)) elemento else it } else this + elemento
