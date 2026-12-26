package app.foresta.famiglia

import android.content.Context
import app.foresta.contratto.models.AccessoGoogle as CorpoGoogle
import app.foresta.contratto.models.Area
import app.foresta.contratto.models.Briefing
import app.foresta.contratto.models.Caricamento
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.Conteggi
import app.foresta.contratto.models.Contenuto
import app.foresta.contratto.models.ContenutoCreato
import app.foresta.contratto.models.EliminazioneFamiglia
import app.foresta.contratto.models.Esportazione
import app.foresta.contratto.models.Famiglia
import app.foresta.contratto.models.IconaArea
import app.foresta.contratto.models.Invito
import app.foresta.contratto.models.InvitoRicevuto
import app.foresta.contratto.models.InvitoRicevutoMembriInner
import app.foresta.contratto.models.Io
import app.foresta.contratto.models.Membro
import app.foresta.contratto.models.ModificaArea
import app.foresta.contratto.models.ModificaContenuto
import app.foresta.contratto.models.ModificaMembro
import app.foresta.contratto.models.Notifica
import app.foresta.contratto.models.NuovaArea
import app.foresta.contratto.models.NuovaFamiglia
import app.foresta.contratto.models.NuovoContenuto
import app.foresta.contratto.models.NuovoInvito
import app.foresta.contratto.models.NuovoMembro
import app.foresta.contratto.models.OrdineAree
import app.foresta.contratto.models.PaginaContenuti
import app.foresta.contratto.models.RefreshToken
import app.foresta.contratto.models.Ruolo
import app.foresta.contratto.models.Salute
import app.foresta.contratto.models.Sessione
import app.foresta.contratto.models.StatoEsportazione
import app.foresta.contratto.models.Trascrizione
import app.foresta.contratto.models.UrlLettura
import app.foresta.dati.ArchivioListe
import app.foresta.dati.Cifra
import app.foresta.dati.DepositoBozze
import app.foresta.dati.DepositoToken
import app.foresta.dati.Foresta
import app.foresta.dati.FormatoJson
import app.foresta.famiglia.accesso.AccessoGoogle
import app.foresta.famiglia.accesso.EsitoGoogle
import java.io.File
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.net.URI
import java.time.Clock
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import javax.crypto.AEADBadTagException
import javax.net.SocketFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.ConnectionPool
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okio.Buffer

/**
 * Il server del contratto, in memoria e con dati inventati. Copia le regole di
 * `backend/src/Foresta.Application` che l'app deve saper trattare.
 */
class BackendFinto : AutoCloseable {
    private val server = MockWebServer()
    val richieste = CopyOnWriteArrayList<RecordedRequest>()

    var io = Io(ulid('U'), "ema@example.com", null, null, emptyList(), puoCreareFamiglia = true)
    var famiglia: Famiglia? = null

    /** Gli errori con cui il server risponde alle prossime creazioni. */
    val guasti = ArrayDeque<Int>()

    /** Al posto di quelli veri, per provare numeri più grandi. */
    var conteggi: Conteggi? = null
    val contenuti = ContenutiFinti(this)
    val caricamenti = CaricamentiFinti(this)
    val chat = ChatFinta(this)
    val voci = VociFinte(this)
    val giornata = GiornataFinta(this)
    val liste = ListeFinte(this)

    /** Le attese della chat, che qui non aspettano. */
    val pause = CopyOnWriteArrayList<Long>()

    /** Ciò che risponde l'archivio dei file. */
    var file: () -> MockResponse = { MockResponse.Builder().body("contenuto inventato").build() }

    /** Audio che si leggono a pezzi, per contenuto. */
    val suoni = ConcurrentHashMap<String, ByteArray>()

    /** Le trascrizioni pronte, per contenuto. */
    val trascrizioni = ConcurrentHashMap<String, Trascrizione>()

    /** Gli indirizzi firmati già dati scadono, come dopo cinque minuti. */
    @Volatile
    var scaduti = 0

    /** Quanti indirizzi firmati ha dato. */
    @Volatile
    var indirizzi = 0
        private set

    /** Le connessioni cadono, come senza rete. */
    @Volatile
    var offline = false

    /** Le richieste arrivate mentre non rispondeva. */
    @Volatile
    var cadute = 0
        private set

