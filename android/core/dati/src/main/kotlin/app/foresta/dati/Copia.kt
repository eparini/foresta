package app.foresta.dati

import app.foresta.contratto.models.Conteggi
import app.foresta.contratto.models.Famiglia
import app.foresta.contratto.models.Io
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable

/** Le ultime risposte del server, di chi le ha lette. */
@Serializable
internal class Salvato<T>(val utente: Utente, val lettoAlle: Long, val dati: T) {
    val istante: Instant get() = Instant.ofEpochMilli(lettoAlle)
}

/** Di un [Salvato] qualsiasi. */
@Serializable
private class Intestazione(val lettoAlle: Long)

@Serializable
internal class CasaSalvata(val io: Io, val famiglia: Famiglia, val conteggi: Conteggi?)

/**
 * Quale risposta del server: a parità di domanda la nuova prende il posto della vecchia. Il nome del file non dice la
 * domanda.
 */
internal class Risposta(tipo: Tipo, vararg domanda: Any?) {
    enum class Tipo(val inizio: String) { VOCI("v-"), CONTENUTI("c-") }

    val nome = tipo.inizio + MessageDigest.getInstance("SHA-256").digest(domanda.joinToString("|").toByteArray())
        .take(16).joinToString("") { "%02x".format(it) }
}

/** Nel contesto di una lettura: risponde la copia, e al server non si chiede nulla. */
internal class DallaCopia(val motivo: ErroreForesta) : AbstractCoroutineContextElement(DallaCopia) {
    /** Se la schermata unisce più risposte conta la più vecchia. */
    var alle: Instant? = null
        private set

    fun usata(istante: Instant) {
        alle = alle?.let { minOf(it, istante) } ?: istante
    }

    companion object : CoroutineContext.Key<DallaCopia>
}

/** Ciò che si vedeva l'ultima volta. */
class Ricordato<out T>(val dati: T, val alle: Instant)

/**
 * F-HOM-04, SPEC 11: ciò che serve ad aprire l'app senza rete, e le ultime risposte lette. Vale solo per chi le ha
 * lette, nello stesso nucleo, e sparisce quando la sessione finisce. Chiamate bloccanti; se il telefono è guasto è come
 * se non ci fosse.
 *
 * @param corrente il turno di adesso: chi finisce di leggere dopo l'uscita non lascia nulla.
 */
internal class Copia(private val deposito: DepositoBozze?, private val orologio: Clock, private val corrente: () -> Turno) {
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

    /** Una copia che non si apre si butta: si rileggerà dal server. */
    fun <T> leggi(mio: Turno, risposta: Risposta, tipo: KSerializer<T>): Salvato<T>? {
        val salvata = leggi(mio, risposta.nome, tipo)?.takeIf { it.istante >= orologio.instant() - DURATA }
        if (salvata == null) togli(mio, risposta)
        return salvata
    }

    /** Restano le risposte più nuove, finché ci stanno. */
    fun <T> scrivi(mio: Turno, risposta: Risposta, tipo: KSerializer<T>, dati: T, lettoAlle: Instant) {
        scrivi(mio, risposta.nome, tipo, dati, lettoAlle)
        val limite = (orologio.instant() - DURATA).toEpochMilli()
        synchronized(serratura) {
            var byte = 0L
            risposte().sortedByDescending { it.alle }.forEachIndexed { indice, scritta ->
                byte += scritta.byte
                if (scritta.alle < limite || byte > BYTE_MASSIMI || indice >= RISPOSTE_MASSIME) deposito?.cancella(scritta.nome)
            }
        }
    }

    fun togli(mio: Turno, risposta: Risposta) = synchronized(serratura) { if (corrente() === mio) deposito?.cancella(risposta.nome) }

    /**
     * Le risposte chieste prima di [quando] che nominano uno di questi [ids], o tutte quelle di questi tipi: possono
     * non essere più vere.
     *
     * @param briefing anche il briefing, che dice pure quante altre decisioni e voci ci sono.
     */
    fun dimentica(mio: Turno, quando: Instant, ids: Set<String>, tutte: Set<Risposta.Tipo>, briefing: Boolean) {
        fun sicura(scritta: Scritto) = if (scritta.nome == BRIEFING) briefing else tutte.any { scritta.nome.startsWith(it.inizio) }
        // Scritte prima, quindi chieste prima: non serve decifrarle. Insieme all'elenco, o potrebbero essere già altre.
        synchronized(serratura) {
            if (corrente() !== mio) return
            deposito?.elenco().orEmpty().filter { (it.eRisposta || it.nome == BRIEFING) && sicura(it) && it.alle <= quando.toEpochMilli() }
                .forEach { deposito?.cancella(it.nome) }
        }
        for (scritta in deposito?.elenco().orEmpty().filter { it.eRisposta || it.nome == BRIEFING }) synchronized(serratura) {
            if (corrente() !== mio) return
            val testo = deposito?.leggi(scritta.nome)
            val nominata = sicura(scritta) || ids.any { it in testo.orEmpty() }
            if (testo == null || nominata && chiesta(testo) <= quando.toEpochMilli()) deposito?.cancella(scritta.nome)
        }
    }

    private fun chiesta(testo: String) = try {
        FormatoJson.decodeFromString(Intestazione.serializer(), testo).lettoAlle
    } catch (_: IllegalArgumentException) {
        0
    }

    private val Scritto.eRisposta get() = Risposta.Tipo.entries.any { nome.startsWith(it.inizio) }

    private fun risposte() = deposito?.elenco().orEmpty().filter { it.eRisposta }

    fun cancella() = synchronized(serratura) {
        val altre = deposito?.elenco().orEmpty().map { it.nome }
        (listOf(CASA, BRIEFING, LISTE, ESPORTAZIONE) + altre).distinct().forEach { deposito?.cancella(it) }
    }

    /** Le copie sono solo di chi è dentro: senza nessuno la chiave non serve più. */
    fun eliminaChiave() = synchronized(serratura) { deposito?.eliminaChiave() }

    companion object {
        const val CASA = "casa"
        const val BRIEFING = "briefing"
        const val LISTE = "liste"
        const val ESPORTAZIONE = "esportazione"

        /** Delle risposte, già cifrate. */
        const val BYTE_MASSIMI = 10L * 1024 * 1024
        const val RISPOSTE_MASSIME = 300

        /** Quanto resta un contenuto nel cestino: dopo può non esserci più da nessuna parte. */
        val DURATA: Duration = Duration.ofDays(30)
    }
}
