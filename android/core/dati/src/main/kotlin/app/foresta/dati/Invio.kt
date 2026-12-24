package app.foresta.dati

import java.io.IOException
import okhttp3.Interceptor

/**
 * Se una richiesta può essere arrivata al server. Il tipo di eccezione non basta: OkHttp ripete da
 * solo su un'altra connessione, e l'ultimo errore può nascondere un primo invio riuscito.
 */
internal class Invio {
    @Volatile
    private var partita = false

    companion object {
        /**
         * Dopo gli altri intercettori: un errore del rinnovo che precede la richiesta non passa di
         * qui. Quello di un rinnovo dopo un 401 sì, ma allora la richiesta era già partita.
         */
        val controlla = Interceptor { catena ->
            val invio = Invio()
            try {
                catena.proceed(catena.request().newBuilder().tag(Invio::class.java, invio).build())
            } catch (e: IOException) {
                throw if (invio.partita) e else NonPartitaIO(e)
            }
        }

        /** Intercettore di rete: OkHttp lo chiama solo a connessione aperta, subito prima di scrivere. */
        val segna = Interceptor { catena ->
            catena.request().tag(Invio::class.java)?.partita = true
            catena.proceed(catena.request())
        }
    }
}
