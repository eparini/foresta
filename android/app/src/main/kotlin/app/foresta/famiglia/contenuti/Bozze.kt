package app.foresta.famiglia.contenuti

import app.foresta.dati.DepositoBozze
import app.foresta.dati.Foresta
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Il nome di una bozza dice di chi è e di quale famiglia: quando una famiglia è eliminata se ne vanno quelle di tutti
 * gli account passati da questo telefono (F-ESP-02). Una di un tipo nuovo va aggiunta qui.
 */
enum class TipoBozza(private val prefisso: String) {
    CHAT("chat"),
    TESTO_CHAT("chat-testo"),
    CORREGGI("correggi"),
    NOTA("nota"),
    ;

    fun di(utenteId: String, famigliaId: String) = "${vecchia(utenteId)}-$famigliaId"

    /** Quella di chi usa l'app. */
    fun di(foresta: Foresta): String {
        val dati = foresta.lettura.value.dati
        return di(dati?.io?.utenteId.orEmpty(), dati?.famiglia?.id.orEmpty())
    }

    /** Com'era prima che i nomi dicessero la famiglia. */
    internal fun vecchia(utenteId: String) = "$prefisso-$utenteId"
}

/** Le bozze di chi sta usando l'app. Letture e scritture passano una alla volta, nell'ordine in cui sono chieste. */
class Bozze(private val deposito: DepositoBozze, private val ambito: CoroutineScope) {
    private val turno = Mutex()

    /** Le schermate si chiudono dopo la sessione, e salverebbero ancora. Una famiglia eliminata non torna. Con [turno]. */
    private val eliminate = mutableSetOf<String>()

    /** Una bozza vecchia passa alla famiglia in cui il suo autore si trova adesso: l'ha scritta quella persona, e la rivede solo lei. */
    suspend fun leggi(nome: String): String? = turno.withLock {
        withContext(Dispatchers.IO) { deposito.leggi(nome) ?: deposito.leggi(vecchiaDi(nome)) }
    }

    /** Arriva in fondo anche se la schermata si chiude. Senza [testo] la bozza si cancella. */
    fun scrivi(nome: String, testo: String?): Job = ambito.launch {
        turno.withLock {
            if (testo != null && nome.substringAfterLast('-') in eliminate) return@withLock
            withContext(Dispatchers.IO) {
                if (testo == null) deposito.cancella(nome) else deposito.scrivi(nome, testo)
                // Se non c'è spazio la nuova non si scrive, e la vecchia è tutto ciò che resta.
                if (testo == null || deposito.leggi(nome) == testo) deposito.cancella(vecchiaDi(nome))
            }
        }
    }

    private fun vecchiaDi(nome: String) = nome.substringBeforeLast('-')

    /** Ciò che [utenteId] stava scrivendo nella chat, quando sceglie di uscire. */
    fun dimenticaTesto(utenteId: String): Job = ambito.launch {
        turno.withLock {
            val sue = TipoBozza.TESTO_CHAT.vecchia(utenteId)
            withContext(Dispatchers.IO) { cancella { it.startsWith(sue) } }
        }
    }

    /** F-ESP-02: quelle di tutti in [famigliaId], e le vecchie di [utenteId], che era dentro. Si può ripetere. */
    suspend fun elimina(famigliaId: String, utenteId: String) = turno.withLock {
        eliminate += famigliaId
        withContext(Dispatchers.IO) {
            val sue = TipoBozza.entries.map { it.vecchia(utenteId) }
            cancella { it.endsWith("-$famigliaId") || it in sue || it == SEGNO }
            deposito.eliminaChiave()
        }
    }

    /**
     * Se il suo autore non la riprende, una bozza resta al massimo quanto i file in attesa (F-ACQ-15), da quando è stata
     * scritta l'ultima volta. Anche una vecchia, che può essere di una famiglia che non c'è più.
     *
     * L'orologio del telefono può essere sbagliato, quando si scrive o adesso: ciò che sembra scaduto si segna, e si
     * elimina solo se lo sembra ancora a un avvio di almeno [RIPENSAMENTO] dopo.
     */
    suspend fun eliminaScadute(adesso: Instant) = turno.withLock {
        withContext(Dispatchers.IO) {
            fun scadute(quando: Instant) = deposito.elenco().filter { it.nome != SEGNO && it.alle < (quando - ATTESA_AUTORE).toEpochMilli() }
            if (scadute(adesso).isEmpty()) return@withContext deposito.cancella(SEGNO)
            val segnate = deposito.leggi(SEGNO)?.toLongOrNull()?.let(Instant::ofEpochMilli)
            if (segnate != null && segnate <= adesso) {
                if (segnate + RIPENSAMENTO > adesso) return@withContext
                scadute(segnate).forEach { deposito.cancella(it.nome) }
            }
            if (scadute(adesso).isEmpty()) deposito.cancella(SEGNO) else deposito.scrivi(SEGNO, adesso.toEpochMilli().toString())
        }
    }

    private fun cancella(quali: (String) -> Boolean) = deposito.elenco().map { it.nome }.filter(quali).forEach(deposito::cancella)

    private companion object {
        val ATTESA_AUTORE: Duration = Duration.ofDays(30)
        val RIPENSAMENTO: Duration = Duration.ofDays(1)

        /** Non è una bozza: dice da quando ce ne sono di scadute, e non di chi. */
        const val SEGNO = "scadute"
    }
}
