package app.foresta.famiglia

import androidx.lifecycle.SavedStateHandle
import app.foresta.contratto.apis.ContenutiApi.VarianteLeggiUrlFile
import app.foresta.contratto.models.Categoria
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.NuovaNota
import app.foresta.contratto.models.NuovoEvento
import app.foresta.contratto.models.StatoAzione
import app.foresta.contratto.models.StatoPagamento
import app.foresta.contratto.models.TipoAzione
import app.foresta.dati.Cambiamento
import app.foresta.dati.Domanda
import app.foresta.dati.ErroreForesta
import app.foresta.dati.FiltroContenuti
import app.foresta.dati.FiltroVoci
import app.foresta.famiglia.BackendFinto.Companion.membro
import app.foresta.famiglia.BackendFinto.Companion.ulid
import app.foresta.famiglia.calendario.CalendarioModello
import app.foresta.famiglia.calendario.EventoModello
import app.foresta.famiglia.calendario.Vista
import app.foresta.famiglia.comuni.Lettore
import app.foresta.famiglia.contenuti.DettaglioModello
import app.foresta.famiglia.contenuti.ElencoModello
import app.foresta.famiglia.contenuti.FileAperti
import app.foresta.famiglia.contenuti.VerificaModello
import app.foresta.famiglia.contenuti.sintesi
import app.foresta.famiglia.nucleo.BriefingModello
import app.foresta.famiglia.pagamenti.DatiPagamenti
import app.foresta.famiglia.pagamenti.PagamentiModello
import app.foresta.famiglia.pagamenti.VistaPagamenti
import java.io.IOException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** SPEC 5, "Offline": ciò che si è già letto resta visibile, anche a processo chiuso. */
@RunWith(RobolectricTestRunner::class)
class SenzaReteTest {
    @get:Rule
    val banco = Banco()
    private val backend get() = banco.backend
    private val voci get() = backend.voci
    private val sara = membro('S', "Sara", Colore.sole)
    private var oggi = LocalDate.of(2026, 12, 25)

    @Before
    fun entra() {
        voci.oggi = oggi
        banco.entra(sara)
    }

    private fun inAereo() {
        backend.offline = true
        banco.riapri()
    }

    private fun <T : Any> letto(lettore: Lettore<T>): T? {
        lettore.davanti(true)
        banco.fino(lettore)
        return lettore.stato.value.dati
    }

    private fun calendario(vista: Vista = Vista.MESE) = CalendarioModello(banco.foresta, SavedStateHandle()) { oggi }.also { it.vista(vista) }
    private fun titoli(modello: CalendarioModello) = letto(modello.voci)?.map { it.titolo }

    private fun elenco(filtro: FiltroContenuti = FiltroContenuti()) = ElencoModello(banco.foresta, filtro).also {
        it.davanti(true)
        banco.finche("l'elenco") { it.stato.value.run { !inCorso && (voci != null || errore != null) } }
    }

    private fun titoli(modello: ElencoModello) = modello.stato.value.voci?.map { it.titolo }

    private fun dettaglio(id: String) = DettaglioModello(banco.foresta, banco.operazioni, FileAperti(RuntimeEnvironment.getApplication()), id).also {
        it.visibile(true)
        banco.finche("il dettaglio") { it.stato.value.run { !inCorso && (contenuto != null || errore != null) } }
    }

    private fun risposte() = banco.copia.scritte.keys.filter { it.startsWith("v-") || it.startsWith("c-") }

    private fun <T> prova(blocco: suspend () -> T): Result<T> = runBlocking { runCatching { blocco() } }

