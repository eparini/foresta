package app.foresta.dati

import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Esportazione
import java.io.IOException
import java.io.InputStream
import java.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.serializer
import okhttp3.OkHttpClient
import okhttp3.Request

/** F-ESP-01. L'API non le elenca: l'ultima chiesta da qui si ricorda sul telefono, finché dura la sessione. */
class Esportazioni internal constructor(
    private val foresta: Foresta,
    private val copia: Copia,
    private val client: OkHttpClient,
    private val orologio: Clock,
) {
    /** Anche se il telefono non riesce a scriverlo: vale finché l'app è aperta. */
    @Volatile
    private var chiesta: Pair<Turno, String>? = null

    /** @param chiave la stessa se si ripete. Se una è già in preparazione il server dà quella. */
    suspend fun crea(mio: Turno, chiave: String): Esportazione =
        foresta.crea(mio) { esportazioni.creaEsportazione(chiave) }.also { nuova ->
            foresta.richiedi(mio)
            chiesta = mio to nuova.id
            withContext(Dispatchers.IO) { copia.scrivi(mio, Copia.ESPORTAZIONE, String.serializer(), nuova.id, orologio.instant()) }
        }

    /** Com'è adesso l'ultima chiesta. Nullo se non ce n'è una, o se il server non la conosce più. */
    suspend fun ultima(mio: Turno): Esportazione? {
        val id = chiesta?.takeIf { it.first === mio }?.second
            ?: withContext(Dispatchers.IO) { copia.leggi(mio, Copia.ESPORTAZIONE, String.serializer()) }?.dati
            ?: return null
        return try {
            leggi(mio, id)
        } catch (e: ErroreForesta.Rifiutato) {
            if (e.codice != CodiceErrore.non_trovato) throw e
            null
        }
    }

    private suspend fun leggi(mio: Turno, id: String): Esportazione = foresta.leggiInSessione(mio) { esportazioni.leggiEsportazione(id) }

    /**
     * L'indirizzo firmato vale pochi minuti: se ne chiede uno ogni volta e non esce da qui.
     *
     * @param leggi riceve i dati un pezzo alla volta: possono essere molti.
     */
    suspend fun <T> scarica(mio: Turno, id: String, leggi: (InputStream) -> T): T {
        val indirizzo = leggi(mio, id).download?.url ?: throw ErroreForesta.Rifiutato(404, CodiceErrore.non_trovato)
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
}
