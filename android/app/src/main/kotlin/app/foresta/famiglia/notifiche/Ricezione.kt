package app.foresta.famiglia.notifiche

import android.content.Context
import androidx.core.content.edit
import app.foresta.contratto.models.CodiceErrore
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Foresta
import app.foresta.dati.StatoSessione
import app.foresta.dati.Turno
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

    /** Per quale sessione, e per chi, questo processo ha già registrato il telefono: a ogni avvio dell'app basta (Firebase). */
    private var fatto: Pair<Turno, String>? = null
    private val unaAllaVolta = Mutex()

    private val io get() = foresta.lettura.value.dati?.io?.membroId

    /** @param aperture cambia quando l'app torna davanti: le notifiche possono essere state accese o spente. */
    fun osserva(ambito: CoroutineScope, aperture: Flow<Int>) {
        // Contengono i titoli di chi c'era prima: si tolgono subito, senza aspettare una registrazione in corso.
        ambito.launch { foresta.statoSessione.collect { if (it is StatoSessione.Assente) notifiche.togliTutte() } }
        ambito.launch {
            combine(foresta.statoSessione, foresta.lettura, aperture) { sessione, _, volte -> Quando(sessione, foresta.turno, io, volte) }
                .distinctUntilChanged()
                .collect {
                    when {
                        it.sessione is StatoSessione.Assente -> congeda()
                        // Se nessuno ha aperto l'app l'ha svegliata Android, magari per un messaggio: è già registrata.
                        it.sessione == StatoSessione.Aperta && it.volte > 0 -> allinea()
                    }
                }
        }
    }

    /** @param turno chi esce e rientra subito è un'altra sessione, anche se l'uscita non si fa in tempo a vederla. */
    private data class Quando(val sessione: StatoSessione, val turno: Turno, val membroId: String?, val volte: Int)

    private suspend fun allinea() = unaAllaVolta.withLock {
        val membroId = io ?: return@withLock
        val accese = notifiche.accese()
        if (accese && fatto != Pair(foresta.turno, membroId)) {
            postino.iscrivi()
        } else if (!accese && iscritto != null) {
            // Messaggi che non si vedono farebbero perdere la priorità a quelli dopo (Firebase).
            try {
                foresta.avvisi.togli(foresta.turno, dispositivoId)
                fatto = null
                if (postino.disiscrivi()) iscritto = null
            } catch (_: ErroreForesta) {
                // Si riprova alla prossima apertura.
            }
        }
    }

    /**
     * Il server elimina il telefono con la sessione, se chi esce ha la rete. Senza, i messaggi continuano ad
     * arrivare, e non si mostrano: si riprova a ogni apertura e a ogni messaggio, finché la disiscrizione riesce.
     */
    private suspend fun congeda() = unaAllaVolta.withLock {
        // Aspettando può essere entrato qualcuno: il telefono adesso è suo.
        if (iscritto == null || foresta.statoSessione.value !is StatoSessione.Assente) return@withLock
        if (postino.disiscrivi()) iscritto = null
    }

    /** Se l'app l'ha svegliata Android, la sessione e chi è dentro possono non essere ancora letti. */
    private suspend fun riprendi() {
        foresta.avvia()
        if (io == null) foresta.aggiorna() // La copia sul telefono può mancare.
    }

    /** Firebase ha dato l'identificativo, o l'ha cambiato: può succedere anche ad app chiusa. */
    suspend fun registra(fid: String) {
        riprendi()
        unaAllaVolta.withLock { registraOra(fid) }
    }

    private suspend fun registraOra(fid: String) {
        val mio = foresta.turno
        val membroId = io ?: return
        if (!notifiche.accese()) return
        iscritto = membroId // Prima: se la risposta si perde, il server può averlo già.
        try {
            foresta.avvisi.registra(mio, dispositivoId, fid)
            fatto = Pair(mio, membroId)
        } catch (_: ErroreForesta) {
            // Si riprova alla prossima apertura.
        }
    }

    /** Non fallisce: se i dettagli non arrivano in tempo resta un testo generico (SPEC 10). */
    suspend fun ricevi(messaggio: Messaggio) {
        riprendi()
        if (foresta.statoSessione.value is StatoSessione.Assente) return congeda()
        val mio = foresta.turno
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