    @Test
    fun `il calendario già letto resta, con la data della lettura, e si riallinea al ritorno della rete`() {
        val cena = voci.aggiungiEvento("Cena", oggi.plusDays(2))
        val prima = Instant.now()
        assertEquals(listOf("Cena"), titoli(calendario()))
        letto(EventoModello(banco.foresta, banco.operazioni, cena.id).evento)
        val dopo = Instant.now()
        inAereo()
        val modello = calendario()
        assertEquals(listOf("Cena"), titoli(modello))
        val stato = modello.voci.stato.value
        assertTrue(stato.errore is ErroreForesta.ReteAssente)
        assertTrue("${stato.alle}", stato.alle!! in prima.minusMillis(1)..dopo)
        assertEquals("Cena", letto(EventoModello(banco.foresta, banco.operazioni, cena.id).evento)?.titolo)
        // Un mese mai aperto non si inventa.
        val altro = calendario()
        altro.mese(java.time.YearMonth.of(2027, 5))
        assertNull(letto(altro.voci))
        // Intanto un altro telefono ha cambiato le cose.
        voci.cambiaEvento(cena.id) { copy(titolo = "Cena spostata") }
        backend.offline = false
        modello.voci.aggiorna()
        assertEquals(listOf("Cena spostata"), titoli(modello))
        assertNull(modello.voci.stato.value.errore)
    }

    @Test
    fun `l'agenda di ieri vale anche oggi, senza ciò che è passato`() {
        voci.aggiungiEvento("Ieri", oggi)
        voci.aggiungiEvento("Domenica", oggi.plusDays(2))
        assertEquals(listOf("Ieri", "Domenica"), titoli(calendario(Vista.AGENDA)))
        oggi = oggi.plusDays(1)
        inAereo()
        assertEquals(listOf("Domenica"), titoli(calendario(Vista.AGENDA)))
    }

    @Test
    fun `pagamenti, pagati e spese già letti restano, ognuno con il suo filtro`() {
        voci.aggiungiPagamento("Luce", 8_430, oggi.plusDays(3))
        voci.aggiungiPagamento("Acqua", 3_000, oggi) { copy(stato = StatoPagamento.pagato, pagatoIl = oggi) }
        fun modello(filtro: FiltroVoci = FiltroVoci()) = PagamentiModello(banco.foresta, SavedStateHandle(), filtro) { oggi }
        fun leggiTutto() = modello().let { m ->
            VistaPagamenti.entries.map { vista ->
                m.vista(vista)
                letto(m.dati)
            }
        }
        val conRete = leggiTutto()
        inAereo()
        val senza = leggiTutto()
        assertEquals(conRete.map { it!!::class }, senza.map { it!!::class })
        assertEquals(listOf("Luce"), (senza[0] as DatiPagamenti.DaPagare).pagina.voci.map { it.causale })
        assertEquals(conRete[2], senza[2])
        assertNull("mai letto", letto(modello(FiltroVoci(membroId = sara.id)).dati))
    }

    @Test
    fun `archivio e note già letti restano, i file e le ricerche no`() {
        val nota = backend.contenuti.aggiungi("Codice del cancello", Categoria.nota) { copy(testo = "Codice inventato") }
        backend.contenuti.aggiungi("Mai aperto")
        elenco()
        elenco(FiltroContenuti(categoria = Categoria.nota))
        elenco(FiltroContenuti(testo = "cancello"))
        elenco(FiltroContenuti(cestino = true))
        dettaglio(nota.id)
        inAereo()
        assertEquals(setOf("Codice del cancello", "Mai aperto"), titoli(elenco())?.toSet())
        val note = elenco(FiltroContenuti(categoria = Categoria.nota))
        assertEquals(listOf("Codice del cancello"), titoli(note))
        assertTrue(note.stato.value.errore is ErroreForesta.ReteAssente)
        assertNotNull(note.stato.value.lettiAlle)
        assertEquals("Codice inventato", dettaglio(nota.id).stato.value.contenuto?.testo)
        assertNull(titoli(elenco(FiltroContenuti(testo = "cancello"))))
        assertNull(titoli(elenco(FiltroContenuti(cestino = true))))
        val mai = backend.contenuti.tutti.last().id
        assertNull(dettaglio(mai).stato.value.contenuto)
        assertTrue(prova { banco.foresta.contenuti.scarica(banco.foresta.turno, nota.id, VarianteLeggiUrlFile.originale) { 1 } }.exceptionOrNull() is ErroreForesta.ReteAssente)
    }

