package app.foresta.dati

import app.foresta.contratto.models.Briefing
import app.foresta.contratto.models.Dispositivo
import app.foresta.contratto.models.Notifica
import java.time.Clock
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class BriefingLetto(val briefing: Briefing, val lettoAlle: Instant)

/** Il briefing di chi è dentro (F-HOM-01). L'ultimo resta sul telefono, cifrato (F-HOM-04). */
class Giornata internal constructor(private val foresta: Foresta, private val copia: Copia, private val orologio: Clock) {
    suspend fun salvato(mio: Turno): BriefingLetto? = withContext(Dispatchers.IO) {
        copia.leggi(mio, Copia.BRIEFING, Briefing.serializer())?.let { BriefingLetto(it.dati, it.istante) }
    }

    suspend fun leggi(mio: Turno): BriefingLetto {
        val versione = mio.versione
        val letto = BriefingLetto(foresta.leggiInSessione(mio) { home.leggiBriefing() }, orologio.instant())
        if (mio.versione == versione) { // Altrimenti può essere di prima di una modifica.
            withContext(Dispatchers.IO) { copia.scrivi(mio, Copia.BRIEFING, Briefing.serializer(), letto.briefing, letto.lettoAlle) }
        }
        return letto
    }
}

/** Le notifiche lato server: a quale telefono mandarle, e che cosa dicono (F-NOT-01…04). */
class Avvisi internal constructor(private val foresta: Foresta) {
    /** @param fid l'identificativo che Firebase dà a questa installazione. Non va mai nei log. */
    suspend fun registra(mio: Turno, dispositivoId: String, fid: String): Unit =
        foresta.leggiInSessione(mio) { notifiche.registraDispositivo(dispositivoId, Dispositivo(fid)) }

    suspend fun togli(mio: Turno, dispositivoId: String): Unit =
        foresta.leggiInSessione(mio) { notifiche.eliminaDispositivo(dispositivoId) }

    suspend fun leggi(mio: Turno, notificaId: String): Notifica = foresta.leggiInSessione(mio) { notifiche.leggiNotifica(notificaId) }
}