    /** In aereo: nessuna connessione si apre e le richieste non partono, mentre con [offline] non si sa. */
    @Volatile
    var aereo = false
        set(valore) {
            field = valore
            // Una connessione rimasta aperta farebbe partire la richiesta. Quelle in uso si aspettano.
            val limite = System.nanoTime() + 10_000_000_000
            while (valore && pozzi.sumOf { it.evictAll(); it.connectionCount() } > 0) {
                check(System.nanoTime() < limite) { "Connessioni ancora in uso" }
                Thread.sleep(5)
            }
        }
    private val pozzi = CopyOnWriteArrayList<ConnectionPool>()

    /** Il server non c'è, anche se il telefono ha la rete. */
    @Volatile
    var spento = false

    /** Lo stesso, ma chi gli sta davanti risponde con questo stato. */
    @Volatile
    var davanti: Int? = null

    /**
     * Quante delle prossime modifiche sono eseguite, ma con la risposta persa. OkHttp ripete da solo
     * una volta se la connessione era già aperta: perché l'app se ne accorga ne servono due.
     */
    @Volatile
    var rispostePerse = 0

    /** Quante modifiche rifiutare perché scrivono in troppi: non salva nulla, e chiede di ripetere. */
    @Volatile
    var occupato = 0

    /** Finché non arriva a zero le letture aspettano, come con una rete lenta. */
    @Volatile
    var letture = CountDownLatch(0)

    /** Lo stesso per le modifiche: il server le riceve, ma non le ha ancora eseguite. */
    @Volatile
    var modifiche = CountDownLatch(0)

    /** Lo stesso per l'archivio dei file. */
    @Volatile
    var archivio = CountDownLatch(0)

    /** Mentre la chat aspetta di ricontrollare: per esempio Android ferma l'app per un giorno. */
    @Volatile
    var durantePausa: () -> Unit = {}

    /** Dopo aver eseguito una richiesta, prima che la risposta parta. */
    @Volatile
    var primaDiRispondere: (RecordedRequest) -> Unit = {}

    /** Quante modifiche sono state eseguite, o respinte. */
    @Volatile
    var eseguite = 0
        private set

    /** I file chiesti, anche se non ancora dati. */
    @Volatile
    var fileChiesti = 0
        private set

    /** Le modifiche ricevute, anche se non ancora eseguite. */
    @Volatile
    var inAttesa = 0
        private set

    /** La sessione vera: ogni refresh token vale una volta, l'ultimo ruotato si può ripresentare. */
    private class SessioneFinta(var refresh: String, var precedente: String? = null, var accesso: String? = null) {
        val passati = mutableSetOf<String>()
    }

    private var sessione: SessioneFinta? = SessioneFinta("refresh")
    private var token = 0
    val sessioneAperta @Synchronized get() = sessione != null

    private val creazioni = mutableMapOf<String, Pair<String, MockResponse>>()

    /** Come dopo 24 ore. */
    @Synchronized
    fun dimenticaChiavi() = creazioni.clear()
    private var contatore = 0
    private var versione = 0

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                // All'arrivo e non dopo le attese: ciò che un'app ha mandato prima di morire un server vero lo esegue.
                if (synchronized(this@BackendFinto) { request.headers[AppFinta.INTESTAZIONE] in morte }) return caduta
                if (request.method == "GET") {
                    letture.await()
                    if (request.url.encodedPath.startsWith("/file/")) {
                        val blocco = archivio // Prima di dirsi chiesto, come per le modifiche.
                        fileChiesti++
                        blocco.await()
                    }
                } else if ("auth/" !in request.url.encodedPath) {
                    val blocco = modifiche // Prima di dirsi arrivata: chi la vede può già cambiarlo per la successiva.
                    inAttesa++
                    blocco.await()
                }
                return synchronized(this@BackendFinto) {
                    esito(request).also { if (request.method != "GET" && "auth/" !in request.url.encodedPath) eseguite++ }
                }.also { primaDiRispondere(request) }
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    private fun esito(request: RecordedRequest): MockResponse {
        if (offline || spento) {
            cadute++
            return caduta
        }
        davanti?.let { return MockResponse.Builder().code(it).body("<html>").build() }
        richieste += request
        if (occupato > 0 && request.method != "GET" && "auth/" !in request.url.encodedPath) {
            occupato--
            return problema(503, "scritture_in_corso", null).newBuilder().addHeader("Retry-After", "1").build()
        }
        val risposta = rispondi(request)
        if (request.url.encodedPath.endsWith("/completa") && caricamenti.muto(request.url.pathSegments.let { it[it.size - 2] })) return caduta
        if (rispostePerse > 0 && request.method != "GET" && "auth/" !in request.url.encodedPath) {
            rispostePerse--
            return caduta
        }
        return risposta
    }