    @Test
    fun `F-ELI-02 di ciò che si elimina da qui non resta nulla, nemmeno negli elenchi`() {
        val gita = backend.contenuti.aggiungi("Circolare gita")
        val altro = backend.contenuti.aggiungi("Altro")
        elenco()
        dettaglio(gita.id)
        dettaglio(altro.id)
        titoli(calendario())
        assertEquals(4, risposte().size)
        runBlocking { banco.foresta.contenuti.elimina(banco.foresta.turno, gita.id) }
        assertTrue(banco.copia.scritte.filterKeys { it in risposte() }.values.none { gita.id in it })
        inAereo()
        assertNull(dettaglio(gita.id).stato.value.contenuto)
        assertEquals("Altro", dettaglio(altro.id).stato.value.contenuto?.titolo)
    }

    @Test
    fun `F-PAG-04 un pagamento segnato pagato non torna da pagare senza rete`() {
        val luce = voci.aggiungiPagamento("Luce", 8_430, oggi.plusDays(3))
        val acqua = voci.aggiungiPagamento("Acqua", 100, oggi)
        fun leggi() = prova { banco.foresta.voci.run { pagamenti(banco.foresta.turno, StatoPagamento.da_pagare) to pagamento(banco.foresta.turno, acqua.id) } }
        leggi()
        assertEquals(2, risposte().size)
        runBlocking { banco.foresta.voci.segnaPagato(banco.foresta.turno, luce.id, luce.etag) }
        assertEquals("già sparita quando la modifica è riuscita", 1, risposte().size)
        // Ciò che si rilegge dopo resta.
        leggi()
        Thread.sleep(200)
        assertEquals(2, risposte().size)
    }

    @Test
    fun `con il Keystore fermo la modifica non resta appesa alla pulizia`() {
        val luce = voci.aggiungiPagamento("Luce", 8_430, oggi.plusDays(3))
        prova { banco.foresta.voci.pagamento(banco.foresta.turno, luce.id) }
        val fermo = CountDownLatch(1)
        banco.copia.primaDiLeggere = { fermo.await() }
        assertTrue(prova { withTimeout(20_000) { banco.foresta.voci.segnaPagato(banco.foresta.turno, luce.id, luce.etag) } }.isSuccess)
        fermo.countDown()
        banco.finche("la pulizia") { risposte().isEmpty() }
    }

    /** Ciò che la chat fa dopo una domanda, con le schermate chiuse. */
    private fun chiede(finta: AzioneFinta): String = runBlocking {
        backend.chat.risponde = { RispostaFinta(listOf("Fatto."), azioni = listOf(finta)) }
        val chat = banco.foresta.conversazioni
        val turno = banco.foresta.turno
        val id = chat.crea(turno, UUID.randomUUID().toString()).id
        chat.chiedi(turno, Domanda(id, UUID.randomUUID().toString(), "Fallo")).collect()
        chat.leggi(turno, id).messaggi.flatMap { it.azioni.orEmpty() }.single().id
    }

    /** Senza rete, con un processo nuovo. */
    private fun <T : Any> ricordato(leggi: suspend () -> T): T? {
        inAereo()
        return prova { banco.foresta.dallaCopia(ErroreForesta.ReteAssente(IOException()), leggi) }.getOrThrow()?.dati
            .also {
                backend.offline = false
                banco.riapri()
            }
    }

