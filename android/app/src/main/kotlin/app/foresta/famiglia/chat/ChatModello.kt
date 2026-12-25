package app.foresta.famiglia.chat

import androidx.annotation.StringRes
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.foresta.contratto.models.AutoreMessaggio
import app.foresta.contratto.models.Azione
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.ConversazioneConMessaggi
import app.foresta.contratto.models.Fonte
import app.foresta.contratto.models.Messaggio
import app.foresta.contratto.models.StatoAzione
import app.foresta.contratto.models.StatoMessaggio
import app.foresta.contratto.models.StrumentoChat
import app.foresta.dati.Domanda
import app.foresta.dati.ErroreForesta
import app.foresta.dati.EventoRisposta
import app.foresta.dati.Foresta
import app.foresta.dati.FormatoJson
import app.foresta.dati.StatoSessione
import app.foresta.dati.radice
import app.foresta.dati.stessaDomanda
import app.foresta.famiglia.R
import app.foresta.famiglia.contenuti.Bozze
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/**
 * La risposta che si sta preparando.
 *
 * @property domanda nullo se la domanda è già tra i messaggi, perché la si è trovata nella conversazione.
 * @property riprende il collegamento è caduto e si sta ricontrollando.
 * @property errore la domanda non è partita, o non si sa com'è finita: si può riprovare.
 * @property ferma riparte solo se lo chiede la persona: di sicuro il server non l'ha presa, o è [scaduta]. Dopo un
 * riavvio dell'app senza [errore]: non si sa più quale fosse.
 * @property scaduta non si sa se il server l'aveva presa, e non glielo si può più chiedere senza rischiare di farla due volte.
 */
data class InArrivo(
    val domanda: String?,
    val domandaId: String? = null,
    val rispostaId: String? = null,
    val testo: String = "",
    val fonti: List<Fonte> = emptyList(),
    val azioni: List<Azione> = emptyList(),
    val cerca: Boolean = false,
    val strumento: StrumentoChat? = null,
    val riprende: Boolean = false,
    val errore: ErroreForesta? = null,
    val ferma: Boolean = false,
    val scaduta: Boolean = false,
) {
    val interrotta get() = ferma || errore != null
}

/**
 * @property pronta falso finché non si sa se c'era una domanda in sospeso.
 * @property messaggi dal più vecchio.
 * @property letta vero se i messaggi sono quelli del server, e non solo quelli scritti da qui.
 * @property cursore per i messaggi più vecchi.
 * @property inDecisione le azioni su cui si sta aspettando il server.
 * @property erroriAzione perché l'ultima decisione su un'azione non è riuscita.
 * @property conclusa la risposta appena finita: TalkBack la legge una volta sola, intera.
 */
data class StatoChat(
    val pronta: Boolean = true,
    val conversazioneId: String? = null,
    val messaggi: List<Messaggio> = emptyList(),
    val letta: Boolean = true,
    val cursore: String? = null,
    val leggo: Boolean = false,
    val errore: ErroreForesta? = null,
    val erroreAltri: ErroreForesta? = null,
    val lettiAlle: Instant? = null,
    val arrivo: InArrivo? = null,
    val conclusa: String? = null,
    val inDecisione: Set<String> = emptySet(),
    val erroriAzione: Map<String, ErroreForesta> = emptyMap(),
    @param:StringRes val avviso: Int? = null,
) {
    val vuota get() = conversazioneId == null && messaggi.isEmpty() && arrivo == null

    /** Da un altro telefono: sono personali, quindi l'ha tolta chi la guarda. Rileggerla non serve. */
    val eliminata get() = (errore as? ErroreForesta.Rifiutato)?.codice == CodiceErrore.non_trovato

    /** Una conversazione prepara una risposta per volta. Una domanda non presa si può lasciar perdere. */
    val puoChiedere get() = pronta && letta && !eliminata && (arrivo == null || arrivo.ferma)

    /** Senza la domanda e la risposta in corso, che si mostrano a parte. */
    val visibili: List<Messaggio>
        get() {
            if (arrivo == null) return messaggi
            val resto = messaggi.filter { it.id != arrivo.domandaId && it.id != arrivo.rispostaId }
            // Se il collegamento è caduto prima dell'inizio non se ne conoscono gli id, ma il server può averle già.
            val incorso = resto.lastOrNull()?.takeIf { it.stato == StatoMessaggio.in_corso } ?: return resto
            val doppia = resto.getOrNull(resto.lastIndex - 1)?.takeIf { it.autore == AutoreMessaggio.persona && stessaDomanda(it.testo, arrivo.domanda.orEmpty()) }
            return if (doppia == null || arrivo.ferma) resto else resto - incorso - doppia
        }
}