    private val ambiti = CopyOnWriteArrayList<CoroutineScope>()

    /** I lavori in sottofondo di [app] finiscono con la prova: sopravvivendo guasterebbero la successiva. */
    fun segui(app: Dipendenze): Dipendenze = app.also { ambiti += it.operazioni.ambito }

    /** Da qui nessuno risponde più, ma l'app va avanti. */
    fun spegni() = server.close()

    override fun close() {
        ambiti.forEach { it.cancel() }
        letture.countDown()
        modifiche.countDown()
        archivio.countDown()
        chat.cancello.countDown()
        server.close()
    }

    /** L'app in vita su ogni telefono, cioè su ogni deposito. */
    private val vive = IdentityHashMap<DepositoToken, AppFinta>()
    private val morte = mutableSetOf<String>()

    /**
     * Un telefono ha un solo processo dell'app: quella nuova parte quando la vecchia è finita. Nelle prove i suoi
     * lavori in sottofondo girano ancora, ma da qui non arrivano al server e non scrivono più i token: con un
     * rinnovo in ritardo revocherebbero la sessione di quella nuova.
     */
    @Synchronized
    private fun avviata(deposito: DepositoToken): AppFinta {
        vive.remove(deposito)?.let {
            it.muore()
            morte += it.nome
        }
        return AppFinta("${vive.size + morte.size}", deposito).also { vive[deposito] = it }
    }

    /**
     * L'app chiama l'indirizzo di sviluppo, l'unico ammesso in chiaro: qui le connessioni arrivano
     * a questo server, senza toccare la configurazione di rete. Con lo stesso [deposito] è un riavvio: vedi [avviata].
     */
    fun foresta(deposito: DepositoToken, copia: DepositoBozze? = null, orologio: Clock = Clock.systemUTC(), modificheListe: ArchivioListe? = null, eliminati: File? = null): Foresta {
        val app = avviata(deposito)
        return Foresta(
            "http://10.0.2.2:8080/v1/",
            app,
            client = OkHttpClient.Builder().addInterceptor(app).socketFactory(Deviazione(server.port) { aereo }).connectionPool(ConnectionPool().also { pozzi += it }).build(),
            pausa = {
                pause += it
                durantePausa()
            },
            copia = copia,
            modificheListe = modificheListe,
            orologio = orologio,
            eliminati = eliminati,
        )
    }

    fun conFamiglia(vararg altri: Membro): BackendFinto {
        io = io.copy(membroId = ulid('E'), ruolo = Ruolo.amministratore, puoCreareFamiglia = false)
        famiglia = Famiglia(
            ulid('F'),
            "Casa nostra",
            listOf(membro('E', "Ema", Colore.bosco, Ruolo.amministratore)) + altri,
            emptyList(),
            areeIniziali(),
        )
        return this
    }

    fun conInvito(): BackendFinto {
        io = io.copy(
            email = "paola@example.com",
            puoCreareFamiglia = false,
            invitiRicevuti = listOf(
                InvitoRicevuto(
                    ulid('P'),
                    "Casa nostra",
                    "Ema",
                    listOf(
                        InvitoRicevutoMembriInner("Ema", Colore.bosco),
                        InvitoRicevutoMembriInner("Sara", Colore.sole),
                        InvitoRicevutoMembriInner("Giulia", Colore.petalo),
                        InvitoRicevutoMembriInner("Marco", Colore.germoglio),
                    ),
                    OffsetDateTime.now(ZoneOffset.UTC).plusDays(5),
                ),
            ),
        )
        return this
    }

    /** Un altro amministratore cambia un membro. */
    @Synchronized
    fun cambiaAltrove(id: String, cambia: Membro.() -> Membro) = aggiorna {
        copy(membri = membri.map { if (it.id == id) it.cambia().copy(etag = etag()) else it })
    }

    /** Un altro amministratore cambia un'area. */
    @Synchronized
    fun cambiaAreaAltrove(id: String, cambia: Area.() -> Area) = aggiorna {
        copy(aree = aree.map { if (it.id == id) it.cambia().copy(etag = etag()) else it })
    }

    /** Da qui ogni 401 dice perché, finché non accede qualcuno (F-ESP-02). */
    private var eliminata = false

    /** Un altro amministratore elimina la famiglia. */
    @Synchronized
    fun eliminaAltrove() {
        sessione = null
        eliminata = true
        famiglia = null
        io = io.copy(membroId = null, ruolo = null)
    }