    // Senza schermate aperte, che rileggerebbero da sole.
    private suspend fun evento(id: String) = banco.foresta.voci.evento(banco.foresta.turno, id).titolo
    private suspend fun mese() = banco.foresta.voci.calendario(banco.foresta.turno, oggi.withDayOfMonth(1), oggi.withDayOfMonth(31)).map { it.titolo }
    private suspend fun titolo(id: String) = banco.foresta.contenuti.leggi(banco.foresta.turno, id).titolo

    @Test
    fun `F-CHA-05 un evento annullato dalla chat non ricompare senza rete`() {
        val azione = chiede(backend.chat.creaEvento(NuovoEvento("Cena", oggi.plusDays(2))))
        val id = backend.chat.azione(azione).risultatoId!!
        assertEquals("Cena" to listOf("Cena"), prova { evento(id) to mese() }.getOrThrow())
        runBlocking { banco.foresta.conversazioni.annulla(banco.foresta.turno, azione) }
        assertNull(ricordato { evento(id) })
        assertNull(ricordato { mese() })
    }

    @Test
    fun `F-CHA-05 un titolo corretto dalla chat non torna quello di prima, che si confermi o si faccia subito`() {
        for (subito in listOf(false, true)) {
            val bolletta = backend.contenuti.aggiungi("Vecchio").id
            val altro = backend.contenuti.aggiungi("Altro").id
            val finta = backend.chat.correggiTitolo(bolletta, "Nuovo").run {
                if (subito) AzioneFinta(scheda.copy(stato = StatoAzione.eseguita), esegui, annulla, esiste) else this
            }
            val azione = if (subito) null else chiede(finta)
            assertEquals("Vecchio" to "Altro", prova { titolo(bolletta) to titolo(altro) }.getOrThrow())
            if (azione == null) chiede(finta) else runBlocking { banco.foresta.conversazioni.conferma(banco.foresta.turno, azione) }
            assertNull(ricordato { titolo(bolletta) })
            assertEquals("Altro", ricordato { titolo(altro) })
        }
    }

    @Test
    fun `se non si sa com'è finita un'azione della chat, non resta né una voce né un contenuto`() {
        val bolletta = backend.contenuti.aggiungi("Vecchio").id
        val azione = chiede(backend.chat.correggiTitolo(bolletta, "Nuovo"))
        prova { titolo(bolletta) to mese() }.getOrThrow()
        assertEquals(2, risposte().size)
        backend.davanti = 503
        assertTrue(prova { banco.foresta.conversazioni.conferma(banco.foresta.turno, azione) }.isFailure)
        assertEquals(emptyList<String>(), risposte())
    }

    @Test
    fun `F-SEZ-02 i pagamenti in arrivo non accorciano l'elenco da pagare`() {
        repeat(8) { voci.aggiungiPagamento("Rata $it", 100, oggi.plusDays(3L + it)) }
        suspend fun leggi(limite: Int? = null) = banco.foresta.voci.run {
            if (limite == null) pagamenti(banco.foresta.turno, StatoPagamento.da_pagare) else pagamenti(banco.foresta.turno, StatoPagamento.da_pagare, limite = limite)
        }.voci.size
        assertEquals(8 to 5, prova { leggi() to leggi(5) }.getOrThrow())
        inAereo()
        val senzaRete = ErroreForesta.ReteAssente(IOException())
        assertEquals(8, prova { banco.foresta.dallaCopia(senzaRete) { leggi() } }.getOrThrow()?.dati)
        assertEquals(5, prova { banco.foresta.dallaCopia(senzaRete) { leggi(5) } }.getOrThrow()?.dati)
    }

