package app.foresta.dati

import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Problema
import java.io.IOException
import java.time.Duration
import kotlinx.serialization.SerializationException
import retrofit2.Response

/** Ciò che può andare storto. I testi per le persone li sceglie l'interfaccia, da [codice]. */
sealed class ErroreForesta(causa: Throwable? = null) : Exception(null, causa) {
    open val codice: CodiceErrore? get() = null

    class ReteAssente(causa: IOException) : ErroreForesta(causa)

    /** Creazione di cui non si conosce l'esito, nemmeno dopo il secondo tentativo: può esserci oppure no. */
    class EsitoIncerto(causa: ErroreForesta) : ErroreForesta(causa)

    /** Il telefono non riesce a scrivere un file arrivato, o una modifica da mandare: di solito manca lo spazio. */
    class CopiaNonScritta(causa: IOException) : ErroreForesta(causa)

    /** Sul telefono ci sono modifiche alle liste che adesso non si aprono: aggiungerne altre le coprirebbe. */
    class ListeBloccate : ErroreForesta()

    /** Il rinnovo è stato rifiutato: l'app torna all'accesso da sola. */
    class SessioneFinita : ErroreForesta()

    /**
     * Risposta di errore dell'API.
     *
     * @property esistenteId il contenuto che c'è già, solo per `file_gia_presente`.
     * @property riprovaDopo quanto chiede di aspettare il server prima di ripetere, se lo dice.
     */
    class Rifiutato(
        val stato: Int,
        override val codice: CodiceErrore,
        val esistenteId: String? = null,
        val riprovaDopo: Duration? = null,
    ) : ErroreForesta()

    /** Risposta che non rispetta il contratto. */
    class Imprevisto(causa: Throwable) : ErroreForesta(causa)

    /** Di sicuro questa richiesta non ha cambiato nulla sul server. */
    internal val senzaEffetto: Boolean
        get() = when (this) {
            is ReteAssente -> cause is NonPartitaIO
            is Rifiutato -> stato < 500 && stato != 408 || codice == CodiceErrore.scritture_in_corso
            is SessioneFinita -> true
            is EsitoIncerto, is Imprevisto, is CopiaNonScritta, is ListeBloccate -> false
        }
}

/** Il server non ha guardato la chiave, e ripetere uguale può riuscire: di un tentativo di prima non dice nulla. */
internal val ErroreForesta.daRipetere: Boolean
    get() = this is ErroreForesta.Rifiutato && (stato == 429 || codice == CodiceErrore.scritture_in_corso)

/** L'errore che ha lasciato l'esito incerto, o questo. */
val ErroreForesta.radice: ErroreForesta get() = if (this is ErroreForesta.EsitoIncerto) cause as? ErroreForesta ?: this else this

// OkHttp lascia passare dagli intercettori solo le IOException.
internal class SessioneFinitaIO : IOException()

internal class NonPartitaIO(causa: IOException) : IOException(causa)

internal class RinnovoNonRiuscitoIO(val stato: Int) : IOException()

internal class RispostaIllegibileIO(causa: IllegalArgumentException) : IOException(causa)

/** Esegue una chiamata del client generato e traduce ogni esito negativo in [ErroreForesta]. */
internal suspend fun <T> esito(chiamata: suspend () -> Response<T>): T {
    val risposta = try {
        chiamata()
    } catch (_: SessioneFinitaIO) {
        throw ErroreForesta.SessioneFinita()
    } catch (e: RinnovoNonRiuscitoIO) {
        throw ErroreForesta.Rifiutato(e.stato, CodiceErrore.errore_interno)
    } catch (e: RispostaIllegibileIO) {
        throw ErroreForesta.Imprevisto(e)
    } catch (e: IOException) {
        throw ErroreForesta.ReteAssente(e)
    } catch (e: IllegalArgumentException) { // SerializationException ne è un caso.
        throw ErroreForesta.Imprevisto(e)
    }
    if (!risposta.isSuccessful) {
        val problema = problemaDi(risposta)
        throw ErroreForesta.Rifiutato(
            risposta.code(),
            problema?.codice ?: CodiceErrore.errore_interno,
            problema?.contenutoEsistenteId,
            risposta.headers()["Retry-After"]?.toLongOrNull()?.takeIf { it >= 0 }?.let(Duration::ofSeconds),
        )
    }
    @Suppress("UNCHECKED_CAST")
    return risposta.body() ?: Unit as T // 204: il contratto lo prevede solo dove T è Unit.
}

private fun problemaDi(risposta: Response<*>): Problema? = try {
    risposta.errorBody()?.use { FormatoJson.decodeFromString(Problema.serializer(), it.string()) }
} catch (_: SerializationException) {
    null // Per esempio la pagina di errore di un proxy.
} catch (_: IOException) {
    null
}