/**
 * Una domanda non conclusa.
 *
 * @property quando è nata [chiave].
 * @property inviata può essere arrivata al server. Si scrive prima di ogni invio: se l'app si chiude a metà non si sa.
 * Vero anche per quelle salvate prima che ci fosse questo campo.
 * @property scaduta non si sa se era arrivata, e il server ne ha dimenticato la chiave: questa è nuova.
 */
@Serializable
private data class Sospesa(
    val testo: String,
    val chiave: String,
    val chiaveConversazione: String,
    @Contextual val quando: OffsetDateTime,
    val conversazioneId: String? = null,
    val domandaId: String? = null,
    val rispostaId: String? = null,
    val inviata: Boolean = true,
    val scaduta: Boolean = false,
) {
    /** Si rimanda solo se lo chiede la persona. */
    val ferma get() = rispostaId == null && (scaduta || !inviata)
}

/** Una domanda che il server non ha ancora confermato, per la cronologia. */
data class DomandaSospesa(val chiave: String, val conversazioneId: String?, val testo: String)

/**
 * F-CHA-01, F-CHA-02, F-CHA-03. Uno solo per sessione: chi torna indietro mentre la risposta arriva
 * la ritrova. Domande e risposte stanno solo in memoria e finiscono con la sessione.
 *
 * Sul telefono restano soltanto le domande non concluse, cifrate come le bozze: se Android chiude
 * l'app, o se si passa a un'altra conversazione, si riprendono con la stessa chiave. Al massimo una
 * per conversazione. Anche ciò che è scritto nel campo e non inviato: quello si toglie quando si esce dall'account.
 */