    /** L'ultima esportazione chiesta. La prova la porta avanti: qui non diventa pronta da sola. */
    @Volatile
    var esportazione: Esportazione? = null

    /** Quante ne ha preparate. */
    @Volatile
    var esportazioni = 0
        private set

    private fun esportazioni(r: RecordedRequest, id: String?): MockResponse {
        if (io.ruolo != Ruolo.amministratore) return problema(403, "solo_amministratore")
        if (r.method == "POST") {
            guasti.removeFirstOrNull()?.let { return problema(it, if (it == 429) "troppe_richieste" else "errore_interno") }
            val attuale = esportazione?.takeIf { it.stato == StatoEsportazione.in_preparazione }
                ?: Esportazione(nuovoId(), StatoEsportazione.in_preparazione, OffsetDateTime.now(ZoneOffset.UTC)).also { esportazioni++ }
            esportazione = attuale
            return json(Esportazione.serializer(), attuale, 202)
        }
        val chiesta = esportazione?.takeIf { it.id == id } ?: return problema(404, "non_trovato")
        val indirizzo = UrlLettura(URI("http://10.0.2.2:8080/file/esportazione?firma=${++indirizzi}"), OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(5))
        return json(Esportazione.serializer(), chiesta.copy(download = indirizzo.takeIf { chiesta.stato == StatoEsportazione.pronta }))
    }

    /** Come quando un altro amministratore rimuove chi sta usando l'app. */
    @Synchronized
    fun revocaSessione() {
        sessione = null
    }

    private fun rispondi(r: RecordedRequest): MockResponse = try {
        eseguita(r)
    } catch (e: Rifiuto) {
        problema(e.stato, e.codice, e.esistenteId)
    }

    private fun nonValida() = problema(401, if (eliminata) "famiglia_eliminata" else "sessione_non_valida")

