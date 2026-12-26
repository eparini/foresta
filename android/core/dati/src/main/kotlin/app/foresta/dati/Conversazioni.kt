package app.foresta.dati

import app.foresta.contratto.models.AutoreMessaggio
import app.foresta.contratto.models.Azione
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Conversazione
import app.foresta.contratto.models.ConversazioneConMessaggi
import app.foresta.contratto.models.Fonte
import app.foresta.contratto.models.Messaggio
import app.foresta.contratto.models.NuovoMessaggio
import app.foresta.contratto.models.PaginaConversazioni
import app.foresta.contratto.models.StatoAzione
import app.foresta.contratto.models.StatoMessaggio
import app.foresta.contratto.models.StrumentoChat
import app.foresta.contratto.models.TipoAzione
import java.io.EOFException
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.ResponseBody
import retrofit2.Call
import retrofit2.Response
import retrofit2.awaitResponse
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.Headers
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Streaming

/** L'unica chiamata che il client generato non sa fare: lui aspetterebbe la risposta intera. */
internal interface FlussoApi {
    // Compressi, i pezzi potrebbero restare fermi finché non ce n'è abbastanza.
    @Streaming
    @Headers("Accept: text/event-stream", "Accept-Encoding: identity")
    @POST("conversazioni/{conversazioneId}/messaggi")
    fun invia(
        @Path("conversazioneId") conversazioneId: String,
        @Header("Idempotency-Key") chiave: String,
        @Body corpo: NuovoMessaggio,
    ): Call<ResponseBody>
}

/** Una domanda da portare a termine: [chiave] resta la stessa finché non lo è. */
data class Domanda(
    val conversazioneId: String,
    val chiave: String,
    val testo: String,
    /** Se il server ha già detto di averla presa: allora non si rimanda, si aspetta la risposta. */
    val rispostaId: String? = null,
    /** Se è già stata mandata senza sapere com'è finita: allora nessun errore dice più che non è stata presa. */
    val incerta: Boolean = false,
)

/** Che cosa succede mentre la risposta si prepara. [Fine] ed [Errore] sono gli ultimi. */
sealed interface EventoRisposta {
    /** Ciò che era già arrivato a pezzi non vale più. */
    data class Inizio(val domandaId: String, val rispostaId: String) : EventoRisposta

    /** Nullo se è uno strumento che questa app non conosce. */
    data class Cerca(val strumento: StrumentoChat?) : EventoRisposta
    data class Pezzo(val testo: String) : EventoRisposta
    data class Usata(val fonte: Fonte) : EventoRisposta

    /** F-CHA-05, F-CHA-06. La stessa può arrivare di nuovo: vale l'ultima. */
    data class Agito(val azione: Azione) : EventoRisposta

    /** Il collegamento si è interrotto, o il server sta già preparando una risposta: si aspetta e si ricontrolla. */
    data object Riprendo : EventoRisposta
    data class Fine(val messaggio: Messaggio) : EventoRisposta

    /** @property messaggio se lo si è letto dalla conversazione. */
    data class Errore(val codice: CodiceErrore, val messaggio: Messaggio? = null) : EventoRisposta
}

/**
 * Falso se questa app non sa che cosa sia. Il contratto dà a ogni tipo un campo suo: un tipo nuovo non ha quello
 * che ci si aspetta, e su ciò che non si può mostrare non si chiede di decidere.
 */
val Azione.conosciuta: Boolean
    get() = when (tipo) {
        TipoAzione.crea_evento -> evento
        TipoAzione.crea_pagamento -> pagamento
        TipoAzione.crea_nota -> nota
        TipoAzione.modifica_lista -> lista
        TipoAzione.correggi_contenuto -> correzione
    } != null

