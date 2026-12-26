package app.foresta.famiglia

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.result.ActivityResult
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import app.foresta.contratto.models.AutoreMessaggio
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.Fonte
import app.foresta.contratto.models.NuovoEvento
import app.foresta.contratto.models.Ruolo
import app.foresta.contratto.models.StatoAzione
import app.foresta.contratto.models.StatoMessaggio
import app.foresta.contratto.models.TipoVoce
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Foresta
import app.foresta.dati.StatoSessione
import app.foresta.famiglia.BackendFinto.Companion.membro
import app.foresta.famiglia.BackendFinto.Companion.ulid
import app.foresta.famiglia.accesso.esciDaForesta
import app.foresta.famiglia.chat.ChatModello
import app.foresta.famiglia.chat.CronologiaModello
import app.foresta.famiglia.chat.EsitoVoce
import app.foresta.famiglia.chat.InArrivo
import app.foresta.famiglia.chat.StatoChat
import app.foresta.famiglia.contenuti.Bozze
import app.foresta.famiglia.contenuti.TipoBozza
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class ChatModelloTest {
    private val backend = BackendFinto()
    private val deposito = BozzeFinte()
    private lateinit var foresta: Foresta
    private lateinit var dipendenze: Dipendenze
    @Volatile
    private var ora = Instant.parse("2026-12-24T09:00:00Z")
    private val orologio = object : Clock() {
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: java.time.ZoneId?) = this
        override fun instant() = ora
    }
    private val magazzino = ViewModelStore()

    @After
    fun chiudi() {
        magazzino.clear()
        backend.close()
    }

    /** Come un avvio dell'app: ciò che resta è solo nel deposito. */
    private fun entra(primaDiAprire: () -> Unit = {}): ChatModello {
        if (backend.famiglia == null) backend.conFamiglia()
        foresta = backend.foresta(DepositoFinto("refresh"))
        runBlocking {
            foresta.avvia()
            if (!backend.sessioneAperta) foresta.accedi("token-google")
            foresta.aggiorna()
        }
        primaDiAprire()
        dipendenze = backend.segui(Dipendenze(foresta, GoogleFinto(), deposito, RuntimeEnvironment.getApplication(), voce = VoceFinta()))
        return modello()
    }

    private var quanti = 0
    private fun modello() = ChatModello(foresta, dipendenze.bozze, orologio).also {
        magazzino.put("chat-${quanti++}", it)
        it.davanti(true)
        finche("pronta") { it.stato.value.pronta }
    }

    private fun gira() = shadowOf(RuntimeEnvironment.getApplication().mainLooper).idle()

    private fun finche(motivo: String, condizione: () -> Boolean) {
        val limite = System.nanoTime() + 10_000_000_000
        while (!condizione()) {
            gira()
            check(System.nanoTime() < limite) { "Non è successo: $motivo" }
            Thread.sleep(5)
        }
    }

    /** Il server lo sa dopo, in sottofondo: se arrivasse a rientro già fatto, chiuderebbe la sessione nuova. */
    private fun esci() {
        runBlocking { foresta.esci(foresta.turno) }
        finche("uscita") { !backend.sessioneAperta }
    }

    private fun ChatModello.chiedi(domanda: String) {
        testo.setTextAndPlaceCursorAtEnd(domanda)
        invia()
    }
    private fun ChatModello.fino() = finche("risposta") { stato.value.arrivo == null && !stato.value.leggo }
    private fun ChatModello.fermo() = finche("interruzione") { stato.value.arrivo?.interrotta == true && !stato.value.leggo }
    private val ChatModello.testi get() = stato.value.messaggi.map { it.testo }
    private fun invii() = backend.richieste.filter { it.url.encodedPath.endsWith("/messaggi") }
    private fun chiavi() = invii().map { it.headers["Idempotency-Key"] }.toSet()
    private val fonte = Fonte(ulid('B'), "Bollo auto 2025", "pdf", 2, null, true)

    @Test
    fun `F-CHA-01 F-CHA-02 la risposta cresce e finisce con fonti e dato principale`() {
        val modello = entra()
        backend.chat.risponde = { RispostaFinta(listOf("Un solo ", "pagamento."), "214,60 €", listOf(fonte)) }
        backend.chat.cancello = CountDownLatch(1)
        modello.chiedi("  Quanto ho speso di bollo?  ")
        assertEquals("il campo si svuota subito", "", modello.testo.text.toString())
        finche("testo parziale") { modello.stato.value.arrivo?.testo == "Un solo pagamento." && modello.stato.value.arrivo?.fonti == listOf(fonte) }
        assertEquals("Quanto ho speso di bollo?", modello.stato.value.arrivo!!.domanda)
        assertFalse(modello.stato.value.puoChiedere)
        backend.chat.cancello.countDown()
        modello.fino()
        assertEquals(listOf("Quanto ho speso di bollo?", "Un solo pagamento."), modello.testi)
        val risposta = modello.stato.value.messaggi.last()
        assertEquals("214,60 €", risposta.evidenza)
        assertEquals(risposta.id, modello.stato.value.conclusa)
        // La seconda domanda resta nella stessa conversazione, con un'altra chiave.
        modello.chiedi("E nel 2026?")
        modello.fino()
        assertEquals(1, backend.chat.tutte.size)
        assertEquals(2, chiavi().size)
        assertEquals(4, modello.testi.size)
    }

    @Test
    fun `F-CHA-02 un doppio tocco fa una domanda sola`() {
        val modello = entra()
        backend.chat.cancello = CountDownLatch(1)
        modello.chiedi("Quando?")
        modello.chiedi("Quando?")
        gira()
        backend.chat.cancello.countDown()
        modello.fino()
        assertEquals(listOf("Quando?"), backend.chat.domande)
        assertEquals("il secondo testo resta nel campo", "Quando?", modello.testo.text.toString())
    }

    @Test
    fun `F-CHA-02 se cade a meta aspetta la risposta senza rifare la domanda`() {
        val modello = entra()
        backend.chat.cadeDopo = 3
        backend.chat.inCorsoPer = 2
        modello.chiedi("Quando?")
        modello.fino()
        assertEquals(listOf("Quando?", "Non trovo niente."), modello.testi)
        assertEquals(1, invii().size)
        assertEquals(listOf(1_000L, 2_000L, 4_000L), backend.pause)
    }

    @Test
    fun `F-CHA-02 se cade prima dell'inizio usa la stessa chiave`() {
        val modello = entra()
        backend.chat.cadeDopo = 0
        modello.chiedi("Quando?")
        modello.fino()
        assertEquals(1, chiavi().size)
        assertEquals(listOf("Quando?"), backend.chat.domande)
        assertEquals(listOf("Quando?", "Non trovo niente."), modello.testi)
    }

    @Test
    fun `F-CHA-02 dopo il limite si puo riprovare, con la stessa chiave`() {
        val modello = entra()
        backend.chat.cadeDopo = 0
        backend.chat.inCorsoPer = 1_000
        modello.chiedi("Quando?")
        modello.fermo()
        backend.chat.inCorsoPer = 0
        assertTrue(modello.stato.value.arrivo!!.errore is ErroreForesta.EsitoIncerto)
        assertFalse(modello.stato.value.puoChiedere)
        modello.riprova()
        modello.riprova()
        modello.fino()
        assertEquals(1, chiavi().size)
        assertEquals(listOf("Quando?"), backend.chat.domande)
    }

    @Test
    fun `F-CHA-02 la conversazione persa si crea una volta sola`() {
        val modello = entra()
        backend.rispostePerse = 2
        modello.chiedi("Quando?")
        modello.fino()
        assertEquals(1, backend.chat.tutte.size)
    }

    @Test
    fun `F-CHA-02 dopo un riavvio la domanda si riprende con la stessa chiave`() {
        val prima = entra()
        backend.chat.cancello = CountDownLatch(1)
        prima.chiedi("Quando?")
        finche("inizio") { prima.stato.value.arrivo?.rispostaId != null }
        finche("salvata") { deposito.scritte.values.any { "rispostaId" in it } }
        magazzino.clear()
        backend.chat.cancello.countDown()
        val dopo = entra()
        finche("ripresa") { dopo.stato.value.messaggi.isNotEmpty() }
        dopo.fino()
        assertEquals(listOf("Quando?", "Non trovo niente."), dopo.testi)
        assertEquals(1, invii().size)
        finche("bozza eliminata") { deposito.scritte.isEmpty() }
    }

    @Test
    fun `dopo un giorno la chiave non vale piu e la domanda aspetta un tocco`() {
        val prima = entra()
        backend.offline = true
        prima.chiedi("Quando?")
        prima.fermo()
        finche("salvata") { deposito.scritte.isNotEmpty() }
        magazzino.clear()
        backend.offline = false
        ora += Duration.ofHours(24)
        val dopo = entra()
        dopo.fermo()
        assertEquals("Quando?", dopo.stato.value.arrivo!!.domanda)
        assertEquals(emptyList<Any>(), invii())
        dopo.riprova()
        dopo.fino()
        assertEquals(listOf("Quando?"), backend.chat.domande)
    }

    @Test
    fun `una domanda mai partita non parte da sola al rientro`() {
        val prima = entra()
        backend.chat.rifiuti += 429 to "tetto_ai_raggiunto"
        prima.chiedi("Quando?")
        prima.fermo()
        assertEquals(CodiceErrore.tetto_ai_raggiunto, prima.stato.value.arrivo!!.errore!!.codice)
        assertTrue("si può chiedere altro", prima.stato.value.puoChiedere)
        finche("salvata") { deposito.scritte.values.any { "\"inviata\":false" in it } }
        magazzino.clear()
        val dopo = entra()
        dopo.fermo()
        assertEquals(1, invii().size)
        dopo.riprova()
        dopo.fino()
        assertEquals(1, chiavi().size)
        assertEquals(listOf("Quando?", "Non trovo niente."), dopo.testi)
    }

    /** Il server riceve la domanda, ma finché dura [blocco] la sua risposta non arriva. */
    private fun senzaRisposta(blocco: () -> Unit) {
        val trattieni = CountDownLatch(1)
        backend.primaDiRispondere = { if (it.url.encodedPath.endsWith("/messaggi")) trattieni.await() }
        try {
            blocco()
        } finally {
            backend.primaDiRispondere = {}
            trattieni.countDown()
        }
    }

    /** L'app si chiude, senza rete si riapre, e la rete torna. [prima] lascia una domanda già presa dal server. */
    private fun riprendeSenzaRete(prima: () -> Unit) {
        prima()
        magazzino.clear()
        val dopo = entra { backend.offline = true }
        finche("senza rete") { dopo.stato.value.arrivo?.errore != null && !dopo.stato.value.leggo }
        val arrivo = dopo.stato.value.arrivo!!
        assertFalse("non si può dire che non è stata presa", arrivo.ferma)
        assertFalse(dopo.stato.value.puoChiedere)
        dopo.chiedi("Altro?")
        assertEquals("resta nel campo", "Altro?", dopo.testo.text.toString())
        backend.offline = false
        dopo.davanti(false)
        dopo.davanti(true)
        dopo.fino()
        finche("risposta") { dopo.testi == listOf("Quando?", "Non trovo niente.") }
        assertEquals("una domanda sola", listOf("Quando?"), backend.chat.domande)
        assertEquals(1, chiavi().size)
        finche("niente in sospeso") { deposito.scritte.keys.none { "testo" !in it } }
    }

    @Test
    fun `F-CHA-02 ripresa senza rete di una domanda di cui si conosce la risposta`() = riprendeSenzaRete {
        val prima = entra()
        backend.chat.cancello = CountDownLatch(1)
        prima.chiedi("Quando?")
        finche("salvata") { deposito.scritte.values.any { "rispostaId" in it } }
        magazzino.clear()
        backend.chat.cancello.countDown()
    }

    @Test
    fun `F-CHA-02 ripresa senza rete di una domanda dall'esito ignoto`() = riprendeSenzaRete {
        val prima = entra()
        senzaRisposta {
            prima.chiedi("Quando?")
            finche("presa") { backend.chat.domande.size == 1 }
            assertTrue(deposito.scritte.values.none { "rispostaId" in it || "\"inviata\":false" in it })
            magazzino.clear()
        }
    }

    @Test
    fun `F-CHA-02 dopo un esito incerto anche riprovare senza rete non la dichiara persa`() = riprendeSenzaRete {
        val prima = entra()
        // Il server la salva, ma l'app vede solo errori.
        backend.chat.cadeDopo = 0
        backend.primaDiRispondere = { if (it.url.encodedPath.endsWith("/messaggi")) backend.offline = true }
        prima.chiedi("Quando?")
        prima.fermo()
        assertTrue(prima.stato.value.arrivo!!.errore is ErroreForesta.EsitoIncerto)
        assertFalse(prima.stato.value.arrivo!!.ferma)
        prima.riprova()
        finche("riprovata") { prima.stato.value.arrivo?.errore != null }
        assertFalse(prima.stato.value.arrivo!!.ferma)
        backend.primaDiRispondere = {}
        backend.offline = false
    }

    @Test
    fun `F-CHA-02 se la sessione finisce durante la risposta al rientro si ritrova`() {
        val prima = entra()
        backend.chat.cancello = CountDownLatch(1)
        prima.chiedi("Quando?")
        finche("inizio") { prima.stato.value.arrivo?.rispostaId != null }
        esci()
        backend.chat.cancello.countDown()
        finche("interrotta") { prima.stato.value.arrivo?.errore is ErroreForesta.SessioneFinita }
        assertFalse(prima.stato.value.arrivo!!.ferma)
        magazzino.clear()
        val dopo = entra()
        finche("ritrovata") { dopo.testi == listOf("Quando?", "Non trovo niente.") && dopo.stato.value.arrivo == null }
        assertEquals(1, invii().size)
    }

    @Test
    fun `F-CHA-02 se la sessione finisce prima dell'inizio la domanda riprende al rientro`() {
        val prima = entra()
        senzaRisposta {
            prima.chiedi("Quando?")
            finche("presa") { backend.chat.domande.size == 1 }
            esci()
        }
        finche("interrotta") { prima.stato.value.arrivo?.errore is ErroreForesta.SessioneFinita }
        assertFalse(prima.stato.value.arrivo!!.ferma)
        magazzino.clear()
        val dopo = entra()
        finche("ritrovata") { dopo.testi == listOf("Quando?", "Non trovo niente.") && dopo.stato.value.arrivo == null }
        assertEquals(listOf("Quando?"), backend.chat.domande)
    }

    /** Il server si rompe mentre riceve la domanda: può averla salvata. */
    private fun rotta(): ChatModello = entra().also {
        it.chiedi("Prima?")
        it.fino()
        backend.chat.rifiuti += 500 to "errore_interno"
        it.chiedi("Quando?")
        it.fermo()
        assertFalse(it.stato.value.arrivo!!.ferma)
    }

    @Test
    fun `F-CHA-02 un rifiuto dopo un esito ignoto non la dichiara non presa`() {
        val modello = rotta()
        backend.chat.rifiuti += 429 to "tetto_ai_raggiunto"
        modello.riprova()
        finche("rifiutata") { (modello.stato.value.arrivo?.errore as? ErroreForesta.EsitoIncerto)?.cause.let { it is ErroreForesta.Rifiutato && it.stato == 429 } }
        assertFalse(modello.stato.value.arrivo!!.ferma)
        assertFalse(modello.stato.value.puoChiedere)
    }

    @Test
    fun `F-CHA-02 una rilettura riuscita fa ripartire la domanda, se la chiave vale ancora`() {
        val modello = rotta()
        modello.rileggi()
        modello.fino()
        assertEquals(listOf("Prima?", "Quando?"), backend.chat.domande)
        assertEquals(2, chiavi().size)
    }

    @Test
    fun `F-CHA-02 una rilettura riuscita con la chiave scaduta chiede alla persona`() {
        val modello = rotta()
        val inviate = invii().size
        ora += Duration.ofHours(24)
        modello.rileggi()
        finche("scaduta") { modello.stato.value.arrivo?.scaduta == true && modello.stato.value.letta && !modello.stato.value.leggo }
        mai("non riparte da sola") { invii().size > inviate }
    }

    @Test
    fun `F-CHA-02 una rilettura con la risposta la mostra sempre`() {
        val prima = entra()
        prima.chiedi("Quando?")
        prima.fino()
        val risposta = prima.stato.value.messaggi.last()
        magazzino.clear()
        finche("vuoto") { deposito.scritte.isEmpty() }
        // Com'era salvata dalla versione precedente, che la credeva non presa.
        deposito.scrivi("chat-" + backend.io.utenteId, """[{"testo":"Quando?","chiave":"chiave-inventata-1","chiaveConversazione":"chiave-inventata-2",
            "quando":"2026-12-24T09:00:00Z","conversazioneId":"${prima.stato.value.conversazioneId}","rispostaId":"${risposta.id}","ferma":true}]""")
        val dopo = entra { backend.offline = true }
        finche("senza rete") { dopo.stato.value.errore != null && dopo.stato.value.arrivo?.errore != null }
        assertFalse(dopo.stato.value.arrivo!!.ferma)
        backend.offline = false
        fun riletture() = backend.richieste.count { it.method == "GET" && "/conversazioni/" in it.url.encodedPath }
        val prime = riletture()
        dopo.rileggi()
        finche("si vede") { dopo.stato.value.visibili.lastOrNull()?.id == risposta.id && dopo.stato.value.arrivo == null }
        assertEquals("basta quella rilettura", prime + 1, riletture())
        assertEquals(1, invii().size)
        finche("niente in sospeso") { deposito.scritte.isEmpty() }
    }

    @Test
    fun `F-CHA-02 con la chiave scaduta prima rilegge e poi chiede`() {
        val modello = entra()
        modello.chiedi("Prima?")
        modello.fino()
        backend.chat.tutte.single().messaggi.replaceAll { it.copy(creatoIl = ora.atOffset(ZoneOffset.UTC)) }
        backend.primaDiRispondere = { if (it.url.encodedPath.endsWith("/messaggi")) backend.offline = true }
        backend.chat.rifiuti += 500 to "errore_interno"
        modello.chiedi("Quando?")
        modello.fermo()
        assertFalse(modello.stato.value.arrivo!!.ferma)
        backend.primaDiRispondere = {}
        val inviate = invii().size
        ora += Duration.ofHours(24)
        // Senza rete non si sa ancora: né mandarla né chiedere altro.
        modello.riprova()
        finche("non riletta") { modello.stato.value.errore != null && !modello.stato.value.leggo }
        assertTrue(modello.stato.value.arrivo!!.scaduta)
        assertFalse(modello.stato.value.puoChiedere)
        backend.offline = false
        modello.riprova()
        finche("riletta") { modello.stato.value.letta }
        gira()
        assertEquals("aspetta la persona", inviate, invii().size)
        assertTrue(modello.stato.value.arrivo!!.scaduta)
        modello.riprova()
        modello.fino()
        assertEquals(1, backend.chat.domande.count { it == "Quando?" })
        assertEquals("Non trovo niente.", modello.testi.last())
    }

    /** Con una conversazione già aperta, l'app resta ferma un giorno durante la prima attesa. */
    private fun congelata(prepara: () -> Unit): ChatModello {
        val modello = entra()
        modello.chiedi("Prima?")
        modello.fino()
        prepara()
        modello.chiedi("Quando?")
        finche("un giorno dopo") { backend.pause.isNotEmpty() }
        return modello
    }

    @Test
    fun `F-CHA-02 ferma un giorno a meta di un'attesa non manda la domanda due volte`() {
        val modello = congelata {
            backend.chat.cadeDopo = 0
            backend.primaDiRispondere = {
                if (it.url.encodedPath.endsWith("/messaggi")) {
                    backend.chat.tutte.single().messaggi.replaceAll { m -> m.copy(creatoIl = ora.atOffset(ZoneOffset.UTC)) }
                }
            }
            backend.durantePausa = {
                ora += Duration.ofHours(24)
                backend.chat.dimenticaChiavi()
            }
        }
        finche("ritrovata") { modello.stato.value.arrivo == null && modello.testi.size == 4 }
        mai("non riparte") { modello.stato.value.arrivo != null }
        assertEquals(listOf("Prima?", "Quando?"), backend.chat.domande)
        assertEquals(1, backend.pause.size)
    }

    @Test
    fun `F-CHA-02 ferma un giorno, se la domanda non era arrivata decide la persona`() {
        val modello = congelata {
            backend.offline = true
            backend.durantePausa = {
                ora += Duration.ofHours(24)
                backend.offline = false
            }
        }
        finche("riletta") { modello.stato.value.arrivo?.scaduta == true && modello.stato.value.letta && !modello.stato.value.leggo }
        mai("non riparte da sola") { backend.chat.domande.size > 1 }
        backend.durantePausa = {}
        modello.riprova()
        modello.fino()
        assertEquals(listOf("Prima?", "Quando?"), backend.chat.domande)
    }

    @Test
    fun `F-CHA-02 una vecchia domanda senza conversazione non resta bloccata`() {
        deposito.scrivi("chat-" + backend.io.utenteId, """[{"testo":"Quando?","chiave":"chiave-inventata-1",
            "chiaveConversazione":"chiave-inventata-2","quando":"2026-12-22T09:00:00Z"}]""")
        val modello = entra()
        finche("chiede") { modello.stato.value.arrivo?.scaduta == true }
        assertTrue(modello.stato.value.letta)
        assertTrue("si può chiedere altro", modello.stato.value.puoChiedere)
        mai("non parte da sola") { invii().isNotEmpty() }
        modello.riprova()
        modello.fino()
        assertEquals(listOf("Quando?"), backend.chat.domande)
    }

    @Test
    fun `F-CHA-03 una domanda ferma in una conversazione eliminata altrove si riprova in un modo solo`() {
        val prima = entra()
        prima.chiedi("Prima?")
        prima.fino()
        backend.chat.rifiuti += 429 to "tetto_ai_raggiunto"
        prima.chiedi("Quando?")
        prima.fermo()
        magazzino.clear()
        finche("salvata") { deposito.scritte.values.any { "Quando?" in it && "\"inviata\":false" in it } }
        backend.chat.tutte.clear()
        val dopo = entra()
        finche("eliminata") { dopo.stato.value.arrivo?.errore?.codice == CodiceErrore.non_trovato }
        assertTrue(dopo.stato.value.arrivo!!.ferma)
        assertNull("niente secondo riquadro", dopo.stato.value.errore)
        assertTrue(dopo.stato.value.letta)
        dopo.riprova()
        dopo.fino()
        assertEquals(listOf("Quando?"), backend.chat.domande)
    }

    /** Domanda senza rete, app uccisa, conversazione eliminata da un altro telefono, app riaperta con la rete. */
    private fun eliminataMentreEraChiusa(ferma: Boolean, senzaRete: (Boolean) -> Unit) {
        val prima = entra()
        prima.chiedi("Prima?")
        prima.fino()
        senzaRete(true)
        prima.chiedi("Quando?")
        prima.fermo()
        assertEquals(ferma, prima.stato.value.arrivo!!.ferma)
        finche("salvata") { deposito.scritte.values.any { "Quando?" in it && ("\"inviata\":false" in it) == ferma } }
        magazzino.clear()
        backend.chat.tutte.clear()
        senzaRete(false)
        val dopo = entra()
        finche("eliminata") { dopo.stato.value.arrivo?.errore?.codice == CodiceErrore.non_trovato && !dopo.stato.value.leggo }
        mai("resta un riquadro solo") {
            val stato = dopo.stato.value
            !stato.letta || stato.errore != null || stato.arrivo?.ferma != true || stato.messaggi.isNotEmpty()
        }
        assertTrue("non riparte da sola", backend.chat.domande.isEmpty())
        dopo.riprova()
        dopo.fino()
        assertEquals(listOf("Quando?", "Non trovo niente."), dopo.testi)
        assertEquals(listOf("Quando?"), backend.chat.domande)
    }

    @Test
    fun `F-CHA-03 domanda fatta in aereo e conversazione eliminata altrove, un riquadro solo`() =
        eliminataMentreEraChiusa(ferma = true) { backend.aereo = it }

    @Test
    fun `F-CHA-03 domanda dall'esito ignoto e conversazione eliminata altrove, un riquadro solo`() =
        eliminataMentreEraChiusa(ferma = false) { backend.offline = it }

    @Test
    fun `F-CHA-03 chi esce senza aver mai aperto la chat non lascia cio che aveva scritto`() {
        backend.conFamiglia()
        val cassaforte = DepositoFinto("refresh")
        val prima = backend.foresta(cassaforte)
        runBlocking {
            prima.avvia()
            prima.aggiorna()
        }
        val mio = TipoBozza.TESTO_CHAT.di(backend.io.utenteId, ulid('F'))
        val altrui = TipoBozza.TESTO_CHAT.di(ulid('W'), ulid('F'))
        deposito.scritte += mapOf(mio to "Riservata", altrui to "Di un'altra persona")
        // Si riapre senza rete: resta la schermata di avvio, da cui si può cambiare account.
        backend.offline = true
        val dopo = backend.foresta(cassaforte)
        val google = GoogleFinto()
        backend.segui(Dipendenze(dopo, google, deposito, RuntimeEnvironment.getApplication(), voce = VoceFinta()))
        runBlocking { dopo.avvia() }
        gira()
        assertNull(dopo.lettura.value.dati)
        assertEquals(setOf(mio, altrui), deposito.scritte.keys.toSet())
        runBlocking { esciDaForesta(dopo.turno, dopo, google) }
        finche("tolta solo la sua") { deposito.scritte.keys.toSet() == setOf(altrui) }
    }

    @Test
    fun `tornando alla chat una chiave scaduta non riparte da sola`() {
        val modello = entra()
        modello.chiedi("Prima?")
        modello.fino()
        backend.chat.rifiuti += 500 to "errore_interno"
        modello.chiedi("Quando?")
        modello.fermo()
        modello.davanti(false)
        val inviate = invii().size
        ora += Duration.ofHours(24)
        modello.davanti(true)
        finche("riletta") { modello.stato.value.arrivo?.scaduta == true && modello.stato.value.letta }
        gira()
        assertEquals(inviate, invii().size)
    }

    /** Lascia il tempo di sbagliare: se il codice è giusto non succede nulla, per quanto si aspetti. */
    private fun mai(motivo: String, condizione: () -> Boolean) = repeat(40) {
        gira()
        assertFalse(motivo, condizione())
        Thread.sleep(5)
    }

    @Test
    fun `F-CHA-02 la domanda parte solo quando la chiave e al sicuro`() {
        val modello = entra()
        deposito.lente = CountDownLatch(1)
        modello.chiedi("Quando?")
        finche("scrittura") { deposito.iniziate.get() > 0 }
        mai("la conversazione non si crea prima") { backend.chat.tutte.isNotEmpty() }
        // Si richiude mentre la conversazione nasce: la scrittura prima dell'invio resta ferma.
        val seconda = CountDownLatch(1)
        backend.primaDiRispondere = { if (it.url.encodedPath.endsWith("/conversazioni")) deposito.lente = seconda }
        val scritte = deposito.iniziate.get()
        deposito.lente.countDown()
        finche("seconda scrittura") { backend.chat.tutte.isNotEmpty() && deposito.iniziate.get() > scritte }
        mai("la domanda non parte prima") { invii().isNotEmpty() }
        backend.primaDiRispondere = {}
        seconda.countDown()
        modello.fino()
        assertEquals(listOf("Quando?"), backend.chat.domande)
    }

    @Test
    fun `quando la risposta comincia non si dice piu che si aspetta`() {
        val modello = entra()
        backend.chat.cadeDopo = 0
        backend.chat.cancello = CountDownLatch(1)
        modello.chiedi("Quando?")
        var aspettava = false
        finche("inizio") {
            aspettava = aspettava || modello.stato.value.arrivo?.riprende == true
            modello.stato.value.arrivo?.rispostaId != null
        }
        assertFalse(modello.stato.value.arrivo!!.riprende)
        backend.chat.cancello.countDown()
        modello.fino()
    }

    @Test
    fun `una rilettura partita prima della fine non copre la risposta`() {
        val modello = entra()
        modello.chiedi("Quando?")
        modello.fino()
        backend.chat.cancello = CountDownLatch(1)
        modello.chiedi("E dove?")
        finche("inizio") { modello.stato.value.arrivo?.rispostaId != null }
        val trattieni = CountDownLatch(1)
        val letta = CountDownLatch(1)
        backend.primaDiRispondere = { if (it.method == "GET" && "/conversazioni/" in it.url.encodedPath) { letta.countDown(); trattieni.await() } }
        backend.chat.inCorsoPer = 1
        modello.rileggi()
        letta.await()
        backend.primaDiRispondere = {}
        backend.chat.cancello.countDown()
        finche("finita") { modello.stato.value.arrivo == null }
        trattieni.countDown()
        mai("la risposta non torna in corso") {
            modello.stato.value.arrivo != null || modello.stato.value.messaggi.any { it.stato == StatoMessaggio.in_corso }
        }
        assertEquals(4, modello.testi.size)
    }

    @Test
    fun `cio che e scritto e non inviato si ritrova dopo la chiusura, anche parlando`() {
        val prima = entra()
        prima.testo.setTextAndPlaceCursorAtEnd("Quando è")
        prima.davanti(false) // La finestra della voce è davanti.
        finche("salvato") { deposito.scritte.values.any { "Quando è" in it } }
        magazzino.clear()
        val dopo = entra()
        dopo.sentito(EsitoVoce.Sentito("la festa?"))
        assertEquals("Quando è la festa?", dopo.testo.text.toString())
        finche("salvato anche quello") { deposito.scritte.values.any { "Quando è la festa?" in it } }
        dopo.invia()
        dopo.fino()
        finche("inviato: non resta nulla") { deposito.scritte.isEmpty() }
    }

    @Test
    fun `cio che e scritto resta se la sessione scade da sola`() {
        val prima = entra()
        backend.revocaSessione()
        prima.chiedi("Quando?")
        finche("scaduta") { foresta.statoSessione.value == StatoSessione.Assente(scaduta = true) }
        prima.testo.setTextAndPlaceCursorAtEnd("Altro")
        prima.davanti(false)
        magazzino.clear()
        finche("salvato") { deposito.scritte.values.any { "Altro" in it } }
        mai("non si toglie") { deposito.scritte.values.none { "Altro" in it } }
        assertEquals("Altro", entra().testo.text.toString())
    }

    @Test
    fun `una domanda gia presa non si vede due volte, anche se il server l'ha ripulita`() {
        val c = backend.chat
        val messaggi = listOf(c.domanda("Perch\u00E9?"), c.risposta("", stato = StatoMessaggio.in_corso))
        assertTrue(StatoChat(messaggi = messaggi, arrivo = InArrivo("Perche\u0301?")).visibili.isEmpty())
        assertEquals(messaggi, StatoChat(messaggi = messaggi, arrivo = InArrivo("Quando?")).visibili)
    }

    @Test
    fun `cio che e scritto si toglie quando si esce`() {
        val prima = entra()
        prima.testo.setTextAndPlaceCursorAtEnd("Riservata")
        prima.conservaTesto()
        finche("salvato") { deposito.scritte.isNotEmpty() }
        magazzino.clear()
        val dopo = entra()
        assertEquals("Riservata", dopo.testo.text.toString())
        esci()
        dopo.davanti(false)
        magazzino.clear()
        finche("tolto") { deposito.scritte.isEmpty() }
        dopo.davanti(false) // La schermata può chiudersi dopo il modello.
        mai("non torna") { deposito.scritte.isNotEmpty() }
    }

    @Test
    fun `F-NUC-05 cio che e scritto si toglie quando ci si toglie dalla famiglia`() {
        backend.conFamiglia(membro('S', "Sara", Colore.sole, Ruolo.amministratore))
        val modello = entra()
        modello.testo.setTextAndPlaceCursorAtEnd("Riservata")
        modello.davanti(false)
        finche("salvato") { deposito.scritte.isNotEmpty() }
        magazzino.clear()
        val uscite = mutableListOf<String>()
        dipendenze.operazioni.ambito.launch { foresta.uscite.collect { uscite += it } }
        val io = backend.io
        runBlocking { foresta.rimuoviMembro(foresta.turno, io.membroId!!) }
        finche("tolto") { deposito.scritte.isEmpty() }
        assertEquals(listOf(io.utenteId), uscite)
    }

    @Test
    fun `F-CHA-02 finche non si e letto cio che era scritto non si vede ne si manda nulla`() {
        val prima = entra()
        backend.aereo = true
        prima.chiedi("Quando?")
        prima.fermo()
        prima.testo.setTextAndPlaceCursorAtEnd("E dove?")
        prima.davanti(false)
        finche("salvate tutte e due") { deposito.scritte.size == 2 }
        magazzino.clear()
        backend.aereo = false
        val lente = CountDownLatch(1)
        val nomeTesto = TipoBozza.TESTO_CHAT.di(backend.io.utenteId, ulid('F'))
        val leggo = CountDownLatch(1)
        lateinit var dopo: ChatModello
        entra {
            deposito.primaDiLeggere = { if (it == nomeTesto) { leggo.countDown(); lente.await() } }
            dopo = ChatModello(foresta, Bozze(deposito, CoroutineScope(Dispatchers.Main)), orologio)
            finche("lettura del testo") { leggo.count == 0L }
            mai("si vede la domanda prima del testo") { dopo.stato.value.arrivo != null || dopo.stato.value.puoChiedere }
            deposito.primaDiLeggere = {}
            lente.countDown()
            finche("pronta") { dopo.stato.value.pronta }
        }
        assertEquals("Quando?", dopo.stato.value.arrivo!!.domanda)
        assertEquals("E dove?", dopo.testo.text.toString())
        magazzino.put("dopo", dopo)
    }

    /** Una domanda presa dal server senza che il telefono lo sappia, in una conversazione che ne ha già una. */
    private fun incerta(modello: ChatModello): String {
        modello.chiedi("Quando?")
        modello.fino()
        val id = modello.stato.value.conversazioneId!!
        senzaRisposta { modello.chiedi("E dove?"); finche("presa") { backend.chat.domande.size == 2 }; modello.nuova() }
        return id
    }

    @Test
    fun `F-CHA-03 passando ad altro la domanda non confermata resta alla sua conversazione`() {
        val modello = entra()
        val id = incerta(modello)
        assertTrue(modello.stato.value.vuota)
        assertEquals(listOf("E dove?"), modello.sospese.value.map { it.testo })
        modello.chiedi("Altro?")
        modello.fino()
        modello.apri(id)
        finche("ritrovata") { modello.stato.value.arrivo == null && modello.testi.size == 4 }
        assertEquals(listOf("Quando?", "Non trovo niente.", "E dove?", "Non trovo niente."), modello.testi)
        assertEquals("una volta sola", 1, backend.chat.domande.count { it == "E dove?" })
        assertTrue(modello.sospese.value.isEmpty())
    }

    @Test
    fun `F-CHA-03 la domanda lasciata sopravvive anche a un riavvio`() {
        val id = incerta(entra())
        finche("salvata") { deposito.scritte.values.any { "E dove?" in it } }
        magazzino.clear()
        val dopo = entra()
        finche("ripresa") { dopo.stato.value.arrivo == null && dopo.testi.size == 4 }
        assertEquals(id, dopo.stato.value.conversazioneId)
        assertEquals(1, backend.chat.domande.count { it == "E dove?" })
    }

    @Test
    fun `una domanda scaduta che era arrivata non si propone di nuovo`() {
        incerta(entra())
        finche("salvata") { deposito.scritte.values.any { "E dove?" in it } }
        magazzino.clear()
        // Quella salvata può non essere identica: vedi `stessaDomanda`.
        backend.chat.tutte.single().messaggi.replaceAll { it.copy(testo = it.testo + "\u200B", creatoIl = ora.atOffset(ZoneOffset.UTC)) }
        ora += Duration.ofHours(24)
        val inviate = invii().size
        val dopo = entra()
        finche("ritrovata") { dopo.stato.value.arrivo == null && dopo.testi.size == 4 }
        assertTrue(dopo.sospese.value.isEmpty())
        assertEquals(inviate, invii().size)
    }

    @Test
    fun `F-CHA-03 eliminando la conversazione sparisce anche la domanda in sospeso`() {
        val modello = entra()
        val id = incerta(modello)
        assertEquals(1, modello.sospese.value.size)
        runBlocking { foresta.conversazioni.elimina(foresta.turno, id) }
        finche("sparita") { modello.sospese.value.isEmpty() }
        finche("bozza eliminata") { deposito.scritte.isEmpty() }
    }

    @Test
    fun `F-CHA-03 si ritrova o si scarta una domanda senza conversazione`() {
        val modello = entra()
        backend.offline = true
        modello.chiedi("Quando?")
        modello.fermo()
        modello.nuova()
        modello.chiedi("Dove?")
        modello.fermo()
        modello.nuova()
        backend.offline = false
        assertEquals(listOf("Quando?", "Dove?"), modello.sospese.value.map { it.testo })
        modello.scarta(modello.sospese.value.last().chiave)
        modello.apriSospesa(modello.sospese.value.single().chiave)
        modello.fermo() // Non era partita nemmeno la conversazione: decide la persona.
        modello.riprova()
        modello.fino()
        assertEquals(listOf("Quando?"), backend.chat.domande)
        finche("bozza eliminata") { deposito.scritte.isEmpty() }
    }

    @Test
    fun `F-CHA-02 se si risponde ad altro la domanda non e presa ma non si perde`() {
        backend.conFamiglia()
        val c = backend.chat
        val modello = entra()
        modello.chiedi("Quando?")
        modello.fino()
        // Intanto, da un altro telefono.
        val messaggi = c.tutte.single().messaggi
        messaggi += listOf(c.domanda("Quanto?"), c.risposta("", stato = StatoMessaggio.in_corso))
        modello.chiedi("E dove?")
        modello.fermo()
        val arrivo = modello.stato.value.arrivo!!
        assertEquals(CodiceErrore.risposta_in_corso, arrivo.errore!!.codice)
        assertTrue(arrivo.ferma)
        assertEquals("E dove?", arrivo.domanda)
        assertEquals(1, invii().count { "E dove?" in it.body!!.utf8() })
        finche("l'altra si vede") { "Quanto?" in modello.testi }
        messaggi[messaggi.lastIndex] = messaggi.last().copy(stato = StatoMessaggio.completo, testo = "10 €")
        modello.riprova()
        modello.fino()
        finche("in ordine") { modello.testi == listOf("Quando?", "Non trovo niente.", "Quanto?", "10 €", "E dove?", "Non trovo niente.") }
    }

    @Test
    fun `chi chiede altro ritrova nel campo la domanda non presa`() {
        val modello = entra()
        backend.chat.rifiuti += 503 to "chat_non_disponibile"
        modello.chiedi("Quando?")
        modello.fermo()
        modello.chiedi("Dove?")
        modello.fino()
        assertEquals(listOf("Dove?"), backend.chat.domande)
        assertEquals("Quando?", modello.testo.text.toString())
    }

    @Test
    fun `una risposta non riuscita si richiede con una chiave nuova`() {
        val modello = entra()
        backend.chat.risponde = { RispostaFinta(listOf("Il 12"), errore = "chat_non_disponibile") }
        modello.chiedi("Quando?")
        modello.fino()
        val fallita = modello.stato.value.messaggi.last()
        assertEquals(StatoMessaggio.errore, fallita.stato)
        assertEquals(CodiceErrore.chat_non_disponibile, fallita.codiceErrore)
        assertEquals("Il 12", fallita.testo)
        backend.chat.risponde = { RispostaFinta(listOf("Il 12 giugno.")) }
        modello.richiedi(fallita)
        modello.fino()
        assertEquals("Il 12 giugno.", modello.testi.last())
        assertEquals(2, chiavi().size)
    }

    @Test
    fun `F-CHA-03 una conversazione eliminata altrove si riapre nuova`() {
        val modello = entra()
        modello.chiedi("Quando?")
        modello.fino()
        backend.chat.tutte.clear()
        modello.chiedi("E dove?")
        modello.fermo()
        modello.riprova()
        modello.fino()
        assertEquals(listOf("E dove?", "Non trovo niente."), modello.testi)
        assertEquals(1, backend.chat.tutte.size)
    }

    @Test
    fun `F-CHA-03 cronologia, apertura a pagine ed eliminazione definitiva`() {
        backend.conFamiglia()
        val c = backend.chat
        val lunga = c.aggiungi("Lunga", *(1..35).map { c.domanda("Domanda $it") }.toTypedArray())
        c.aggiungi("Di un'altra persona", c.domanda("Segreto"), autoreId = ulid('S'))
        val modello = entra()
        val cronologia = CronologiaModello(foresta, dipendenze.operazioni, orologio).also { magazzino.put("cronologia", it) }
        cronologia.aggiorna()
        finche("elenco") { cronologia.stato.value.voci != null }
        assertEquals(listOf("Lunga"), cronologia.stato.value.voci!!.map { it.titolo })
        modello.apri(lunga.conversazione.id)
        modello.fino()
        assertEquals("Domanda 6", modello.testi.first())
        assertEquals("Domanda 35", modello.testi.last())
        modello.altri()
        finche("messaggi più vecchi") { modello.testi.size == 35 }
        assertEquals("Domanda 1", modello.testi.first())
        assertNull(modello.stato.value.cursore)

        cronologia.elimina(lunga.conversazione.id)
        finche("eliminata") { cronologia.stato.value.voci!!.isEmpty() }
        finche("chat vuota") { modello.stato.value.vuota }
        assertEquals(listOf("Di un'altra persona"), c.tutte.map { it.conversazione.titolo })
    }

    @Test
    fun `una risposta in corso trovata nella conversazione si aspetta`() {
        backend.conFamiglia()
        val c = backend.chat
        val aperta = c.aggiungi("Quando", c.domanda("Quando?"), c.risposta("Il 12 giugno."))
        c.inCorsoPer = 3
        val modello = entra()
        modello.apri(aperta.conversazione.id)
        finche("risposta") { modello.testi == listOf("Quando?", "Il 12 giugno.") && modello.stato.value.arrivo == null }
        assertEquals(StatoMessaggio.completo, modello.stato.value.messaggi.last().stato)
        assertEquals(emptyList<Any>(), invii())
    }

    @Test
    fun `una fonte eliminata si vede tornando alla chat`() {
        val modello = entra()
        val contenuto = backend.contenuti.aggiungi("Circolare")
        val viva = Fonte(contenuto.id, "Circolare", null, null, null, true)
        backend.chat.risponde = { RispostaFinta(listOf("Il 12."), fonti = listOf(viva)) }
        modello.chiedi("Quando?")
        modello.fino()
        modello.davanti(false)
        backend.chat.tutte.single().messaggi.let { it[1] = it[1].copy(fonti = listOf(viva.copy(titolo = null, disponibile = false))) }
        runBlocking { foresta.contenuti.elimina(foresta.turno, contenuto.id) }
        gira()
        modello.davanti(true)
        finche("rilettura") { modello.stato.value.messaggi.last().fonti.single().disponibile.not() }
        assertEquals(2, modello.testi.size)
    }

    @Test
    fun `un evento cambiato si vede tornando alla chat`() {
        val modello = entra()
        val cena = backend.voci.aggiungiEvento("Cena", oggiInventato())
        backend.chat.risponde = { RispostaFinta(listOf("Stasera."), voci = listOf(backend.voci.citata(TipoVoce.evento, cena.id))) }
        modello.chiedi("Che cosa c'è stasera?")
        modello.fino()
        modello.davanti(false)
        runBlocking { foresta.voci.eliminaEvento(foresta.turno, cena.id) }
        gira()
        modello.davanti(true)
        finche("rilettura") { modello.stato.value.messaggi.last().voci!!.single().disponibile.not() }
    }

    // F-CHA-04, F-CHA-05, F-CHA-06

    private val cena = NuovoEvento("Cena dai nonni", LocalDate.of(2027, 1, 9), ora = "19:30")
    private val ChatModello.azioni get() = stato.value.messaggi.last().azioni.orEmpty()
    private val eventi get() = backend.voci.tuttiEventi.filter { it.eliminatoIl == null }.map { it.titolo }
    private fun decisioni() = backend.richieste.count { "/azioni/" in it.url.encodedPath }

    /** Una conversazione con una scheda. */
    private fun conAzione(azione: ChatFinta.() -> AzioneFinta): ChatModello {
        val modello = entra()
        val finta = backend.chat.azione()
        backend.chat.risponde = { RispostaFinta(listOf("Ecco."), azioni = listOf(finta)) }
        modello.chiedi("Segnalo")
        modello.fino()
        return modello
    }

    private fun ChatModello.deciso() = finche("decisione") { stato.value.inDecisione.isEmpty() && !stato.value.leggo }

    @Test
    fun `F-CHA-05 una scheda arriva con la risposta, si annulla e si ripristina`() {
        val modello = entra()
        backend.chat.cancello = CountDownLatch(1)
        val finta = backend.chat.creaEvento(cena)
        backend.chat.risponde = { RispostaFinta(listOf("Fatto."), azioni = listOf(finta)) }
        modello.chiedi("Segna la cena")
        finche("scheda") { modello.stato.value.arrivo?.azioni?.size == 1 }
        backend.chat.cancello.countDown()
        modello.fino()
        assertEquals(StatoAzione.eseguita, modello.azioni.single().stato)
        assertEquals(listOf("Cena dai nonni"), eventi)
        modello.decidi(modello.azioni.single(), false)
        modello.deciso()
        assertEquals(StatoAzione.annullata to null, modello.azioni.single().run { stato to risultatoId })
        assertEquals(emptyList<String>(), eventi)
        modello.decidi(modello.azioni.single(), true)
        modello.deciso()
        assertEquals(StatoAzione.eseguita, modello.azioni.single().stato)
        assertEquals("è lo stesso evento", 1, backend.voci.tuttiEventi.size)
    }

    @Test
    fun `F-CHA-05 ciò che la chat fa da sola non fa rileggere la conversazione aperta`() {
        val modello = entra()
        repeat(3) {
            val finta = backend.chat.creaEvento(cena)
            backend.chat.risponde = { RispostaFinta(listOf("Fatto."), azioni = listOf(finta)) }
            modello.chiedi("Segna la cena")
            modello.fino()
        }
        modello.davanti(false)
        modello.davanti(true)
        modello.fino()
        assertEquals(3, eventi.size)
        assertEquals(0, backend.richieste.count { it.method == "GET" && "/conversazioni/" in it.url.encodedPath })
    }

    @Test
    fun `F-CHA-06 una scheda da confermare non fa nulla finché non si conferma, e un doppio tocco conta uno`() {
        val modello = conAzione { creaEvento(cena, daConfermare = true) }
        assertEquals(emptyList<String>(), eventi)
        backend.modifiche = CountDownLatch(1)
        val scheda = modello.azioni.single()
        modello.decidi(scheda, true)
        modello.decidi(scheda, true)
        modello.decidi(scheda, false)
        assertEquals(setOf(scheda.id), modello.stato.value.inDecisione)
        backend.modifiche.countDown()
        modello.deciso()
        gira()
        assertEquals(1, decisioni())
        assertEquals(listOf("Cena dai nonni"), eventi)
        assertNotNull(modello.azioni.single().risultatoId)
    }

    @Test
    fun `F-CHA-05 se la risposta si perde la conversazione dice com'è finita`() {
        val modello = conAzione { creaEvento(cena, daConfermare = true) }
        backend.primaDiRispondere = { if ("/azioni/" in it.url.encodedPath) backend.spento = true }
        backend.rispostePerse = 1
        modello.decidi(modello.azioni.single(), true)
        modello.deciso()
        assertTrue(modello.stato.value.erroriAzione.values.single() is ErroreForesta.EsitoIncerto)
        assertEquals("non si inventa", StatoAzione.da_confermare, modello.azioni.single().stato)
        backend.primaDiRispondere = {}
        backend.spento = false
        modello.davanti(false)
        modello.davanti(true)
        finche("rilettura") { modello.azioni.single().stato == StatoAzione.eseguita }
        assertEquals(emptyMap<String, ErroreForesta>(), modello.stato.value.erroriAzione)
        assertEquals(1, eventi.size)
    }

    @Test
    fun `F-CHA-05 di una scheda più su si rilegge la pagina giusta prima di dire com'è finita`() {
        val modello = conAzione { creaEvento(cena, daConfermare = true) }
        fun scheda() = modello.stato.value.messaggi.flatMap { it.azioni.orEmpty() }.single()
        // Intanto la conversazione è andata avanti: la scheda non è più nella prima pagina.
        backend.chat.run { tutte.single().messaggi += (1..65).map { domanda("Domanda $it") } }
        backend.primaDiRispondere = { if ("/azioni/" in it.url.encodedPath) backend.spento = true }
        backend.rispostePerse = 1
        modello.decidi(scheda(), true)
        modello.deciso()
        assertTrue(modello.stato.value.erroriAzione.values.single() is ErroreForesta.EsitoIncerto)
        backend.primaDiRispondere = {}
        backend.spento = false
        modello.davanti(false)
        modello.davanti(true)
        finche("rilettura") { !modello.stato.value.leggo && modello.stato.value.errore == null }
        assertEquals(StatoAzione.eseguita, scheda().stato)
        assertEquals(emptyMap<String, ErroreForesta>(), modello.stato.value.erroriAzione)
        assertEquals(listOf("Segnalo", "Ecco.") + (1..65).map { "Domanda $it" }, modello.testi)
        // Quando non c'è più un dubbio basta la prima pagina.
        fun lette() = backend.richieste.count { it.method == "GET" && "/conversazioni/" in it.url.encodedPath }
        val prima = lette()
        modello.rileggi()
        modello.fino()
        assertEquals(prima + 1, lette())
    }

    @Test
    fun `F-CHA-05 un esito perso resta nella sua conversazione`() {
        val modello = conAzione { creaEvento(cena, daConfermare = true) }
        val sua = modello.stato.value.conversazioneId!!
        val altra = backend.chat.run { aggiungi("Altra", *(1..65).map { domanda("Domanda $it") }.toTypedArray()) }.conversazione
        fun lavori() = modello.viewModelScope.coroutineContext.job.children.count()
        val fermo = lavori()
        backend.modifiche = CountDownLatch(1)
        backend.rispostePerse = 10
        modello.decidi(modello.azioni.single(), true)
        modello.apri(altra.id)
        modello.fino()
        fun lette() = backend.richieste.count { it.method == "GET" && altra.id in it.url.encodedPath }
        assertEquals(1, lette())

        backend.modifiche.countDown()
        finche("esito perso") { backend.rispostePerse < 10 && lavori() <= fermo }
        assertEquals(1, eventi.size)
        assertEquals(emptyMap<String, ErroreForesta>(), modello.stato.value.erroriAzione)
        modello.rileggi()
        modello.fino()
        assertEquals("una pagina per volta", 2, lette())
        assertNotNull(modello.stato.value.cursore)

        modello.apri(sua)
        modello.fino()
        assertEquals(StatoAzione.eseguita, modello.azioni.single().stato)
        assertEquals(emptyMap<String, ErroreForesta>(), modello.stato.value.erroriAzione)
    }

    @Test
    fun `F-CHA-05 F-CHA-06 se scrivono in troppi la scheda resta com'era e si riprova`() {
        val modello = conAzione { creaEvento(cena, daConfermare = true) }
        backend.occupato = 1
        modello.decidi(modello.azioni.single(), true)
        modello.deciso()
        assertEquals("ripete da sola", StatoAzione.eseguita, modello.azioni.single().stato)
        listOf(false to StatoAzione.eseguita, true to StatoAzione.annullata).forEach { (fai, prima) ->
            backend.occupato = 2
            modello.decidi(modello.azioni.single(), fai)
            modello.deciso()
            assertEquals(CodiceErrore.scritture_in_corso, modello.stato.value.erroriAzione.values.single().codice)
            assertEquals(prima, modello.azioni.single().stato)
            modello.decidi(modello.azioni.single(), fai)
            modello.deciso()
            assertEquals(emptyMap<String, ErroreForesta>(), modello.stato.value.erroriAzione)
        }
        assertEquals(StatoAzione.eseguita, modello.azioni.single().stato)
        assertEquals(1, eventi.size)
    }

    @Test
    fun `F-CHA-05 senza rete non si fa nulla e si può riprovare`() {
        val modello = conAzione { creaEvento(cena, daConfermare = true) }
        backend.aereo = true
        modello.decidi(modello.azioni.single(), true)
        modello.deciso()
        assertTrue(modello.stato.value.erroriAzione.values.single() is ErroreForesta.ReteAssente)
        backend.aereo = false
        modello.decidi(modello.azioni.single(), true)
        modello.deciso()
        assertEquals(StatoAzione.eseguita, modello.azioni.single().stato)
        assertEquals(emptyMap<String, ErroreForesta>(), modello.stato.value.erroriAzione)
    }

    @Test
    fun `F-CHA-05 ciò che qualcuno ha cambiato non si annulla, e si dice`() {
        val modello = conAzione { creaEvento(cena) }
        backend.voci.cambiaEvento(modello.azioni.single().risultatoId!!) { copy(titolo = "Cena dagli zii") }
        modello.decidi(modello.azioni.single(), false)
        modello.deciso()
        assertEquals(CodiceErrore.azione_superata, modello.stato.value.erroriAzione.values.single().codice)
        assertEquals(StatoAzione.eseguita, modello.azioni.single().stato)
        assertEquals(listOf("Cena dagli zii"), eventi)
    }

    @Test
    fun `F-CHA-05 a una conferma superata si può ancora rinunciare`() {
        if (backend.famiglia == null) backend.conFamiglia()
        val bolletta = backend.contenuti.aggiungi("Bolletta")
        val modello = conAzione { correggiTitolo(bolletta.id, "Bolletta della luce") }
        backend.contenuti.cambiaAltrove(bolletta.id) { copy(titolo = "Bolletta di gennaio") }
        modello.decidi(modello.azioni.single(), true)
        modello.deciso()
        assertEquals(CodiceErrore.azione_superata, modello.stato.value.erroriAzione.values.single().codice)
        assertEquals(StatoAzione.da_confermare, modello.azioni.single().stato)
        modello.decidi(modello.azioni.single(), false)
        modello.deciso()
        assertEquals(StatoAzione.annullata, modello.azioni.single().stato)
        assertEquals(emptyMap<String, ErroreForesta>(), modello.stato.value.erroriAzione)
        assertEquals("Bolletta di gennaio", backend.contenuti.di(bolletta.id).titolo)
    }

    @Test
    fun `F-CHA-03 F-CHA-05 dopo la chiusura dell'app la scheda si ritrova nella cronologia com'è adesso`() {
        val prima = conAzione { creaEvento(cena, daConfermare = true) }
        val conversazione = prima.stato.value.conversazioneId!!
        prima.decidi(prima.azioni.single(), true)
        prima.deciso()
        magazzino.clear()
        val dopo = entra()
        dopo.apri(conversazione)
        finche("letta") { dopo.stato.value.letta && dopo.azioni.isNotEmpty() }
        assertEquals(StatoAzione.eseguita, dopo.azioni.single().stato)
        // Un altro telefono la elimina dal calendario.
        backend.voci.cambiaEvento(dopo.azioni.single().risultatoId!!) { copy(eliminatoIl = OffsetDateTime.now()) }
        dopo.rileggi()
        finche("sparita") { dopo.azioni.single().risultatoId == null }
    }

    @Test
    fun `F-CHA-05 una lettura partita prima non copre la decisione`() {
        val modello = conAzione { creaEvento(cena, daConfermare = true) }
        val vecchia = CountDownLatch(1)
        // La lettura è già eseguita, con lo stato di prima, ma la risposta tarda.
        backend.primaDiRispondere = { if (it.method == "GET" && "/conversazioni/" in it.url.encodedPath) vecchia.await() }
        val lette = backend.richieste.size
        modello.rileggi()
        finche("lettura partita") { backend.richieste.size > lette }
        modello.decidi(modello.azioni.single(), true)
        finche("decisa") { modello.azioni.single().stato == StatoAzione.eseguita }
        backend.primaDiRispondere = {}
        vecchia.countDown()
        modello.deciso()
        gira()
        assertEquals(StatoAzione.eseguita, modello.azioni.single().stato)
    }

    @Test
    fun `F-CHA-05 se la risposta non riesce le schede restano`() {
        val modello = entra()
        val finta = backend.chat.creaEvento(cena)
        backend.chat.risponde = { RispostaFinta(emptyList(), errore = "errore_interno", azioni = listOf(finta)) }
        modello.chiedi("Segna la cena")
        modello.fino()
        assertEquals(StatoMessaggio.errore, modello.stato.value.messaggi.last().stato)
        assertEquals(finta.scheda.id, modello.azioni.single().id)
    }

    @Test
    fun `F-CHA-03 domande e risposte non restano sul telefono`() {
        val modello = entra()
        modello.chiedi("Domanda riservata")
        modello.fino()
        finche("bozza eliminata") { deposito.scritte.isEmpty() }
        assertNotNull(modello.stato.value.conversazioneId)
    }

    @Test
    fun `F-CHA-07 cio che si dice finisce nel campo e non parte da solo`() {
        val modello = entra()
        modello.sentito(EsitoVoce.Sentito("quando è la festa"))
        modello.sentito(EsitoVoce.Sentito("della scuola"))
        assertEquals("quando è la festa della scuola", modello.testo.text.toString())
        gira()
        assertNull(modello.stato.value.arrivo)
        modello.sentito(EsitoVoce.Sentito("a".repeat(3_000)))
        assertEquals(2_000, modello.testo.text.length)
        modello.sentito(EsitoVoce.NonCapito)
        assertEquals(R.string.voce_non_capita, modello.stato.value.avviso)
        modello.sentito(EsitoVoce.Annullato)
        assertNull(modello.stato.value.avviso)
    }

    @Test
    fun `F-CHA-07 gli esiti del riconoscimento vocale`() {
        fun esito(codice: Int, vararg testi: String) =
            EsitoVoce.di(ActivityResult(codice, Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, arrayListOf(*testi))))
        assertEquals(EsitoVoce.Sentito("ciao"), esito(Activity.RESULT_OK, " ciao ", "ciano"))
        assertEquals(EsitoVoce.NonCapito, esito(Activity.RESULT_OK))
        assertEquals(EsitoVoce.NonCapito, esito(Activity.RESULT_OK, " "))
        assertEquals(EsitoVoce.NonCapito, EsitoVoce.di(ActivityResult(Activity.RESULT_OK, null)))
        assertEquals(EsitoVoce.Annullato, esito(Activity.RESULT_CANCELED))
        assertEquals(EsitoVoce.SenzaRete, esito(RecognizerIntent.RESULT_NETWORK_ERROR))
        assertEquals(EsitoVoce.NonRiuscito, esito(RecognizerIntent.RESULT_AUDIO_ERROR))
    }
}