    private fun eseguita(r: RecordedRequest): MockResponse {
        if (r.url.encodedPath.startsWith("/carico/")) {
            return caricamenti.scrivi(r)?.let { MockResponse.Builder().code(it).build() } ?: caduta
        }
        if (r.url.encodedPath.startsWith("/file/")) {
            // L'archivio dei file non è l'API: il token non gli deve arrivare.
            if (r.headers["Authorization"] != null) return MockResponse.Builder().code(400).build()
            return suoni[r.url.pathSegments[1]]?.let { suono(it, r) } ?: file()
        }
        val percorso = r.url.encodedPath.removePrefix("/v1/").split('/')
        val chiamata = "${r.method} ${percorso.joinToString("/")}"
        if (chiamata == "GET salute") return json(Salute.serializer(), Salute(Salute.Stato.attivo, "prova"))
        when (chiamata) {
            "POST auth/google" -> {
                leggi(CorpoGoogle.serializer(), r)
                sessione = SessioneFinta("")
                eliminata = false
                return ruota()
            }
            "POST auth/rinnova" -> {
                val presentato = leggi(RefreshToken.serializer(), r).refreshToken
                val attuale = sessione ?: return nonValida()
                if (presentato == attuale.precedente) return json(attuale)
                if (presentato == attuale.refresh) return ruota()
                // Un riuso revoca la sessione di quel token, non quella di chi è entrato dopo.
                if (presentato in attuale.passati) sessione = null
                return problema(401, "sessione_non_valida")
            }
        }
        if (r.headers["Authorization"] != sessione?.accesso?.let { "Bearer $it" }) return nonValida()
        if (chiamata == "POST auth/esci") {
            sessione = null
            giornata.dispositivi.clear()
            return VUOTA
        }
        if (chiamata == "GET io") return json(Io.serializer(), io)
        if (r.method == "PATCH" && r.headers["If-Match"] == null) return problema(428, "versione_mancante")
        if (percorso[0] == "azioni") return chat.decidi(percorso[1], conferma = percorso[2] == "conferma")
        if (percorso[0] == "conversazioni") return chat.esegui(r, percorso)
        if (percorso[0] == "esportazioni" && famiglia != null) return esportazioni(r, percorso.getOrNull(1))
        r.headers["Idempotency-Key"]?.let { chiave ->
            guasti.removeFirstOrNull()?.let { return problema(it, "errore_interno") }
            val corpo = r.body?.utf8().orEmpty()
            if (chiamata == "POST contenuti") {
                if (famiglia == null || io.membroId == null) return problema(404, "non_trovato")
                val nuovo = leggi(NuovoContenuto.serializer(), r)
                if (nuovo.file != null) return json(ContenutoCreato.serializer(), caricamenti.crea(chiave, nuovo), 201)
            }
            creazioni[chiave]?.let { (prima, risposta) ->
                return if (prima == corpo) risposta else problema(409, "chiave_riutilizzata")
            }
            return crea(chiamata, r).also { if (it.status.contains("201")) creazioni[chiave] = corpo to it }
        }
        if (percorso[0] in setOf("calendario", "eventi", "pagamenti") && famiglia != null) return voci.esegui(r, percorso)
        if (percorso[0] == "liste" && famiglia != null && io.membroId != null) return liste.esegui(r, percorso)
        if (percorso[0] == "dispositivi") {
            if (r.method == "PUT") giornata.registra(percorso[1], r) else giornata.dispositivi.remove(percorso[1])
            return VUOTA
        }
        if (percorso[0] == "inviti") return rispostaInvito(percorso[1], percorso[2])
        val nucleo = famiglia ?: return problema(404, "non_trovato")
        if (percorso[0] == "contenuti" || percorso[0] == "cestino") return suiContenuti(r, percorso)
        val id = percorso.getOrNull(2)
        return when ("${r.method} ${percorso.take(2).joinToString("/")}") {
            "GET famiglia" -> json(Famiglia.serializer(), nucleo)
            "GET notifiche/${percorso.getOrNull(1)}" -> json(Notifica.serializer(), giornata.notifica(percorso[1]))
            "GET briefing" -> json(Briefing.serializer(), giornata.briefing())
            "GET archivio/conteggi" -> json(Conteggi.serializer(), conteggi ?: contenuti.conta())
            "POST famiglia/elimina" -> {
                if (io.ruolo != Ruolo.amministratore) return problema(403, "solo_amministratore")
                val nome = leggi(EliminazioneFamiglia.serializer(), r).nomeConferma
                if (!nome.trim().equals(nucleo.nome, ignoreCase = true)) return problema(400, "dati_non_validi")
                eliminaAltrove()
                MockResponse.Builder().code(202).build()
            }
            "PATCH famiglia/membri" -> modificaMembro(nucleo, id!!, r)
            "DELETE famiglia/membri" -> {
                if (nucleo.senzaAmministratori { filter { it.id != id } }) return problema(409, "ultimo_amministratore")
                if (id == io.membroId) {
                    sessione = null
                    io = io.copy(membroId = null, ruolo = null)
                }
                aggiorna { copy(membri = membri.filter { it.id != id }, inviti = inviti.filter { it.membroId != id }) }
                VUOTA
            }
            "DELETE famiglia/inviti" -> {
                if (nucleo.inviti.none { it.id == id }) return problema(404, "non_trovato")
                aggiorna { copy(inviti = inviti.filter { it.id != id }) }
                VUOTA
            }
            "PATCH famiglia/aree" -> modificaArea(nucleo, id!!, r)
            "PUT famiglia/ordine-aree" -> {
                val ids = leggi(OrdineAree.serializer(), r).areeIds.toList()
                val attive = nucleo.aree.filter { !it.archiviata }
                if (ids.toSet() != attive.map { it.id }.toSet()) return problema(409, "elenco_aree_superato")
                aggiorna {
                    copy(aree = ids.map { i -> attive.single { it.id == i }.copy(etag = etag()) } + aree.filter { it.archiviata })
                }
                json(ListSerializer(Area.serializer()), famiglia!!.aree)
            }
            else -> problema(404, "non_trovato")
        }
    }

