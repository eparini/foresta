package app.foresta.famiglia.chat

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.result.ActivityResult
import androidx.core.content.edit
import app.foresta.famiglia.registrazione.NoteVocali

/** F-CHA-07. Dietro un'interfaccia perché nelle prove non c'è nessuno che ascolti. */
interface RiconoscimentoVocale {
    /** Falso se sul telefono nessuna app sa ascoltare: allora il pulsante non c'è. */
    fun disponibile(): Boolean

    /** Da aprire per un risultato: si legge con [EsitoVoce.di]. */
    fun richiesta(): Intent
}

/**
 * La finestra di sistema, `ACTION_RECOGNIZE_SPEECH`. Il microfono lo usa chi la offre, quindi Foresta
 * non chiede permessi. Secondo la documentazione è probabile che mandi l'audio ai propri server; la
 * preferenza per il riconoscimento sul telefono può non avere effetto, quindi non si promette.
 */
class VoceDelTelefono(private val contesto: Context, private val invito: String) : RiconoscimentoVocale {
    override fun disponibile() = richiesta().resolveActivity(contesto.packageManager) != null

    override fun richiesta(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "it-IT")
        .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        .putExtra(RecognizerIntent.EXTRA_PROMPT, invito)
}

/** Il microfono è uno solo: chi comincia a dettare mette in pausa la nota vocale (F-ACQ-06). */
class VoceConNota(private val voce: RiconoscimentoVocale, private val note: NoteVocali) : RiconoscimentoVocale {
    override fun disponibile() = voce.disponibile()
    override fun richiesta(): Intent {
        note.cedi()
        return voce.richiesta()
    }
}

sealed interface EsitoVoce {
    data class Sentito(val testo: String) : EsitoVoce
    data object Annullato : EsitoVoce
    data object NonCapito : EsitoVoce
    data object SenzaRete : EsitoVoce
    data object NonRiuscito : EsitoVoce

    companion object {
        fun di(risultato: ActivityResult): EsitoVoce = when (risultato.resultCode) {
            Activity.RESULT_OK -> risultato.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.let(::Sentito) ?: NonCapito
            Activity.RESULT_CANCELED -> Annullato
            RecognizerIntent.RESULT_NO_MATCH -> NonCapito
            RecognizerIntent.RESULT_NETWORK_ERROR -> SenzaRete
            else -> NonRiuscito
        }
    }
}

/** Chi ha già letto dove può andare la sua voce. Una volta per persona, solo dopo Continua. */
class AvvisoVoce(contesto: Context) {
    private val preferenze by lazy { contesto.getSharedPreferences("voce", Context.MODE_PRIVATE) }
    fun letto(utenteId: String) = preferenze.getBoolean(utenteId, false)
    fun segnaLetto(utenteId: String) = preferenze.edit { putBoolean(utenteId, true) }
}
