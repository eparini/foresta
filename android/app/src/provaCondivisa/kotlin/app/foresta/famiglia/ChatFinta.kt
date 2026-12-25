package app.foresta.famiglia

import android.content.Intent
import app.foresta.contratto.models.Autore
import app.foresta.contratto.models.AutoreMessaggio
import app.foresta.contratto.models.Azione
import app.foresta.contratto.models.AzioneCorrezione
import app.foresta.contratto.models.AzioneLista
import app.foresta.contratto.models.CampoCorretto
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Conversazione
import app.foresta.contratto.models.ConversazioneConMessaggi
import app.foresta.contratto.models.Fonte
import app.foresta.contratto.models.Messaggio
import app.foresta.contratto.models.ModificaVoce
import app.foresta.contratto.models.NuovoEvento
import app.foresta.contratto.models.NuovoMessaggio
import app.foresta.contratto.models.PaginaConversazioni
import app.foresta.contratto.models.StatoAzione
import app.foresta.contratto.models.StatoMessaggio
import app.foresta.contratto.models.TipoAzione
import app.foresta.contratto.models.VoceCitata
import app.foresta.contratto.models.VoceDaAggiungere
import app.foresta.dati.FormatoJson
import app.foresta.famiglia.chat.RiconoscimentoVocale
import java.text.Normalizer
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import kotlinx.serialization.KSerializer
import kotlinx.serialization.encodeToString
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okio.BufferedSink

/** Ciò che direbbe il modello. Con [errore] la risposta non riesce. */
class RispostaFinta(
    val pezzi: List<String>,
    val evidenza: String? = null,
    val fonti: List<Fonte> = emptyList(),
    val strumenti: List<String> = listOf("cerca_contenuti", "leggi_contenuto"),
    val errore: String? = null,
    val voci: List<VoceCitata> = emptyList(),
    val azioni: List<AzioneFinta> = emptyList(),
)

/**
 * Un'azione della chat. [esegui] dice che cosa ha creato o cambiato, [annulla] lo riporta com'era. Tutti e due rifiutano
 * con `azione_superata` se intanto qualcuno l'ha toccato.
 */
class AzioneFinta(val scheda: Azione, val esegui: () -> String, val annulla: () -> Unit, val esiste: (String) -> Boolean = { true })

/** La chat del contratto 1.3.0, in memoria. Si usa con il blocco di [BackendFinto]. */
class ChatFinta(private val backend: BackendFinto) {
    class Tenuta(val conversazione: Conversazione, val autoreId: String?, val messaggi: MutableList<Messaggio> = mutableListOf())

    val tutte = mutableListOf<Tenuta>()
    private val risposte = mutableMapOf<String, Triple<String, String, List<String>>>()

    @Volatile
    var risponde: (String) -> RispostaFinta = { RispostaFinta(listOf("Non trovo ", "niente.")) }

    /** Il collegamento cade dopo questi eventi, una volta sola. Il server intanto finisce. */
    @Volatile
    var cadeDopo: Int? = null

    /** Quante riletture trovano ancora la risposta in corso. */
    @Volatile
    var inCorsoPer = 0

    /** Il server rifiuta le prossime domande prima di prenderle: stato e codice. */
    val rifiuti = ArrayDeque<Pair<Int, String>>()

    /** Finché non arriva a zero la risposta resta ferma prima della fine. */
    @Volatile
    var cancello = CountDownLatch(0)

    /** Come dopo 24 ore. */
    fun dimenticaChiavi() = synchronized(backend) { risposte.clear() }

    val domande get() = synchronized(backend) { tutte.flatMap { it.messaggi }.filter { it.autore == AutoreMessaggio.persona }.map { it.testo } }

    fun aggiungi(titolo: String, vararg messaggi: Messaggio, autoreId: String? = backend.io.membroId, quando: OffsetDateTime = adesso()): Tenuta =
        Tenuta(Conversazione(backend.nuovoId(), titolo, quando, quando), autoreId, messaggi.toMutableList()).also { tutte += it }

    fun domanda(testo: String) =
        Messaggio(backend.nuovoId(), AutoreMessaggio.persona, StatoMessaggio.completo, testo, null, emptyList(), adesso())

