package app.foresta.famiglia

import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.Origine
import app.foresta.dati.ArchivioListe
import app.foresta.dati.Caricamenti
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Foresta
import app.foresta.dati.Sorgente
import app.foresta.dati.StatoSessione
import app.foresta.dati.nuovoUlid
import app.foresta.famiglia.caricamento.MotivoFerma
import app.foresta.famiglia.contenuti.TipoBozza
import app.foresta.famiglia.registrazione.Fase
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** F-ESP-02: che cosa resta sul telefono quando la famiglia non c'è più. */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [35])
class EliminazioneTest {
    @get:Rule
    val temporanea = TemporaryFolder()

    private val backend = BackendFinto().conFamiglia(BackendFinto.membro('S', "Sara", Colore.sole))
    private val app get() = RuntimeEnvironment.getApplication()
    private val deposito = DepositoFinto("refresh")
    private val bozze = BozzeFinte()
    private val copia = BozzeFinte()
    private val cifra = CifraFinta()
    private val cifraListe = CifraFinta()
    private val microfono = MicrofonoFinto()
    private lateinit var dipendenze: Dipendenze
    private val foresta: Foresta get() = dipendenze.foresta

    @Before
    fun prepara() = nuove()

    @After
    fun chiudi() = backend.close()

    /** Lo stesso telefono, dopo che l'app è stata chiusa. */
    private fun nuove() {
        val foresta = backend.foresta(
            deposito, copia, modificheListe = ArchivioListe(File(temporanea.root, "liste"), cifraListe), eliminati = File(temporanea.root, "nuclei"),
        )
        dipendenze = backend.segui(
            Dipendenze(
                foresta, GoogleFinto(), bozze, app, { true }, cifra, pianifica = {}, postino = PostinoFinto(),
                microfono = microfono, servizioRegistrazione = {}, registrazioneNascosta = { false }, pianificaListe = {},
            ),
        )
    }

    private fun riavvia() {
        dipendenze.operazioni.ambito.cancel()
        gira()
        nuove()
        runBlocking { foresta.avvia() }
        gira()
    }

    private fun gira() = shadowOf(app.mainLooper).idle()

    private fun finche(motivo: String, condizione: () -> Boolean) {
        val limite = System.nanoTime() + LIMITE * 1_000_000
        while (!condizione()) {
            gira()
            check(System.nanoTime() < limite) { "Non è successo: $motivo" }
            Thread.sleep(5)
        }
    }

    private fun entra() = runBlocking {
        foresta.avvia()
        foresta.aggiorna()
        gira()
    }

    /** Qualcosa di ogni tipo, non ancora partito. */
    private fun riempi() = runBlocking {
        val mio = foresta.turno
        val lotto = nuovoUlid()
        dipendenze.caricamenti.copia(mio, lotto, Origine.condivisione, Sorgente("Circolare.pdf", "application/pdf") { "inventato".byteInputStream() })
        dipendenze.caricamenti.conferma(mio, lotto)
        val ferma = dipendenze.scansioniFerme.nuova("Nota.ogg", foresta.utente.value!!)
        ferma.pdf.writeText("inventata")
        dipendenze.scansioniFerme.tieni(ferma, MotivoFerma.SPAZIO)
        foresta.liste.apri(mio)
        val _ = foresta.liste.crea(mio, "Spesa")
        TipoBozza.entries.forEach { scrivi(it.di(foresta), "inventata") }
        finche("copia") { copia.scritte.isNotEmpty() }
    }

    /** Finisce sul thread principale, che è questo: non si può solo aspettare. */
    private fun scrivi(nome: String, testo: String?) {
        val scrittura = dipendenze.bozze.scrivi(nome, testo)
        finche("bozza scritta") { scrittura.isCompleted }
    }

    private fun suDisco(cartella: String) = File(app.noBackupFilesDir, cartella).fileDentro()
    private fun code() = File(temporanea.root, "liste").fileDentro()
    private fun segni() = File(temporanea.root, "nuclei").fileDentro().map { it.name }.sorted()
    private val stato get() = foresta.statoSessione.value

