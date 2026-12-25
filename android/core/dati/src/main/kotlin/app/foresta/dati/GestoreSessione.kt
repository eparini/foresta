package app.foresta.dati

import app.foresta.contratto.apis.AccessoApi
import app.foresta.contratto.models.AccessoGoogle
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Problema
import app.foresta.contratto.models.RefreshToken
import app.foresta.contratto.models.Sessione
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Dispatcher
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import retrofit2.Retrofit
import retrofit2.create

sealed interface StatoSessione {
    /** Il deposito non è ancora stato letto. */
    data object DaLeggere : StatoSessione
    /** @property famigliaEliminata si dice a chi accede dopo (F-ESP-02). */
    data class Assente(val scaduta: Boolean, val famigliaEliminata: Boolean = false) : StatoSessione
    data object Aperta : StatoSessione
}

/**
 * Token di accesso solo in memoria, refresh token nel deposito cifrato. Aggiunge il primo a ogni
 * richiesta e su un 401 lo rinnova: chi arriva mentre un rinnovo è in corso ne aspetta l'esito e lo
 * riusa, perché ripresentare un refresh token già ruotato revoca la sessione.
 *
 * Il rinnovo tiene fermo solo chi lavora per lo stesso [Turno]; [serratura] non aspetta mai la rete,
 * così uscire è immediato.
 *
 * Il client con i token di accesso non esce da qui: si raggiunge solo da un [Turno].
 */