/** La chat (F-CHA-01, F-CHA-02, F-CHA-03). Non tiene copia di nulla: sta in memoria di chi la mostra. */
class Conversazioni internal constructor(private val foresta: Foresta, private val pausa: suspend (Long) -> Unit) {
    private val _eliminate = MutableSharedFlow<String>(extraBufferCapacity = 64)

    /** Quelle tolte da questo telefono. */
    val eliminate: SharedFlow<String> = _eliminate.asSharedFlow()

    suspend fun elenca(mio: Turno, cursore: String? = null, limite: Int = 30): PaginaConversazioni =
        foresta.leggiInSessione(mio) { chat.elencaConversazioni(cursore, limite) }

    /** I messaggi vanno dal più recente. */
    suspend fun leggi(mio: Turno, id: String, cursore: String? = null, limite: Int = 30): ConversazioneConMessaggi =
        foresta.leggiInSessione(mio) { chat.leggiConversazione(id, cursore, limite) }

    suspend fun crea(mio: Turno, chiave: String): Conversazione =
        foresta.crea(mio) { chat.creaConversazione(chiave) }.also { foresta.richiedi(mio) }

    /** Definitiva. Se non c'era già più, va bene lo stesso. */
    suspend fun elimina(mio: Turno, id: String) {
        try {
            foresta.leggiInSessione(mio) { chat.eliminaConversazione(id) }
        } catch (e: ErroreForesta.Rifiutato) {
            if (e.codice != CodiceErrore.non_trovato) throw e
        }
        _eliminate.tryEmit(id)
    }

    /** F-CHA-05, F-CHA-06. Esegue un'azione da confermare, o rifà una annullata. Si può ripetere. */
    suspend fun conferma(mio: Turno, azioneId: String): Azione = decidi(mio) { chat.confermaAzione(azioneId) }

    /** F-CHA-05. Annulla ciò che è stato fatto, o rinuncia a ciò che era da confermare. Si può ripetere. */
    suspend fun annulla(mio: Turno, azioneId: String): Azione = decidi(mio) { chat.annullaAzione(azioneId) }

    /** `azione_superata` se intanto qualcuno ha cambiato ciò che c'era: anche allora chi lo mostra rilegge. */
    private suspend fun decidi(mio: Turno, chiamata: suspend Api.() -> Response<Azione>): Azione {
        var decisa: Azione? = null
        var forseFatta = true
        try {
            return foresta.cambia(mio, conConteggi = true) { foresta.crea(mio, chiamata) }.also {
                decisa = it
                foresta.richiedi(mio)
            }
        } catch (e: ErroreForesta) {
            forseFatta = !e.senzaEffetto || e is ErroreForesta.Rifiutato // Mai partita: ciò che si era letto vale ancora.
            throw e
        } finally {
            try {
                if (forseFatta) dimentica(mio, decisa)
            } finally {
                foresta.voci.forseCambiate(mio)
                foresta.contenuti.forseCambiati(mio)
                if (decisa == null || decisa?.tipo == TipoAzione.modifica_lista) foresta.liste.forseCambiate(mio)
            }
        }
    }

    /**
     * Ciò che si era letto prima dell'azione, come per una modifica fatta dalle schermate.
     *
     * @param azione nulla se non si sa com'è finita: allora non si sa nemmeno che cosa riguardasse.
     */
    private suspend fun dimentica(mio: Turno, azione: Azione?) {
        val id = azione?.correzione?.contenutoId ?: azione?.risultatoId
        when {
            azione?.tipo == TipoAzione.modifica_lista -> {} // Le liste hanno la loro copia.
            // Annullata, la nota non dice più quale fosse.
            azione == null || azione.tipo == TipoAzione.crea_nota && id == null ->
                foresta.dimentica(mio, emptySet(), Risposta.Tipo.VOCI, Risposta.Tipo.CONTENUTI, briefing = true)
            else -> foresta.dimentica(mio, setOfNotNull(id), Risposta.Tipo.VOCI, briefing = true)
        }
    }

