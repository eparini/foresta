package app.foresta.famiglia.contenuti

import app.foresta.dati.DepositoBozze
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Ogni bozza è di una persona: una di un tipo nuovo va aggiunta qui, o resterebbe quando la sua famiglia è eliminata. */
enum class TipoBozza(private val prefisso: String) {
    CHAT("chat"),
    TESTO_CHAT("chat-testo"),
    CORREGGI("correggi"),
    NOTA("nota"),
    ;

    fun di(utenteId: String) = "$prefisso-$utenteId"
}

/** Le bozze di chi sta usando l'app. Letture e scritture passano una alla volta, nell'ordine in cui sono chieste. */
class Bozze(private val deposito: DepositoBozze, private val ambito: CoroutineScope) {
    private val turno = Mutex()

    /** Di chi non deve scriverne altre: le schermate si chiudono dopo la sessione, e salverebbero ancora. Con [turno]. */
    private var finito: String? = null

    suspend fun leggi(nome: String): String? = turno.withLock { withContext(Dispatchers.IO) { deposito.leggi(nome) } }

    /** Arriva in fondo anche se la schermata si chiude. Senza [testo] la bozza si cancella. */
    fun scrivi(nome: String, testo: String?): Job = ambito.launch {
        turno.withLock {
            if (testo != null && finito?.let { chi -> TipoBozza.entries.any { it.di(chi) == nome } } == true) return@withLock
            withContext(Dispatchers.IO) { if (testo == null) deposito.cancella(nome) else deposito.scrivi(nome, testo) }
        }
    }

    /** F-ESP-02: tutte quelle di [utenteId], e finché non accede qualcuno non ne scrive altre. */
    suspend fun elimina(utenteId: String) = turno.withLock {
        finito = utenteId
        withContext(Dispatchers.IO) {
            TipoBozza.entries.forEach { deposito.cancella(it.di(utenteId)) }
            deposito.eliminaChiave()
        }
    }

    suspend fun riapri() = turno.withLock { finito = null }
}