    fun risposta(
        testo: String,
        evidenza: String? = null,
        fonti: List<Fonte> = emptyList(),
        stato: StatoMessaggio = StatoMessaggio.completo,
        voci: List<VoceCitata> = emptyList(),
    ) = Messaggio(backend.nuovoId(), AutoreMessaggio.foresta, stato, testo, evidenza, fonti, adesso(), voci)

    // Azioni

    private val azioni = mutableMapOf<String, Pair<AzioneFinta, Azione>>()

    /** Com'è adesso, per il server. */
    fun azione(id: String): Azione = synchronized(backend) {
        val (finta, ora) = azioni.getValue(id)
        ora.copy(risultatoId = ora.risultatoId?.takeIf(finta.esiste))
    }

    /** @param daConfermare perché nel contesto c'è il testo di un contenuto (F-CHA-06). */
    fun creaEvento(nuovo: NuovoEvento, daConfermare: Boolean = false): AzioneFinta {
        var id: String? = null
        var etag = ""
        fun attuale() = backend.voci.evento(id!!).also { if (it.etag != etag) throw Rifiuto(409, "azione_superata") }
        return AzioneFinta(
            scheda(TipoAzione.crea_evento, daConfermare).copy(evento = nuovo),
            esegui = {
                val e = if (id == null) {
                    backend.voci.aggiungiEvento(nuovo.titolo, nuovo.giorno, nuovo.ora, persone = nuovo.personeIds.orEmpty(), aree = nuovo.areeIds.orEmpty())
                } else {
                    attuale()
                    backend.voci.cambiaEvento(id!!) { copy(eliminatoIl = null) }
                }
                id = e.id
                etag = backend.voci.evento(e.id).etag
                e.id
            },
            annulla = {
                attuale()
                backend.voci.cambiaEvento(id!!) { copy(eliminatoIl = adesso()) }
                etag = backend.voci.evento(id!!).etag
            },
            esiste = { backend.voci.evento(it).eliminatoIl == null },
        )
    }

    fun correggiTitolo(contenutoId: String, dopo: String): AzioneFinta {
        val prima = backend.contenuti.di(contenutoId).titolo
        fun cambia(da: String, a: String) {
            if (backend.contenuti.di(contenutoId).titolo != da) throw Rifiuto(409, "azione_superata")
            backend.contenuti.cambiaAltrove(contenutoId) { copy(titolo = a) }
        }
        return AzioneFinta(
            scheda(TipoAzione.correggi_contenuto, true).copy(correzione = AzioneCorrezione(contenutoId, prima, listOf(CampoCorretto("titolo", prima, dopo)))),
            esegui = { cambia(prima, dopo); contenutoId },
            annulla = { cambia(dopo, prima) },
        )
    }

    /** @param nuova il nome, se la lista nasce qui. */
    fun modificaLista(vararg aggiunte: String, daConfermare: Boolean = false, id: String = ListeFinte.SPESA, nuova: String? = null): AzioneFinta {
        val lista = if (nuova == null) id else backend.nuovoId()
        val io = Autore(backend.io.membroId!!, "Ema")
        var voci = emptyList<String>()
        return AzioneFinta(
            scheda(TipoAzione.modifica_lista, daConfermare)
                .copy(lista = AzioneLista(nuova ?: backend.liste.lista(id).nome, nuova != null, aggiunte.map { VoceDaAggiungere(it, null) }, emptyList())),
            esegui = {
                if (nuova != null) backend.liste.creaAltrove(nuova, lista)
                if (voci.isEmpty()) {
                    voci = backend.liste.aggiungi(lista, io, *aggiunte)
                } else {
                    voci.forEach { backend.liste.altrove(lista, io, ModificaVoce(it, eliminata = false)) }
                }
                lista
            },
            annulla = {
                if (nuova != null) backend.liste.eliminaAltrove(lista) else voci.forEach { backend.liste.altrove(lista, io, ModificaVoce(it, eliminata = true)) }
            },
        )
    }

    fun scheda(tipo: TipoAzione, daConfermare: Boolean) =
        Azione(backend.nuovoId(), tipo, if (daConfermare) StatoAzione.da_confermare else StatoAzione.eseguita, null)