    /**
     * Fa la domanda e porta la risposta fino in fondo. Se il collegamento cade il server continua:
     * si ricontrolla con attese crescenti, senza mai fare una seconda domanda.
     *
     * Fallisce con [ErroreForesta.EsitoIncerto] se il server può averla presa: ripetere con la stessa
     * [Domanda] è sicuro. Con ogni altro errore non è stata presa, tranne che con
     * [ErroreForesta.SessioneFinita], che non lo dice, e con `non_trovato`: la conversazione non c'è più.
     *
     * @param vale falso quando il server può aver dimenticato la chiave. Si chiede prima di ogni invio: Android può
     * fermare l'app per ore a metà di un'attesa. Da allora non si manda più nulla.
     */
    fun chiedi(mio: Turno, domanda: Domanda, vale: () -> Boolean = { true }): Flow<EventoRisposta> = flusso(mio) {
        var rispostaId = domanda.rispostaId
        insisti(mio, incerta = domanda.incerta || rispostaId != null, puo = { rispostaId != null || vale() }) {
            val attesa = rispostaId
            if (attesa != null) {
                ricontrolla(mio, domanda.conversazioneId, attesa)
            } else {
                try {
                    invia(mio, domanda) { if (it is EventoRisposta.Inizio) rispostaId = it.rispostaId }
                    true
                } catch (e: ErroreForesta.Rifiutato) {
                    if (e.codice != CodiceErrore.risposta_in_corso) throw e
                    val presa = presaInCorso(mio, domanda, e)
                    rispostaId = presa?.rispostaId
                    presa?.let { send(it) }
                    false
                }
            }
        }
    }

    /**
     * Il server sta già preparando una risposta: può essere a questa domanda, arrivata senza che lo
     * sapessimo, o a un'altra, magari da un altro telefono. Allora questa non è stata presa, e si fallisce con [rifiuto].
     *
     * @return nullo se intanto ha finito, o se non si riesce a leggere: si ripete con la stessa chiave.
     */
    private suspend fun presaInCorso(mio: Turno, domanda: Domanda, rifiuto: ErroreForesta): EventoRisposta.Inizio? {
        val messaggi = try {
            leggi(mio, domanda.conversazioneId).messaggi
        } catch (e: ErroreForesta) {
            if (e is ErroreForesta.ReteAssente || e is ErroreForesta.Imprevisto || e is ErroreForesta.Rifiutato && e.stato >= 500) return null
            throw e
        }
        val quale = messaggi.indexOfFirst { it.autore == AutoreMessaggio.foresta && it.stato == StatoMessaggio.in_corso }
        if (quale < 0) return null
        val sua = messaggi.getOrNull(quale + 1)?.takeIf { it.autore == AutoreMessaggio.persona && stessaDomanda(it.testo, domanda.testo) } ?: throw rifiuto
        return EventoRisposta.Inizio(sua.id, messaggi[quale].id)
    }

    /** Aspetta una risposta che il server sta già preparando. Fallisce come [chiedi]. */
    fun segui(mio: Turno, conversazioneId: String, rispostaId: String): Flow<EventoRisposta> =
        flusso(mio) { insisti(mio, incerta = true) { ricontrolla(mio, conversazioneId, rispostaId) } }

    /** Ciò che era già in viaggio quando la sessione è finita non arriva a nessuno. */
    private fun flusso(mio: Turno, blocco: suspend ProducerScope<EventoRisposta>.() -> Unit): Flow<EventoRisposta> {
        val viste = mutableSetOf<String>()
        return channelFlow(blocco).flowOn(Dispatchers.IO).onEach { evento ->
            foresta.richiedi(mio)
            // F-CHA-05: ciò che la chat fa senza chiedere conferma si vede subito anche nelle liste.
            val nuove = evento.azioni.filter { it.stato == StatoAzione.eseguita && it.id !in viste }
            if (nuove.any { it.tipo == TipoAzione.modifica_lista }) foresta.liste.forseCambiate(mio)
            viste += nuove.map { it.id }
            try {
                nuove.forEach { dimentica(mio, it) }
            } finally {
                // Dopo la pulizia, come in `decidi`. La Home, tornando davanti, deve rifare il briefing appena tolto.
                if (nuove.any { it.tipo != TipoAzione.modifica_lista }) {
                    foresta.voci.forseCambiate(mio, inRisposta = true)
                    foresta.contenuti.forseCambiati(mio, inRisposta = true)
                    foresta.rileggiDopo(mio, conConteggi = true) // Una nota in più, in Archivio.
                }
            }
        }
    }

