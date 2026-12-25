package app.foresta.famiglia.notifiche

import android.content.Context
import androidx.core.content.edit
import app.foresta.contratto.models.CodiceErrore
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Foresta
import app.foresta.dati.StatoSessione
import app.foresta.dati.nuovoUlid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** Ciò che porta Firebase: nessun titolo, nome o importo (SPEC 10). */
class Messaggio(val tipo: TipoAvviso, val notificaId: String, val membroId: String) {
    companion object {
        /** Nullo se non è un messaggio di Foresta, o se è di un tipo che questa app non conosce. */
        fun da(dati: Map<String, String?>): Messaggio? {
            val tipo = TipoAvviso.entries.find { it.name.lowercase() == dati["tipo"] } ?: return null
            return Messaggio(tipo, dati["notificaId"]?.takeIf(::ulid) ?: return null, dati["membroId"]?.takeIf(::ulid) ?: return null)
        }

        private fun ulid(testo: String) = testo.length == 26 && testo.all { it in '0'..'9' || it in 'A'..'Z' }
    }
}

/** Registra il telefono per chi è dentro, e trasforma i messaggi in notifiche (F-NOT-01…04). */
class Ricezione(
    contesto: Context,
    private val foresta: Foresta,
    private val postino: Postino,
    private val notifiche: NotificheFamiglia,
    /** Il server può impiegare 10 secondi ad avviarsi (SPEC 12). */
    private val attesa: Long = 20_000,
) {
    private val preferenze = contesto.getSharedPreferences("notifiche", Context.MODE_PRIVATE)

    /** Creato alla prima apertura, e non dice nulla di chi lo usa. */
    private val dispositivoId: String
        get() = preferenze.getString(DISPOSITIVO, null) ?: nuovoUlid().also { preferenze.edit { putString(DISPOSITIVO, it) } }

    /** Di chi sono le notifiche che arrivano qui. Resta dopo un riavvio, per sapere che cosa togliere. */
    private var iscritto: String?
        get() = preferenze.getString(ISCRITTO, null)
        set(membroId) = preferenze.edit { putString(ISCRITTO, membroId) }

    /** Per chi questo processo ha già registrato il telefono: farlo a ogni apertura dell'app basta (Firebase). */
    @Volatile
    private var fatto: String? = null
    private val unaAllaVolta = Mutex()

    private val io get() = foresta.lettura.value.dati?.io?.membroId

    /** @param aperture cambia quando l'app torna davanti: le notifiche possono essere state accese o spente. */
    fun osserva(ambito: CoroutineScope, aperture: Flow<Int>) = ambito.launch {
        combine(foresta.statoSessione, foresta.lettura, aperture) { sessione, lettura, volte -> Triple(sessione, lettura.dati?.io?.membroId, volte) }
            .distinctUntilChanged()
            .collect { (sessione, membroId, volte) ->
                when {
                    sessione is StatoSessione.Assente -> congeda()
                    // Se nessuno ha aperto l'app l'ha svegliata Android, magari per un messaggio: è già registrata.
                    sessione == StatoSessione.Aperta && membroId != null && volte > 0 -> allinea(membroId)
                }
            }
    }

    private suspend fun allinea(membroId: String) = unaAllaVolta.withLock {
        val accese = notifiche.accese()
        if (accese && fatto != membroId) {
            postino.iscrivi()
        } else if (!accese && iscritto != null) {
            // Messaggi che non si vedono farebbero perdere la priorità a quelli dopo (Firebase).
            try {
                foresta.avvisi.togli(foresta.turno, dispositivoId)
                postino.disiscrivi()
                iscritto = null
                fatto = null
            } catch (_: ErroreForesta) {
                // Si riprova alla prossima apertura.
            }
        }
    }

    /** Il server elimina il telefono con la sessione; se è uscito senza rete, se ne accorge perché qui non arriva più nulla. */
    private fun congeda() {
        fatto = null
        notifiche.togliTutte() // Contengono i titoli di chi c'era prima.
        if (iscritto == null) return
        postino.disiscrivi()
        iscritto = null
    }

    /** Firebase ha dato l'identificativo, o l'ha cambiato. */
    suspend fun registra(fid: String) = unaAllaVolta.withLock {
        val mio = foresta.turno
        val membroId = io ?: return@withLock
        iscritto = membroId // Prima: se la risposta si perde, il server può averlo già.
        try {
            foresta.avvisi.registra(mio, dispositivoId, fid)
            fatto = membroId
        } catch (_: ErroreForesta) {
            // Si riprova alla prossima apertura.
        }
    }

    /** Non fallisce: se i dettagli non arrivano in tempo resta un testo generico (SPEC 10). */
    suspend fun ricevi(messaggio: Messaggio) {
        foresta.avvia()
        val mio = foresta.turno
        if (io == null) foresta.aggiorna() // La copia sul telefono può mancare.
        if (foresta.statoSessione.value != StatoSessione.Aperta || io != messaggio.membroId) return
        val dettagli = try {
            withTimeoutOrNull(attesa) { foresta.avvisi.leggi(mio, messaggio.notificaId) }
        } catch (e: ErroreForesta) {
            if (e is ErroreForesta.SessioneFinita || e.codice == CodiceErrore.non_trovato) return
            null
        }
        // Mentre si aspettava può essere uscito, ed entrato qualcun altro.
        if (foresta.turno === mio) notifiche.mostra(messaggio, dettagli)
    }

    private companion object {
        const val DISPOSITIVO = "dispositivo"
        const val ISCRITTO = "iscritto"
    }
}
