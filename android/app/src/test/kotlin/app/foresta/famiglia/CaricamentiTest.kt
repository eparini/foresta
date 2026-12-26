package app.foresta.famiglia

import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.Origine
import app.foresta.contratto.models.Ruolo
import app.foresta.contratto.models.StatoContenuto
import app.foresta.dati.Caricamenti
import app.foresta.dati.Cifra
import app.foresta.dati.CifraConRiserva
import app.foresta.dati.Mancanti
import app.foresta.dati.CausaCaricamento
import app.foresta.dati.ErroreForesta
import app.foresta.dati.EsitoCopia
import app.foresta.dati.Fermo
import app.foresta.dati.FileInCarico
import app.foresta.dati.Foresta
import app.foresta.dati.FormatoFile
import app.foresta.dati.Sorgente
import app.foresta.dati.StatoCaricamento
import app.foresta.dati.StatoSessione
import app.foresta.dati.chiediAltraApp
import app.foresta.dati.nuovoUlid
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import javax.crypto.AEADBadTagException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** F-ACQ-08, F-ACQ-09, F-ACQ-10, F-ACQ-15. Un "riavvio" è un'altra coda sulla stessa cartella e sullo stesso deposito. */
class CaricamentiTest {
    @get:Rule
    val temporanea = TemporaryFolder()

