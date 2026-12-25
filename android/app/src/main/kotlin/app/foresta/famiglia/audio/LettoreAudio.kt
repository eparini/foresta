package app.foresta.famiglia.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaDataSource
import android.media.MediaPlayer
import androidx.core.content.ContextCompat
import app.foresta.dati.ErroreForesta
import app.foresta.dati.FileRemoto
import java.io.IOException
import kotlin.concurrent.thread

/** Un audio aperto. Si usa dal thread principale. */
interface LettoreAudio {
    /** In millesimi di secondo. */
    val posizione: Int

    /** @return falso se il telefono non lo permette adesso, per esempio durante una telefonata. */
    fun suona(): Boolean
    fun pausa()
    fun vai(posizione: Int)
    fun chiudi()
}

/** Che cosa succede a un [LettoreAudio]. Arriva sul thread principale. */
interface AscoltaLettore {
    fun pronto(durata: Int)

    /** Arrivato in fondo, o rimasto senza dati: lo dice `FileRemoto.guasto`. */
    fun finito()
    fun guasto()

    /** Suona un'altra app, o sono state tolte le cuffie. */
    fun interrotto()
}

fun interface ApriAudio {
    /** Prepara [file] senza farlo suonare. Il lettore lo chiude quando si chiude lui. */
    fun apri(file: FileRemoto, ascolta: AscoltaLettore): LettoreAudio
}

/** Riceve i byte, non l'indirizzo firmato: `MediaPlayer` lo scriverebbe nei log del telefono, e non saprebbe rinnovarlo. */
class AudioSulTelefono(private val contesto: Context) : ApriAudio {
    override fun apri(file: FileRemoto, ascolta: AscoltaLettore): LettoreAudio = LettoreSulTelefono(contesto, file, ascolta)
}

private class LettoreSulTelefono(private val contesto: Context, private val file: FileRemoto, private val ascolta: AscoltaLettore) : LettoreAudio {
    private val gestore = contesto.getSystemService(AudioManager::class.java)
    private val parlato = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private var chiuso = false

    /** Abbassare il volume di una voce la rende incomprensibile: ci si ferma. Quando l'altra app finisce decide la persona. */
    private val richiesta = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(parlato).setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener { if (it < 0 && !chiuso) ascolta.interrotto() }.build()

    private val cuffieTolte = object : BroadcastReceiver() {
        override fun onReceive(contesto: Context, intento: Intent) = ascolta.interrotto()
    }
    private var suona = false

    private val lettore = MediaPlayer().apply {
        setAudioAttributes(parlato)
        setOnPreparedListener { if (!chiuso) ascolta.pronto(it.duration.coerceAtLeast(0)) }
        setOnCompletionListener { if (!chiuso) ascolta.finito() }
        setOnErrorListener { _, _, _ -> true.also { if (!chiuso) ascolta.guasto() } }
        setDataSource(object : MediaDataSource() {
            override fun getSize() = file.byte
            override fun readAt(posizione: Long, dati: ByteArray, da: Int, quanti: Int): Int = try {
                if (quanti == 0) 0 else file.leggi(posizione, dati, da, quanti)
            } catch (e: ErroreForesta) {
                throw IOException(e)
            }
            override fun close() = file.close()
        })
        prepareAsync()
    }

    override val posizione get() = lettore.currentPosition

    override fun suona(): Boolean {
        if (gestore.requestAudioFocus(richiesta) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        if (!suona) {
            ContextCompat.registerReceiver(contesto, cuffieTolte, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        suona = true
        lettore.start()
        return true
    }

    override fun pausa() {
        if (lettore.isPlaying) lettore.pause()
        lascia()
    }

    private fun lascia() {
        if (!suona) return
        suona = false
        contesto.unregisterReceiver(cuffieTolte)
        gestore.abandonAudioFocusRequest(richiesta)
    }

    override fun vai(posizione: Int) = lettore.seekTo(posizione.toLong(), MediaPlayer.SEEK_CLOSEST)

    override fun chiudi() {
        chiuso = true
        lascia()
        file.close()
        // Aspetta la lettura in corso, che può essere ferma sulla rete.
        thread(name = "chiudi-audio") { lettore.release() }
    }
}