class ChatModello(
    private val foresta: Foresta,
    private val bozze: Bozze,
    private val orologio: Clock = Clock.systemUTC(),
) : ViewModel() {
    val testo = TextFieldState()
    private val _stato = MutableStateFlow(StatoChat(pronta = false))
    val stato: StateFlow<StatoChat> = _stato.asStateFlow()

    /** Quello di chi è entrato: il modello non gli sopravvive. */
    private val mio = foresta.turno
    private val utenteId = foresta.lettura.value.dati?.io?.utenteId.orEmpty()
    private val nome = "chat-$utenteId"
    private val nomeTesto = bozzaTesto(utenteId)

    /** L'ultima è quella più recente. */
    private var tutte = emptyList<Sospesa>()
    private var corrente: String? = null

    /** Quella della conversazione che si vede. */
    private val sospesa get() = tutte.find { it.chiave == corrente }
    private val _sospese = MutableStateFlow<List<DomandaSospesa>>(emptyList())

    /** Quelle che nella conversazione potrebbero non esserci. */
    val sospese: StateFlow<List<DomandaSospesa>> = _sospese.asStateFlow()

    /** La domanda in corso, o l'attesa di una risposta. */
    private var lavoro: Job? = null
    private var lettura: Job? = null
    private var altri: Job? = null
    private var pronta = false
    private var davanti = false

    /** Un contenuto, un evento o un pagamento è cambiato: una fonte può avere un altro titolo, o non esserci più. */
    private var daRileggere = false

    init {
        viewModelScope.launch {
            foresta.conversazioni.eliminate.collect { id ->
                conserva(tutte.filter { it.conversazioneId != id })
                if (id == _stato.value.conversazioneId) nuova()
            }
        }
        viewModelScope.launch {
            foresta.contenuti.cambiamenti.collect { daRileggere = true }
        }
        viewModelScope.launch {
            foresta.voci.cambiamenti.collect { daRileggere = true }
        }
        viewModelScope.launch {
            val salvate = bozze.leggi(nome)?.let {
                try {
                    FormatoJson.decodeFromString(ListSerializer(Sospesa.serializer()), it)
                } catch (_: IllegalArgumentException) {
                    null // Scritta da una versione diversa dell'app.
                }
            }
            val scritto = bozze.leggi(nomeTesto) // Prima di mostrare qualcosa: da lì in poi si può scrivere e inviare.
            if (salvate != null) {
                tutte = salvate
                pubblicaSospese()
                tutte.lastOrNull()?.let(::mostra)
            }
            scritto?.let { testo.setTextAndPlaceCursorAtEnd(insieme(it, testo.text)) }
            pronta = true
            _stato.update { it.copy(pronta = true) }
            if (davanti) riprendi()
        }
    }

    private fun chiaveValida(s: Sospesa) = s.quando.toInstant() + SCADENZA_CHIAVE >= orologio.instant()

    /** Dopo un giorno il server ha dimenticato la chiave: rimandarla da soli potrebbe fare la domanda due volte. */
    private fun valida(s: Sospesa): Sospesa {
        if (s.scaduta || s.rispostaId != null || chiaveValida(s)) return s
        return s.copy(
            chiave = nuovaChiave(),
            chiaveConversazione = nuovaChiave(),
            quando = if (s.inviata) s.quando else adesso(), // Per cercarla nella conversazione.
            inviata = false,
            scaduta = s.inviata,
        )
    }

    /** Riprende con la stessa chiave. Se è scaduta prima si rilegge la conversazione, poi decide la persona. */
    private fun prosegui(s: Sospesa) {
        val valida = valida(s)
        if (!valida.scaduta) return manda(valida)
        annota(valida)
        _stato.update { it.copy(letta = it.conversazioneId == null, arrivo = InArrivo(valida.testo, ferma = true, scaduta = true)) }
        rileggi()
    }

    private fun mostra(salvata: Sospesa) {
        corrente = salvata.chiave
        _stato.value = StatoChat(
            conversazioneId = salvata.conversazioneId,
            letta = salvata.conversazioneId == null,
            arrivo = InArrivo(
                salvata.testo,
                salvata.domandaId,
                salvata.rispostaId,
                ferma = salvata.ferma,
                scaduta = salvata.scaduta,
            ),
        )
    }

    fun davanti(davanti: Boolean) {
        this.davanti = davanti
        if (!davanti) conservaTesto() else if (pronta) riprendi()
    }

    /** Ciò che è nel campo: come una nota non salvata. */
    fun conservaTesto() {
        if (pronta && !uscito) bozze.scrivi(nomeTesto, testo.text.toString().ifBlank { null })
    }

    /** La persona ha scelto di uscire, e la bozza l'ha già tolta `Dipendenze`. Se la sessione è solo scaduta, al rientro ritrova tutto. */
    private val uscito get() = (foresta.statoSessione.value as? StatoSessione.Assente)?.scaduta == false

    private fun riprendi() {
        val attuale = _stato.value
        val s = sospesa
        when {
            lavoro?.isActive == true -> Unit
            s != null && !s.ferma -> prosegui(s)
            attuale.conversazioneId != null && (daRileggere || !attuale.letta || s == null && attuale.arrivo != null) -> rileggi()
        }
    }

    /** Un secondo tocco trova la domanda già in arrivo e non ne manda un'altra. */
    fun invia() {
        val domanda = testo.text.toString().trim()
        if (domanda.isEmpty() || !_stato.value.puoChiedere) return
        // Quella non presa lascia il posto a questa, ma non sparisce: torna nel campo.
        val lasciata = sospesa
        if (lasciata == null) testo.clearText() else testo.setTextAndPlaceCursorAtEnd(lasciata.testo)
        chiedi(domanda)
        conservaTesto() // Dopo la domanda: se l'app si chiude in mezzo, meglio due volte che nessuna.
    }

    private fun chiedi(domanda: String) = manda(
        Sospesa(domanda, nuovaChiave(), nuovaChiave(), adesso(), _stato.value.conversazioneId, inviata = false),
    )

    fun riprova() {
        if (lavoro?.isActive == true) return
        val s = sospesa ?: return rileggi()
        // Scaduta e non trovata nella conversazione appena riletta: la persona ha deciso.
        if (s.scaduta && _stato.value.letta) manda(s) else prosegui(s)
    }

    /** Il server ha concluso senza rispondere: è una domanda nuova, con una chiave nuova. */
    fun richiedi(fallita: Messaggio) {
        val attuale = _stato.value
        if (!attuale.puoChiedere || attuale.arrivo != null) return
        val domanda = attuale.messaggi.takeWhile { it.id != fallita.id }.lastOrNull { it.autore == AutoreMessaggio.persona } ?: return
        chiedi(domanda.testo)
    }

    private fun manda(s: Sospesa) {
        lettura?.cancel()
        val parte = s.copy(scaduta = false, quando = if (s.scaduta) adesso() else s.quando)
        annota(parte)
        _stato.update {
            it.copy(leggo = false, arrivo = InArrivo(s.testo, s.domandaId, s.rispostaId), conclusa = null, avviso = null)
        }
        segui(rilegge = true) {
            // Prima si conserva la chiave: se l'app si chiude da qui in poi, la domanda è una sola.
            salvataggio?.join()
            val id = s.conversazioneId ?: foresta.conversazioni.crea(mio, s.chiaveConversazione).id.also { id ->
                annota(sospesa?.copy(conversazioneId = id))
                _stato.update { it.copy(conversazioneId = id) }
            }
            annota(sospesa?.copy(inviata = true))
            salvataggio?.join()
            foresta.conversazioni.chiedi(mio, Domanda(id, s.chiave, s.testo, s.rispostaId, incerta = s.inviata)) { chiaveValida(parte) }
        }
    }

    /** @param rilegge alla fine, se ciò che si vede può non essere tutto. */
    private fun segui(rilegge: Boolean = false, risposta: suspend () -> Flow<EventoRisposta>) {
        lavoro?.cancel()
        lavoro = viewModelScope.launch {
            try {
                risposta().collect(::ricevi)
            } catch (e: ErroreForesta) {
                nonRiuscita(e)
            }
            val adesso = _stato.value
            if (rilegge && (daRileggere || !adesso.letta || adesso.messaggi.any { it.stato == StatoMessaggio.in_corso })) rileggi(riprende = false)
        }
    }

    private fun ricevi(evento: EventoRisposta) = when (evento) {
        is EventoRisposta.Inizio -> {
            annota(sospesa?.copy(domandaId = evento.domandaId, rispostaId = evento.rispostaId))
            arriva { InArrivo(domanda, evento.domandaId, evento.rispostaId) }
        }
        is EventoRisposta.Cerca -> arriva { copy(cerca = true, strumento = evento.strumento) }
        is EventoRisposta.Pezzo -> arriva { copy(testo = testo + evento.testo, cerca = false) }
        is EventoRisposta.Usata -> arriva { copy(fonti = if (evento.fonte in fonti) fonti else fonti + evento.fonte) }
        is EventoRisposta.Agito -> arriva { copy(azioni = azioni.filter { it.id != evento.azione.id } + evento.azione, cerca = false) }
        EventoRisposta.Riprendo -> arriva { copy(riprende = true, cerca = false) }
        is EventoRisposta.Fine -> concludi(evento.messaggio)
        is EventoRisposta.Errore -> concludi(evento.messaggio ?: fallita(evento.codice))
    }

    private fun arriva(cambia: InArrivo.() -> InArrivo) = _stato.update { it.copy(arrivo = it.arrivo?.cambia()) }

    private fun fallita(codice: CodiceErrore): Messaggio {
        val arrivo = _stato.value.arrivo
        return Messaggio(
            id = arrivo?.rispostaId ?: "risposta-${sospesa?.chiave}",
            autore = AutoreMessaggio.foresta,
            stato = StatoMessaggio.errore,
            testo = arrivo?.testo.orEmpty(),
            evidenza = null,
            fonti = arrivo?.fonti.orEmpty(),
            creatoIl = adesso(),
            azioni = arrivo?.azioni.orEmpty(),
            codiceErrore = codice,
        )
    }

    private fun concludi(risposta: Messaggio) {
        val arrivo = _stato.value.arrivo
        val domanda = arrivo?.domanda?.let {
            Messaggio(
                id = arrivo.domandaId ?: "domanda-${sospesa?.chiave}",
                autore = AutoreMessaggio.persona,
                stato = StatoMessaggio.completo,
                testo = it,
                evidenza = null,
                fonti = emptyList(),
                creatoIl = adesso(),
            )
        }
        annota(null)
        if (lettura?.isActive == true) {
            // Può essere partita prima di questa risposta: la coprirebbe.
            lettura?.cancel()
            daRileggere = true
        }
        _stato.update {
            it.copy(leggo = false, messaggi = it.visibili.uniti(listOfNotNull(domanda, risposta)), arrivo = null, conclusa = risposta.id)
        }
    }

    private fun nonRiuscita(errore: ErroreForesta) {
        val s = sospesa
        if (s != null) {
            if ((errore as? ErroreForesta.Rifiutato)?.codice == CodiceErrore.non_trovato) {
                senzaConversazione(s)
            } else {
                val nonSiSa = errore is ErroreForesta.EsitoIncerto || errore is ErroreForesta.SessioneFinita
                annota(s.copy(inviata = s.inviata && nonSiSa))
                // C'è un'altra domanda, fatta da un altro telefono: la si fa vedere.
                if (errore.radice.codice == CodiceErrore.risposta_in_corso) daRileggere = true
                // Tra un tentativo e l'altro può essere passato un giorno.
                sospesa?.let { if (!it.ferma && valida(it).scaduta) return prosegui(it) }
            }
        }
        arriva { copy(cerca = false, riprende = false, errore = errore, ferma = sospesa?.ferma == true) }
    }

    /** La conversazione è stata eliminata da un altro telefono: riprovando se ne apre un'altra. */
    private fun senzaConversazione(s: Sospesa) {
        annota(Sospesa(s.testo, nuovaChiave(), nuovaChiave(), adesso(), inviata = false))
        _stato.value = StatoChat(arrivo = InArrivo(s.testo))
    }

    fun apri(conversazioneId: String) {
        if (conversazioneId == _stato.value.conversazioneId) return
        ricomincia(StatoChat(conversazioneId = conversazioneId, letta = false, leggo = true))
        tutte.find { it.conversazioneId == conversazioneId }?.let(::riapri)
        rileggi()
    }

    /** Dalla cronologia: può non avere ancora una conversazione. */
    fun apriSospesa(chiave: String) {
        val s = tutte.find { it.chiave == chiave } ?: return
        if (chiave == corrente) return
        if (s.conversazioneId != null) return apri(s.conversazioneId)
        ricomincia(StatoChat())
        riapri(s)
    }

    private fun riapri(s: Sospesa) {
        mostra(s)
        if (!s.ferma) prosegui(s)
    }

    /** Rinuncia a una domanda in sospeso. Se il server l'aveva presa, resta nella sua conversazione. */
    fun scarta(chiave: String) {
        if (chiave == corrente) nuova()
        conserva(tutte.filter { it.chiave != chiave })
    }

    fun nuova() = ricomincia(StatoChat())

    /**
     * Se il server ha preso la domanda la finisce, e la si ritrova nella sua conversazione. Se non
     * lo ha confermato resta tra le [sospese].
     */
    private fun ricomincia(stato: StatoChat) {
        listOf(lavoro, lettura, altri).forEach { it?.cancel() }
        if (sospesa?.rispostaId != null) annota(null)
        corrente = null
        _stato.value = stato
    }

    fun rileggi() = rileggi(riprende = true)

    /** @param riprende se si riesce a leggere, riparte anche la domanda in sospeso. Non subito dopo che non è riuscita. */
    private fun rileggi(riprende: Boolean) {
        if (_stato.value.conversazioneId == null || lettura?.isActive == true) return
        lettura = viewModelScope.launch { leggiMessaggi(riprende) }
    }

    private suspend fun leggiMessaggi(riprende: Boolean) {
        val id = _stato.value.conversazioneId ?: return
        _stato.update { it.copy(leggo = true, errore = it.errore.takeIf { _ -> it.letta }) }
        daRileggere = false
        try {
            val letta = foresta.conversazioni.leggi(mio, id).finoAlleIncerte(id)
            val riletti = letta.messaggi.flatMap { it.azioni.orEmpty() }.map(Azione::id).toSet()
            _stato.update {
                val messaggi = letta.messaggi.asReversed()
                val gia = it.lettiAlle != null
                it.copy(
                    // I messaggi più vecchi già letti restano, con il loro cursore.
                    messaggi = if (gia) it.messaggi.uniti(messaggi) else messaggi,
                    cursore = if (gia) it.cursore else letta.cursore,
                    letta = true,
                    leggo = false,
                    errore = null,
                    // Adesso com'è finita si vede.
                    erroriAzione = it.erroriAzione.filterNot { (azione, e) -> e is ErroreForesta.EsitoIncerto && azione in riletti },
                    lettiAlle = orologio.instant(),
                )
            }
            var s = sospesa
            if (s != null && !s.ferma && lavoro?.isActive != true) {
                s = valida(s)
                if (s.scaduta) {
                    annota(s)
                    arriva { copy(errore = null, ferma = true, scaduta = true) }
                }
            }
            if (s != null && letta.contiene(s)) {
                lavoro?.cancel()
                annota(null)
                if (s.rispostaId != null) _stato.update { it.copy(conclusa = s.rispostaId) }
            } else if (s != null && riprende && !s.ferma && lavoro?.isActive != true) {
                return prosegui(s)
            }
            val ultima = letta.messaggi.firstOrNull()
            if (sospesa == null && ultima?.stato == StatoMessaggio.in_corso) {
                _stato.update { it.copy(arrivo = InArrivo(null, rispostaId = ultima.id, testo = ultima.testo), conclusa = null) }
                segui { foresta.conversazioni.segui(mio, id, ultima.id) }
            } else if (sospesa == null) {
                _stato.update { it.copy(arrivo = null) }
            }
        } catch (e: ErroreForesta) {
            val s = sospesa
            if (s != null && e.codice == CodiceErrore.non_trovato && lavoro?.isActive != true) {
                // Rileggere non serve più: resta solo la domanda da rimandare.
                senzaConversazione(s)
                arriva { copy(errore = e, ferma = true) }
                return
            }
            daRileggere = true
            _stato.update { it.copy(leggo = false, errore = e) }
        }
    }

    /** Aggiunge le pagine più vecchie finché c'è un'azione di cui non si sa com'è finita: può essere più su. */
    private suspend fun ConversazioneConMessaggi.finoAlleIncerte(id: String): ConversazioneConMessaggi {
        var letta = this
        while (true) {
            val cursore = letta.cursore ?: return letta
            val lette = letta.messaggi.flatMap { it.azioni.orEmpty() }.map(Azione::id).toSet()
            if (_stato.value.erroriAzione.none { (azione, e) -> e is ErroreForesta.EsitoIncerto && azione !in lette }) return letta
            val altra = foresta.conversazioni.leggi(mio, id, cursore)
            letta = letta.copy(messaggi = letta.messaggi + altra.messaggi, cursore = altra.cursore)
        }
    }

    /** Vero se c'è la risposta, o se si ritrova la domanda di cui non si può più chiedere. */
    private fun ConversazioneConMessaggi.contiene(s: Sospesa) = messaggi.any {
        if (s.scaduta) {
            it.autore == AutoreMessaggio.persona && stessaDomanda(it.testo, s.testo) && it.creatoIl > s.quando.minus(OROLOGI_DIVERSI)
        } else {
            it.id == s.rispostaId && it.stato != StatoMessaggio.in_corso
        }
    }

    /**
     * F-CHA-05, F-CHA-06. Un secondo tocco, mentre si aspetta il server, non conta. Se la risposta si perde si
     * rilegge la conversazione, che dice com'è finita: lo stato delle azioni lo sa solo il server. Se intanto
     * se n'è aperta un'altra non c'è niente da dire: tornando a questa la si rilegge comunque.
     *
     * @param fai vero per eseguirla, o rifarla; falso per annullarla, o rinunciare.
     */
    fun decidi(azione: Azione, fai: Boolean) {
        val gia = if (fai) StatoAzione.eseguita else StatoAzione.annullata
        if (azione.id in _stato.value.inDecisione || azione.stato == gia) return
        val conversazione = _stato.value.conversazioneId
        _stato.update { it.copy(inDecisione = it.inDecisione + azione.id, erroriAzione = it.erroriAzione - azione.id) }
        viewModelScope.launch {
            var errore: ErroreForesta? = null
            try {
                val decisa = foresta.conversazioni.run { if (fai) conferma(mio, azione.id) else annulla(mio, azione.id) }
                _stato.update { s ->
                    s.copy(messaggi = s.messaggi.map { m -> m.copy(azioni = m.azioni?.map { if (it.id == decisa.id) decisa else it }) })
                }
            } catch (e: ErroreForesta) {
                errore = e
            }
            if (_stato.value.conversazioneId != conversazione) return@launch
            _stato.update {
                it.copy(
                    inDecisione = it.inDecisione - azione.id,
                    erroriAzione = if (errore == null) it.erroriAzione else it.erroriAzione + (azione.id to errore),
                )
            }
            // Una lettura partita prima coprirebbe ciò che si è appena deciso.
            val superata = lettura?.isActive == true
            if (superata) lettura?.cancel()
            if (superata || errore != null && errore !is ErroreForesta.ReteAssente) rileggi(riprende = false)
        }
    }

    fun altri() {
        val attuale = _stato.value
        val id = attuale.conversazioneId ?: return
        val cursore = attuale.cursore ?: return
        if (altri?.isActive == true) return
        _stato.update { it.copy(erroreAltri = null) }
        altri = viewModelScope.launch {
            try {
                val letta = foresta.conversazioni.leggi(mio, id, cursore)
                _stato.update {
                    val gia = it.messaggi.map(Messaggio::id).toSet()
                    it.copy(messaggi = letta.messaggi.asReversed().filter { m -> m.id !in gia } + it.messaggi, cursore = letta.cursore)
                }
            } catch (e: ErroreForesta) {
                _stato.update { it.copy(erroreAltri = e) }
            }
        }
    }

    /** F-CHA-07: ciò che si è detto finisce nel campo. Parte solo con un tocco. */
    fun sentito(esito: EsitoVoce) {
        if (esito is EsitoVoce.Sentito) {
            testo.setTextAndPlaceCursorAtEnd(insieme(testo.text, esito.testo))
            conservaTesto()
        }
        avvisa(
            when (esito) {
                is EsitoVoce.Sentito, EsitoVoce.Annullato -> null
                EsitoVoce.NonCapito -> R.string.voce_non_capita
                EsitoVoce.SenzaRete -> R.string.voce_senza_rete
                EsitoVoce.NonRiuscito -> R.string.voce_non_riuscita
            },
        )
    }

    fun avvisa(@StringRes testo: Int?) = _stato.update { it.copy(avviso = testo) }

    fun proponi(domanda: String) = testo.setTextAndPlaceCursorAtEnd(domanda)

    private var salvataggio: Job? = null

    /** Mette [s] al posto di quella della conversazione che si vede. */
    private fun annota(s: Sospesa?) {
        val prima = corrente
        corrente = s?.chiave
        conserva(tutte.filter { it.chiave != prima && it.chiave != corrente } + listOfNotNull(s))
    }

    private fun conserva(nuove: List<Sospesa>) {
        if (nuove == tutte) return
        tutte = nuove
        pubblicaSospese()
        salvataggio = bozze.scrivi(
            nome,
            if (nuove.isEmpty()) null else FormatoJson.encodeToString(ListSerializer(Sospesa.serializer()), nuove),
        )
    }

    private fun pubblicaSospese() {
        _sospese.value = tutte.filter { it.rispostaId == null }.map { DomandaSospesa(it.chiave, it.conversazioneId, it.testo) }
    }

    private fun adesso() = OffsetDateTime.ofInstant(orologio.instant(), ZoneOffset.UTC)

    companion object {
        /** Come nel contratto. */
        const val MASSIMO = 2_000

        /** Il server conserva le chiavi 24 ore: un'ora di margine per gli orologi diversi. */
        private val SCADENZA_CHIAVE: Duration = Duration.ofHours(23)

        private val OROLOGI_DIVERSI: Duration = Duration.ofMinutes(10)

        /** Android può aver chiuso l'app mentre si parlava: ciò che era scritto si ritrova prima di ciò che si è detto. */
        private fun insieme(prima: CharSequence, dopo: CharSequence) =
            listOf(prima.trim(), dopo.trim()).filter { it.isNotEmpty() }.joinToString(" ").take(MASSIMO)

        /** Il nome della bozza con ciò che è scritto nel campo. */
        fun bozzaTesto(utenteId: String) = "chat-testo-$utenteId"

        private fun nuovaChiave() = UUID.randomUUID().toString()
    }
}

/** I messaggi [nuovi] sostituiscono quelli con lo stesso id e seguono gli altri. */
private fun List<Messaggio>.uniti(nuovi: List<Messaggio>): List<Messaggio> {
    val ids = nuovi.map { it.id }.toSet()
    return filter { it.id !in ids } + nuovi
}
