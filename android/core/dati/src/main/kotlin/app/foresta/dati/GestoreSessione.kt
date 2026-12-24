package app.foresta.dati

import app.foresta.contratto.apis.AccessoApi
import app.foresta.contratto.models.AccessoGoogle
import app.foresta.contratto.models.RefreshToken
import app.foresta.contratto.models.Sessione
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.Authenticator
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route

sealed interface StatoSessione {
    /** Il deposito non è ancora stato letto. */
    data object DaLeggere : StatoSessione
    data class Assente(val scaduta: Boolean) : StatoSessione
    data object Aperta : StatoSessione
}

/** I token di una sessione. Ogni richiesta resta legata ai suoi, anche se intanto è entrato qualcun altro. */
internal class Credenziali(@Volatile var refresh: String, @Volatile var accesso: String? = null)

/**
 * Token di accesso solo in memoria, refresh token nel deposito cifrato. Aggiunge il primo a ogni
 * richiesta e su un 401 lo rinnova: chi arriva mentre un rinnovo è in corso ne aspetta l'esito e lo
 * riusa, perché ripresentare un refresh token già ruotato revoca la sessione.
 *
 * Il rinnovo tiene fermo solo chi usa le stesse [Credenziali]; [serratura] non aspetta mai la rete,
 * così uscire è immediato.
 *
 * @param api client senza questo gestore: le sue chiamate non devono chiedere altri rinnovi.
 */
internal class GestoreSessione(
    private val api: AccessoApi,
    private val deposito: DepositoToken,
    private val allaChiusura: () -> Unit,
) : Interceptor, Authenticator {
    private val serratura = Any()
    private var corrente: Credenziali? = null

    private val _stato = MutableStateFlow<StatoSessione>(StatoSessione.DaLeggere)
    val stato: StateFlow<StatoSessione> = _stato.asStateFlow()

    /** Bloccante. */
    fun leggiDeposito() = synchronized(serratura) {
        if (_stato.value == StatoSessione.DaLeggere) {
            corrente = colDeposito { leggi() }?.let(::Credenziali)
            _stato.value = if (corrente == null) StatoSessione.Assente(scaduta = false) else StatoSessione.Aperta
        }
    }

    suspend fun accedi(idToken: String) {
        val sessione = chiama { api.accediConGoogle(AccessoGoogle(idToken)) }
        synchronized(serratura) {
            corrente = Credenziali(sessione.refreshToken, sessione.tokenAccesso)
            conserva(sessione.refreshToken)
            _stato.value = StatoSessione.Aperta
        }
    }

    /**
     * @param quali se non sono più quelle correnti non succede nulla.
     * @return le credenziali tolte, per [congeda].
     */
    fun chiudi(scaduta: Boolean, quali: Credenziali? = null): Credenziali? = synchronized(serratura) {
        val tolte = corrente
        if (quali != null && quali !== tolte) return null
        corrente = null
        colDeposito { cancella() }
        _stato.value = StatoSessione.Assente(scaduta)
        allaChiusura()
        tolte
    }

    fun correnti(): Credenziali? = synchronized(serratura) { corrente }

    /**
     * Chiude sul server una sessione già tolta da qui. Bloccante: se un rinnovo è in corso lo
     * aspetta, perché il token da revocare è quello che ne esce.
     */
    fun congeda(tolte: Credenziali, esci: suspend (accesso: String, refresh: String) -> Int) = synchronized(tolte) {
        runBlocking {
            val stato = tolte.accesso?.let { esci(it, tolte.refresh) }
            if (stato == null || stato == 401) {
                val nuova = api.rinnovaSessione(RefreshToken(tolte.refresh)).body() ?: return@runBlocking
                val _ = esci(nuova.tokenAccesso, nuova.refreshToken)
            }
        }
    }

    /**
     * Lega [richiesta] alla sessione di adesso. Va fatto appena la si chiede: quando OkHttp la fa partire,
     * su un altro thread, può essere già entrato qualcun altro.
     */
    fun lega(richiesta: Request): Request =
        richiesta.newBuilder().tag(Credenziali::class.java, correnti() ?: throw SessioneFinitaIO()).build()

    override fun intercept(chain: Interceptor.Chain): Response {
        val mie = chain.request().tag(Credenziali::class.java) ?: throw SessioneFinitaIO()
        richiediCorrenti(mie)
        // Dopo un riavvio c'è solo il refresh token: si rinnova prima di una richiesta destinata al 401.
        val token = mie.accesso ?: rinnova(mie, rifiutato = null)
        return chain.proceed(chain.request().con(token))
    }

    override fun authenticate(route: Route?, response: Response): Request? {
        val mie = response.request.tag(Credenziali::class.java) ?: return null
        val rifiutato = response.request.header(AUTORIZZAZIONE)?.removePrefix(PREFISSO)
        // Rifiutato anche appena rinnovato: insistere non serve.
        if (response.priorResponse != null && mie.accesso == rifiutato) {
            chiudi(scaduta = true, mie)
            throw SessioneFinitaIO()
        }
        return response.request.con(rinnova(mie, rifiutato))
    }

    private fun Request.con(token: String) = newBuilder().header(AUTORIZZAZIONE, PREFISSO + token).build()

    /** @param rifiutato il token di accesso che ha avuto un 401: se intanto è cambiato non serve rinnovare. */
    private fun rinnova(mie: Credenziali, rifiutato: String?): String = synchronized(mie) {
        richiediCorrenti(mie)
        mie.accesso?.let { if (it != rifiutato) return it }
        val risposta = try {
            runBlocking { api.rinnovaSessione(RefreshToken(mie.refresh)) }
        } catch (e: IllegalArgumentException) {
            throw RispostaIllegibileIO(e) // Per esempio la pagina di accesso di un Wi-Fi pubblico.
        }
        val sessione = risposta.body()
        when {
            risposta.isSuccessful && sessione != null -> {
                val ruotato = sessione.refreshToken != mie.refresh
                mie.refresh = sessione.refreshToken
                mie.accesso = sessione.tokenAccesso
                synchronized(serratura) {
                    richiediCorrenti(mie)
                    if (ruotato) conserva(sessione.refreshToken)
                }
                sessione.tokenAccesso
            }
            // 400: il token salvato non ha nemmeno la forma giusta.
            risposta.code() == 401 || risposta.code() == 400 -> {
                chiudi(scaduta = true, mie)
                throw SessioneFinitaIO()
            }
            else -> throw RinnovoNonRiuscitoIO(risposta.code())
        }
    }

    private fun richiediCorrenti(mie: Credenziali) {
        if (correnti() !== mie) throw SessioneFinitaIO()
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
    }
}