internal class GestoreSessione(
    client: OkHttpClient,
    retrofit: (Call.Factory) -> Retrofit,
    private val deposito: DepositoToken,
    private val eliminati: NucleiEliminati,
    /** Riceve chi ha scelto di uscire. Nullo se la sessione è scaduta, o se è entrato qualcuno. */
    private val alCambio: (uscito: Utente?) -> Unit,
) : Interceptor, Authenticator {
    /** Senza questo gestore: le sue chiamate non devono chiedere altri rinnovi. */
    private val api = retrofit(client).create<AccessoApi>()

    /** Le richieste portano con sé il loro turno: quando partono può essere già entrato qualcun altro. */
    private val apiDi: (Turno) -> Api

    init {
        // Una coda propria: le richieste ferme ad aspettare un rinnovo non devono togliergli il posto.
        val autenticato = client.newBuilder().dispatcher(Dispatcher()).authenticator(this)
            .addInterceptor(this).addInterceptor(Invio.controlla).addNetworkInterceptor(Invio.segna)
            .build()
        apiDi = { mio -> Api(retrofit { autenticato.newCall(it.newBuilder().tag(Turno::class.java, mio).build()) }) }
    }

    private val serratura = Any()

    /** Senza una sessione è un turno senza token: le sue richieste non partono. */
    @Volatile
    var corrente = Turno(apiDi)
        private set

    private val _stato = MutableStateFlow<StatoSessione>(StatoSessione.DaLeggere)
    val stato: StateFlow<StatoSessione> = _stato.asStateFlow()

    private val _utente = MutableStateFlow<Utente?>(null)

    /** Quello di [corrente]. */
    val utente: StateFlow<Utente?> = _utente.asStateFlow()

    private fun inizia(turno: Turno, utente: Utente? = null) {
        turno.utente = utente
        corrente = turno
        _utente.value = utente
    }

    /** Ciò che il server ha appena detto di chi è dentro. Bloccante. */
    fun impara(mio: Turno, utente: Utente?): Unit = synchronized(serratura) {
        if (corrente !== mio || mio.utente == utente) return
        mio.utente = utente
        _utente.value = utente
        colDeposito { scriviUtente(utente?.let { FormatoJson.encodeToString(Utente.serializer(), it) }) }
    }

    private fun utenteSalvato(): Utente? = colDeposito {
        leggiUtente()?.let { FormatoJson.decodeFromString(Utente.serializer(), it) }
    }

    /** Bloccante. */
    fun leggiDeposito() = synchronized(serratura) {
        if (_stato.value == StatoSessione.DaLeggere) {
            var salvato = colDeposito { leggi() }
            val utente = if (salvato == null) null else utenteSalvato()
            // L'app si è fermata tra il segno e la fine della sessione.
            if (utente != null && eliminati.restano.value.any { it.famigliaId == utente.famigliaId }) {
                colDeposito { cancella() }
                salvato = null
            }
            if (salvato != null) inizia(Turno(apiDi, salvato), utente)
            _stato.value = if (salvato == null) StatoSessione.Assente(scaduta = false, eliminati.daDire) else StatoSessione.Aperta
        }
    }

    suspend fun accedi(idToken: String) {
        val sessione = esito { api.accediConGoogle(AccessoGoogle(idToken)) }
        synchronized(serratura) {
            inizia(Turno(apiDi, sessione.refreshToken, sessione.tokenAccesso))
            alCambio(null)
            colDeposito { cancella() } // Chi c'era prima non deve passare per chi entra.
            conserva(sessione.refreshToken)
            eliminati.detto()
            _stato.value = StatoSessione.Aperta
        }
    }

    /**
     * @param quale se non è più quello corrente non succede nulla.
     * @param eliminato il suo nucleo non c'è più: i dati si cancellano a partire da [NucleiEliminati].
     * @return il turno chiuso, per [congeda]. Nullo se non c'era niente da chiudere.
     */
    fun chiudi(scaduta: Boolean, quale: Turno, eliminato: Boolean = false): Turno? = synchronized(serratura) {
        val chiuso = corrente
        if (quale !== chiuso) return null
        if (eliminato) {
            chiuso.eliminato = true
            eliminati.segna(chiuso.utente) // Prima di tutto: se l'app si ferma qui, si riprende da questo.
        }
        inizia(Turno(apiDi))
        colDeposito { cancella() }
        if (eliminato) colDeposito { eliminaChiave() }
        _stato.value = StatoSessione.Assente(scaduta, eliminato)
        alCambio(chiuso.utente.takeIf { !scaduta })
        chiuso.takeIf { it.refresh != null }
    }

    /**
     * Chiude sul server una sessione già tolta da qui. Bloccante: se un rinnovo è in corso lo
     * aspetta, perché il token da revocare è quello che ne esce.
     */
    fun congeda(chiuso: Turno, esci: suspend (accesso: String, refresh: String) -> Int): Unit = synchronized(chiuso) {
        val refresh = chiuso.refresh ?: return
        runBlocking {
            val stato = chiuso.accesso?.let { esci(it, refresh) }
            if (stato == null || stato == 401) {
                val nuova = api.rinnovaSessione(RefreshToken(refresh)).body() ?: return@runBlocking
                val _ = esci(nuova.tokenAccesso, nuova.refreshToken)
            }
        }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val mio = chain.request().tag(Turno::class.java) ?: throw SessioneFinitaIO()
        richiediCorrente(mio)
        // Dopo un riavvio c'è solo il refresh token: si rinnova prima di una richiesta destinata al 401.
        val token = mio.accesso ?: rinnova(mio, rifiutato = null)
        return chain.proceed(chain.request().con(token))
    }

    override fun authenticate(route: Route?, response: Response): Request? {
        val mio = response.request.tag(Turno::class.java) ?: return null
        val rifiutato = response.request.header(AUTORIZZAZIONE)?.removePrefix(PREFISSO)
        if (famigliaEliminata(response.peekBody(BYTE_PROBLEMA).string())) {
            chiudi(scaduta = false, mio, eliminato = true)
            throw SessioneFinitaIO()
        }
        // Rifiutato anche appena rinnovato: insistere non serve.
        if (response.priorResponse != null && mio.accesso == rifiutato) {
            chiudi(scaduta = true, mio)
            throw SessioneFinitaIO()
        }
        return response.request.con(rinnova(mio, rifiutato))
    }

    private fun Request.con(token: String) = newBuilder().header(AUTORIZZAZIONE, PREFISSO + token).build()

    /** @param rifiutato il token di accesso che ha avuto un 401: se intanto è cambiato non serve rinnovare. */
    private fun rinnova(mio: Turno, rifiutato: String?): String = synchronized(mio) {
        richiediCorrente(mio)
        val refresh = mio.refresh ?: throw SessioneFinitaIO()
        mio.accesso?.let { if (it != rifiutato) return it }
        val risposta = try {
            runBlocking { api.rinnovaSessione(RefreshToken(refresh)) }
        } catch (e: IllegalArgumentException) {
            throw RispostaIllegibileIO(e) // Per esempio la pagina di accesso di un Wi-Fi pubblico.
        }
        val sessione = risposta.body()
        when {
            risposta.isSuccessful && sessione != null -> {
                val ruotato = sessione.refreshToken != refresh
                mio.refresh = sessione.refreshToken
                mio.accesso = sessione.tokenAccesso
                synchronized(serratura) {
                    richiediCorrente(mio)
                    if (ruotato) conserva(sessione.refreshToken)
                }
                sessione.tokenAccesso
            }
            // 400: il token salvato non ha nemmeno la forma giusta.
            risposta.code() == 401 || risposta.code() == 400 -> {
                val eliminato = famigliaEliminata(risposta.errorBody()?.string().orEmpty())
                chiudi(scaduta = !eliminato, mio, eliminato)
                throw SessioneFinitaIO()
            }
            else -> throw RinnovoNonRiuscitoIO(risposta.code())
        }
    }

    /** Ogni altro 401, anche di un membro rimosso, lascia sul telefono ciò che aspetta (F-ACQ-15). */
    private fun famigliaEliminata(problema: String) = try {
        FormatoJson.decodeFromString(Problema.serializer(), problema).codice == CodiceErrore.famiglia_eliminata
    } catch (_: IllegalArgumentException) {
        false
    }

    private fun richiediCorrente(mio: Turno) {
        if (corrente !== mio) throw SessioneFinitaIO()
    }

    /** Se il deposito è guasto la sessione vale fino alla chiusura dell'app; il token vecchio non serve più. */
    private fun conserva(refresh: String) {
        colDeposito { scrivi(refresh) } ?: colDeposito { cancella() }
    }

    /** I Keystore dei telefoni lanciano eccezioni di ogni tipo, che da un intercettore chiuderebbero l'app. */
    private fun <T> colDeposito(blocco: DepositoToken.() -> T): T? = try {
        deposito.blocco()
    } catch (_: Exception) {
        null
    }

    private companion object {
        const val AUTORIZZAZIONE = "Authorization"
        const val PREFISSO = "Bearer "
        const val BYTE_PROBLEMA = 64L * 1024
    }
}