    private fun nonRestaNulla() {
        finche("cancellato") { foresta.daCancellare.value.isEmpty() }
        assertEquals("caricamenti", emptyList<File>(), suDisco("caricamenti"))
        assertEquals("scansioni", emptyList<File>(), suDisco("scansioni"))
        assertEquals("liste", emptyList<File>(), code())
        assertEquals("bozze", emptyMap<String, String>(), bozze.scritte.toMap())
        assertEquals("copie lette", emptyMap<String, String>(), copia.scritte.toMap())
        assertNull(deposito.leggi())
        assertNull(deposito.leggiUtente())
        assertEquals("resta solo da dirlo", listOf("da-dire"), segni())
        assertEquals(StatoSessione.Assente(scaduta = false, famigliaEliminata = true), stato)
    }

    @Test
    fun `F-ESP-02 lo scopre un lavoro in background, e si cancella tutto`() {
        entra()
        riempi()
        backend.eliminaAltrove()
        runBlocking { val _ = dipendenze.caricamenti.carica() }
        nonRestaNulla()
        assertEquals("nessun avviso di modifica interrotta", 0, dipendenze.operazioni.avvisi.value.size)
    }

    @Test
    fun `F-ESP-02 lo scopre la prima lettura dopo un riavvio, dal rinnovo`() {
        entra()
        riempi()
        backend.eliminaAltrove()
        riavvia()
        entra()
        nonRestaNulla()
    }

    @Test
    fun `F-ACQ-15 F-ESP-02 un altro 401 conserva tutto`() {
        entra()
        riempi()
        val prima = suDisco("caricamenti") + suDisco("scansioni")
        backend.revocaSessione()
        runBlocking { foresta.aggiorna() }
        gira()
        assertEquals(StatoSessione.Assente(scaduta = true), stato)
        assertEquals(emptyList<File>(), prima - (suDisco("caricamenti") + suDisco("scansioni")).toSet())
        assertTrue(code().isNotEmpty())
        assertEquals(TipoBozza.entries.size, bozze.scritte.size)
        assertEquals(emptyList<String>(), segni())
    }

    @Test
    fun `F-ESP-02 durante un invio`() {
        entra()
        riempi()
        backend.modifiche = CountDownLatch(1)
        runBlocking {
            val invio = async(Dispatchers.IO) { dipendenze.caricamenti.carica() }
            finche("richiesta arrivata") { backend.inAttesa > 0 }
            backend.eliminaAltrove()
            backend.modifiche.countDown()
            val _ = invio.await()
        }
        nonRestaNulla()
    }

    @Test
    fun `F-ESP-02 F-ACQ-06 durante una registrazione`() {
        entra()
        dipendenze.noteVocali.inizia()
        gira()
        microfono.passa(3_000)
        gira()
        assertEquals(Fase.ASCOLTA, dipendenze.noteVocali.nota.value!!.fase)
        assertEquals(1, suDisco("scansioni").size)
        backend.eliminaAltrove()
        runBlocking { foresta.aggiorna() }
        finche("registrazione finita") { dipendenze.noteVocali.nota.value == null }
        finche("eliminata") { suDisco("scansioni").isEmpty() }
        assertTrue("il microfono è libero", "chiudi" in microfono.ultimo.fatto)
        assertEquals(StatoSessione.Assente(scaduta = false, famigliaEliminata = true), stato)
    }

    @Test
    fun `F-ESP-02 l'app si ferma prima di cancellare, e riprende al prossimo avvio`() {
        entra()
        riempi()
        dipendenze.operazioni.ambito.cancel() // Da qui non cancella più nulla.
        backend.eliminaAltrove()
        runBlocking { foresta.aggiorna() }
        assertEquals(1, foresta.daCancellare.value.size)
        assertTrue(suDisco("caricamenti").isNotEmpty() && suDisco("scansioni").isNotEmpty())
        riavvia()
        nonRestaNulla()
    }

    @Test
    fun `F-ESP-02 l'app si ferma prima di chiudere la sessione, e non la riapre`() {
        entra()
        riempi()
        val utente = foresta.utente.value!!
        val salvato = deposito.leggiUtente()
        dipendenze.operazioni.ambito.cancel()
        File(temporanea.root, "nuclei").mkdirs()
        File(temporanea.root, "nuclei/eliminati").writeText("${utente.famigliaId} ${utente.utenteId}")
        File(temporanea.root, "nuclei/da-dire").createNewFile()
        assertTrue(deposito.leggi() != null && salvato != null)
        riavvia()
        nonRestaNulla()
    }

