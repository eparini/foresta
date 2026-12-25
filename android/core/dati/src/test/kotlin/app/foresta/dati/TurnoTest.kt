package app.foresta.dati

import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.ConfermaPagamento
import app.foresta.contratto.models.ModificaArea
import app.foresta.contratto.models.ModificaContenuto
import app.foresta.contratto.models.ModificaEvento
import app.foresta.contratto.models.ModificaMembro
import app.foresta.contratto.models.ModificaPagamento
import app.foresta.contratto.models.NuovaArea
import app.foresta.contratto.models.NuovaFamiglia
import app.foresta.contratto.models.NuovaNota
import app.foresta.contratto.models.NuovoContenuto
import app.foresta.contratto.models.NuovoEvento
import app.foresta.contratto.models.NuovoInvito
import app.foresta.contratto.models.NuovoMembro
import app.foresta.contratto.models.NuovoPagamento
import app.foresta.contratto.models.Origine
import app.foresta.contratto.models.StatoPagamento
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Test

private const val IO_STESSO = "01JFRX0000000000000000000B"
private const val ALTRO = "01JFRX0000000000000000000C"
private val OGGI = LocalDate.of(2026, 12, 25)

/** Dove si trova ciò che ha chiesto A quando A esce ed entra B. */
private enum class Punto {
    /** Il tocco c'è stato, l'operazione non è ancora cominciata: chi l'ha chiesta aspettava altro. */
    TOCCO,

    /** Si prepara il corpo: la sessione è già stata controllata, la richiesta non esiste ancora. */
    CORPO,

    /** La richiesta esiste, ma OkHttp non l'ha ancora fatta partire. */
    PARTENZA,

    /** Il token di A è scaduto e il rinnovo è in corso. */
    RINNOVO,

    /** Il server ha ricevuto la prima richiesta e risponde dopo: può servirne un'altra. */
    RISPOSTA,

    /** La risposta si perde: si riprova. */
    PERSA,
}

/** F-NUC-08. Ciò che ha chiesto A non parte mai con il token di B e non tocca la sua sessione. */
class TurnoTest {
    private class Fermo {
        val arrivato = CountDownLatch(1)
        val libero = CountDownLatch(1)
        fun ferma() {
            arrivato.countDown()
            libero.await(15, TimeUnit.SECONDS)
        }
    }

    private class Token(@Volatile var token: String?) : DepositoToken {
        override fun leggi() = token
        override fun leggiUtente(): String? = null
        override fun scriviUtente(utente: String?) = Unit
        override fun scrivi(token: String) {
            this.token = token
        }
        override fun cancella() {
            token = null
        }
    }

    private class Banco(private val punto: Punto) : AutoCloseable {
        val fermo = Fermo()
        val deposito = Token("A-1")
        val richieste = CopyOnWriteArrayList<String>()

        @Volatile
        var armato = false