    @Test
    fun `F-HOM-04 il briefing non ricorda una voce cambiata, e quello riletto dopo resta`() {
        val luce = voci.aggiungiPagamento("Luce", 8_430, oggi)
        fun salvato() = prova { banco.foresta.giornata.salvato(banco.foresta.turno) }.getOrThrow()
        fun leggi() = prova { banco.foresta.giornata.leggi(banco.foresta.turno) }.getOrThrow()
        leggi()
        assertNotNull(salvato())
        runBlocking { banco.foresta.voci.segnaPagato(banco.foresta.turno, luce.id, luce.etag) }
        assertNull(salvato())
        Thread.sleep(5)
        leggi()
        assertNotNull(salvato())
        val nota = backend.contenuti.aggiungi("Nota")
        Thread.sleep(5)
        runBlocking { banco.foresta.contenuti.elimina(banco.foresta.turno, nota.id) }
        assertNull("può nominare i collegati", salvato())
    }

    @Test
    fun `F-HOM-04 rispondendo dalla Home aperta il briefing riletto resta anche senza rete`() {
        val domanda = DomandaFinta("personeIds", "Per chi è?", OpzioneFinta("Sara", listOf(sara.id)))
        val bolletta = backend.contenuti.aggiungi("Bolletta", domande = listOf(domanda))
        val home = BriefingModello(banco.foresta)
        assertEquals(1, letto(home.lettore)?.briefing?.decisioni?.size)
        fun salvato() = prova { banco.foresta.giornata.salvato(banco.foresta.turno) }.getOrThrow()?.briefing
        assertEquals(1, salvato()?.decisioni?.size)
        val verifica = VerificaModello(banco.foresta, banco.operazioni)
        verifica.rispondi(backend.contenuti.di(bolletta.id).sintesi(), "0")
        banco.fino(verifica)
        banco.finche("il briefing nuovo sul telefono") { salvato()?.decisioni?.isEmpty() == true }
        home.lettore.davanti(false)
        inAereo()
        assertEquals(0, letto(BriefingModello(banco.foresta).lettore)?.briefing?.decisioni?.size)
    }

    @Test
    fun `F-HOM-04 chi mostra contenuti lo sa solo dopo la pulizia, anche se chi li cambia se ne va`() {
        val nota = backend.contenuti.aggiungi("Nota")
        prova { titolo(nota.id) }.getOrThrow()
        val fermo = CountDownLatch(1)
        val pulisce = CountDownLatch(1)
        banco.copia.primaDiLeggere = {
            pulisce.countDown()
            fermo.await()
        }
        val avvisi = CopyOnWriteArrayList<Cambiamento>()
        val ambito = CoroutineScope(Dispatchers.Unconfined)
        ambito.launch { banco.foresta.contenuti.cambiamenti.collect { avvisi += it } }
        val modifica = ambito.launch(Dispatchers.IO) { banco.foresta.contenuti.elimina(banco.foresta.turno, nota.id) }
        pulisce.await()
        assertEquals("prima della pulizia", emptyList<Cambiamento>(), avvisi.toList())
        modifica.cancel()
        banco.finche("l'avviso") { avvisi.isNotEmpty() }
        assertEquals(listOf(nota.id), avvisi.map { it.id })
        fermo.countDown()
        banco.finche("la pulizia") { risposte().isEmpty() }
        ambito.cancel()
    }

    @Test
    fun `F-HOM-04 F-CHA-05 ciò che la chat fa da sola si ritrova nella Home, anche senza rete`() {
        val home = BriefingModello(banco.foresta)
        assertEquals(0, letto(home.lettore)?.briefing?.agenda?.size)
        home.lettore.davanti(false)
        val _ = chiede(backend.chat.creaEvento(NuovoEvento("Cena", oggi)))
        banco.gira()
        home.lettore.davanti(true) // Poco dopo l'ultima lettura: da sola non rileggerebbe.
        fun agenda() = prova { banco.foresta.giornata.salvato(banco.foresta.turno) }.getOrThrow()?.briefing?.agenda?.map { it.titolo }
        banco.finche("il briefing nuovo sul telefono") { agenda() == listOf("Cena") }
        home.lettore.davanti(false)
        inAereo()
        assertEquals(listOf("Cena"), letto(BriefingModello(banco.foresta).lettore)?.briefing?.agenda?.map { it.titolo })
    }