    internal fun decidi(id: String, conferma: Boolean): MockResponse {
        val (finta, ora) = azioni[id] ?: throw Rifiuto(404, "non_trovato")
        val dopo = when {
            conferma && ora.stato != StatoAzione.eseguita -> ora.copy(stato = StatoAzione.eseguita, risultatoId = finta.esegui())
            !conferma && ora.stato == StatoAzione.eseguita -> ora.copy(stato = StatoAzione.annullata, risultatoId = null).also { finta.annulla() }
            !conferma -> ora.copy(stato = StatoAzione.annullata)
            else -> ora
        }
        azioni[id] = finta to dopo
        return json(Azione.serializer(), azione(id))
    }

    internal fun esegui(r: RecordedRequest, percorso: List<String>): MockResponse {
        val chiave = r.headers["Idempotency-Key"]
        if (percorso.size == 1) {
            if (r.method == "GET") return elenca(r)
            check(CHIAVE.matches(chiave.orEmpty())) { "Chiave non valida" }
            val nuova = risposte[chiave]?.let { (_, id) -> tutte.single { it.conversazione.id == id } }
                ?: aggiungi("").also { risposte[chiave!!] = Triple("", it.conversazione.id, emptyList()) }
            return json(Conversazione.serializer(), nuova.conversazione.copy(titolo = null), 201)
        }
        val tenuta = tutte.find { it.conversazione.id == percorso[1] && it.autoreId == backend.io.membroId } ?: throw Rifiuto(404, "non_trovato")
        return when {
            percorso.size == 3 -> chiedi(tenuta, chiave!!, FormatoJson.decodeFromString(NuovoMessaggio.serializer(), r.body!!.utf8()).testo)
            r.method == "DELETE" -> {
                tutte -= tenuta
                MockResponse.Builder().code(204).build()
            }
            else -> leggi(tenuta, r)
        }
    }

    private fun elenca(r: RecordedRequest): MockResponse {
        val mie = tutte.filter { it.autoreId == backend.io.membroId && it.messaggi.isNotEmpty() }.map { it.conversazione }.sortedByDescending { it.aggiornataIl }
        val (pagina, cursore) = mie.pagina(r)
        return json(PaginaConversazioni.serializer(), PaginaConversazioni(pagina, cursore))
    }

    private fun leggi(tenuta: Tenuta, r: RecordedRequest): MockResponse {
        val ultima = tenuta.messaggi.lastOrNull()
        val messaggi = if (inCorsoPer > 0 && ultima?.autore == AutoreMessaggio.foresta) {
            inCorsoPer--
            tenuta.messaggi.dropLast(1) + ultima.copy(stato = StatoMessaggio.in_corso, testo = "", evidenza = null, fonti = emptyList(), voci = emptyList(), azioni = emptyList(), codiceErrore = null)
        } else {
            tenuta.messaggi
        }
        val (pagina, cursore) = messaggi.asReversed().pagina(r)
        return json(ConversazioneConMessaggi.serializer(), ConversazioneConMessaggi(tenuta.conversazione, pagina.map(::attuale), cursore))
    }

    /** Titolo e disponibilità sono quelli di adesso. */
    private fun attuale(m: Messaggio) = m.copy(
        voci = m.voci?.map { backend.voci.citata(it.tipo, it.id) },
        azioni = m.azioni?.map { if (it.id in azioni) azione(it.id) else it },
    )

    private fun <T> List<T>.pagina(r: RecordedRequest): Pair<List<T>, String?> {
        val da = r.url.queryParameter("cursore")?.toInt() ?: 0
        val fino = da + (r.url.queryParameter("limite")?.toInt() ?: 30)
        return drop(da).take(fino - da) to fino.toString().takeIf { fino < size }
    }

