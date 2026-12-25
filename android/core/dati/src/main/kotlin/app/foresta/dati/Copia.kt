package app.foresta.dati

import app.foresta.contratto.models.Conteggi
import app.foresta.contratto.models.Famiglia
import app.foresta.contratto.models.Io
import java.time.Instant
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable

/** Le ultime risposte del server, di chi le ha lette. */
@Serializable
internal class Salvato<T>(val utente: Utente, val lettoAlle: Long, val dati: T) {
    val istante: Instant get() = Instant.ofEpochMilli(lettoAlle)
}

@Serializable
internal class CasaSalvata(val io: Io, val famiglia: Famiglia, val conteggi: Conteggi?)

/**
 * F-HOM-04: ciò che serve ad aprire l'app senza rete. Vale solo per chi l'ha letto, nello stesso nucleo, e
 * sparisce quando la sessione finisce. Chiamate bloccanti; se il telefono è guasto è come se non ci fosse.
 *
 * @param corrente il turno di adesso: chi finisce di leggere dopo l'uscita non lascia nulla.
 */
internal class Copia(private val deposito: DepositoBozze?, private val corrente: () -> Turno) {
    private val serratura = Any()

    fun <T> leggi(mio: Turno, nome: String, tipo: KSerializer<T>): Salvato<T>? = try {
        synchronized(serratura) { deposito?.leggi(nome) }
            ?.let { FormatoJson.decodeFromString(Salvato.serializer(tipo), it) }
            ?.takeIf { it.utente == mio.utente }
    } catch (_: IllegalArgumentException) {
        null // Scritta da una versione diversa dell'app.
    }

    fun <T> scrivi(mio: Turno, nome: String, tipo: KSerializer<T>, dati: T, lettoAlle: Instant) {
        val utente = mio.utente ?: return
        val testo = FormatoJson.encodeToString(Salvato.serializer(tipo), Salvato(utente, lettoAlle.toEpochMilli(), dati))
        synchronized(serratura) { if (corrente() === mio) deposito?.scrivi(nome, testo) }
    }

    /** Di più persone: ogni parte dice di chi è, e chi la legge guarda solo la propria. */
    fun <T> leggiDiTutti(nome: String, tipo: KSerializer<T>): T? = try {
        synchronized(serratura) { deposito?.leggi(nome) }?.let { FormatoJson.decodeFromString(tipo, it) }
    } catch (_: IllegalArgumentException) {
        null
    }

    /** @param dati nulli se non c'è più niente di nessuno. */
    fun <T> scriviDiTutti(nome: String, tipo: KSerializer<T>, dati: T?): Unit = synchronized(serratura) {
        if (dati == null) deposito?.cancella(nome) else deposito?.scrivi(nome, FormatoJson.encodeToString(tipo, dati))
    }

    /** Tranne [CODA_LISTE]: ciò che non è partito aspetta che chi l'ha fatto rientri. */
    fun cancella() = synchronized(serratura) { listOf(CASA, BRIEFING, LISTE).forEach { deposito?.cancella(it) } }

    companion object {
        const val CASA = "casa"
        const val BRIEFING = "briefing"
        const val LISTE = "liste"

        /** Le modifiche alle liste non ancora inviate: un documento a parte, così una spunta non riscrive tutto. */
        const val CODA_LISTE = "coda-liste"
    }
}
