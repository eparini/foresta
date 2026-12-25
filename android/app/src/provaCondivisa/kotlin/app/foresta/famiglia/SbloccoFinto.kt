package app.foresta.famiglia

import app.foresta.famiglia.blocco.EsitoSblocco
import app.foresta.famiglia.blocco.Sblocco

/** Al posto della finestra di Android, che risponde solo quando lo dice la prova. */
class SbloccoFinto(@Volatile override var serve: Boolean = true) : Sblocco {
    class Richiesta(val soloPin: Boolean, val rispondi: (EsitoSblocco) -> Unit) {
        var ritirata = false
    }

    val richieste = mutableListOf<Richiesta>()

    override fun chiedi(soloPin: Boolean, esito: (EsitoSblocco) -> Unit): () -> Unit {
        val richiesta = Richiesta(soloPin, esito).also { richieste += it }
        return { richiesta.ritirata = true }
    }

    fun rispondi(esito: EsitoSblocco = EsitoSblocco.RIUSCITO) = richieste.last().rispondi(esito)
}