    @Test
    fun `F-ESP-02 ciò che adesso non si apre si cancella al prossimo avvio, senza toccare le bozze nuove`() {
        entra()
        riempi()
        backend.eliminaAltrove()
        cifraListe.guasta = true
        riavvia() // Le liste non si aprono, e lo scopre così.
        entra()
        finche("le bozze non ci sono più") { bozze.scritte.isEmpty() && suDisco("scansioni").isEmpty() }
        assertTrue(code().isNotEmpty())
        assertEquals(1, foresta.daCancellare.value.size)
        cifraListe.guasta = false
        val nuova = TipoBozza.NOTA.di(backend.io.utenteId, BackendFinto.ulid('Z'))
        bozze.scritte[nuova] = "scritta dopo, in un'altra famiglia"
        riavvia()
        finche("cancellato") { foresta.daCancellare.value.isEmpty() }
        assertEquals(emptyList<File>(), code())
        assertEquals(setOf(nuova), bozze.scritte.keys.toSet())
    }

    @Test
    fun `F-ESP-02 i dati di un altro account, in un'altra famiglia, non si toccano`() {
        val (io, famiglia) = backend.io to backend.famiglia
        backend.io = io.copy(utenteId = BackendFinto.ulid('V'), email = "altro@example.com")
        backend.famiglia = famiglia!!.copy(id = BackendFinto.ulid('Z'), nome = "Casa al mare")
        entra()
        riempi()
        val suoi = suDisco("caricamenti").toSet() + suDisco("scansioni")
        val sue = bozze.scritte.toMap()
        backend.revocaSessione() // È scaduta: ciò che aspettava resta per lui.
        runBlocking {
            foresta.aggiorna()
            backend.io = io
            backend.famiglia = famiglia
            foresta.accedi("token-inventato")
        }
        entra()
        riempi()
        backend.eliminaAltrove()
        runBlocking { foresta.aggiorna() }
        finche("cancellato") { foresta.daCancellare.value.isEmpty() }
        assertEquals(suoi, suDisco("caricamenti").toSet() + suDisco("scansioni"))
        assertEquals(sue, bozze.scritte.toMap())

        backend.io = io.copy(utenteId = BackendFinto.ulid('V'), email = "altro@example.com")
        backend.famiglia = famiglia.copy(id = BackendFinto.ulid('Z'), nome = "Casa al mare")
        riavvia()
        assertEquals("detto anche dopo un riavvio", StatoSessione.Assente(scaduta = false, famigliaEliminata = true), stato)
        runBlocking { foresta.accedi("token-inventato") }
        entra()
        assertEquals("detto una volta", emptyList<String>(), segni())
        runBlocking {
            foresta.liste.apri(foresta.turno)
            assertEquals("Circolare.pdf", dipendenze.caricamenti.file.first().single().nome)
            assertEquals("Spesa", foresta.liste.stato.value.liste!!.single().nome)
        }
    }

    @Test
    fun `F-ESP-02 le schermate che si chiudono dopo non riscrivono le bozze`() {
        entra()
        riempi()
        val nome = TipoBozza.CHAT.di(foresta)
        backend.eliminaAltrove()
        runBlocking { foresta.aggiorna() }
        nonRestaNulla()
        scrivi(nome, "tardiva")
        assertEquals(emptyMap<String, String>(), bozze.scritte.toMap())
        val altrove = TipoBozza.CHAT.di(backend.io.utenteId, BackendFinto.ulid('Z'))
        scrivi(altrove, "nuova")
        assertEquals("in un'altra famiglia si scrive", mapOf(altrove to "nuova"), bozze.scritte.toMap())
    }

    /** Esce dalla sessione di adesso, scaduta, ed entra come un'altra persona. */
    private fun cambia(utente: Char, famiglia: Char) {
        val era = backend.famiglia!!
        backend.revocaSessione()
        runBlocking { foresta.aggiorna() }
        backend.io = backend.io.copy(utenteId = BackendFinto.ulid(utente))
        backend.famiglia = era.copy(id = BackendFinto.ulid(famiglia))
        runBlocking { foresta.accedi("token-inventato") }
        entra()
    }