    private fun crea(chiamata: String, r: RecordedRequest): MockResponse = when (chiamata) {
        "POST eventi", "POST pagamenti" -> voci.esegui(r, listOf(chiamata.removePrefix("POST ")))
        "POST contenuti" ->
            json(ContenutoCreato.serializer(), ContenutoCreato(contenuti.crea(leggi(NuovoContenuto.serializer(), r)), null), 201)
        "POST famiglia" -> {
            val corpo = leggi(NuovaFamiglia.serializer(), r)
            conFamiglia()
            aggiorna {
                copy(
                    nome = corpo.nome,
                    membri = listOf(membri[0].copy(nome = corpo.nomeMembro, colore = corpo.colore)),
                    aree = aree.filter { a -> a.protetta || corpo.areeIniziali!!.any { it.value == a.id } },
                )
            }
            json(Famiglia.serializer(), famiglia!!, 201)
        }
        "POST famiglia/membri" -> {
            val corpo = leggi(NuovoMembro.serializer(), r)
            val nuovo = Membro(nuovoId(), corpo.nome, corpo.soprannomi.orEmpty(), corpo.colore, false, null, null, etag())
            aggiorna { copy(membri = membri + nuovo) }
            json(Membro.serializer(), nuovo, 201)
        }
        "POST famiglia/inviti" -> {
            val corpo = leggi(NuovoInvito.serializer(), r)
            val esistente = famiglia!!.membri.find { it.id == corpo.membroId }
            if (famiglia!!.inviti.any { it.email == corpo.email }) {
                problema(409, "gia_presente")
            } else {
                val invito = Invito(
                    nuovoId(),
                    esistente?.nome ?: corpo.nome!!,
                    esistente?.colore ?: corpo.colore!!,
                    corpo.email,
                    corpo.membroId,
                    OffsetDateTime.now(ZoneOffset.UTC).plusDays(7),
                )
                aggiorna { copy(inviti = inviti + invito) }
                json(Invito.serializer(), invito, 201)
            }
        }
        "POST famiglia/aree" -> {
            val corpo = leggi(NuovaArea.serializer(), r)
            if (famiglia!!.aree.size >= 50) {
                problema(400, "dati_non_validi")
            } else if (famiglia!!.aree.any { it.nome.equals(corpo.nome, ignoreCase = true) }) {
                problema(409, "nome_gia_usato")
            } else {
                val area = Area(nuovoId(), corpo.nome, IconaArea.altro, false, false, etag())
                aggiorna { copy(aree = aree.filter { !it.protetta } + area + aree.filter { it.protetta }) }
                json(Area.serializer(), area, 201)
            }
        }
        else -> problema(404, "non_trovato")
    }

    private fun suono(dati: ByteArray, r: RecordedRequest): MockResponse {
        if (r.url.queryParameter("firma")!!.toInt() <= scaduti) return MockResponse.Builder().code(403).build()
        val (da, a) = Regex("bytes=(\\d+)-(\\d+)").matchEntire(r.headers["Range"].orEmpty())!!.destructured
        val pezzo = dati.copyOfRange(da.toInt(), minOf(a.toInt() + 1, dati.size))
        return MockResponse.Builder().code(206).body(Buffer().write(pezzo)).build()
    }

    private fun suiContenuti(r: RecordedRequest, percorso: List<String>): MockResponse {
        val id = percorso.getOrNull(1)
        return when ("${r.method} ${listOfNotNull(percorso[0], id?.let { "id" }, percorso.getOrNull(2)).joinToString("/")}") {
            "GET contenuti" -> json(PaginaContenuti.serializer(), contenuti.elenca(r.url))
            "GET contenuti/id" -> json(Contenuto.serializer(), contenuti.leggi(id!!).copy(collegati = voci.collegati(id)))
            "PATCH contenuti/id" -> json(
                Contenuto.serializer(),
                contenuti.modifica(id!!, r.headers["If-Match"], leggi(ModificaContenuto.serializer(), r)),
            )
            "DELETE contenuti/id" -> VUOTA.also {
                contenuti.elimina(id!!)
                voci.eliminaCon(id, r.url.queryParameter("eliminaCollegati") == "true")
            }
            "GET contenuti/id/file" -> json(
                UrlLettura.serializer(),
                UrlLettura(URI(contenuti.file(id!!, r.url.queryParameter("variante"), ++indirizzi)), OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(5)),
            )
            "GET contenuti/id/trascrizione" -> json(Trascrizione.serializer(), trascrizioni[contenuti.leggi(id!!).id] ?: throw Rifiuto(404, "non_trovato"))
            "POST contenuti/id/completa" -> json(Contenuto.serializer(), caricamenti.completa(id!!), 202)
            "POST contenuti/id/caricamento" -> json(Caricamento.serializer(), caricamenti.rinnova(id!!))
            "POST contenuti/id/riprova" -> json(Contenuto.serializer(), contenuti.riprova(id!!), 202)
            "POST contenuti/id/ripristina" -> json(Contenuto.serializer(), contenuti.ripristina(id!!).also { voci.ripristinaCon(id) })
            "DELETE cestino" -> MockResponse.Builder().code(202).build().also { contenuti.svuota() }
            else -> problema(404, "non_trovato")
        }
    }