    private val finto = BackendFinto().conFamiglia(BackendFinto.membro('S', "Sara", Colore.sole, Ruolo.membro))
    private val deposito = DepositoFinto("refresh")
    private var adesso = Instant.parse("2026-12-24T10:00:00Z")
    private val orologio = object : Clock() {
        override fun instant() = adesso
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zona: java.time.ZoneId?) = this
    }
    private val cartella get() = File(temporanea.root, "caricamenti")
    private var pianificati = 0
    private val subiti = mutableListOf<Boolean>()
    private val ambito = CoroutineScope(Dispatchers.IO)
    private lateinit var foresta: Foresta
    private lateinit var coda: Caricamenti

    @After
    fun chiudi() = finto.close()

    private var connesso = true
    private val cifra = CifraFinta()
    private fun nuova(pazienza: Duration = Duration.ofMinutes(2)) =
        Caricamenti(cartella, foresta, orologio, { connesso && !finto.offline }, cifra, pazienza) { subito -> pianificati++; subiti += subito }

    private suspend fun avvia() {
        foresta = finto.foresta(deposito)
        coda = nuova()
        foresta.avvia()
        coda.riprendi(persona = true)
    }

    private fun prova(blocco: suspend () -> Unit) = runBlocking {
        withTimeout(60_000) {
            avvia()
            foresta.aggiorna()
            blocco()
        }
    }

    private suspend fun tutti() = coda.file.first()
    private suspend fun solo() = tutti().single()
    private suspend fun stati() = tutti().map { it.stato }

    private fun file(testo: String = "contenuto inventato", nome: String = "Circolare.pdf", mime: String? = "application/pdf") =
        Sorgente(nome, mime) { testo.byteInputStream() }

    private suspend fun aggiungi(vararg file: Sorgente, lotto: String = nuovoUlid(orologio)): List<EsitoCopia> {
        val esiti = file.map { coda.copia(foresta.turno, lotto, Origine.condivisione, it) }
        coda.conferma(foresta.turno, lotto)
        return esiti
    }

    private fun suDisco() = cartella.fileDentro()

    private fun creazioni() = finto.richieste.filter { it.method == "POST" && it.url.encodedPath == "/v1/contenuti" }

    private fun arrivato(testo: String = "contenuto inventato") {
        val contenuto = finto.contenuti.tutti.single()
        assertEquals(StatoContenuto.in_elaborazione, contenuto.stato)
        assertEquals(testo, String(finto.caricamenti.archivio.getValue(contenuto.id).byte))
        assertEquals(listOf(contenuto.id), finto.caricamenti.accettati)
        assertEquals(emptyList<File>(), suDisco())
    }

    @Test
    fun `F-ACQ-08 un file arriva, e la copia non resta`() = prova {
        aggiungi(file())
        assertEquals(1, pianificati)
        assertEquals(StatoCaricamento.IN_ATTESA, solo().stato)
        assertFalse(coda.carica())
        assertEquals(StatoCaricamento.CARICATO, solo().stato)
        arrivato()
        assertEquals(1, creazioni().size)
        assertTrue(finto.richieste.none { "/carico/" in it.url.encodedPath && it.headers["Authorization"] != null })
    }

    /** Riscriverla può non riuscire, e il file si direbbe rifiutato per mancanza di spazio. */
    @Test
    fun `F-ACQ-02 la conferma di un invio si scrive una volta sola`() = prova {
        val lotto = nuovoUlid(orologio)
        aggiungi(file("uno"), lotto = lotto)
        File(cartella, "$lotto.confermato.nuova").mkdirs() // Da qui non si scrive più.
        aggiungi(file("due"), lotto = lotto)
        assertEquals(List(2) { StatoCaricamento.IN_ATTESA }, stati())
    }

    @Test
    fun `F-ACQ-09 i file dello stesso invio condividono il lotto`() = prova {
        aggiungi(file("uno"), file("due"))
        coda.carica()
        assertEquals(2, finto.contenuti.tutti.size)
        assertEquals(1, finto.contenuti.tutti.map { it.lottoId }.toSet().size)
    }

    @Test
    fun `F-ACQ-15 senza conferma non parte nulla, e chi rinuncia non lascia copie`() = prova {
        val lotto = nuovoUlid(orologio)
        coda.copia(foresta.turno, lotto, Origine.condivisione, file())
        assertFalse(coda.carica())
        assertEquals(0, creazioni().size)
        coda.rinuncia(lotto)
        assertEquals(emptyList<File>(), suDisco())
        assertEquals(0, tutti().size)
    }

    private suspend fun prepara(vararg file: Sorgente) =
        nuovoUlid(orologio).also { lotto -> file.forEach { coda.copia(foresta.turno, lotto, Origine.condivisione, it) } }

    private fun voce(id: String) = File(cartella, "$id/voce")

    @Test
    fun `F-ACQ-15 se la conferma non si scrive non e confermato nessun file, e si puo riprovare`() = prova {
        val lotto = prepara(file("uno"), file("due"))
        val intralcio = File(cartella, "$lotto.confermato.nuova").apply { mkdirs() }
        val errore = runCatching { coda.conferma(foresta.turno, lotto) }.exceptionOrNull()
        assertTrue("$errore", errore is ErroreForesta.CopiaNonScritta)
        assertEquals(List(2) { StatoCaricamento.PREPARATO }, stati())
        assertEquals(0, pianificati)
        intralcio.delete()
        coda.conferma(foresta.turno, lotto)
        assertFalse(coda.carica())
        assertEquals(2, finto.caricamenti.accettati.size)
        assertEquals(emptyList<File>(), suDisco())
    }

    @Test
    fun `F-ACQ-15 confermare copie che non ci sono piu non passa per riuscito`() = prova {
        val errore = runCatching { coda.conferma(foresta.turno, nuovoUlid(orologio)) }.exceptionOrNull()
        assertTrue("$errore", errore is ErroreForesta.CopiaNonScritta)
    }

    @Test
    fun `F-ACQ-08 F-ACQ-15 dopo la conferma una voce che non si scrive non perde il file`() = prova {
        val lotto = prepara(file("uno"), file("due"))
        val intralci = tutti().map { File(cartella, "${it.id}/voce.nuova").apply { mkdirs() } }
        coda.conferma(foresta.turno, lotto)
        adesso += Duration.ofHours(2)
        avvia()
        assertEquals(List(2) { StatoCaricamento.IN_ATTESA }, stati())
        intralci.forEach { it.delete() }
        assertFalse(coda.carica())
        assertEquals(2, finto.caricamenti.accettati.size)
        assertEquals(emptyList<File>(), suDisco())
    }

    /** Ricompone il disco com'era a ogni passo: nessuna conferma, poi quella, poi una voce alla volta. */
    @Test
    fun `F-ACQ-08 F-ACQ-15 l'app uccisa in qualunque punto della conferma non perde file`() = prova {
        for (scritte in -1..3) {
            val arrivati = finto.caricamenti.accettati.size
            val lotto = prepara(file("a$scritte"), file("b$scritte"), file("c$scritte"))
            val ids = tutti().filter { it.lottoId == lotto }.map { it.id }
            val prima = ids.map { voce(it).readBytes() }
            coda.conferma(foresta.turno, lotto)
            ids.drop(maxOf(0, scritte)).forEachIndexed { i, id -> voce(id).writeBytes(prima[i + maxOf(0, scritte)]) }
            if (scritte < 0) File(cartella, "$lotto.confermato").let { it.renameTo(File("${it.path}.nuova")) }
            avvia()
            val attesi = List(3) { if (scritte < 0) StatoCaricamento.PREPARATO else StatoCaricamento.IN_ATTESA }
            assertEquals("$scritte", attesi, tutti().filter { it.lottoId == lotto }.map { it.stato })
            if (scritte < 0) {
                coda.conferma(foresta.turno, lotto) // Il pannello, che si ritrova, la chiede di nuovo.
            } else {
                adesso += Duration.ofHours(2)
                avvia()
            }
            assertFalse(coda.carica())
            assertEquals("$scritte", arrivati + 3, finto.caricamenti.accettati.size)
            assertEquals("$scritte", emptyList<File>(), suDisco())
        }
    }

    @Test
    fun `F-ACQ-08 un invio confermato continua anche se gli altri suoi file sono gia arrivati`() = prova {
        val lotto = prepara(file("uno", "uno"), file("due", "due"))
        val due = tutti().last().id
        val prima = voce(due).readBytes()
        coda.conferma(foresta.turno, lotto)
        finto.caricamenti.interrotti = setOf("due")
        assertTrue(coda.carica())
        voce(due).writeBytes(prima) // Come se nessuna scrittura dopo la conferma fosse riuscita.
        finto.caricamenti.interrotti = emptySet()
        adesso += Duration.ofHours(2)
        avvia()
        assertFalse(coda.carica())
        assertEquals(2, finto.caricamenti.accettati.size)
        assertEquals(emptyList<File>(), suDisco())
    }

    @Test
    fun `F-ACQ-08 un guasto passeggero del Keystore non costa ne il file ne la conferma`() = prova {
        val lotto = prepara(file("uno", "Uno.pdf"))
        val id = solo().id
        val prima = voce(id).readBytes()
        coda.conferma(foresta.turno, lotto)
        voce(id).writeBytes(prima)
        cifra.guasta = true
        assertEquals(EsitoCopia.NonProtetto, coda.copia(foresta.turno, nuovoUlid(orologio), Origine.condivisione, file()))
        avvia()
        assertEquals(0, tutti().size)
        assertEquals(Mancanti(illeggibili = true), coda.mancanti.value)
        cifra.guasta = false
        coda.riprendi(persona = true) // Basta riaprire l'app: non serve che riparta il processo.
        assertEquals(StatoCaricamento.IN_ATTESA, solo().stato)
        assertEquals(Mancanti(), coda.mancanti.value)
        voce(id).writeBytes(byteArrayOf(1, 2, 3))
        avvia()
        assertEquals("una voce illeggibile per sempre non resta", listOf("persi"), suDisco().map { it.name })
    }

    @Test
    fun `F-ACQ-15 se la chiave e persa la persona lo sa, finche non chiude l'avviso`() = prova {
        aggiungi(file())
        prepara(file("due"))
        cifra.chiave = 2
        avvia()
        assertEquals(0, tutti().size)
        assertEquals(Mancanti(persi = true), coda.mancanti.value)
        avvia()
        assertEquals("resta anche dopo un riavvio", Mancanti(persi = true), coda.mancanti.value)
        aggiungi(file("tre"))
        assertFalse(coda.carica())
        assertEquals("e dopo altri caricamenti", Mancanti(persi = true), coda.mancanti.value)
        coda.dimenticaPersi()
        assertEquals(Mancanti(), coda.mancanti.value)
        avvia()
        assertEquals("e poi non torna", Mancanti(), coda.mancanti.value)
        assertEquals(emptyList<File>(), suDisco())
    }

    @Test
    fun `F-ACQ-15 di cio che non era confermato non si dice nulla`() = prova {
        prepara(file())
        cifra.chiave = 2
        avvia()
        assertEquals(0, tutti().size)
        assertEquals(Mancanti(), coda.mancanti.value)
        assertEquals(emptyList<File>(), suDisco())
    }

    @Test
    fun `F-ACQ-15 l'app chiusa mentre elimina un file gia arrivato non lo dice perso`() = prova {
        aggiungi(file())
        voce(solo().id).delete()
        avvia()
        assertEquals(Mancanti(), coda.mancanti.value)
        assertEquals(emptyList<File>(), suDisco())
    }

    @Test
    fun `F-ACQ-15 confermato con il Keystore guasto e poi perso si dice lo stesso`() = prova {
        val lotto = prepara(file())
        cifra.guasta = true
        coda.conferma(foresta.turno, lotto)
        cifra.guasta = false
        cifra.chiave = 2
        avvia()
        assertEquals(Mancanti(persi = true), coda.mancanti.value)
    }

    @Test
    fun `SPEC 11 con una chiave guasta si usa la riserva, senza perdere cio che c'era`() {
        val prima = CifraFinta()
        val riserva = CifraFinta().apply { chiave = 9 }
        val cifra = CifraConRiserva(prima, riserva)
        val vecchia = cifra.cifra("vecchia")
        assertEquals("vecchia", prima.decifra(vecchia))
        prima.guasta = true
        val nuova = cifra.cifra("nuova")
        assertEquals("nuova", cifra.decifra(nuova))
        val errore = runCatching { cifra.decifra(vecchia) }.exceptionOrNull()
        assertTrue("è un guasto, non una perdita: $errore", errore is IllegalStateException)
        prima.guasta = false
        assertEquals("vecchia" to "nuova", cifra.decifra(vecchia) to cifra.decifra(nuova))
        riserva.guasta = true
        assertTrue(runCatching { cifra.decifra(nuova) }.exceptionOrNull() is IllegalStateException)
        riserva.guasta = false
        riserva.chiave = 8
        assertTrue(runCatching { cifra.decifra(nuova) }.exceptionOrNull() is AEADBadTagException)
        // Un guasto di un momento non fa cambiare chiave.
        var volte = 0
        val incerta = object : Cifra by prima {
            override fun cifra(testo: String) = if (volte++ == 0) throw IllegalStateException("inventato") else prima.cifra(testo)
        }
        assertEquals("x", prima.decifra(CifraConRiserva(incerta, riserva).cifra("x")))
    }

    @Test
    fun `SPEC 11 nomi e testi non sono in chiaro sul disco`() = prova {
        aggiungi(file(nome = "Nome inventato.pdf", testo = "%PDF"))
        val lotto = nuovoUlid(orologio)
        coda.copiaTesto(foresta.turno, lotto, "Riunione inventata")
        coda.conferma(foresta.turno, lotto)
        suDisco().forEach { f -> assertFalse(f.name, f.readBytes().decodeToString().contains("inventat")) }
    }

    @Test
    fun `F-ACQ-08 un file a cui il server non risponde mai non ferma gli altri`() = prova {
        aggiungi(file("uno", "uno"))
        adesso += Duration.ofSeconds(1) // Così viene di sicuro dopo.
        aggiungi(file("due", "due"))
        finto.caricamenti.muti = setOf("uno")
        assertTrue(coda.carica())
        assertEquals(listOf(StatoCaricamento.IN_ATTESA, StatoCaricamento.CARICATO), stati())
        assertEquals(Fermo.SERVIZIO, coda.coda.value.fermo)
        repeat(Caricamenti.TENTATIVI - 2) { assertTrue(coda.carica()) }
        assertFalse(coda.carica())
        assertEquals(listOf(StatoCaricamento.FALLITO, StatoCaricamento.CARICATO), stati())
    }

    @Test
    fun `F-ACQ-08 senza rete non si contano tentativi`() = prova {
        aggiungi(file("uno", "uno"), file("due", "due"))
        finto.caricamenti.muti = setOf("uno", "due")
        connesso = false
        repeat(Caricamenti.TENTATIVI + 1) { assertTrue(coda.carica()) }
        assertEquals(List(2) { StatoCaricamento.IN_ATTESA }, stati())
        assertEquals(Fermo.RETE, coda.coda.value.fermo)
    }

    @Test
    fun `F-ACQ-13 con il server giu non si consumano tentativi, e poi si riprende`() = prova {
        aggiungi(file("uno", "uno"), file("due", "due"))
        for (stato in listOf(null, 502, 503, 504)) {
            finto.spento = stato == null
            finto.davanti = stato
            repeat(Caricamenti.TENTATIVI + 1) { assertTrue(coda.carica()) }
            assertEquals("$stato", List(2) { StatoCaricamento.IN_ATTESA }, stati())
            assertEquals("$stato", Fermo.SERVIZIO, coda.coda.value.fermo)
        }
        finto.davanti = null
        assertFalse(coda.carica())
        assertEquals(2, finto.caricamenti.accettati.size)
    }

    @Test
    fun `F-ACQ-13 una connessione che cade a meta non conta, anche se Android non lo sa ancora`() = prova {
        aggiungi(file("uno", "uno"))
        finto.caricamenti.interrotti = setOf("uno")
        finto.primaDiRispondere = { if (it.method == "PUT") finto.spento = true }
        repeat(Caricamenti.TENTATIVI + 1) {
            finto.spento = false
            assertTrue(coda.carica())
        }
        assertEquals(StatoCaricamento.IN_ATTESA, solo().stato)
        assertEquals(Fermo.SERVIZIO, coda.coda.value.fermo)
    }

    /** Un file che fa cadere il server a ogni invio, anche se tra un giro e l'altro l'app si chiude. */
    private fun unoFermaTutto(passo: String) = prova {
        for (nome in listOf("uno", "due", "tre")) {
            aggiungi(file(nome, nome))
            adesso += Duration.ofSeconds(1)
        }
        if (passo == "PUT") finto.caricamenti.interrotti = setOf("uno") else finto.caricamenti.muti = setOf("uno")
        finto.primaDiRispondere = { r ->
            val uno = finto.contenuti.tutti.find { it.titolo == "uno" }?.id
            if (r.method == passo && uno in r.url.pathSegments) finto.spento = true
        }
        repeat(2) {
            avvia()
            assertTrue(coda.carica())
            finto.spento = false
        }
        assertEquals(listOf(StatoCaricamento.IN_ATTESA, StatoCaricamento.CARICATO, StatoCaricamento.CARICATO), stati().sorted())
    }

    @Test
    fun `F-ACQ-08 il file che ferma il giro mentre si scrive va in fondo, e gli altri partono`() = unoFermaTutto("PUT")

    @Test
    fun `F-ACQ-08 il file che ferma il giro mentre si completa va in fondo, e gli altri partono`() = unoFermaTutto("POST")

    @Test
    fun `F-ACQ-15 ai file che non si aprono si puo rinunciare, ma non a quelli che intanto si aprono`() = prova {
        aggiungi(file())
        cifra.guasta = true
        avvia()
        cifra.guasta = false
        coda.eliminaIlleggibili()
        assertEquals(StatoCaricamento.IN_ATTESA, solo().stato)
        cifra.guasta = true
        avvia()
        assertEquals(Mancanti(illeggibili = true), coda.mancanti.value)
        coda.eliminaIlleggibili()
        assertEquals(Mancanti(), coda.mancanti.value)
        cifra.guasta = false
        avvia()
        assertEquals(0, tutti().size)
        assertEquals(Mancanti(), coda.mancanti.value)
        assertEquals(emptyList<File>(), suDisco())
    }

    @Test
    fun `F-ACQ-13 un file solo a cui Foresta non risponde mai arriva a Riprova`() = prova {
        aggiungi(file("uno", "uno"))
        finto.caricamenti.muti = setOf("uno")
        repeat(Caricamenti.TENTATIVI - 1) { assertTrue(coda.carica()) }
        assertEquals(StatoCaricamento.IN_ATTESA, solo().stato)
        assertFalse(coda.carica())
        assertEquals(StatoCaricamento.FALLITO to CausaCaricamento.SERVIZIO, solo().stato to solo().causa)
    }

    @Test
    fun `F-ACQ-13 riaprire l'app o aggiungere altro fa ripartire subito, ma non consuma tentativi`() = prova {
        aggiungi(file("uno", "uno"))
        finto.caricamenti.muti = setOf("uno")
        assertTrue(coda.carica())
        repeat(Caricamenti.TENTATIVI) {
            coda.riprendi(persona = true)
            assertTrue(coda.carica())
            adesso += Duration.ofSeconds(1)
            aggiungi(file("altro $it", "altro $it"))
            assertTrue(coda.carica())
        }
        assertEquals(StatoCaricamento.IN_ATTESA, tutti().first().stato)
        assertTrue(subiti.all { it })
        // Da soli, invece, si contano.
        repeat(Caricamenti.TENTATIVI - 2) { assertTrue(coda.carica()) }
        assertFalse(coda.carica())
        assertEquals(StatoCaricamento.FALLITO, tutti().first().stato)
    }

    @Test
    fun `F-ACQ-13 se Android sveglia l'app i tentativi si contano, uno per giro`() = prova {
        aggiungi(file("uno", "uno"))
        finto.caricamenti.muti = setOf("uno")
        repeat(Caricamenti.TENTATIVI - 1) {
            finto.modifiche = CountDownLatch(1)
            val prima = finto.inAttesa
            val lavoro = ambito.async { coda.carica() }
            while (finto.inAttesa == prima) delay(5)
            coda.riprendi(persona = false) // Mentre gira: il file si prova due volte.
            finto.modifiche.countDown()
            assertTrue(lavoro.await())
        }
        assertEquals(StatoCaricamento.IN_ATTESA, solo().stato)
        coda.riprendi(persona = false)
        assertFalse(subiti.last())
        assertFalse(coda.carica())
        assertEquals(StatoCaricamento.FALLITO, solo().stato)
    }

    @Test
    fun `F-ACQ-01 una nota arrivata con la risposta persa non si crea due volte, nemmeno a chiave scaduta`() = prova {
        for (cestinata in listOf(false, true)) {
            val quante = finto.contenuti.tutti.size
            val lotto = nuovoUlid(orologio)
            coda.copiaTesto(foresta.turno, lotto, "Riunione $cestinata")
            coda.conferma(foresta.turno, lotto)
            finto.rispostePerse = 100
            assertTrue(coda.carica())
            finto.rispostePerse = 0
            finto.dimenticaChiavi() // Sono passate più di 24 ore.
            if (cestinata) finto.contenuti.elimina(finto.contenuti.tutti.single { it.lottoId == lotto }.id)
            avvia()
            assertFalse(coda.carica())
            assertEquals(quante + 1, finto.contenuti.tutti.size)
            assertEquals(emptyList<File>(), suDisco())
        }
    }

    /** Il server ha già tolto il contenuto, ma chi lo elimina non lo sa ancora: intanto il caricamento trova un 404. */
    @Test
    fun `F-ELI-02 chi elimina mentre il file parte non lo vede ricreato`() = prova {
        aggiungi(file())
        val scritto = CountDownLatch(1)
        val tolto = CountDownLatch(1)
        val finito = CountDownLatch(1)
        finto.primaDiRispondere = {
            if (it.method == "PUT") {
                scritto.countDown()
                tolto.await()
            }
            if (it.method == "DELETE") {
                tolto.countDown()
                finito.await()
            }
        }
        val lavoro = ambito.async { coda.carica() }
        withContext(Dispatchers.IO) { scritto.await() }
        val elimina = ambito.async { foresta.contenuti.elimina(foresta.turno, finto.contenuti.tutti.single().id) }
        try {
            lavoro.await()
        } finally {
            finito.countDown() // Se no il server finto non si chiuderebbe.
        }
        elimina.await()
        assertEquals(1, creazioni().size)
        assertFalse(coda.carica())
        assertEquals(0, finto.contenuti.tutti.size)
        assertEquals(emptyList<File>(), suDisco())
    }

    /** Secondi, solo per non restare appesi se qualcosa non va: nessuna prova li misura. */
    private val limite = 20L

    /** Un'app che non risponde finché non la si lascia andare. */
    private inner class Bloccata(val apre: Boolean) : InputStream() {
        val via = CountDownLatch(1)
        val chiusa = CountDownLatch(1)
        val chiesta = CompletableDeferred<Unit>()
        fun apri(): InputStream {
            chiesta.complete(Unit)
            if (!apre) via.await()
            return this
        }
        override fun read() = -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            chiusa.await(limite, TimeUnit.SECONDS) // Come una pipe: chi chiude sveglia chi legge.
            throw IOException()
        }
        override fun close() = chiusa.countDown()
        fun siChiude() = assertTrue("non si chiude", chiusa.await(limite, TimeUnit.SECONDS))
    }

    @Test
    fun `F-ACQ-15 un'app che non risponde non si aspetta per sempre`() = prova {
        val impaziente = nuova(Duration.ofMillis(20))
        for (apre in listOf(true, false)) {
            val app = Bloccata(apre)
            assertEquals(EsitoCopia.NonLeggibile, impaziente.copia(foresta.turno, nuovoUlid(orologio), Origine.condivisione, Sorgente("x", null, app::apri)))
            app.via.countDown()
            app.siChiude() // Anche se arriva tardi, ciò che ha dato.
        }
        assertEquals(emptyList<File>(), suDisco())
    }

    @Test
    fun `F-ACQ-15 chi annulla non aspetta l'app di origine`() = prova {
        for (apre in listOf(true, false)) {
            val app = Bloccata(apre)
            val copia = ambito.launch { coda.copia(foresta.turno, nuovoUlid(orologio), Origine.condivisione, Sorgente("x", null, app::apri)) }
            app.chiesta.await()
            copia.cancelAndJoin()
            app.via.countDown()
            app.siChiude()
        }
        assertEquals(emptyList<File>(), suDisco())
    }

    @Test
    fun `le app bloccate non prendono piu di quattro thread`() = prova {
        val via = CountDownLatch(1)
        val dentro = AtomicInteger()
        val attese = List(20) {
            ambito.launch {
                chiediAltraApp(Duration.ofMinutes(2)) {
                    dentro.incrementAndGet()
                    via.await()
                }
            }
        }
        while (dentro.get() < 4) delay(5)
        attese.forEach { it.cancelAndJoin() }
        via.countDown()
        chiediAltraApp(Duration.ofMinutes(2)) {} // Arriva dopo tutte quelle in fila.
        assertEquals(4, dentro.get())
    }

    /** Ferma il lavoro dopo ogni richiesta possibile, riavvia e finisce. */
    @Test
    fun `F-ACQ-08 l'app uccisa in qualunque punto riprende senza doppioni`() = prova {
        val passi = listOf("/v1/contenuti", "/carico/", "/completa")
        for (passo in passi) for (persa in listOf(false, true)) {
            val quante = finto.contenuti.tutti.size
            val accettati = finto.caricamenti.accettati.size
            aggiungi(file("caso $passo $persa"))
            // `persa`: il server ha eseguito la richiesta, ma l'app è morta prima di saperlo.
            finto.modifiche = CountDownLatch(1)
            var arrivate = finto.inAttesa
            val lavoro = ambito.launch { coda.carica() }
            for (p in passi) {
                while (finto.inAttesa == arrivate) delay(5)
                arrivate = finto.inAttesa
                if (p == passo) break
                finto.modifiche.let { finto.modifiche = CountDownLatch(1); it.countDown() }
            }
            if (!persa) finto.offline = true
            val prima = finto.modifiche
            lavoro.cancel()
            finto.modifiche = CountDownLatch(0)
            prima.countDown()
            lavoro.join()
            while (finto.eseguite < finto.inAttesa) delay(5) // Il server finisce ciò che ha ricevuto.
            finto.offline = false
            avvia()
            assertFalse("$passo $persa", coda.carica())
            assertEquals("$passo $persa", quante + 1, finto.contenuti.tutti.size)
            assertEquals("$passo $persa", accettati + 1, finto.caricamenti.accettati.size)
            assertEquals("$passo $persa", emptyList<File>(), suDisco())
        }
    }

    /** Uccisa mentre rileggeva: se il suo rinnovo arrivasse dopo altri due riavvii, il server revocherebbe la sessione. */
    @Test
    fun `F-ACQ-08 di un'app uccisa non resta nulla che chiuda la sessione di quella nuova`() = prova {
        val uccisa = foresta
        finto.letture = CountDownLatch(1)
        aggiungi(file("prima"))
        assertFalse(coda.carica())
        uccisa.lettura.first { it.inCorso }
        repeat(2) {
            avvia()
            aggiungi(file("dopo il riavvio $it"))
            assertFalse(coda.carica())
        }
        finto.letture.countDown()
        uccisa.lettura.first { !it.inCorso }
        assertTrue(finto.sessioneAperta)
        assertEquals(StatoSessione.Aperta, foresta.statoSessione.value)
        avvia()
        aggiungi(file("ultimo"))
        assertFalse(coda.carica())
        assertEquals(4, finto.caricamenti.accettati.size)
        assertEquals(emptyList<File>(), suDisco())
    }

    /** Il giro finisce senza nulla da riprovare, perché non c'è più nessuno dentro: il file però non è perso. */
    @Test
    fun `F-ACQ-08 se la sessione finisce il file resta, e parte quando la stessa persona rientra`() = prova {
        aggiungi(file())
        avvia() // Senza token di accesso: la prima richiesta è un rinnovo.
        finto.revocaSessione()
        assertFalse(coda.carica())
        assertEquals(StatoSessione.Assente(scaduta = true), foresta.statoSessione.value)
        assertEquals(0, finto.caricamenti.accettati.size)
        assertTrue(suDisco().isNotEmpty())
        avvia()
        foresta.accedi("token-inventato")
        foresta.aggiorna()
        val prima = pianificati
        coda.riprendi(persona = true)
        assertEquals(prima + 1, pianificati)
        assertFalse(coda.carica())
        arrivato()
    }

    @Test
    fun `F-ACQ-15 la coda appena aperta non si dice vuota prima di aver letto il disco`() = prova {
        aggiungi(file())
        val altra = nuova()
        assertEquals(1, altra.file.first().size)
    }

    @Test
    fun `F-ACQ-08 senza rete resta tutto, anche dopo un riavvio`() = prova {
        aggiungi(file("uno"), file("due"))
        finto.offline = true
        repeat(10) { assertTrue(coda.carica()) } // La rete assente non consuma i tentativi.
        assertEquals(Fermo.RETE, coda.coda.value.fermo)
        avvia()
        assertEquals(List(2) { StatoCaricamento.IN_ATTESA }, stati()) // Di chi sono si sa anche senza rete.
        assertTrue(coda.carica())
        finto.offline = false
        assertFalse(coda.carica())
        assertEquals(2, finto.caricamenti.accettati.size)
        assertEquals(emptyList<File>(), suDisco())
    }

    @Test
    fun `F-ACQ-08 un URL scaduto si rinnova`() = prova {
        finto.caricamenti.scaduti = 1
        aggiungi(file())
        assertFalse(coda.carica())
        arrivato()
    }

    @Test
    fun `F-ACQ-08 un record scaduto si ricrea dalla copia, con un'altra chiave`() = prova {
        aggiungi(file())
        finto.caricamenti.interrotti = setOf("Circolare.pdf")
        assertTrue(coda.carica())
        assertEquals(StatoContenuto.in_caricamento, finto.contenuti.tutti.single().stato)
        finto.caricamenti.togliIncompleti()
        finto.caricamenti.interrotti = emptySet()
        avvia()
        assertFalse(coda.carica())
        arrivato()
        assertEquals(2, creazioni().map { it.headers["Idempotency-Key"] }.toSet().size)
    }

    @Test
    fun `F-ACQ-08 una creazione con la risposta persa e il record scaduto si rifa`() = prova {
        aggiungi(file())
        finto.rispostePerse = 100
        assertTrue(coda.carica())
        finto.rispostePerse = 0
        finto.caricamenti.togliIncompleti()
        assertFalse(coda.carica())
        arrivato()
    }

    @Test
    fun `una scrittura interrotta non ferma gli altri file`() = prova {
        aggiungi(file("uno", "uno"), file("due", "due"))
        finto.caricamenti.interrotti = setOf("uno")
        assertTrue(coda.carica())
        assertEquals(listOf(StatoCaricamento.IN_ATTESA, StatoCaricamento.CARICATO), stati())
        finto.caricamenti.interrotti = emptySet()
        assertFalse(coda.carica())
    }

    @Test
    fun `un altro giro non rimanda cio che e arrivato`() = prova {
        aggiungi(file())
        assertFalse(coda.carica())
        val id = finto.contenuti.tutti.single().id
        assertEquals(id, solo().contenutoId)
        assertFalse(coda.carica())
        assertEquals(1, finto.caricamenti.scritture)
        assertEquals(listOf(id), finto.caricamenti.accettati)
    }

    @Test
    fun `due lavori insieme caricano ogni file una volta`() = prova {
        aggiungi(*Array(6) { file("file $it") })
        List(4) { ambito.async { coda.carica() } }.awaitAll()
        assertEquals(6, creazioni().size)
        assertEquals(6, finto.caricamenti.scritture)
        assertEquals(6, finto.caricamenti.accettati.toSet().size)
    }

    @Test
    fun `un file aggiunto mentre il lavoro gira parte senza pianificarne un altro`() = prova {
        aggiungi(file("uno"))
        finto.modifiche = CountDownLatch(1)
        val lavoro = ambito.async { coda.carica() }
        while (finto.inAttesa == 0) delay(5)
        aggiungi(file("due"))
        assertEquals(1, pianificati)
        finto.modifiche.countDown()
        assertFalse(lavoro.await())
        assertEquals(2, finto.caricamenti.accettati.size)
        aggiungi(file("tre"))
        assertEquals(2, pianificati)
    }

    @Test
    fun `F-ACQ-10 un doppione aspetta la scelta, che resta dopo un riavvio`() = prova {
        aggiungi(file())
        coda.carica()
        val esistente = finto.contenuti.tutti.single().id
        aggiungi(file(nome = "Altro nome.pdf"))
        assertFalse(coda.carica())
        avvia()
        assertEquals(StatoCaricamento.DOPPIONE, solo().stato)
        assertEquals(esistente, solo().esistenteId)
        coda.aggiungiComunque(foresta.turno, solo().id)
        assertFalse(coda.carica())
        assertEquals(2, finto.caricamenti.accettati.size)
        assertEquals(creazioni().size, creazioni().map { it.headers["Idempotency-Key"] }.toSet().size)
    }

    @Test
    fun `F-ACQ-10 un file nel cestino non conta`() = prova {
        aggiungi(file())
        coda.carica()
        foresta.contenuti.elimina(foresta.turno, finto.contenuti.tutti.single().id)
        aggiungi(file())
        coda.carica()
        assertEquals(StatoCaricamento.CARICATO, solo().stato)
        assertEquals(2, finto.caricamenti.accettati.size)
    }

    @Test
    fun `F-ACQ-13 dopo i tentativi automatici si chiede alla persona`() = prova {
        aggiungi(file())
        finto.guasti += List(Caricamenti.TENTATIVI) { 503 }
        repeat(Caricamenti.TENTATIVI - 1) { assertTrue(coda.carica()) }
        assertEquals(Fermo.SERVIZIO, coda.coda.value.fermo)
        assertFalse(coda.carica())
        avvia()
        assertEquals(StatoCaricamento.FALLITO, solo().stato)
        assertEquals(CausaCaricamento.SERVIZIO, solo().causa)
        coda.riprova(foresta.turno)
        assertFalse(coda.carica())
        arrivato()
    }

    @Test
    fun `troppe richieste non consumano tentativi`() = prova {
        aggiungi(file())
        finto.guasti += List(Caricamenti.TENTATIVI + 1) { 429 }
        repeat(Caricamenti.TENTATIVI + 1) { assertTrue(coda.carica()) }
        assertFalse(coda.carica())
        arrivato()
    }

    @Test
    fun `un file arrivato rovinato si riscrive`() = prova {
        aggiungi(file())
        finto.caricamenti.rovinati = 1
        assertTrue(coda.carica())
        assertFalse(coda.carica())
        arrivato()
        assertEquals(1, creazioni().size)
    }

    @Test
    fun `una copia rovinata sul telefono non si spaccia per buona`() = prova {
        aggiungi(file("buona"), file("corta"))
        val (buona, corta) = tutti().map { File(File(cartella, it.id), "dati") }
        buona.writeText("cativ")
        corta.writeText("")
        assertFalse(coda.carica())
        assertEquals(List(2) { CausaCaricamento.COPIA_ROVINATA }, tutti().map { it.causa })
        assertEquals(0, finto.caricamenti.accettati.size)
        coda.riprova(foresta.turno) // Riprovare non serve.
        assertEquals(List(2) { StatoCaricamento.FALLITO }, stati())
        tutti().forEach { coda.togli(foresta.turno, it.id) }
        assertEquals(emptyList<File>(), suDisco())
        assertEquals(0, finto.contenuti.tutti.size)
    }

    /** A esce ed entra B in ogni punto del caricamento di A. */
    @Test
    fun `F-NUC-08 i file di A non partono mai per B, e riprendono quando A rientra`() {
        for (punto in 0..3) {
            val finto = BackendFinto().conFamiglia(BackendFinto.membro('S', "Sara", Colore.sole, Ruolo.membro))
            val deposito = DepositoFinto("refresh")
            val dove = temporanea.newFolder()
            runBlocking {
                withTimeout(30_000) {
                    val foresta = finto.foresta(deposito)
                    val coda = Caricamenti(dove, foresta, orologio, { true }, CifraFinta()) {}
                    foresta.avvia()
                    foresta.aggiorna()
                    val a = finto.io
                    val b = a.copy(utenteId = BackendFinto.ulid('V'), email = "sara@example.com", membroId = BackendFinto.ulid('S'), ruolo = Ruolo.membro)
                    val diA = foresta.turno
                    val lotto = nuovoUlid()
                    coda.copia(diA, lotto, Origine.condivisione, file("di A"))
                    coda.conferma(diA, lotto)
                    // Il punto 0 è prima di cominciare.
                    if (punto > 0) finto.modifiche = CountDownLatch(1)
                    val lavoro = async(Dispatchers.IO) { if (punto > 0) coda.carica() }
                    var arrivate = 0
                    repeat(punto) {
                        if (it > 0) finto.modifiche.let { prima -> finto.modifiche = CountDownLatch(1); prima.countDown() }
                        while (finto.inAttesa == arrivate) delay(5)
                        arrivate = finto.inAttesa
                    }
                    foresta.esci(diA)
                    finto.io = b
                    foresta.accedi("token-inventato")
                    val richiesteDiA = finto.richieste.size
                    finto.modifiche.countDown()
                    lavoro.await()
                    foresta.aggiorna()
                    coda.riprendi(persona = true)
                    coda.carica()
                    assertEquals("punto $punto", emptyList<FileInCarico>(), coda.file.first())
                    assertTrue(finto.contenuti.tutti.all { it.creatoDa.membroId == a.membroId })
                    assertTrue(
                        "punto $punto",
                        finto.richieste.drop(richiesteDiA).none { r -> r.method == "POST" && r.url.encodedPath.startsWith("/v1/contenuti") && punto == 0 },
                    )
                    val errore = runCatching { coda.togli(diA, "qualunque") }.exceptionOrNull()
                    assertTrue("$errore", errore is ErroreForesta.SessioneFinita)

                    foresta.esci(foresta.turno)
                    finto.io = a
                    foresta.accedi("token-inventato")
                    foresta.aggiorna()
                    coda.riprendi(persona = true)
                    assertFalse(coda.carica())
                    val contenuto = finto.contenuti.tutti.single()
                    assertEquals(a.membroId, contenuto.creatoDa.membroId)
                    assertEquals(listOf(contenuto.id), finto.caricamenti.accettati)
                    assertEquals(0, dove.fileDentro().size)
                }
            }
            finto.close()
        }
    }

    @Test
    fun `F-NUC-08 la stessa persona in un altro nucleo non ritrova i file del primo`() = prova {
        aggiungi(file())
        foresta.esci(foresta.turno)
        finto.famiglia = finto.famiglia!!.copy(id = BackendFinto.ulid('G'))
        foresta.accedi("token-inventato")
        foresta.aggiorna()
        coda.riprendi(persona = true)
        assertFalse(coda.carica())
        assertEquals(0, tutti().size)
        assertEquals(0, finto.contenuti.tutti.size)
    }

    @Test
    fun `i file di chi non rientra si eliminano dopo 30 giorni`() = prova {
        aggiungi(file())
        adesso += Duration.ofDays(60) // Offline per due mesi, ma sempre dentro.
        avvia()
        assertEquals(1, tutti().size)
        foresta.esci(foresta.turno)
        assertEquals(StatoSessione.Assente(false), foresta.statoSessione.value)
        coda.riprendi(persona = true)
        adesso += Duration.ofDays(29)
        avvia()
        assertEquals("copia, voce, segno e conferma", 4, suDisco().size)
        adesso += Duration.ofDays(2)
        avvia()
        assertEquals(emptyList<File>(), suDisco())
    }

    @Test
    fun `una copia a meta o mai confermata si elimina`() = prova {
        File(cartella, "a-meta").mkdirs()
        File(cartella, "a-meta/dati").writeText("mezzo")
        avvia()
        assertEquals(0, tutti().size)
        assertEquals(emptyList<File>(), suDisco())
        coda.copia(foresta.turno, nuovoUlid(orologio), Origine.condivisione, file())
        avvia()
        assertEquals(1, tutti().size) // L'app è stata chiusa col pannello aperto: si ritrova.
        adesso += Duration.ofHours(2)
        avvia()
        assertEquals(emptyList<File>(), suDisco())
    }

    @Test
    fun `chi elimina il contenuto non lo vede tornare`() = prova {
        aggiungi(file())
        finto.caricamenti.interrotti = setOf("Circolare.pdf")
        coda.carica()
        foresta.contenuti.elimina(foresta.turno, finto.contenuti.tutti.single().id)
        assertEquals(0, tutti().size)
        assertFalse(coda.carica())
        assertEquals(0, finto.contenuti.tutti.size)
        assertEquals(emptyList<File>(), suDisco())
    }

    @Test
    fun `chi toglie un file mentre parte lo ferma`() = prova {
        aggiungi(file())
        finto.modifiche = CountDownLatch(1)
        val lavoro = ambito.async { coda.carica() }
        while (finto.inAttesa == 0) delay(5)
        val prima = finto.modifiche
        finto.modifiche = CountDownLatch(0)
        coda.togli(foresta.turno, solo().id)
        prima.countDown()
        assertFalse(lavoro.await())
        assertEquals(0, finto.caricamenti.accettati.size)
        assertEquals(emptyList<File>(), suDisco())
        assertNull(coda.coda.value.fermo)
    }

    @Test
    fun `F-ACQ-01 un testo condiviso diventa una nota, una volta sola`() = prova {
        val lotto = nuovoUlid(orologio)
        coda.copiaTesto(foresta.turno, lotto, "Riunione giovedì alle 17")
        coda.conferma(foresta.turno, lotto)
        finto.rispostePerse = 100
        assertTrue(coda.carica())
        finto.rispostePerse = 0
        avvia()
        assertFalse(coda.carica())
        val nota = finto.contenuti.tutti.single()
        assertEquals("Riunione giovedì alle 17", nota.testo)
        assertEquals(Origine.condivisione, nota.origine)
        assertEquals(emptyList<File>(), suDisco())
    }

    @Test
    fun `F-ACQ-03 un flusso infinito si ferma al limite, un blocco alla volta`() = prova {
        var letti = 0L
        var massimo = 0
        val infinito = object : InputStream() {
            override fun read() = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                massimo = maxOf(massimo, len)
                letti += len
                return len
            }
        }
        val esito = coda.copia(foresta.turno, nuovoUlid(orologio), Origine.condivisione, Sorgente("Infinito.mp3", "audio/mpeg") { infinito })
        assertEquals("audio/mpeg", (esito as EsitoCopia.TroppoGrande).mime)
        assertTrue(letti <= FormatoFile.MASSIMO_AUDIO + 64 * 1024)
        assertEquals(64 * 1024, massimo)
        assertEquals(emptyList<File>(), suDisco())
    }

    @Test
    fun `F-ACQ-03 cento mega di audio passano, un documento si ferma a cinquanta`() = prova {
        fun grande(byte: Long) = object : InputStream() {
            var restano = byte
            override fun read() = throw UnsupportedOperationException()
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (restano == 0L) return -1
                return minOf(len.toLong(), restano).toInt().also { restano -= it }
            }
        }
        suspend fun copia(nome: String, mime: String, byte: Long) =
            coda.copia(foresta.turno, nuovoUlid(orologio), Origine.condivisione, Sorgente(nome, mime) { grande(byte) })
        assertTrue(copia("Lezione.mp3", "audio/mpeg", FormatoFile.MASSIMO_AUDIO) is EsitoCopia.Riuscita)
        assertEquals(FormatoFile.MASSIMO_AUDIO, solo().byte)
        assertTrue(copia("Atti.pdf", "application/pdf", FormatoFile.MASSIMO_DOCUMENTO + 1) is EsitoCopia.TroppoGrande)
        assertTrue(copia("Atti.pdf", "application/pdf", FormatoFile.MASSIMO_DOCUMENTO) is EsitoCopia.Riuscita)
        assertEquals(EsitoCopia.Vuoto, copia("Vuoto.pdf", "application/pdf", 0))
    }

    @Test
    fun `una sorgente che sparisce o si guasta a meta non lascia nulla`() = prova {
        suspend fun copia(apri: () -> InputStream) =
            coda.copia(foresta.turno, nuovoUlid(orologio), Origine.condivisione, Sorgente("x", null, apri))
        assertEquals(EsitoCopia.NonLeggibile, copia { throw IOException("sparito") })
        assertEquals(EsitoCopia.NonLeggibile, copia { throw SecurityException("permesso finito") })
        assertEquals(
            EsitoCopia.NonLeggibile,
            copia {
                object : InputStream() {
                    var volte = 0
                    override fun read() = throw UnsupportedOperationException()
                    override fun read(b: ByteArray, off: Int, len: Int) = if (volte++ < 3) len else throw IllegalStateException("a metà")
                }
            },
        )
        assertEquals(emptyList<File>(), suDisco())
        assertEquals(0, tutti().size)
    }

    @Test
    fun `se il telefono non riesce a scrivere lo si dice`() = prova {
        cartella.deleteRecursively()
        cartella.writeText("al posto della cartella")
        assertEquals(EsitoCopia.SenzaSpazio, coda.copia(foresta.turno, nuovoUlid(orologio), Origine.condivisione, file()))
        assertEquals(0, tutti().size)
    }

    @Test
    fun `una sorgente che non risponde si puo abbandonare`() = prova {
        val fermo = CountDownLatch(1)
        val lenta = object : InputStream() {
            override fun read() = throw UnsupportedOperationException()
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                fermo.await()
                throw IOException("chiuso")
            }
            override fun close() = fermo.countDown()
        }
        val lavoro = ambito.launch {
            coda.copia(foresta.turno, nuovoUlid(orologio), Origine.condivisione, Sorgente("x", null) { lenta })
        }
        delay(100)
        withTimeout(5_000) { lavoro.cancelAndJoin() }
        assertEquals(emptyList<File>(), suDisco())
    }

    @Test
    fun `sul disco e negli errori non c'e l'URL firmato`() = prova {
        aggiungi(file())
        finto.caricamenti.interrotti = setOf("Circolare.pdf")
        coda.carica()
        suDisco().forEach { assertFalse(it.name, "firma" in it.readText()) }
        assertFalse("firma" in tutti().toString())
    }

    @Test
    fun `il tipo si riconosce dai byte, non da cio che si dice`() {
        fun tipo(testa: String, detto: String?, nome: String) = FormatoFile.riconosci(testa.toByteArray(Charsets.ISO_8859_1), detto, nome)
        val docx = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        assertEquals("application/pdf", tipo("%PDF-1.7", "image/jpeg", "foto.jpg"))
        assertEquals("application/pdf", tipo("xx%PDF-1.7", "application/pdf", "a.pdf"))
        assertEquals("image/jpeg", tipo("\u00FF\u00D8\u00FF\u00E0", "*/*", "senza"))
        assertEquals("image/heic", tipo("0000ftypheic", null, "IMG"))
        assertEquals("audio/mp4", tipo("0000ftypisom", "audio/x-m4a", "a.m4a"))
        assertEquals("video/mp4", tipo("0000ftypisom", "video/mp4", "a.mp4"))
        assertEquals("audio/ogg", tipo("OggS", "application/octet-stream", "PTT.opus"))
        assertEquals(docx, tipo("PK\u0003\u0004", "application/zip", "Lettera.docx"))
        assertEquals("application/octet-stream", tipo("PK\u0003\u0004", "image/png", "foto.png"))
        assertEquals("application/zip", tipo("PK\u0003\u0004", "application/zip", "a.zip"))
        assertEquals("text/plain", tipo("ciao", null, "note.txt"))
        assertEquals("application/octet-stream", tipo("ciao", "non un tipo\r\nX: y", "x"))
        assertEquals("application/pdf", tipo("", "Application/PDF; name=x", "x"))
    }
}