    @Test
    fun `F-CHA-05 una nota scritta dalla chat si conta subito in Archivio`() {
        fun note() = banco.foresta.lettura.value.dati?.conteggi?.note
        assertEquals(0, note())
        val nota = AzioneFinta(
            backend.chat.scheda(TipoAzione.crea_nota, false).copy(nota = NuovaNota("Latte")),
            esegui = { backend.contenuti.aggiungi("Latte", Categoria.nota).id }, annulla = {},
        )
        val _ = chiede(nota)
        banco.finche("il conto") { note() == 1 }
    }

    @Test
    fun `quando la rete torna si rilegge ciò che si guarda, anche se nessuna lettura era fallita`() {
        val davanti = calendario()
        val dietro = calendario()
        listOf(davanti, dietro).forEach { assertEquals(emptyList<String>(), titoli(it)) }
        dietro.voci.davanti(false)
        voci.aggiungiEvento("Cena", oggi.plusDays(1))
        val prima = dietro.voci.stato.value
        banco.rete.value = false
        passa(1_500)
        banco.rete.value = true
        passa(1_500)
        banco.finche("il calendario nuovo") { davanti.voci.stato.value.dati?.map { it.titolo } == listOf("Cena") }
        // Una lettura si vede appena comincia, e quando finisce ha un'altra ora: non serve aspettare il server.
        assertEquals("solo ciò che si guarda", prima, dietro.voci.stato.value)
    }

    private fun passa(millis: Long) = shadowOf(RuntimeEnvironment.getApplication().mainLooper).idleFor(Duration.ofMillis(millis))

    @Test
    fun `F-CHA-05 senza rete un'azione che non si riesce ad annullare lascia Home e Calendario come erano`() {
        val azione = chiede(backend.chat.creaEvento(NuovoEvento("Cena", oggi)))
        val home = BriefingModello(banco.foresta)
        val calendario = calendario()
        fun agenda(modello: BriefingModello) = letto(modello.lettore)?.briefing?.agenda?.map { it.titolo }
        assertEquals(listOf("Cena") to listOf("Cena"), agenda(home) to titoli(calendario))
        backend.aereo = true
        assertTrue(prova { banco.foresta.conversazioni.annulla(banco.foresta.turno, azione) }.isFailure)
        banco.gira()
        assertEquals(listOf("Cena") to listOf("Cena"), agenda(home) to titoli(calendario))
        banco.riapri()
        assertEquals("anche a processo chiuso", listOf("Cena") to listOf("Cena"), agenda(BriefingModello(banco.foresta)) to titoli(calendario()))
    }

    @Test
    fun `F-HOM-04 un briefing riscritto durante la pulizia resta`() {
        val note = List(20) { backend.contenuti.aggiungi("Nota $it") }
        prova {
            note.forEach { titolo(it.id) }
            banco.foresta.giornata.leggi(banco.foresta.turno)
        }.getOrThrow()
        val vecchio = banco.copia.scritte.getValue("briefing")
        val nuovo = vecchio.replace(Regex("\"lettoAlle\":\\d+"), "\"lettoAlle\":${Instant.now().plusSeconds(60).toEpochMilli()}")
        assertNotEquals(vecchio, nuovo)
        val riscritto = AtomicBoolean()
        banco.copia.primaDiLeggere = { if (it.startsWith("c-") && !riscritto.getAndSet(true)) banco.copia.scrivi("briefing", nuovo) }
        runBlocking { banco.foresta.contenuti.elimina(banco.foresta.turno, note.first().id) }
        assertTrue(riscritto.get())
        assertEquals(19, risposte().size)
        assertEquals(nuovo, banco.copia.scritte["briefing"])
    }

