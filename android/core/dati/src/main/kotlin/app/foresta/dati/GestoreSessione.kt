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

/**
 * Token di accesso solo in memoria, refresh token nel deposito cifrato. Aggiunge il primo a ogni
 * richiesta e su un 401 lo rinnova: chi arriva mentre un rinnovo è in corso ne aspetta l'esito e lo
 * riusa, perché ripresentare un refresh token già ruotato revoca la sessione.
 *
 * @param api client senza questo gestore: le sue chiamate non devono chiedere altri rinnovi.
 */
internal class GestoreSessione(
    private val api: AccessoApi,
    private val deposito: DepositoToken,
    private val allaChiusura: () -> Unit,
) : Interceptor, Authenticator {
    private val serratura = Any()
    private var tokenAccesso: String? = null
    private var refresh: String? = null

    private val _stato = MutableStateFlow<StatoSessione>(StatoSessione.DaLeggere)
    val stato: StateFlow<StatoSessione> = _stato.asStateFlow()

    /** Bloccante. */
    fun leggiDeposito() = synchronized(serratura) {
        if (_stato.value == StatoSessione.DaLeggere) {
            refresh = deposito.leggi()
            _stato.value = if (refresh == null) StatoSessione.Assente(scaduta = false) else StatoSessione.Aperta
        }
    }

    suspend fun accedi(idToken: String) {
        val sessione = chiama { api.accediConGoogle(AccessoGoogle(idToken)) }
        synchronized(serratura) {
            conserva(sessione)
            _stato.value = StatoSessione.Aperta
        }
    }

    fun refreshAttuale(): String? = synchronized(serratura) { refresh }

    fun chiudi(scaduta: Boolean) = synchronized(serratura) {
        tokenAccesso = null
        refresh = null
        deposito.cancella()
        _stato.value = StatoSessione.Assente(scaduta)
        allaChiusura()
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        // Dopo un riavvio c'è solo il refresh token: si rinnova prima di una richiesta destinata al 401.
        val token = synchronized(serratura) { tokenAccesso ?: rinnova() }
        return chain.proceed(chain.request().con(token))
    }

    override fun authenticate(route: Route?, response: Response): Request? {
        val usato = response.request.header(AUTORIZZAZIONE)?.removePrefix(PREFISSO) ?: return null
        val token = synchronized(serratura) {
            val attuale = tokenAccesso
            when {
                attuale != null && attuale != usato -> attuale
                // Rifiutato anche appena rinnovato: insistere non serve.
                response.priorResponse != null -> {
                    chiudi(scaduta = true)
                    throw SessioneFinitaIO()
                }
                else -> rinnova()
            }
        }
        return response.request.con(token)
    }

    private fun Request.con(token: String) = newBuilder().header(AUTORIZZAZIONE, PREFISSO + token).build()

    /** Da chiamare con [serratura]. */
    private fun rinnova(): String {
        val attuale = refresh ?: throw SessioneFinitaIO()
        val risposta = runBlocking { api.rinnovaSessione(RefreshToken(attuale)) }
        val sessione = risposta.body()
        return when {
            risposta.isSuccessful && sessione != null -> {
                conserva(sessione)
                sessione.tokenAccesso
            }
            // 400: il token salvato non ha nemmeno la forma giusta.
            risposta.code() == 401 || risposta.code() == 400 -> {
                chiudi(scaduta = true)
                throw SessioneFinitaIO()
            }
            else -> throw RinnovoNonRiuscitoIO(risposta.code())
        }
    }

    private fun conserva(sessione: Sessione) {
        if (sessione.refreshToken != refresh) deposito.scrivi(sessione.refreshToken)
        refresh = sessione.refreshToken
        tokenAccesso = sessione.tokenAccesso
    }

    private companion object {
        const val AUTORIZZAZIONE = "Authorization"
        const val PREFISSO = "Bearer "
    }
}
