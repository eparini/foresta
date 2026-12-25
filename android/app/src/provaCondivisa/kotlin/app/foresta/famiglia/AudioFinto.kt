package app.foresta.famiglia

import app.foresta.dati.FileRemoto
import app.foresta.famiglia.audio.ApriAudio
import app.foresta.famiglia.audio.AscoltaLettore
import app.foresta.famiglia.audio.LettoreAudio
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Non suona nulla: che cosa succede lo decide la prova. Con [subito] è pronto appena aperto. */
class AudioFinto(private val subito: Int? = null) : ApriAudio {
    inner class Aperto(val file: FileRemoto, val ascolta: AscoltaLettore) : LettoreAudio {
        override var posizione = 0
        var suona = false
        var chiuso = false
        override fun suona(): Boolean {
            suona = !occupato
            return suona
        }
        override fun pausa() {
            suona = false
        }
        override fun vai(posizione: Int) {
            this.posizione = posizione
        }
        override fun chiudi() {
            chiuso = true
            suona = false
            file.close()
        }
    }

    val aperti = mutableListOf<Aperto>()
    val ultimo get() = aperti.last()

    /** C'è una telefonata. */
    var occupato = false

    override fun apri(file: FileRemoto, ascolta: AscoltaLettore): LettoreAudio =
        Aperto(file, ascolta).also { aperti += it }.also { if (subito != null) android.os.Handler(android.os.Looper.getMainLooper()).post { ascolta.pronto(subito) } }
}

/** Un WAV di [secondi], con un suono basso: lo riproduce qualunque telefono. */
fun suonoInventato(secondi: Int): ByteArray {
    val campioni = secondi * 8_000
    val dati = ByteBuffer.allocate(44 + campioni).order(ByteOrder.LITTLE_ENDIAN)
    dati.put("RIFF".toByteArray()).putInt(36 + campioni).put("WAVEfmt ".toByteArray()).putInt(16)
        .putShort(1).putShort(1).putInt(8_000).putInt(8_000).putShort(1).putShort(8).put("data".toByteArray()).putInt(campioni)
    repeat(campioni) { dati.put((128 + if (it / 20 % 2 == 0) 4 else -4).toByte()) }
    return dati.array()
}