    /** Se il collegamento è caduto, un'azione si scopre solo dal messaggio finito. */
    private val EventoRisposta.azioni: List<Azione>
        get() = when (this) {
            is EventoRisposta.Agito -> listOf(azione)
            is EventoRisposta.Fine -> messaggio.azioni.orEmpty()
            is EventoRisposta.Errore -> messaggio?.azioni.orEmpty()
            else -> emptyList()
        }

    /**
     * @param incerta come in [Domanda].
     * @param puo falso se non si deve più provare.
     * @param prova vero se la risposta è arrivata, o se si sa che non arriverà.
     */
    private suspend fun ProducerScope<EventoRisposta>.insisti(
        mio: Turno,
        incerta: Boolean,
        puo: () -> Boolean = { true },
        prova: suspend () -> Boolean,
    ) {
        var ultimo: ErroreForesta = ErroreForesta.Rifiutato(409, CodiceErrore.risposta_in_corso)
        for ((tentativo, attesa) in (listOf(0L) + ATTESE).withIndex()) {
            if (tentativo > 0) pausa(attesa)
            foresta.richiedi(mio)
            if (!puo()) break
            try {
                if (prova()) return
            } catch (e: ErroreForesta) {
                ensureActive() // Chi se ne va interrompe la lettura, che sembra una rete caduta.
                foresta.richiedi(mio)
                if (!daRicontrollare(e, primo = tentativo == 0)) {
                    val definitivo = e is ErroreForesta.SessioneFinita || e.codice == CodiceErrore.non_trovato
                    throw if (definitivo || !incerta && tentativo == 0 && e.nonPresa) e else ErroreForesta.EsitoIncerto(e)
                }
                ultimo = e
            }
            send(EventoRisposta.Riprendo)
        }
        throw ErroreForesta.EsitoIncerto(ultimo)
    }

    /** Vale solo per il primo invio. Il server rifiuta con `chat_non_disponibile` prima di salvare la domanda. */
    private val ErroreForesta.nonPresa get() = senzaEffetto || codice == CodiceErrore.chat_non_disponibile

    private fun daRicontrollare(errore: ErroreForesta, primo: Boolean) = when (errore) {
        is ErroreForesta.ReteAssente -> !primo || !errore.senzaEffetto
        is ErroreForesta.Imprevisto -> true
        is ErroreForesta.Rifiutato -> when (errore.codice) {
            // Il primo: la risposta in corso è a un'altra domanda. Gli altri: ripetere da soli non serve.
            CodiceErrore.risposta_in_corso, CodiceErrore.chat_non_disponibile, CodiceErrore.tetto_ai_raggiunto -> false
            // Il primo rifiuto si dice subito; dopo, la domanda può essere già stata presa.
            else -> !primo && (errore.stato >= 500 || errore.stato == 408 || errore.stato == 429)
        }
        else -> false
    }

    private suspend fun ProducerScope<EventoRisposta>.ricontrolla(mio: Turno, conversazioneId: String, rispostaId: String): Boolean {
        val messaggio = leggi(mio, conversazioneId).messaggi.find { it.id == rispostaId } ?: return false
        when (messaggio.stato) {
            StatoMessaggio.in_corso -> return false
            StatoMessaggio.completo -> send(EventoRisposta.Fine(messaggio))
            StatoMessaggio.errore -> send(EventoRisposta.Errore(messaggio.codiceErrore ?: CodiceErrore.errore_interno, messaggio))
        }
        return true
    }

