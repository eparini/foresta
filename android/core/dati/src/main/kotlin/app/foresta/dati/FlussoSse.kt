package app.foresta.dati

import java.io.EOFException
import java.io.IOException
import okio.BufferedSource

/** @property nome quello di `event:`; senza, lo standard dice "message". */
internal class EventoSse(val nome: String, val dati: String)

/**
 * Legge gli eventi di `text/event-stream` man mano che arrivano. Si decodifica solo una riga intera,
 * quindi non importa dove la rete ha spezzato i byte. Lo standard ammette anche il solo CR come fine
 * riga: il nostro server non lo usa e qui non si riconosce.
 */
internal class FlussoSse(private val fonte: BufferedSource, private val massimoEvento: Long = 256L * 1024, massimo: Long = 4L * 1024 * 1024) {
    private var restanti = massimo
    private var inizio = true

    /** Bloccante. Nullo se il flusso è finito: un evento rimasto a metà si scarta, come vuole lo standard. */
    fun prossimo(): EventoSse? {
        var nome = "message"
        val dati = StringBuilder()
        var righe = 0
        while (true) {
            val riga = riga() ?: return null
            if (riga.isEmpty()) {
                if (righe > 0) return EventoSse(nome, dati.toString())
                nome = "message"
                continue
            }
            val campo = riga.substringBefore(':') // Vuoto per i commenti.
            val valore = riga.substringAfter(':', "").removePrefix(" ")
            when (campo) {
                "event" -> nome = valore
                "data" -> {
                    if (righe++ > 0) dati.append('\n')
                    dati.append(valore)
                    if (dati.length > massimoEvento) throw IOException("Evento troppo lungo")
                }
            }
        }
    }

    private fun riga(): String? {
        if (fonte.exhausted()) return null
        val limite = minOf(massimoEvento, restanti)
        val fine = fonte.indexOf('\n'.code.toByte(), 0, limite + 1)
        if (fine < 0) {
            if (fonte.request(limite + 1)) throw IOException("Risposta troppo lunga")
            return null
        }
        restanti -= fine + 1
        if (restanti < 0) throw IOException("Risposta troppo lunga")
        val riga = try {
            fonte.readUtf8LineStrict(limite + 1)
        } catch (e: EOFException) {
            throw IOException(e)
        }
        return if (inizio) riga.removePrefix("\uFEFF").also { inizio = false } else riga
    }
}
