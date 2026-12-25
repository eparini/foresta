package app.foresta.famiglia.registrazione

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.Build
import android.os.StatFs
import android.os.SystemClock
import java.io.File
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** F-ACQ-06. Dietro un'interfaccia perché nelle prove non c'è un microfono, né si aspetta un'ora. */
interface Microfono {
    /** Un colpo ogni volta che c'è da guardare come va: tempo, voce, spazio. */
    val battito: Flow<Unit>

    /** Millisecondi che vanno solo avanti, anche a schermo spento o se si cambia l'ora. */
    fun adesso(): Long

    /** Quanti byte restano sul telefono per [file]. */
    fun spazio(file: File): Long

    /**
     * Comincia a registrare in [file].
     *
     * @param guasto se si ferma da solo, anche durante un comando a [Presa]: quello che c'era resta nel file.
     * @return nullo se il microfono non si apre. Può restare un file vuoto.
     */
    fun apri(file: File, guasto: () -> Unit): Presa?

    interface Presa {
        fun pausa()
        fun riprendi()

        /** Quanto è forte la voce, da 0 a 1, dall'ultima volta che si è chiesto. */
        fun livello(): Float

        /** Vero se Android dà silenzio, perché il microfono è di una telefonata o di un'altra app. */
        fun silenziato(): Boolean

        /** Finisce il file e lascia il microfono. @return falso se non c'è dentro nulla da ascoltare. */
        fun chiudi(): Boolean
    }
}

/** OGG con Opus, mono: è tra i formati della trascrizione, e un'ora pesa circa 15 MB. */
class MicrofonoDelTelefono(private val contesto: Context) : Microfono {
    override val battito: Flow<Unit> = flow {
        while (true) {
            delay(BATTITO)
            emit(Unit)
        }
    }

    override fun adesso() = SystemClock.elapsedRealtime()

    override fun spazio(file: File) = StatFs(file.parent).availableBytes

    override fun apri(file: File, guasto: () -> Unit): Microfono.Presa? {
        val registratore = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(contesto)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        return try {
            registratore.setAudioSource(MediaRecorder.AudioSource.MIC)
            registratore.setOutputFormat(MediaRecorder.OutputFormat.OGG)
            registratore.setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
            registratore.setAudioChannels(1)
            registratore.setAudioSamplingRate(CAMPIONI)
            registratore.setAudioEncodingBitRate(BIT)
            registratore.setOutputFile(file)
            registratore.setOnErrorListener { _, _, _ -> guasto() }
            registratore.prepare()
            registratore.start()
            Aperto(registratore, guasto)
        } catch (_: IOException) {
            registratore.release()
            null
        } catch (_: RuntimeException) { // Occupato, senza permesso, o in uno stato che Android non spiega.
            registratore.release()
            null
        }
    }

    private inner class Aperto(private val registratore: MediaRecorder, private val guasto: () -> Unit) : Microfono.Presa {
        private val gestore = contesto.getSystemService(AudioManager::class.java)

        /** Chi suona si ferma mentre si parla. Se non si ottiene si registra lo stesso. */
        private val silenzio = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            )
            .setOnAudioFocusChangeListener {}
            .build()

        init {
            gestore.requestAudioFocus(silenzio)
        }

        override fun pausa() {
            prova { registratore.pause() }
            gestore.abandonAudioFocusRequest(silenzio)
        }

        override fun riprendi() {
            gestore.requestAudioFocus(silenzio)
            prova { registratore.resume() }
        }

        override fun livello(): Float {
            var massimo = 0
            prova { massimo = registratore.maxAmplitude }
            return massimo / Short.MAX_VALUE.toFloat()
        }

        override fun silenziato(): Boolean {
            var si = false
            prova { si = registratore.activeRecordingConfiguration?.isClientSilenced == true }
            return si
        }

        override fun chiudi(): Boolean {
            gestore.abandonAudioFocusRequest(silenzio)
            return try {
                registratore.stop()
                true
            } catch (_: RuntimeException) { // Non è arrivato nessun suono: il file non vale.
                false
            } finally {
                registratore.release()
            }
        }

        /** Se un comando lancia non si sta più registrando, anche se Android non l'ha detto. */
        private fun prova(comando: () -> Unit) = try {
            comando()
        } catch (_: RuntimeException) {
            guasto()
        }
    }

    private companion object {
        val BATTITO = 100.milliseconds
        const val CAMPIONI = 48_000
        const val BIT = 32_000
    }
}
