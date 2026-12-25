package app.foresta.famiglia.registrazione

import app.foresta.dati.Foresta
import app.foresta.dati.Turno
import app.foresta.famiglia.caricamento.MotivoFerma
import app.foresta.famiglia.caricamento.ScansioneFerma
import app.foresta.famiglia.caricamento.ScansioniFerme
import java.io.IOException
import java.time.Clock
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

enum class Fase {
    ASCOLTA,
    PAUSA,

    /** Non si può più riprendere: si salva o si butta via. */
    FINITA,
}

/** Perché si è fermata senza che la persona lo chiedesse. */
enum class Interruzione {
    MICROFONO_OCCUPATO,

    /** La persona usa un'altra app, e non può vedere che si sta registrando. */
    NASCOSTA,

    /** La persona sta dettando, nella chat o in una lista. */
    DETTATURA,
    LIMITE,
    SPAZIO,
    GUASTO,
}

/**
 * @property durata in millisecondi, senza le pause.
 * @property livelli gli ultimi [NoteVocali.BARRE], da 0 a 1: il più recente è l'ultimo.
 */
data class NotaInCorso(
    val fase: Fase = Fase.ASCOLTA,
    val durata: Long = 0,
    val livelli: List<Float> = emptyList(),
    val interruzione: Interruzione? = null,
) {
    val secondi get() = (durata / 1_000).toInt()

    /** I minuti che restano, quando è ora di dirlo. */
    val restano: Int?
        get() = ((NoteVocali.LIMITE - durata + 59_999) / 60_000).toInt()
            .takeIf { fase != Fase.FINITA && durata >= NoteVocali.AVVISO }?.let { if (it > 1) NoteVocali.MINUTI_AVVISO else 1 }
}

/** Perché non c'è una nota. */
enum class NonRegistrata { MICROFONO, SPAZIO, VUOTA }

/**
 * F-ACQ-06. La nota vocale che si sta registrando: dura quanto l'app, non quanto la schermata, quindi
 * girare il telefono o spegnere lo schermo non la fermano. Si registra direttamente nella cartella di
 * [ScansioniFerme]: se Android chiude l'app, quello che c'è si ritrova lì, ed è solo di chi parlava.
 *
 * Si usa dal thread principale.
 */