        @Volatile
        private var generazione = 1
        private val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = risposta(request)
            }
            start()
        }
        val foresta = Foresta(
            server.url("/v1/").toString(),
            deposito,
            client = OkHttpClient.Builder().addInterceptor {
                if (armato && punto == Punto.PARTENZA && "auth" !in it.request().url.encodedPath) fermo.ferma()
                it.proceed(it.request())
            }.build(),
        )

        private fun json(corpo: String, stato: Int = 200) =
            MockResponse.Builder().code(stato).addHeader("Content-Type", "application/json").body(corpo).build()

        private fun sessione(nome: String) = json(
            """{"tokenAccesso":"acc-$nome","scadeIl":"2026-12-24T10:30:00Z","refreshToken":"$nome","refreshScadeIl":"2027-02-22T10:00:00Z"}""",
        )

        private fun risposta(r: RecordedRequest): MockResponse {
            val chiamata = r.method + " " + r.url.encodedPath.removePrefix("/v1/")
            val token = r.headers["Authorization"].orEmpty()
            when (chiamata) {
                "POST auth/google" -> return sessione("B-1")
                "POST auth/esci" -> return MockResponse.Builder().code(204).build()
                "POST auth/rinnova" -> {
                    if (armato && punto == Punto.RINNOVO) fermo.ferma()
                    return sessione(if ("B-" in r.body!!.utf8()) "B-2" else "A-${++generazione}")
                }
            }
            if (armato) richieste += "$chiamata [$token]"
            if (armato && punto == Punto.RINNOVO && generazione == 2) {
                return json("""{"title":"x","status":401,"codice":"sessione_non_valida"}""", 401)
            }
            if (armato && punto == Punto.PERSA && "acc-A" in token) {
                fermo.arrivato.countDown()
                fermo.libero.await(50, TimeUnit.MILLISECONDS) // Con la risposta persa prima o dopo il cambio.
                return MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()
            }
            if (armato && punto == Punto.RISPOSTA) fermo.ferma()
            return when {
                chiamata == "GET io" -> json(
                    """{"utenteId":"01JFRX0000000000000000000A","email":"ema@example.com","membroId":"$IO_STESSO",
                    "ruolo":"amministratore","invitiRicevuti":[],"puoCreareFamiglia":false}""",
                )
                chiamata == "GET famiglia" ->
                    json("""{"id":"01JFRX0000000000000000000F","nome":"Casa","membri":[],"inviti":[],"aree":[]}""")
                chiamata.endsWith("/file") -> json("""{"url":"${server.url("/firmato")}","scadeIl":"2026-12-24T10:30:00Z"}""")
                chiamata == "GET /firmato" -> MockResponse.Builder().body("inventato").build()
                else -> json("""{"title":"x","status":404,"codice":"non_trovato"}""", 404)
            }
        }

        override fun close() = server.close()
    }

    /** Si ferma quando la si legge, cioè mentre si scrive il corpo. */
    private class Lenta<T>(private val fermo: Fermo, private val vere: Set<T>) : AbstractSet<T>() {
        override val size get() = vere.size
        override fun iterator(): Iterator<T> {
            fermo.ferma()
            return vere.iterator()
        }
    }

    private class ListaLenta<T>(private val fermo: Fermo, private val vere: List<T>) : AbstractList<T>() {
        override val size get() = vere.size
        override fun get(index: Int): T {
            fermo.ferma()
            return vere[index]
        }
    }

    /** @param fermo dove fermarsi mentre si prepara il corpo. Nullo se non serve. */
    private fun operazioni(fermo: Fermo?): Map<String, suspend Foresta.(Turno) -> Unit> {
        val insieme = setOf("x").let { if (fermo == null) it else Lenta(fermo, it) }
        val elenco = listOf("x").let { if (fermo == null) it else ListaLenta(fermo, it) }
        val nota = NuovoContenuto(
            origine = Origine.scritta,
            dataRiferimento = OffsetDateTime.parse("2026-12-24T10:00:00Z"),
            nota = NuovaNota("Inventata", insieme, emptySet()),
        )
        return mapOf(
            "aggiorna" to { aggiorna() },
            "creaFamiglia" to { creaFamiglia(it, "k", NuovaFamiglia("Casa", "Ema", Colore.bosco, emptySet())) },
            "accettaInvito" to { accettaInvito(it, ALTRO) },
            "rifiutaInvito" to { rifiutaInvito(it, ALTRO) },
            "creaMembro" to { creaMembro(it, "k", NuovoMembro("Giulia", Colore.bosco, elenco)) },
            "modificaMembro" to { modificaMembro(it, ALTRO, "\"1\"", ModificaMembro(soprannomi = elenco)) },
            "rimuoviMembro" to { rimuoviMembro(it, ALTRO) },
            "eliminaFamiglia" to { eliminaFamiglia(it, "Casa") },
            "creaEsportazione" to { val _ = esportazioni.crea(it, "k") },
            "scaricaEsportazione" to { val _ = esportazioni.scarica<ByteArray>(it, ALTRO) { dati -> dati.readBytes() } },
            "rimuoviSeStesso" to { rimuoviMembro(it, IO_STESSO) },
            "creaInvito" to { creaInvito(it, "k", NuovoInvito("sara@example.com", membroId = ALTRO)) },
            "revocaInvito" to { revocaInvito(it, ALTRO) },
            "creaArea" to { creaArea(it, "k", NuovaArea("Orto")) },
            "modificaArea" to { modificaArea(it, "a", "\"1\"", ModificaArea(nome = "Orto")) },
            "ordinaAree" to { ordinaAree(it) { fermo?.ferma(); listOf("a") } },
            "elenca" to { contenuti.elenca(it, FiltroContenuti()) },
            "leggi" to { contenuti.leggi(it, ALTRO) },
            "creaNota" to { contenuti.creaNota(it, "k", nota) },
            "modificaContenuto" to { contenuti.modifica(it, ALTRO, "\"1\"", ModificaContenuto(personeIds = insieme)) },
            "riprova" to { contenuti.riprova(it, ALTRO) },
            "elimina" to { contenuti.elimina(it, ALTRO) },
            "ripristina" to { contenuti.ripristina(it, ALTRO) },
            "svuotaCestino" to { contenuti.svuotaCestino(it) },
            "calendario" to { voci.calendario(it, OGGI, OGGI) },
            "evento" to { voci.evento(it, ALTRO) },
            "creaEvento" to { voci.creaEvento(it, "k", NuovoEvento("Gita", OGGI, personeIds = insieme)) },
            "modificaEvento" to { voci.modificaEvento(it, ALTRO, "\"1\"", ModificaEvento(personeIds = insieme)) },
            "eliminaEvento" to { voci.eliminaEvento(it, ALTRO) },
            "ripristinaEvento" to { voci.ripristinaEvento(it, ALTRO) },
            "confermaEvento" to { voci.confermaEvento(it, ALTRO, "\"1\"") },
            "scartaEvento" to { voci.scartaEvento(it, ALTRO, "\"1\"") },
            "riproponiEvento" to { voci.riproponiEvento(it, ALTRO, "\"1\"") },
            "pagamenti" to { voci.pagamenti(it, StatoPagamento.da_pagare) },
            "riepilogo" to { voci.riepilogo(it, 2026) },
            "pagamento" to { voci.pagamento(it, ALTRO) },
            "creaPagamento" to { voci.creaPagamento(it, "k", NuovoPagamento(100, "a", causale = "Gita", personeIds = insieme)) },
            "modificaPagamento" to { voci.modificaPagamento(it, ALTRO, "\"1\"", ModificaPagamento(personeIds = insieme)) },
            "eliminaPagamento" to { voci.eliminaPagamento(it, ALTRO) },
            "ripristinaPagamento" to { voci.ripristinaPagamento(it, ALTRO) },
            "confermaPagamento" to { voci.confermaPagamento(it, ALTRO, "\"1\"", ConfermaPagamento.Esito.abbina, ALTRO) },
            "scartaPagamento" to { voci.scartaPagamento(it, ALTRO, "\"1\"") },
            "riproponiPagamento" to { voci.riproponiPagamento(it, ALTRO, "\"1\"") },
            "segnaPagato" to { voci.segnaPagato(it, ALTRO, "\"1\"") },
            "segnaDaPagare" to { voci.segnaDaPagare(it, ALTRO, "\"1\"") },
            "collegaRicevuta" to { voci.collegaRicevuta(it, ALTRO, "\"1\"", ALTRO) },
            "scollegaRicevuta" to { voci.scollegaRicevuta(it, ALTRO, "\"1\"") },
            "scarica" to { contenuti.scarica(it, ALTRO) { dati -> dati.readBytes() } },
        )
    }

    /** Nullo se va tutto bene. */
    private fun prova(punto: Punto, nome: String): String? = Banco(punto).use { banco ->
        runBlocking {
            val foresta = banco.foresta
            foresta.avvia()
            foresta.aggiorna()
            val operazione = operazioni(banco.fermo.takeIf { punto == Punto.CORPO }).getValue(nome)
            banco.armato = true
            val diA = foresta.turno
            var esito: ErroreForesta? = null
            val lavoro = launch(Dispatchers.IO) {
                if (punto == Punto.TOCCO) banco.fermo.ferma()
                try {
                    foresta.operazione(diA)
                } catch (e: ErroreForesta) {
                    esito = e
                }
            }
            val raggiunto = withContext(Dispatchers.IO) { banco.fermo.arrivato.await(10, TimeUnit.SECONDS) }
            foresta.esci(foresta.turno)
            foresta.accedi("token-inventato")
            banco.fermo.libero.countDown()
            lavoro.join()
            delay(50) // Le riletture che nessuno aspetta.
            val problemi = listOfNotNull(
                "punto non raggiunto".takeIf { !raggiunto },
                banco.richieste.filter { "acc-B" in it }.ifEmpty { null }?.let { "con il token di B: $it" },
                "partite: ${banco.richieste}".takeIf { punto == Punto.TOCCO && banco.richieste.isNotEmpty() },
                "esito $esito".takeIf { punto <= Punto.PARTENZA && nome != "aggiorna" && esito !is ErroreForesta.SessioneFinita },
                "B non è più dentro".takeIf { foresta.statoSessione.value != StatoSessione.Aperta || banco.deposito.token != "B-1" },
                "a B è arrivato qualcosa: ${foresta.lettura.value}".takeIf { foresta.lettura.value != Lettura() },
            )
            problemi.ifEmpty { null }?.let { "$nome: $it" }
        }
    }

    private fun prova(punto: Punto, nomi: Set<String> = operazioni(null).keys) =
        assertEquals(emptyList<String>(), nomi.mapNotNull { prova(punto, it) })

    // Aggiornare non segue un tocco: riguarda sempre chi c'è.
    @Test
    fun `chi aspettava dopo il tocco non parte per la sessione seguente`() = prova(Punto.TOCCO, operazioni(null).keys - "aggiorna")

    @Test
    fun `la sessione cambia mentre si prepara il corpo`() =
        prova(Punto.CORPO, setOf(
            "creaMembro", "modificaMembro", "ordinaAree", "creaNota", "modificaContenuto",
            "creaEvento", "modificaEvento", "creaPagamento", "modificaPagamento",
        ))

    @Test
    fun `la sessione cambia prima che la richiesta parta`() = prova(Punto.PARTENZA)

    @Test
    fun `la sessione cambia durante il rinnovo`() = prova(Punto.RINNOVO)

    @Test
    fun `la sessione cambia prima della risposta`() = prova(Punto.RISPOSTA)

    @Test
    fun `la sessione cambia e la risposta si perde`() = prova(Punto.PERSA)

    @Test
    fun `F-IMP-08 chi ha toccato Esci non chiude la sessione seguente`() = Banco(Punto.TOCCO).use { banco ->
        runBlocking {
            val foresta = banco.foresta
            foresta.avvia()
            val diA = foresta.turno
            foresta.esci(diA)
            foresta.accedi("token-inventato")
            foresta.esci(diA)
            assertEquals(StatoSessione.Aperta, foresta.statoSessione.value)
            assertEquals("B-1", banco.deposito.token)
        }
    }
}