    private fun chiedi(tenuta: Tenuta, chiave: String, testo: String): MockResponse {
        check(CHIAVE.matches(chiave) && testo.length in 1..2_000) { "Domanda non valida" }
        risposte[chiave]?.let { (prima, _, eventi) ->
            if (prima != testo) throw Rifiuto(409, "chiave_riutilizzata")
            if (inCorsoPer > 0) {
                inCorsoPer--
                throw Rifiuto(409, "risposta_in_corso")
            }
            return flusso(eventi.filter { it.startsWith("event: inizio") || it.startsWith("event: fonte") || it.startsWith("event: azione") || it.startsWith("event: fine") || it.startsWith("event: errore") })
        }
        if (tenuta.messaggi.lastOrNull()?.stato == StatoMessaggio.in_corso) throw Rifiuto(409, "risposta_in_corso")
        rifiuti.removeFirstOrNull()?.let { (stato, codice) -> throw Rifiuto(stato, codice) }
        val r = risponde(testo)
        // Il server salva il testo ripulito: senza caratteri invisibili e con gli accenti uniti.
        val domanda = domanda(Normalizer.normalize(testo.replace("\u200B", ""), Normalizer.Form.NFC))
        val risposta = risposta(r.pezzi.joinToString(""), r.evidenza, r.fonti, if (r.errore == null) StatoMessaggio.completo else StatoMessaggio.errore, r.voci)
            .copy(
                codiceErrore = r.errore?.let(CodiceErrore::valueOf),
                azioni = r.azioni.map { finta ->
                    val scheda = finta.scheda.copy(risultatoId = if (finta.scheda.stato == StatoAzione.eseguita) finta.esegui() else null)
                    scheda.also { azioni[it.id] = finta to it }
                },
            )
        tenuta.messaggi += listOf(domanda, risposta)
        tutte[tutte.indexOf(tenuta)] = Tenuta(
            tenuta.conversazione.copy(titolo = tenuta.conversazione.titolo?.ifEmpty { null } ?: testo.take(80), aggiornataIl = adesso()),
            tenuta.autoreId,
            tenuta.messaggi,
        )
        val eventi = listOf(evento("inizio", """{"domandaId":"${domanda.id}","rispostaId":"${risposta.id}"}"""), ": vivo\n\n") +
            r.strumenti.map { evento("strumento", """{"strumento":"$it"}""") } +
            r.pezzi.map { evento("testo", """{"testo":${FormatoJson.encodeToString(it)}}""") } +
            r.fonti.map { evento("fonte", """{"fonte":${FormatoJson.encodeToString(Fonte.serializer(), it)}}""") } +
            risposta.azioni.orEmpty().map { evento("azione", """{"azione":${FormatoJson.encodeToString(Azione.serializer(), it)}}""") } +
            if (r.errore == null) {
                evento("fine", """{"messaggio":${FormatoJson.encodeToString(Messaggio.serializer(), risposta)}}""")
            } else {
                evento("errore", """{"codice":"${r.errore}"}""")
            }
        risposte[chiave] = Triple(testo, tenuta.conversazione.id, eventi)
        return flusso(eventi)
    }

    private fun evento(nome: String, dati: String) = "event: $nome\ndata: $dati\n\n"

    private fun flusso(eventi: List<String>): MockResponse {
        val risposta = MockResponse.Builder().addHeader("Content-Type", "text/event-stream")
        cadeDopo?.let { quanti ->
            cadeDopo = null
            val arrivati = eventi.take(quanti).joinToString("").encodeToByteArray()
            return risposta.body(object : MockResponseBody {
                override val contentLength = arrivati.size + 1L // L'ultimo byte non arriverà.
                override fun writeTo(sink: BufferedSink) {
                    sink.write(arrivati).flush()
                }
            }).onResponseEnd(SocketEffect.CloseSocket()).build()
        }
        val attesa = cancello
        return risposta.body(object : MockResponseBody {
            override val contentLength = -1L
            override fun writeTo(sink: BufferedSink) {
                eventi.forEachIndexed { indice, evento ->
                    if (indice == eventi.lastIndex) attesa.await()
                    sink.writeUtf8(evento).flush()
                }
            }
        }).build()
    }

    private fun adesso(): OffsetDateTime = OffsetDateTime.now(ZoneOffset.UTC)

    private fun <T> json(tipo: KSerializer<T>, valore: T, stato: Int = 200) = MockResponse.Builder().code(stato)
        .addHeader("Content-Type", "application/json").body(FormatoJson.encodeToString(tipo, valore)).build()

    private companion object {
        val CHIAVE = Regex("^[A-Za-z0-9_-]{16,64}$")
    }
}

/** Nessuno ascolta davvero: l'esito lo decide la prova. */
class VoceFinta(var presente: Boolean = true) : RiconoscimentoVocale {
    override fun disponibile() = presente
    override fun richiesta() = Intent("app.foresta.prova.VOCE")
}