    private suspend fun ProducerScope<EventoRisposta>.invia(mio: Turno, domanda: Domanda, visto: (EventoRisposta) -> Unit) {
        var chiamata: Call<ResponseBody>? = null
        try {
            val corpo = mio.chiama {
                flusso.invia(domanda.conversazioneId, domanda.chiave, NuovoMessaggio(domanda.testo)).also { chiamata = it }.awaitResponse()
            }
            corpo.use {
                // La pagina di accesso di un Wi-Fi pubblico risponde 200 a tutto.
                if (it.contentType()?.run { "$type/$subtype" } != "text/event-stream") {
                    throw ErroreForesta.Imprevisto(IllegalArgumentException("Non è un flusso di eventi"))
                }
                leggendo(chiamata!!) { inoltra(FlussoSse(it.source()), visto) }
            }
        } finally {
            chiamata?.cancel()
        }
    }

    /** La lettura è bloccante: chi se ne va deve poterla interrompere. */
    private suspend fun leggendo(chiamata: Call<*>, leggi: suspend () -> Unit) = coroutineScope {
        val guardia = launch {
            try {
                awaitCancellation()
            } finally {
                chiamata.cancel()
            }
        }
        try {
            leggi()
        } catch (e: IOException) {
            throw ErroreForesta.ReteAssente(e)
        } catch (e: IllegalArgumentException) { // SerializationException ne è un caso.
            throw ErroreForesta.Imprevisto(e)
        }
        guardia.cancel()
    }

    private suspend fun ProducerScope<EventoRisposta>.inoltra(flusso: FlussoSse, visto: (EventoRisposta) -> Unit) {
        while (true) {
            val evento = eventoDi(flusso.prossimo() ?: throw EOFException("Il flusso si è interrotto")) ?: continue
            visto(evento)
            send(evento)
            if (evento is EventoRisposta.Fine || evento is EventoRisposta.Errore) return
        }
    }

    private companion object {
        /** Tre minuti e mezzo in tutto: dopo tre il server dichiara fallita una risposta ancora in corso. */
        val ATTESE = listOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L, 30_000L, 45_000L, 45_000L, 60_000L)
    }
}

/** Nullo se è un evento che questa app non conosce. Campo per campo: [app.foresta.contratto.models.EventoChat] li ha tutti facoltativi. */
internal fun eventoDi(sse: EventoSse): EventoRisposta? {
    val campi by lazy { FormatoJson.parseToJsonElement(sse.dati).jsonObject }
    return when (sse.nome) {
        "inizio" -> EventoRisposta.Inizio(campi.leggi("domandaId", String.serializer()), campi.leggi("rispostaId", String.serializer()))
        "strumento" -> EventoRisposta.Cerca(StrumentoChat.decode(campi.leggi("strumento", String.serializer())))
        "testo" -> EventoRisposta.Pezzo(campi.leggi("testo", String.serializer()))
        "fonte" -> EventoRisposta.Usata(campi.leggi("fonte", Fonte.serializer()))
        "azione" -> EventoRisposta.Agito(campi.leggi("azione", Azione.serializer()))
        "fine" -> EventoRisposta.Fine(campi.leggi("messaggio", Messaggio.serializer()))
        "errore" -> EventoRisposta.Errore(CodiceErrore.decode(campi.leggi("codice", String.serializer())) ?: CodiceErrore.errore_interno)
        else -> null
    }
}

private fun <T> JsonObject.leggi(nome: String, tipo: DeserializationStrategy<T>): T =
    FormatoJson.decodeFromJsonElement(tipo, this[nome] ?: throw SerializationException("Manca $nome"))