    @Test
    fun `F-ESP-02 due account nella stessa famiglia e uno in un'altra, sullo stesso telefono`() {
        entra()
        cambia('V', 'Z')
        riempi()
        val altraFamiglia = bozze.scritte.toMap()
        assertEquals(TipoBozza.entries.size, altraFamiglia.size)
        cambia('W', 'F')
        riempi()
        val vecchiaDiW = "nota-" + BackendFinto.ulid('W')
        val vecchiaDiV = "nota-" + BackendFinto.ulid('V')
        val vecchiaDiU = "chat-testo-" + BackendFinto.ulid('U')
        cambia('U', 'F')
        riempi()
        assertEquals(TipoBozza.entries.size * 3, bozze.scritte.size)
        listOf(vecchiaDiU, vecchiaDiV, vecchiaDiW).forEach { bozze.scrivi(it, "senza famiglia") }
        backend.eliminaAltrove()
        runBlocking { foresta.aggiorna() }
        finche("cancellato") { foresta.daCancellare.value.isEmpty() }
        // Di chi era dentro si sa; di un altro, senza la famiglia nel nome, no.
        assertEquals(altraFamiglia.keys + vecchiaDiV + vecchiaDiW, bozze.scritte.keys.toSet())
        assertTrue(suDisco("scansioni").single().name.startsWith("${BackendFinto.ulid('V')}.${BackendFinto.ulid('Z')}."))
    }

    @Test
    fun `F-ESP-02 una bozza vecchia passa al suo autore, o sparisce dopo trenta giorni`() {
        val (mia, altrui, recente) = listOf('U', 'V', 'W').map { "nota-" + BackendFinto.ulid(it) }
        listOf(mia, altrui, recente).forEach { bozze.scrivi(it, "da finire") }
        entra()
        val nome = TipoBozza.NOTA.di(foresta)
        assertEquals("da finire", runBlocking { dipendenze.bozze.leggi(nome) })
        scrivi(nome, "finita")
        assertEquals(setOf(nome, altrui, recente), bozze.scritte.keys.toSet())
        bozze.quando[altrui] = System.currentTimeMillis() - 32L * 24 * 3_600_000
        riavvia()
        segnateIeri()
        riavvia()
        finche("scaduta") { altrui !in bozze.scritte.keys }
        assertEquals(setOf(nome, recente), bozze.scritte.keys.toSet())
    }

    @Test
    fun `F-ESP-02 ogni bozza sparisce trenta giorni dopo l'ultima scrittura`() {
        entra()
        TipoBozza.entries.forEach { scrivi(it.di(foresta), "da finire") }
        val altrui = TipoBozza.NOTA.di(BackendFinto.ulid('V'), BackendFinto.ulid('Z'))
        bozze.scrivi(altrui, "da finire")
        val ripresa = TipoBozza.NOTA.di(foresta)
        bozze.scritte.keys.forEach { bozze.quando[it] = System.currentTimeMillis() - 32L * 24 * 3_600_000 }
        scrivi(ripresa, "ripresa")
        bozze.quando[altrui] = System.currentTimeMillis() - 29L * 24 * 3_600_000
        riavvia()
        segnateIeri()
        riavvia()
        finche("scadute") { bozze.scritte.size <= 2 }
        assertEquals(setOf(ripresa, altrui), bozze.scritte.keys.toSet())
    }

    /** Un avvio ha già trovato bozze scadute, un giorno fa. */
    private fun segnateIeri() {
        finche("segnate") { "scadute" in bozze.scritte.keys }
        bozze.scritte["scadute"] = (System.currentTimeMillis() - 25L * 3_600_000).toString()
    }

