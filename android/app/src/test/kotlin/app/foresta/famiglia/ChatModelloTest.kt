package app.foresta.famiglia

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.result.ActivityResult
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.lifecycle.ViewModelStore
import app.foresta.contratto.models.AutoreMessaggio
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Fonte
import app.foresta.contratto.models.StatoMessaggio
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Foresta
import app.foresta.famiglia.BackendFinto.Companion.ulid
import app.foresta.famiglia.chat.ChatModello
import app.foresta.famiglia.chat.CronologiaModello
import app.foresta.famiglia.chat.EsitoVoce
import app.foresta.famiglia.contenuti.Bozze
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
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
    private fun entra(): ChatModello {
        if (backend.famiglia == null) backend.conFamiglia()
        foresta = backend.foresta(DepositoFinto("refresh"))
        runBlocking {
            foresta.avvia()
            foresta.aggiorna()
        }
        dipendenze = Dipendenze(foresta, GoogleFinto(), deposito, RuntimeEnvironment.getApplication(), voce = VoceFinta())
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

    private fun ChatModello.chiedi(domanda: String) {
        testo.setTextAndPlaceCursorAtEnd(domanda)
        invia()
    }
    private fun ChatModello.fino() = finche("risposta") { stato.value.arrivo == null && !stato.value.leggo }
    private fun ChatModello.fermo() = finche("interruzione") { stato.value.arrivo?.interrotta == true && !stato.value.leggo }
    private val ChatModello.testi get() = stato.value.messaggi.map { it.testo }
    private fun invii() = backend.richieste.filter { it.url.encodedPath.endsWith("/messaggi") }
    private fun chiavi() = invii().map { it.headers["Idempotency-Key"] }.toSet()
    private val fonte = Fonte(ulid('B'), "Bollo auto 2025", 2, true)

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
        backend.chat.inCorsoPer = 7
        modello.chiedi("Quando?")
        modello.fermo()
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
    fun `dopo un giorno la chiave non vale piu e la domanda torna nel campo`() {
        val prima = entra()
        backend.offline = true
        prima.chiedi("Quando?")
        prima.fermo()
        finche("salvata") { deposito.scritte.isNotEmpty() }
        magazzino.clear()
        backend.offline = false
        ora += Duration.ofHours(24)
        val dopo = entra()
        finche("nel campo") { dopo.testo.text.toString() == "Quando?" }
        gira()
        assertTrue(dopo.stato.value.vuota)
        assertEquals(emptyList<Any>(), invii())
    }

    @Test
    fun `una domanda mai partita non parte da sola al rientro`() {
        val prima = entra()
        backend.chat.rifiuti += 429 to "tetto_ai_raggiunto"
        prima.chiedi("Quando?")
        prima.fermo()
        assertEquals(CodiceErrore.tetto_ai_raggiunto, prima.stato.value.arrivo!!.errore!!.codice)
        assertTrue("si può chiedere altro", prima.stato.value.puoChiedere)
        finche("salvata") { deposito.scritte.values.any { "ferma" in it } }
        magazzino.clear()
        val dopo = entra()
        dopo.fermo()
        assertEquals(1, invii().size)
        dopo.riprova()
        dopo.fino()
        assertEquals(1, chiavi().size)
        assertEquals(listOf("Quando?", "Non trovo niente."), dopo.testi)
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
        val viva = Fonte(contenuto.id, "Circolare", null, true)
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