    @Test
    fun `una modifica mai partita non toglie la copia`() {
        val luce = voci.aggiungiPagamento("Luce", 8_430, oggi.plusDays(3))
        prova { banco.foresta.voci.pagamento(banco.foresta.turno, luce.id) }
        backend.aereo = true
        assertTrue(prova { banco.foresta.voci.segnaPagato(banco.foresta.turno, luce.id, luce.etag) }.isFailure)
        Thread.sleep(200)
        assertEquals(1, risposte().size)
    }

    @Test
    fun `eliminato da un altro telefono - la copia si butta appena il server lo dice`() {
        val nota = backend.contenuti.aggiungi("Nota", Categoria.nota)
        dettaglio(nota.id)
        backend.contenuti.dimentica(nota.id)
        banco.riapri()
        assertTrue(dettaglio(nota.id).stato.value.sparito)
        inAereo()
        assertNull(dettaglio(nota.id).stato.value.contenuto)
    }

    @Test
    fun `chi esce non lascia copie, e un altro account non le legge`() {
        backend.contenuti.aggiungi("Segreto di Ema")
        elenco()
        val rimaste = banco.copia.scritte.toMap()
        assertTrue(rimaste.keys.any { it.startsWith("c-") })
        runBlocking { banco.foresta.esci(banco.foresta.turno) }
        assertTrue("${banco.copia.scritte.keys}", banco.copia.scritte.isEmpty())
        backend.io = backend.io.copy(utenteId = ulid('W'))
        runBlocking {
            banco.foresta.accedi("token-inventato")
            banco.foresta.aggiorna()
        }
        rimaste.filterKeys { it.startsWith("c-") }.forEach { (nome, testo) -> banco.copia.scrivi(nome, testo) }
        backend.offline = true
        assertNull(titoli(elenco()))
    }

    @Test
    fun `una copia illeggibile si butta e l'app va avanti`() {
        backend.contenuti.aggiungi("Uno")
        elenco()
        risposte().forEach { banco.copia.scrivi(it, "{rotta") }
        inAereo()
        assertNull(titoli(elenco()))
        assertEquals(emptyList<String>(), risposte())
        backend.offline = false
        assertEquals(listOf("Uno"), titoli(elenco()))
    }

    @Test
    fun `dopo trenta giorni una copia non si mostra più`() {
        backend.contenuti.aggiungi("Uno")
        elenco()
        backend.offline = true
        banco.riapri(Clock.fixed(Instant.now() + Duration.ofDays(31), ZoneOffset.UTC))
        assertNull(titoli(elenco()))
        assertEquals(emptyList<String>(), risposte())
    }

    @Test
    fun `le copie hanno un limite, e restano le più nuove`() {
        fun leggi(quale: Int) = prova { banco.foresta.contenuti.elenca(banco.foresta.turno, FiltroContenuti(areaId = "area-$quale")) }
        leggi(0)
        val prima = risposte().single()
        Thread.sleep(5)
        for (n in 1..300) leggi(n)
        assertEquals(300, risposte().size)
        assertFalse(prima in risposte())
        // Il limite di spazio: una copia enorme fa posto togliendo le altre.
        val lungo = backend.contenuti.aggiungi("Lunga", Categoria.nota) { copy(testo = "a".repeat(9_990_000)) }
        Thread.sleep(5)
        prova { banco.foresta.contenuti.leggi(banco.foresta.turno, lungo.id) }
        assertTrue("${risposte().size}", banco.copia.scritte.filterKeys { it in risposte() }.values.sumOf { it.length } <= 10 * 1024 * 1024)
        assertTrue("la casa non si tocca", banco.copia.scritte.containsKey("casa"))
    }

    @Test
    fun `se il server si guasta si vede la copia, senza dire che manca la rete`() {
        backend.contenuti.aggiungi("Uno")
        elenco()
        backend.davanti = 503
        banco.riapri()
        val dopo = elenco()
        assertEquals(listOf("Uno"), titoli(dopo))
        assertTrue(dopo.stato.value.errore is ErroreForesta.Rifiutato)
    }
}