    @Test
    fun `F-ESP-02 con l'orologio sbagliato una bozza appena scritta non sparisce`() {
        entra()
        val nome = TipoBozza.NOTA.di(foresta)
        val giorno = Duration.ofDays(1)
        val adesso = Instant.now()
        fun avvio(quando: Instant) {
            val pulizia = dipendenze.operazioni.ambito.launch { dipendenze.bozze.eliminaScadute(quando) }
            finche("la pulizia") { pulizia.isCompleted }
        }
        // Scritta con l'orologio fermo al 2020, che poi si corregge.
        bozze.scrivi(nome, "appena scritta")
        bozze.quando[nome] = Instant.parse("2020-01-01T00:00:00Z").toEpochMilli()
        repeat(2) { avvio(adesso) }
        assertEquals("appena scritta", bozze.scritte[nome])
        // Ripresa in tempo, resta.
        bozze.scrivi(nome, "ripresa")
        avvio(adesso + giorno.multipliedBy(2))
        assertEquals(setOf(nome), bozze.scritte.keys.toSet())
        // L'orologio va avanti di quaranta giorni, poi si corregge.
        avvio(adesso + giorno.multipliedBy(40))
        avvio(adesso)
        assertEquals(mapOf(nome to "ripresa"), bozze.scritte.toMap())
        // Quella che scade mentre se ne aspettano altre aspetta anche lei.
        val altra = TipoBozza.CHAT.di(foresta)
        bozze.scrivi(altra, "scritta dopo")
        bozze.quando[altra] = (adesso + giorno.multipliedBy(5)).toEpochMilli()
        avvio(adesso + giorno.multipliedBy(31))
        avvio(adesso + giorno.multipliedBy(36))
        assertEquals(setOf(altra, "scadute"), bozze.scritte.keys.toSet())
        avvio(adesso + giorno.multipliedBy(38))
        assertEquals(emptySet<String>(), bozze.scritte.keys.toSet())
    }

    @Test
    fun `F-ESP-02 se non c'è spazio per la bozza nuova resta la vecchia`() {
        val vecchia = "nota-" + BackendFinto.ulid('U')
        bozze.scrivi(vecchia, "da finire")
        entra()
        val nome = TipoBozza.NOTA.di(foresta)
        bozze.piena = true
        scrivi(nome, "finita")
        assertEquals("da finire", runBlocking { dipendenze.bozze.leggi(nome) })
        bozze.piena = false
        scrivi(nome, "finita")
        assertEquals(mapOf(nome to "finita"), bozze.scritte.toMap())
        scrivi(nome, null)
        assertEquals(emptyMap<String, String>(), bozze.scritte.toMap())
    }

    @Test
    fun `F-ESP-02 F-HOM-04 le copie di chi è dentro in un'altra famiglia restano`() {
        entra()
        finche("copia") { copia.scritte.isNotEmpty() }
        val prima = copia.scritte.keys.toSet()
        dipendenze.operazioni.ambito.cancel()
        File(temporanea.root, "nuclei").mkdirs()
        File(temporanea.root, "nuclei/eliminati").writeText("${BackendFinto.ulid('Z')} ${BackendFinto.ulid('V')}")
        nuove() // Senza chiamare `avvia`: la cancellazione può arrivare prima.
        finche("cancellato") { foresta.daCancellare.value.isEmpty() }
        assertEquals(prima, copia.scritte.keys.toSet())
        assertEquals(StatoSessione.Aperta, stato)
    }

    private fun elimina(nome: String) = runBlocking { foresta.eliminaFamiglia(foresta.turno, nome) }

    @Test
    fun `F-ESP-02 chi elimina cancella anche qui, e non si legge come scaduta`() {
        entra()
        riempi()
        elimina(" casa NOSTRA ")
        nonRestaNulla()
        assertFalse(backend.sessioneAperta)
    }

    @Test
    fun `F-ESP-02 con la risposta persa ripete, e il 401 vuol dire riuscita`() {
        entra()
        riempi()
        backend.rispostePerse = 1
        elimina("Casa nostra")
        nonRestaNulla()
    }

    @Test
    fun `F-ESP-02 un nome sbagliato non cancella nulla`() {
        entra()
        riempi()
        try {
            elimina("Casa loro")
            fail("accettato")
        } catch (e: ErroreForesta.Rifiutato) {
            assertEquals(400, e.stato)
        }
        assertEquals(StatoSessione.Aperta, stato)
        assertTrue(suDisco("caricamenti").isNotEmpty())
        assertEquals(emptyList<String>(), segni())
    }

    @Test
    fun `F-ESP-02 se la sessione è finita per altro non si dice eliminata`() {
        entra()
        riempi()
        backend.revocaSessione()
        try {
            elimina("Casa nostra")
            fail("riuscita")
        } catch (_: ErroreForesta.SessioneFinita) {
            assertEquals(StatoSessione.Assente(scaduta = true), stato)
        }
        assertTrue(suDisco("caricamenti").isNotEmpty())
        assertTrue(backend.famiglia != null)
    }
}