    private fun rispostaInvito(id: String, azione: String): MockResponse {
        if (io.invitiRicevuti.none { it.id == id }) return problema(410, "invito_non_valido")
        io = io.copy(invitiRicevuti = emptyList())
        if (azione == "rifiuta") return VUOTA
        val email = io.email
        conFamiglia(
            membro('S', "Sara", Colore.sole, Ruolo.membro),
            membro('P', "Paola", Colore.lilla, Ruolo.membro),
        )
        io = io.copy(email = email, membroId = ulid('P'), ruolo = Ruolo.membro)
        return json(Famiglia.serializer(), famiglia!!)
    }

    private fun modificaMembro(nucleo: Famiglia, id: String, r: RecordedRequest): MockResponse {
        val membro = nucleo.membri.find { it.id == id } ?: return problema(404, "non_trovato")
        val corpo = leggi(ModificaMembro.serializer(), r)
        if (r.headers["If-Match"] != membro.etag) return problema(412, "versione_superata")
        if (corpo.ruolo != null && !membro.haAccount) return problema(409, "stato_non_compatibile")
        val nuovo = membro.copy(
            nome = corpo.nome ?: membro.nome,
            soprannomi = corpo.soprannomi ?: membro.soprannomi,
            colore = corpo.colore ?: membro.colore,
            ruolo = corpo.ruolo ?: membro.ruolo,
            etag = etag(),
        )
        if (nucleo.senzaAmministratori { map { if (it.id == id) nuovo else it } }) return problema(409, "ultimo_amministratore")
        aggiorna { copy(membri = membri.map { if (it.id == id) nuovo else it }) }
        if (id == io.membroId) io = io.copy(ruolo = nuovo.ruolo)
        return json(Membro.serializer(), nuovo)
    }

    private fun modificaArea(nucleo: Famiglia, id: String, r: RecordedRequest): MockResponse {
        val area = nucleo.aree.find { it.id == id } ?: return problema(404, "non_trovato")
        val corpo = leggi(ModificaArea.serializer(), r)
        if (r.headers["If-Match"] != area.etag) return problema(412, "versione_superata")
        if (corpo.archiviata == true && area.protetta) return problema(409, "area_protetta")
        if (nucleo.aree.any { it.id != id && it.nome.equals(corpo.nome, ignoreCase = true) }) return problema(409, "nome_gia_usato")
        val nuova = area.copy(
            nome = corpo.nome ?: area.nome,
            archiviata = corpo.archiviata ?: area.archiviata,
            etag = etag(),
        )
        aggiorna { copy(aree = aree.map { if (it.id == id) nuova else it }) }
        return json(Area.serializer(), nuova)
    }

    private fun Famiglia.senzaAmministratori(dopo: List<Membro>.() -> List<Membro>) =
        membri.dopo().none { it.ruolo == Ruolo.amministratore }

    private fun aggiorna(cambia: Famiglia.() -> Famiglia) {
        famiglia = famiglia!!.cambia()
    }

    internal fun etag() = "\"v${++versione}\""
    internal fun nuovoId() = "01JFRX" + (++contatore).toString().padStart(20, '0')

    private fun ruota(): MockResponse {
        val attuale = sessione!!
        attuale.precedente?.let(attuale.passati::add)
        attuale.precedente = attuale.refresh
        attuale.refresh = "refresh-${++token}"
        attuale.accesso = "accesso-$token"
        return json(attuale)
    }

    private fun json(s: SessioneFinta): MockResponse {
        val adesso = OffsetDateTime.now(ZoneOffset.UTC)
        return json(Sessione.serializer(), Sessione(s.accesso!!, adesso.plusMinutes(30), s.refresh, adesso.plusDays(60)))
    }

    companion object {
        private val VUOTA = MockResponse.Builder().code(204).build()
        private val caduta = MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()

        fun ulid(lettera: Char) = "01JFRX" + "0".repeat(19) + lettera

        fun membro(
            lettera: Char,
            nome: String,
            colore: Colore,
            ruolo: Ruolo? = null,
            soprannomi: List<String> = emptyList(),
        ) = Membro(ulid(lettera), nome, soprannomi, colore, ruolo != null, ruolo, null, "\"$lettera\"")

        fun areeIniziali() = listOf("Casa", "Auto", "Salute", "Scuola", "Redditi", "Bollette", "Altro").map {
            Area("area-${it.lowercase()}", it, IconaArea.valueOf(it.lowercase()), false, it == "Altro", "\"$it\"")
        }

        private fun <T> leggi(tipo: KSerializer<T>, r: RecordedRequest): T =
            FormatoJson.decodeFromString(tipo, r.body!!.utf8())

        private fun <T> json(tipo: KSerializer<T>, valore: T, stato: Int = 200) = MockResponse.Builder().code(stato)
            .addHeader("Content-Type", "application/json").body(FormatoJson.encodeToString(tipo, valore)).build()

        private fun problema(stato: Int, codice: String, esistenteId: String? = null) = MockResponse.Builder().code(stato)
            .addHeader("Content-Type", "application/problem+json")
            .body(
                """{"title":"Errore","status":$stato,"codice":"$codice"${esistenteId?.let { ",\"contenutoEsistenteId\":\"$it\"" }.orEmpty()}}""",
            ).build()
    }
}

