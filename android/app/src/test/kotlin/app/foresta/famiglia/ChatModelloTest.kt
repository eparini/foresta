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
    private val fonte = Fonte(ulid('B'), "Bollo auto 2025", "pdf", 2, true)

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

    /** Una domanda presa dal server senza che il telefono lo sappia, in una conversazione che ne ha già una. */
    private fun incerta(modello: ChatModello): String {
        modello.chiedi("Quando?")
        modello.fino()
        val id = modello.stato.value.conversazioneId!!
        backend.chat.cadeDopo = 0
        backend.chat.inCorsoPer = 1_000
        // Finché si legge non risulta in corso: resta solo il 409, e non si sa.
        modello.chiedi("E dove?")
        finche("presa") { backend.chat.domande.size == 2 }
        modello.nuova()
        backend.chat.inCorsoPer = 0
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
        backend.chat.tutte.single().messaggi.replaceAll { it.copy(creatoIl = ora.atOffset(ZoneOffset.UTC)) }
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
        modello.fino() // Non si sapeva se era arrivata: riprende da sola, con la stessa chiave.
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
        val viva = Fonte(contenuto.id, "Circolare", null, null, true)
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
