package app.foresta.famiglia.contenuti

import app.foresta.dati.DepositoBozze
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Le bozze di chi sta usando l'app. Letture e scritture passano una alla volta, nell'ordine in cui sono chieste. */
class Bozze(private val deposito: DepositoBozze, private val ambito: CoroutineScope) {
    private val turno = Mutex()

    suspend fun leggi(nome: String): String? = turno.withLock { withContext(Dispatchers.IO) { deposito.leggi(nome) } }

    /** Arriva in fondo anche se la schermata si chiude. Senza [testo] la bozza si cancella. */
    fun scrivi(nome: String, testo: String?): Job = ambito.launch {
        turno.withLock {
            withContext(Dispatchers.IO) { if (testo == null) deposito.cancella(nome) else deposito.scrivi(nome, testo) }
        }
    }
}