private class Deviazione(private val porta: Int, private val aereo: () -> Boolean) : SocketFactory() {
    override fun createSocket(): Socket = object : Socket() {
        override fun connect(endpoint: SocketAddress?, timeout: Int) {
            if (aereo()) throw ConnectException("in aereo")
            super.connect(InetSocketAddress("127.0.0.1", porta), timeout)
        }
    }
    override fun createSocket(host: String?, port: Int) = throw UnsupportedOperationException()
    override fun createSocket(host: String?, port: Int, l: InetAddress?, lp: Int) = throw UnsupportedOperationException()
    override fun createSocket(host: InetAddress?, port: Int) = throw UnsupportedOperationException()
    override fun createSocket(a: InetAddress?, p: Int, l: InetAddress?, lp: Int) = throw UnsupportedOperationException()
}

/** Senza Keystore. Si legge solo con un altro giro, come quella vera. */
class CifraFinta : Cifra {
    /** Il Keystore ha un guasto passeggero. */
    @Volatile
    var guasta = false

    /** Guasti che vanno e vengono: si chiede ogni volta. */
    @Volatile
    var capriccio: () -> Boolean = { false }

    /** Con un'altra non si leggono più le voci di prima. */
    @Volatile
    var chiave: Byte = 1
    private fun gira(dati: ByteArray) = ByteArray(dati.size) { (dati[it].toInt() xor 0x5A).toByte() }
    private fun controlla() = check(!guasta && !capriccio()) { "inventato" }
    override fun cifra(testo: String): ByteArray {
        controlla()
        return byteArrayOf(chiave) + gira(testo.encodeToByteArray())
    }
    override fun decifra(dati: ByteArray): String {
        controlla()
        if (dati[0] != chiave) throw AEADBadTagException()
        return gira(dati.copyOfRange(1, dati.size)).decodeToString()
    }
}

/** Un processo dell'app: firma le sue richieste e, finito, non scrive più. */
private class AppFinta(val nome: String, private val deposito: DepositoToken) : DepositoToken, Interceptor {
    private var viva = true

    @Synchronized
    fun muore() {
        viva = false
    }

    @Synchronized
    private fun seViva(scrivi: () -> Unit) {
        if (viva) scrivi()
    }

    override fun leggi() = deposito.leggi()
    override fun scrivi(token: String) = seViva { deposito.scrivi(token) }
    override fun leggiUtente() = deposito.leggiUtente()
    override fun scriviUtente(utente: String?) = seViva { deposito.scriviUtente(utente) }
    override fun cancella() = seViva { deposito.cancella() }
    override fun eliminaChiave() = seViva { deposito.eliminaChiave() }
    override fun intercept(chain: Interceptor.Chain) = chain.proceed(chain.request().newBuilder().header(INTESTAZIONE, nome).build())

    companion object {
        const val INTESTAZIONE = "App-Finta"
    }
}

class DepositoFinto(private var token: String? = null) : DepositoToken {
    override fun leggi() = token
    override fun scrivi(token: String) {
        this.token = token
    }
    private var utente: String? = null
    override fun leggiUtente() = utente
    override fun scriviUtente(utente: String?) {
        this.utente = utente
    }
    override fun cancella() {
        token = null
        utente = null
    }
}

/** Al posto della finestra di Google: esiste solo nelle prove. */
class GoogleFinto(var esito: EsitoGoogle = EsitoGoogle.Riuscito("token-inventato", "Ema")) : AccessoGoogle {
    /** Finché non è completo `dimentica` aspetta, come Credential Manager. */
    var risposta = CompletableDeferred(Unit)
    var dimenticato = false
    override suspend fun chiedi(attivita: Context) = esito
    override suspend fun dimentica() {
        risposta.await()
        dimenticato = true
    }
}