class NoteVocali(
    private val foresta: Foresta,
    private val ferme: ScansioniFerme,
    private val microfono: Microfono,
    private val ambito: CoroutineScope,
    private val orologio: () -> Clock,
    private val nome: (String) -> String,
    /** Tiene viva l'app a schermo spento, e si ferma da solo quando [nota] torna nulla o finita. */
    private val servizio: () -> Unit,
    /** Vero se la persona usa un'altra app e non può vedere che si sta registrando: vedi [Segno]. */
    private val nascosta: () -> Boolean,
) {
    private class Aperta(val file: ScansioneFerma, val mio: Turno) {
        var presa: Microfono.Presa? = null
        var battito: Job? = null
        var dal = 0L
        var prima = 0L
        var zittaDal: Long? = null
        var guardataAl = 0L
        var nascosta = false
        var piena = true
    }

    private var aperta: Aperta? = null
    private val _nota = MutableStateFlow<NotaInCorso?>(null)
    val nota: StateFlow<NotaInCorso?> = _nota.asStateFlow()

    /** Le note non salvate e le scansioni ferme di chi è dentro: se esce restano sul telefono. */
    val daSalvare: Flow<Int> = combine(_nota, ferme.mie) { nota, ferme -> ferme.size + if (nota == null) 0 else 1 }

    private val _errore = MutableStateFlow<NonRegistrata?>(null)
    val errore: StateFlow<NonRegistrata?> = _errore.asStateFlow()

    init {
        // Chi esce non la perde, e chi entra dopo non la vede: la ritrova solo chi parlava.
        ambito.launch { foresta.utente.collect { if (aperta != null && it != aperta?.file?.utente) lascia() } }
    }

    /** Con il permesso del microfono già dato. Se ce n'è una aperta resta quella. */
    fun inizia() {
        if (aperta != null) return
        _errore.value = null
        val utente = foresta.utente.value ?: return
        val file = try {
            ferme.nuova(nome(LocalDateTime.now(orologio()).format(QUANDO)), utente)
        } catch (_: IOException) {
            _errore.value = NonRegistrata.SPAZIO
            return
        }
        if (microfono.spazio(file.pdf) < SPAZIO_MINIMO) return nonRegistrata(file, NonRegistrata.SPAZIO)
        val questa = Aperta(file, foresta.turno)
        questa.presa = microfono.apri(file.pdf) { ambito.launch { if (aperta === questa) finisci(Interruzione.GUASTO) } }
            ?: return nonRegistrata(file, NonRegistrata.MICROFONO)
        questa.dal = microfono.adesso()
        questa.guardataAl = questa.dal
        aperta = questa
        _nota.value = NotaInCorso()
        questa.battito = ambito.launch { microfono.battito.collect { guarda() } }
        servizio()
    }

    fun pausa() = pausa(null)

    /** Il microfono è uno solo: se serve per dettare la nota aspetta, senza registrare silenzio. */
    fun cedi() = pausa(Interruzione.DETTATURA)

    private fun pausa(perche: Interruzione?) {
        val questa = aperta ?: return
        val nota = _nota.value?.takeIf { it.fase == Fase.ASCOLTA } ?: return
        questa.prima = durata(questa)
        _nota.value = nota.copy(fase = Fase.PAUSA, durata = questa.prima, interruzione = perche)
        questa.presa?.pausa() // Per ultimo, anche in [riprendi]: se non riesce la nota finisce qui dentro.
    }

    fun riprendi() {
        val questa = aperta ?: return
        val nota = _nota.value?.takeIf { it.fase == Fase.PAUSA } ?: return
        questa.dal = microfono.adesso()
        questa.zittaDal = null
        questa.nascosta = false
        _nota.value = nota.copy(fase = Fase.ASCOLTA, interruzione = null)
        questa.presa?.riprendi()
    }

    /** @return falso se non c'era nulla da salvare. Da qui la nota segue la coda, anche se si cambia schermata. */
    fun salva(): Boolean {
        val questa = aperta ?: return false
        chiudi(questa)
        aperta = null
        _nota.value = null
        if (!questa.piena) {
            nonRegistrata(questa.file, NonRegistrata.VUOTA)
            return false
        }
        ambito.launch { ferme.accoda(questa.file, questa.mio) }
        return true
    }

    fun butta() {
        val questa = aperta ?: return
        chiudi(questa)
        aperta = null
        _nota.value = null
        ambito.launch { ferme.elimina(questa.file) }
    }

    /** Una rimasta dall'ultima volta: vedi [ScansioniFerme]. */
    fun salvaFerma(ferma: ScansioneFerma) {
        if (!ferme.riprendi(ferma)) return
        // Se Android ha chiuso l'app appena si era cominciato, può non esserci dentro nulla.
        ambito.launch { if (ferme.accoda(ferma, foresta.turno) != null) _errore.value = NonRegistrata.VUOTA }
    }

    fun buttaFerma(ferma: ScansioneFerma) {
        ambito.launch { ferme.togli(ferma) }
    }

    fun letto() {
        _errore.value = null
    }

    private fun nonRegistrata(file: ScansioneFerma, perche: NonRegistrata) {
        _errore.value = perche
        ambito.launch { ferme.elimina(file) }
    }

    /** Il microfono si spegne, e la nota aspetta tra quelle da salvare: chi parlava è uscito, o ha tolto l'app dalle recenti. */
    fun lascia() {
        val questa = aperta ?: return
        chiudi(questa)
        aperta = null
        _nota.value = null
        if (questa.piena) ferme.tieni(questa.file, MotivoFerma.INTERROTTA) else ambito.launch { ferme.elimina(questa.file) }
    }

    /** Il microfono si lascia, la nota resta davanti finché la persona non decide. */
    private fun finisci(perche: Interruzione) {
        val questa = aperta ?: return
        val nota = _nota.value?.takeIf { it.fase != Fase.FINITA } ?: return
        val durata = if (nota.fase == Fase.ASCOLTA) durata(questa) else nota.durata
        chiudi(questa)
        _nota.value = nota.copy(fase = Fase.FINITA, durata = durata, interruzione = perche)
    }

    private fun chiudi(questa: Aperta) {
        val presa = questa.presa ?: return
        questa.presa = null
        questa.battito?.cancel()
        // Dopo un guasto la chiusura può non riuscire, ma ciò che era già scritto si può ascoltare.
        questa.piena = presa.chiudi() || (_nota.value?.secondi ?: 0) > 0 && questa.file.pdf.length() > 0
    }

    private fun durata(questa: Aperta) = questa.prima + microfono.adesso() - questa.dal

    private fun guarda() {
        val questa = aperta ?: return
        val presa = questa.presa ?: return
        if (microfono.spazio(questa.file.pdf) < SPAZIO_MINIMO) return finisci(Interruzione.SPAZIO)
        val nota = _nota.value?.takeIf { it.fase == Fase.ASCOLTA } ?: return
        val adesso = microfono.adesso()
        val silenziato = presa.silenziato()
        if (questa.presa == null) return
        if (silenziato) {
            val dal = questa.zittaDal ?: adesso.also { questa.zittaDal = it }
            if (adesso - dal >= SILENZIO) return pausa(Interruzione.MICROFONO_OCCUPATO)
        } else {
            questa.zittaDal = null
        }
        if (adesso - questa.guardataAl >= SGUARDO) {
            val prima = questa.nascosta
            questa.guardataAl = adesso
            questa.nascosta = nascosta()
            if (prima && questa.nascosta) return pausa(Interruzione.NASCOSTA)
        }
        val durata = durata(questa)
        if (durata >= LIMITE) return finisci(Interruzione.LIMITE)
        val livello = presa.livello()
        if (questa.presa == null) return // Si è scoperto adesso che non registra più.
        _nota.value = nota.copy(durata = durata, livelli = (nota.livelli + livello).takeLast(BARRE))
    }

    companion object {
        const val BARRE = 28

        /** [A] Un po' meno dei 60 minuti che il server trascrive, perché il file può risultare più lungo di quanto si è contato. */
        const val LIMITE = 60 * 60_000L - 5_000

        /** [A] Quando si comincia a dire che il tempo sta per finire. */
        const val MINUTI_AVVISO = 5
        const val AVVISO = 55 * 60_000L

        /** Meno di così può essere solo il passaggio da un'app all'altra. */
        const val SILENZIO = 500L

        /** [A] Ogni quanto si guarda se si vede. Nascosta vale solo alla seconda volta: girare il telefono la nasconde un attimo. */
        const val SGUARDO = 1_000L

        /** Con meno, oltre alla nota, non funzionerebbe più nemmeno la coda. */
        const val SPAZIO_MINIMO = 20L * 1024 * 1024
        private val QUANDO = DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm")
    }
}
