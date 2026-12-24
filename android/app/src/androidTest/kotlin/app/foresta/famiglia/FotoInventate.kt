package app.foresta.famiglia

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/** Immagini senza disegno: pochi byte per moltissimi pixel. Si generano qui per non tenerle nel repository. */

/** Trasparente. Un PNG interlacciato si legge solo tenendolo intero in memoria. @param vuoto senza i pixel. */
fun pngInterlacciato(largo: Int, alto: Int, vuoto: Boolean = false): ByteArray {
    val pixel = ByteArrayOutputStream()
    DeflaterOutputStream(pixel, Deflater(Deflater.BEST_SPEED), 65_536).use { flusso ->
        if (!vuoto) {
            PASSI.forEach { (x, y, ogniX, ogniY) ->
                val riga = ByteArray(1 + (largo - x + ogniX - 1) / ogniX * 4)
                repeat((alto - y + ogniY - 1) / ogniY) { flusso.write(riga) }
            }
        }
    }
    val intestazione = byte {
        writeInt(largo)
        writeInt(alto)
        write(byteArrayOf(8, 6, 0, 0, 1)) // 8 bit, RGBA, interlacciato.
    }
    return byte {
        write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        blocco("IHDR", intestazione)
        blocco("IDAT", pixel.toByteArray())
        blocco("IEND", ByteArray(0))
    }
}

/** Le sette passate di Adam7: da dove si parte e ogni quanto. */
private val PASSI = listOf(
    listOf(0, 0, 8, 8), listOf(4, 0, 8, 8), listOf(0, 4, 4, 8), listOf(2, 0, 4, 4), listOf(0, 2, 2, 4), listOf(1, 0, 2, 2), listOf(0, 1, 1, 2),
)

private fun DataOutputStream.blocco(tipo: String, dati: ByteArray) {
    val nome = tipo.encodeToByteArray()
    writeInt(dati.size)
    write(nome)
    write(dati)
    writeInt(CRC32().apply { update(nome) }.apply { update(dati) }.value.toInt())
}

/** Grigio uniforme, a colori: ogni quadrato di 8 pixel è uno zero di un bit (due se non è progressivo). @param vuoto senza i pixel. */
fun jpegGrigio(largo: Int, alto: Int, progressivo: Boolean, vuoto: Boolean = false) = byte {
    writeShort(0xFFD8)
    segmento(0xDB) { write(0); write(ByteArray(64) { 1 }) }
    segmento(if (progressivo) 0xC2 else 0xC0) {
        write(8)
        writeShort(alto)
        writeShort(largo)
        write(3)
        (1..3).forEach { write(byteArrayOf(it.toByte(), 0x11, 0)) }
    }
    // Una tabella per i valori medi e una per i dettagli, con un codice solo: "0" vuol dire zero.
    listOf(0x00, 0x10).forEach { tabella -> segmento(0xC4) { write(tabella); write(1); write(ByteArray(15)); write(0) } }
    segmento(0xDA) {
        write(3)
        (1..3).forEach { write(byteArrayOf(it.toByte(), 0)) }
        write(byteArrayOf(0, if (progressivo) 0 else 63, 0))
    }
    val quadrati = ((largo + 7) / 8).toLong() * ((alto + 7) / 8)
    if (!vuoto) write(ByteArray((quadrati * 3 * (if (progressivo) 1 else 2) / 8 + 1).toInt()))
    writeShort(0xFFD9)
}

/** Grigia, scritta dal telefono, con lo stesso riquadro ripetuto in [righe] e [colonne]. Nulla se non sa farlo. */
fun heic(largo: Int, alto: Int, righe: Int = 1, colonne: Int = 1): ByteArray? {
    val formato = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, largo, alto).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        setInteger(MediaFormat.KEY_BIT_RATE, 2_000_000)
        setInteger(MediaFormat.KEY_FRAME_RATE, 1)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 0)
    }
    val nome = MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(formato) ?: return null
    val file = File.createTempFile("foto", ".heic")
    val codec = MediaCodec.createByCodecName(nome)
    val scrittore = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_HEIF)
    try {
        codec.configure(formato, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val ingresso = codec.dequeueInputBuffer(5_000_000)
        codec.getInputImage(ingresso)!!.planes.forEach { piano -> while (piano.buffer.hasRemaining()) piano.buffer.put(128.toByte()) }
        codec.queueInputBuffer(ingresso, 0, largo * alto * 3 / 2, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        val info = MediaCodec.BufferInfo()
        var traccia = -1
        while (true) {
            val uscita = codec.dequeueOutputBuffer(info, 5_000_000)
            if (uscita == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val immagine = MediaFormat(codec.outputFormat).apply {
                    setString(MediaFormat.KEY_MIME, MediaFormat.MIMETYPE_IMAGE_ANDROID_HEIC)
                    setInteger(MediaFormat.KEY_WIDTH, largo * colonne)
                    setInteger(MediaFormat.KEY_HEIGHT, alto * righe)
                    if (righe * colonne > 1) {
                        setInteger(MediaFormat.KEY_TILE_WIDTH, largo)
                        setInteger(MediaFormat.KEY_TILE_HEIGHT, alto)
                        setInteger(MediaFormat.KEY_GRID_ROWS, righe)
                        setInteger(MediaFormat.KEY_GRID_COLUMNS, colonne)
                    }
                }
                traccia = scrittore.addTrack(immagine)
                scrittore.start()
            } else {
                check(uscita >= 0) { "Il telefono non ha scritto la foto: $uscita" }
                val dati = codec.getOutputBuffer(uscita)!!
                val configurazione = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                if (!configurazione && info.size > 0) {
                    val pezzo = MediaCodec.BufferInfo().apply { set(info.offset, info.size, 0, MediaCodec.BUFFER_FLAG_KEY_FRAME) }
                    repeat(righe * colonne) { scrittore.writeSampleData(traccia, dati, pezzo) }
                    break
                }
                codec.releaseOutputBuffer(uscita, false)
            }
        }
        scrittore.stop()
        return file.readBytes()
    } finally {
        scrittore.release()
        codec.release()
        file.delete()
    }
}

/** La stessa foto, con l'orientamento EXIF che le darebbe un telefono girato. */
fun jpegGirato(jpeg: ByteArray, orientamento: Int) = byte {
    write(jpeg, 0, 2)
    segmento(0xE1) {
        write("Exif\u0000\u0000MM".encodeToByteArray())
        writeShort(42)
        writeInt(8)
        writeShort(1)
        writeShort(0x0112)
        writeShort(3)
        writeInt(1)
        writeShort(orientamento)
        writeShort(0)
        writeInt(0)
    }
    write(jpeg, 2, jpeg.size - 2)
}

private fun DataOutputStream.segmento(tipo: Int, scrivi: DataOutputStream.() -> Unit) {
    val dati = byte(scrivi)
    writeShort(0xFF00 or tipo)
    writeShort(dati.size + 2)
    write(dati)
}

private fun byte(scrivi: DataOutputStream.() -> Unit) = ByteArrayOutputStream().also { DataOutputStream(it).scrivi() }.toByteArray()
