package app.foresta.famiglia

import app.foresta.famiglia.registrazione.Microfono
import java.io.File
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.yield

/** Non sente nulla, e il tempo passa solo quando lo dice la prova: vedi [passa]. */
class MicrofonoFinto : Microfono {
    private val colpi = MutableSharedFlow<Unit>(extraBufferCapacity = 64)

    /** Riparte dal looper, come dopo un'attesa vera: ciò che si lancia da qui si esegue subito. */
    override val battito = colpi.onEach { yield() }

    @Volatile
    var ora = 1_000L
    var spazio = Long.MAX_VALUE

    /** Falso se lo tiene un'altra app, o se Android lo nega. */
    var apribile = true

    /** C'è una telefonata. */
    @Volatile
    var zitto = false

    /** Falso se non è arrivato nessun suono. */
    var sente = true
    var forza = 0.5f

    /** Vero se ogni comando non riesce, senza che Android abbia detto nulla. */
    var rotto = false

    inner class Preso(val file: File, val guasto: () -> Unit) : Microfono.Presa {
        val fatto = mutableListOf<String>()
        override fun pausa() {
            fatto += "pausa"
            if (rotto) guasto()
        }
        override fun riprendi() {
            fatto += "riprendi"
            if (rotto) guasto()
        }
        override fun livello(): Float {
            if (rotto) guasto()
            return if (rotto) 0f else forza
        }
        override fun silenziato() = zitto
        override fun chiudi(): Boolean {
            fatto += "chiudi"
            return sente
        }
    }

    val presi = mutableListOf<Preso>()
    val ultimo get() = presi.last()

    fun passa(millisecondi: Long) {
        ora += millisecondi
        colpi.tryEmit(Unit)
    }

    override fun adesso() = ora
    override fun spazio(file: File) = spazio
    override fun apri(file: File, guasto: () -> Unit): Microfono.Presa? {
        if (!apribile) return null
        file.writeText(VOCE)
        return Preso(file, guasto).also { presi += it }
    }

    companion object {
        /** Quanto basta perché si riconosca come OGG. */
        const val VOCE = "OggS voce inventata"
    }
}
