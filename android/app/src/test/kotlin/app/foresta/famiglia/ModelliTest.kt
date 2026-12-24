package app.foresta.famiglia

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.lifecycle.SavedStateHandle
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.ModificaMembro
import app.foresta.contratto.models.Ruolo
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Caricamenti
import app.foresta.dati.Foresta
import java.io.File
import app.foresta.dati.StatoSessione
import app.foresta.design.ColorePersona
import app.foresta.famiglia.BackendFinto.Companion.membro
import app.foresta.famiglia.BackendFinto.Companion.ulid
import app.foresta.famiglia.accesso.AccessoModello
import app.foresta.famiglia.accesso.CreaFamigliaModello
import app.foresta.famiglia.accesso.EsitoGoogle
import app.foresta.famiglia.accesso.InvitoModello
import app.foresta.famiglia.aree.AreaModello
import app.foresta.famiglia.aree.AreeModello
import app.foresta.famiglia.aree.attive
import app.foresta.famiglia.aree.spostata
import app.foresta.famiglia.comuni.AvvisoGenerale
import app.foresta.famiglia.comuni.ModelloAzioni
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.membri.EsitoMembro
import app.foresta.famiglia.membri.InvitoMandatoModello
import app.foresta.famiglia.membri.MembroModello
import app.foresta.famiglia.membri.NuovoMembroModello
import app.foresta.famiglia.nucleo.ImpostazioniModello
import app.foresta.contratto.models.NuovaFamiglia.AreeIniziali
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class ModelliTest {
    private val backend = BackendFinto()
    private val google = GoogleFinto()
    private lateinit var foresta: Foresta
    private val operazioni by lazy { Operazioni(foresta) }
    private val contesto get() = RuntimeEnvironment.getApplication()

    @After
    fun chiudi() = backend.close()

    private fun entra() {
        foresta = backend.foresta(DepositoFinto("refresh"))
        runBlocking {
            foresta.avvia()
            foresta.aggiorna()
        }
        backend.richieste.clear()
    }

    private fun finche(motivo: String, condizione: () -> Boolean) {
        val limite = System.nanoTime() + 10_000_000_000
        while (!condizione()) {
            shadowOf(contesto.mainLooper).idle()
            check(System.nanoTime() < limite) { "Non è successo: $motivo" }
            Thread.sleep(5)
        }
    }

    private fun ModelloAzioni.fino() = finche("fine dell'azione") { !azione.value.inCorso }
    private fun creazioni(percorso: String) =
        backend.richieste.filter { it.method == "POST" && it.url.encodedPath == "/v1/$percorso" }

    @Test
    fun `F-NUC-01 ogni esito di Google ha il suo avviso`() {
        foresta = backend.foresta(DepositoFinto())
        runBlocking { foresta.avvia() }
        val modello = AccessoModello(foresta, operazioni, google) {}
        mapOf(
            EsitoGoogle.NonCompletato to R.string.accesso_non_completato,
            EsitoGoogle.NessunAccount to R.string.accesso_nessun_account,
            EsitoGoogle.NonDisponibile to R.string.accesso_non_disponibile,
            EsitoGoogle.ReteAssente to R.string.errore_rete,
            EsitoGoogle.Errore to R.string.accesso_errore,
        ).forEach { (esito, avviso) ->
            google.esito = esito
            modello.accedi(contesto)
            modello.fino()
            assertEquals(avviso, modello.azione.value.avviso)
            assertEquals(StatoSessione.Assente(false), foresta.statoSessione.value)
        }
        google.esito = EsitoGoogle.Riuscito("token-inventato", "Ema")
        backend.offline = true
        modello.accedi(contesto)
        modello.fino()
        assertEquals(R.string.errore_rete, modello.azione.value.avviso)
        backend.offline = false
        modello.accedi(contesto)
        modello.fino()
        assertNull(modello.azione.value.avviso)
        assertEquals(StatoSessione.Aperta, foresta.statoSessione.value)
    }

    @Test
    fun `F-NUC-02 la risposta persa di una creazione si ripete con la stessa chiave`() {
        entra()
        val salvato = SavedStateHandle()
        val modello = CreaFamigliaModello(foresta, operazioni, google, salvato, "Ema")
        modello.crea()
        assertEquals(R.string.errore_nome_vuoto, modello.modulo.value.erroreNome)
        modello.nome.setTextAndPlaceCursorAtEnd(" Casa nostra ")
        modello.cambiaArea(AreeIniziali.areaMinusAuto, false)
        modello.scegliColore(ColorePersona.LILLA)
        backend.rispostePerse = Int.MAX_VALUE
        modello.crea()
        modello.fino()
        assertEquals(R.string.errore_esito_incerto, modello.azione.value.avviso)
        backend.rispostePerse = 0
        // Anche dopo che Android ha chiuso e riaperto l'app.
        val ripreso = SavedStateHandle.createHandle(salvato.savedStateProvider().saveState(), null)
        val riaperto = CreaFamigliaModello(foresta, operazioni, google, ripreso, null)
        assertEquals(" Casa nostra ", riaperto.nome.text.toString())
        riaperto.crea()
        riaperto.fino()
        assertNull(riaperto.azione.value.avviso)
        val inviate = creazioni("famiglia")
        assertEquals(1, inviate.map { it.headers["Idempotency-Key"] }.toSet().size)
        val famiglia = foresta.lettura.value.dati!!.famiglia!!
        assertEquals("Casa nostra", famiglia.nome)
        assertEquals(Colore.lilla, famiglia.membri.single().colore)
        assertFalse(famiglia.aree.any { it.id == "area-auto" })
    }

    @Test
    fun `una creazione con dati diversi usa un'altra chiave`() {
        backend.conFamiglia()
        entra()
        val modello = NuovoMembroModello(foresta, operazioni, SavedStateHandle(), null)
        modello.scegliUso(false)
        modello.nome.setTextAndPlaceCursorAtEnd("Giulia")
        modello.soprannomi.setTextAndPlaceCursorAtEnd("Giuli, la piccola, , giuli")
        backend.rispostePerse = Int.MAX_VALUE
        modello.conferma()
        modello.fino()
        backend.rispostePerse = 0
        modello.nome.setTextAndPlaceCursorAtEnd("Marco")
        modello.conferma()
        modello.fino()
        assertEquals(EsitoMembro.Aggiunto, modello.esito.value)
        val chiavi = creazioni("famiglia/membri").map { it.headers["Idempotency-Key"] }
        assertEquals("tutti i tentativi di Giulia, poi Marco", 1, chiavi.dropLast(1).toSet().size)
        assertNotEquals(chiavi.first(), chiavi.last())
        assertEquals(listOf("Giuli", "la piccola"), backend.famiglia!!.membri.first { it.nome == "Marco" }.soprannomi)
    }

    @Test
    fun `F-IMP-03 l'invito chiede nome ed email validi`() {
        backend.conFamiglia()
        entra()
        val modello = NuovoMembroModello(foresta, operazioni, SavedStateHandle(), null)
        modello.email.setTextAndPlaceCursorAtEnd("paola@")
        modello.conferma()
        assertEquals(R.string.errore_nome_vuoto, modello.modulo.value.erroreNome)
        assertEquals(R.string.errore_email, modello.modulo.value.erroreEmail)
        assertTrue(backend.richieste.isEmpty())
        modello.nome.setTextAndPlaceCursorAtEnd("Paola")
        modello.email.setTextAndPlaceCursorAtEnd("paola@example.com ")
        modello.conferma()
        modello.fino()
        val invito = foresta.lettura.value.dati!!.famiglia!!.inviti.single()
        assertEquals(EsitoMembro.Invitato(invito.id), modello.esito.value)
        assertEquals("paola@example.com", invito.email)

        val doppio = NuovoMembroModello(foresta, operazioni, SavedStateHandle(), null)
        doppio.nome.setTextAndPlaceCursorAtEnd("Paola")
        doppio.email.setTextAndPlaceCursorAtEnd("paola@example.com")
        doppio.conferma()
        doppio.fino()
        assertEquals(R.string.errore_gia_presente, doppio.azione.value.avviso)
    }

    @Test
    fun `F-NUC-07 collegare un account manda solo email e membro`() {
        backend.conFamiglia(membro('G', "Giulia", Colore.petalo))
        entra()
        val modello = NuovoMembroModello(foresta, operazioni, SavedStateHandle(), ulid('G'))
        modello.email.setTextAndPlaceCursorAtEnd("giulia@example.com")
        modello.conferma()
        modello.fino()
        assertEquals(
            """{"email":"giulia@example.com","membroId":"${ulid('G')}"}""",
            creazioni("famiglia/inviti").single().body?.utf8(),
        )
        assertNotNull(foresta.lettura.value.dati!!.invitoDi(ulid('G')))
    }

    @Test
    fun `F-IMP-04 un 412 rilegge, avvisa e tiene ciò che si è scritto`() {
        backend.conFamiglia(membro('G', "Giulia", Colore.petalo))
        entra()
        val modello = MembroModello(foresta, operazioni, SavedStateHandle(), ulid('G'))
        modello.nome.setTextAndPlaceCursorAtEnd("Giulietta")
        backend.cambiaAltrove(ulid('G')) { copy(colore = Colore.cielo, soprannomi = listOf("Giuli")) }
        modello.salva()
        modello.fino()
        assertEquals(R.string.errore_versione, modello.azione.value.avviso)
        assertFalse(modello.concluso.value)
        assertEquals("Giulietta", modello.nome.text.toString())
        assertEquals("Giuli", modello.soprannomi.text.toString())
        assertEquals(ColorePersona.CIELO, modello.modulo.value.colore)
        modello.salva()
        modello.fino()
        assertTrue(modello.concluso.value)
        val giulia = backend.famiglia!!.membri.first { it.id == ulid('G') }
        assertEquals("Giulietta", giulia.nome)
        assertEquals("la modifica altrui resta", Colore.cielo, giulia.colore)
    }

    @Test
    fun `F-NUC-12 si cambia il ruolo di chi ha un account`() {
        backend.conFamiglia(membro('S', "Sara", Colore.sole, Ruolo.membro))
        entra()
        assertTrue(foresta.lettura.value.dati!!.unicoAmministratore(ulid('E')))
        val modello = MembroModello(foresta, operazioni, SavedStateHandle(), ulid('S'))
        modello.scegliRuolo(Ruolo.amministratore)
        modello.salva()
        modello.fino()
        assertEquals("""{"ruolo":"amministratore"}""", backend.richieste.single { it.method == "PATCH" }.body?.utf8())
        assertFalse(foresta.lettura.value.dati!!.unicoAmministratore(ulid('E')))
    }

    @Test
    fun `salvare senza cambiamenti non chiama il server`() {
        backend.conFamiglia(membro('G', "Giulia", Colore.petalo, soprannomi = listOf("Giuli", "la piccola")))
        entra()
        val modello = MembroModello(foresta, operazioni, SavedStateHandle(), ulid('G'))
        modello.salva()
        assertTrue(modello.concluso.value)
        assertTrue(backend.richieste.isEmpty())
    }

    @Test
    fun `F-IMP-06 revocare un invito già revocato va bene`() {
        backend.conFamiglia()
        entra()
        val modello = InvitoMandatoModello(foresta, operazioni, ulid('X'))
        modello.revoca()
        modello.fino()
        assertTrue(modello.revocato.value)
        assertNull(modello.azione.value.avviso)
    }

    @Test
    fun `F-NUC-11 un invito revocato intanto si spiega e sparisce`() {
        backend.conInvito()
        entra()
        backend.io = backend.io.copy(invitiRicevuti = emptyList())
        val modello = InvitoModello(foresta, operazioni, google)
        modello.accetta(ulid('P'))
        modello.fino()
        assertEquals(listOf(AvvisoGenerale(R.string.errore_invito_non_valido)), operazioni.avvisi.value)
        assertTrue(foresta.lettura.value.dati!!.io.invitiRicevuti.isEmpty())
    }

    @Test
    fun `F-NUC-10 riordino, con Altro sempre in fondo`() {
        backend.conFamiglia()
        entra()
        val aree = foresta.lettura.value.dati!!.famiglia!!.aree
        assertEquals("Casa", aree.spostata("area-casa", -1).first().nome)
        assertEquals(listOf("Bollette", "Altro"), aree.spostata("area-bollette", 5).takeLast(2).map { it.nome })
        assertEquals(aree, aree.spostata("area-altro", -1))

        val modello = AreeModello(foresta, operazioni)
        modello.ordina("area-salute", aree.spostata("area-salute", -2).map { it.id })
        modello.fino()
        assertEquals("Salute", foresta.lettura.value.dati!!.famiglia!!.aree.attive().first().nome)
        assertNull(modello.provvisorio.value)

        // Intanto qualcun altro ne ha archiviata una.
        backend.cambiaAreaAltrove("area-auto") { copy(archiviata = true) }
        modello.ordina("area-casa", listOf("area-casa", "area-salute"))
        modello.fino()
        assertEquals(R.string.errore_ordine_aree, modello.azione.value.avviso)
        assertNull(modello.provvisorio.value)

        // Trascinata sotto un'area che nel frattempo non è più attiva: non si indovina il posto.
        val prima = ordine()
        modello.ordina("area-salute", listOf("area-casa", "area-auto", "area-salute"))
        modello.fino()
        assertEquals(R.string.errore_ordine_aree, modello.azione.value.avviso)
        assertEquals(prima, ordine())
    }

    @Test
    fun `F-NUC-10 spostare un'area non fa perdere il nome che si sta scrivendo`() {
        backend.conFamiglia()
        entra()
        val modello = AreaModello(foresta, operazioni, SavedStateHandle(), "area-auto")
        modello.nome.setTextAndPlaceCursorAtEnd("Macchina")
        modello.sposta(1)
        modello.fino()
        modello.salva()
        modello.fino()
        assertNull(modello.azione.value.avviso)
        assertEquals("Macchina", backend.famiglia!!.aree[2].nome)
    }

    @Test
    fun `F-NUC-10 archiviare, riattivare e nomi già usati`() {
        backend.conFamiglia()
        entra()
        AreaModello(foresta, operazioni, SavedStateHandle(), "area-auto").apply { archivia(true) }.fino()
        assertTrue(backend.famiglia!!.aree.single { it.id == "area-auto" }.archiviata)
        AreaModello(foresta, operazioni, SavedStateHandle(), "area-auto").apply { archivia(false) }.fino()
        assertFalse(backend.famiglia!!.aree.single { it.id == "area-auto" }.archiviata)
        val nuova = AreaModello(foresta, operazioni, SavedStateHandle(), null)
        nuova.nome.setTextAndPlaceCursorAtEnd("casa")
        nuova.salva()
        nuova.fino()
        assertEquals(R.string.errore_nome_area, nuova.azione.value.avviso)
        assertFalse(nuova.concluso.value)
    }

    @Test
    fun `F-IMP-08 uscire funziona anche senza rete e dimentica l'account`() {
        backend.conFamiglia()
        entra()
        backend.offline = true
        ImpostazioniModello(foresta, operazioni, google, Caricamenti(File(contesto.cacheDir, "caricamenti"), foresta, connesso = { true }, cifra = CifraFinta()) {}).apply { esci() }.fino()
        assertEquals(StatoSessione.Assente(false), foresta.statoSessione.value)
        assertTrue(google.dimenticato)
    }

    @Test
    fun `F-NUC-10 il limite delle aree si spiega prima di chiedere al server`() {
        backend.conFamiglia()
        backend.famiglia = backend.famiglia!!.let { f ->
            f.copy(aree = (1..43).map { f.aree[0].copy(id = "area-$it", nome = "Area $it", archiviata = it > 20) } + f.aree)
        }
        entra()
        val nuova = AreaModello(foresta, operazioni, SavedStateHandle(), null)
        nuova.nome.setTextAndPlaceCursorAtEnd("Animali")
        nuova.salva()
        assertEquals(R.string.errore_troppe_aree, nuova.errore.value)
        assertTrue(backend.richieste.isEmpty())
    }

    @Test
    fun `l'email di un invito non finisce nello stato salvato`() {
        backend.conFamiglia()
        entra()
        val salvato = SavedStateHandle()
        val modello = NuovoMembroModello(foresta, operazioni, salvato, null)
        modello.nome.setTextAndPlaceCursorAtEnd("Paola")
        modello.email.setTextAndPlaceCursorAtEnd("paola@example.com")
        modello.conferma()
        modello.fino()
        val stato = salvato.savedStateProvider().saveState().toString()
        assertTrue(stato, "Paola" in stato)
        assertFalse(stato, "example.com" in stato)
    }

    private fun area(id: String) = AreaModello(foresta, operazioni, SavedStateHandle(), id)
    private fun giulia() = MembroModello(foresta, operazioni, SavedStateHandle(), ulid('G'))
    private fun ordine() = backend.famiglia!!.aree.map { it.nome }

    @Test
    fun `F-NUC-10 due spostamenti di fila valgono entrambi`() {
        backend.conFamiglia()
        entra()
        backend.modifiche = CountDownLatch(1)
        val casa = area("area-casa").apply { sposta(1) }
        val salute = area("area-salute").apply { sposta(1) }
        val elenco = AreeModello(foresta, operazioni)
        val visto = foresta.lettura.value.dati!!.famiglia!!.aree
        elenco.ordina("area-bollette", visto.spostata("area-bollette", -1).map { it.id })
        backend.modifiche.countDown()
        listOf(casa, salute, elenco).forEach { it.fino() }
        assertEquals(listOf("Auto", "Casa", "Scuola", "Bollette", "Salute", "Redditi", "Altro"), ordine())
    }

    @Test
    fun `F-IMP-04 due modifiche proprie in coda valgono entrambe`() {
        backend.conFamiglia(membro('G', "Giulia", Colore.petalo))
        entra()
        backend.modifiche = CountDownLatch(1)
        val prima = giulia().apply {
            nome.setTextAndPlaceCursorAtEnd("Giulietta")
            salva()
        }
        val seconda = giulia().apply {
            scegliColore(ColorePersona.CIELO)
            salva()
        }
        backend.modifiche.countDown()
        prima.fino()
        seconda.fino()
        assertNull(seconda.azione.value.avviso)
        val giulia = backend.famiglia!!.membri.last()
        assertEquals("Giulietta" to Colore.cielo, giulia.nome to giulia.colore)
    }

    @Test
    fun `F-IMP-04 dopo una modifica propria quella altrui resta un conflitto`() {
        backend.conFamiglia(membro('G', "Giulia", Colore.petalo))
        for (rilegge in listOf(false, true)) {
            entra()
            val etag = foresta.lettura.value.dati!!.famiglia!!.membri.last().etag
            runBlocking { foresta.modificaMembro(foresta.turno, ulid('G'), etag, ModificaMembro(soprannomi = listOf("Giuli $rilegge"))) }
            backend.cambiaAltrove(ulid('G')) { copy(nome = "Giulia $rilegge") }
            if (rilegge) runBlocking { foresta.aggiorna() }
            val errore = runBlocking {
                try {
                    foresta.modificaMembro(foresta.turno, ulid('G'), etag, ModificaMembro(nome = "Giulietta"))
                    null
                } catch (e: ErroreForesta) {
                    e
                }
            }
            assertEquals(CodiceErrore.versione_superata, errore?.codice)
            assertEquals("Giulia $rilegge", backend.famiglia!!.membri.last().nome)
        }
    }

    @Test
    fun `F-NUC-07 una risposta persa non crea un doppione`() {
        backend.conFamiglia()
        entra()
        val modello = NuovoMembroModello(foresta, operazioni, SavedStateHandle(), null)
        modello.scegliUso(false)
        modello.nome.setTextAndPlaceCursorAtEnd("Giulia")
        backend.rispostePerse = 2
        modello.conferma()
        modello.fino()
        assertEquals(EsitoMembro.Aggiunto, modello.esito.value)
        assertNull(modello.azione.value.avviso)
        assertEquals(1, creazioni("famiglia/membri").map { it.headers["Idempotency-Key"] }.toSet().size)
        assertEquals(listOf("Ema", "Giulia"), backend.famiglia!!.membri.map { it.nome })
    }

    @Test
    fun `F-NUC-07 se l'esito resta ignoto si dice, e si rilegge`() {
        backend.conFamiglia()
        entra()
        val modello = NuovoMembroModello(foresta, operazioni, SavedStateHandle(), null)
        modello.scegliUso(false)
        modello.nome.setTextAndPlaceCursorAtEnd("Giulia")
        backend.rispostePerse = Int.MAX_VALUE
        modello.conferma()
        modello.fino()
        assertEquals(R.string.errore_esito_incerto, modello.azione.value.avviso)
        finche("Giulia nell'elenco") { foresta.lettura.value.dati!!.famiglia!!.membri.any { it.nome == "Giulia" } }
    }

    @Test
    fun `F-IMP-08 chi esce sa che una modifica è in sospeso, chi entra dopo no`() {
        backend.conFamiglia()
        entra()
        backend.modifiche = CountDownLatch(1)
        val modello = area("area-casa").apply { sposta(1) }
        finche("modifica in corso") { modello.azione.value.inCorso }
        ImpostazioniModello(foresta, operazioni, google, Caricamenti(File(contesto.cacheDir, "caricamenti"), foresta, connesso = { true }, cifra = CifraFinta()) {}).apply { esci() }.fino()
        finche("avviso") { operazioni.avvisi.value == listOf(Operazioni.INTERROTTA) }
        runBlocking { foresta.accedi("token-inventato") }
        finche("coda vuota") { operazioni.avvisi.value.isEmpty() }
        backend.modifiche.countDown()
        modello.fino()
        assertTrue(operazioni.avvisi.value.isEmpty())
    }

    @Test
    fun `F-NUC-08 una modifica fermata dalla sessione scaduta si dice`() {
        backend.conFamiglia()
        entra()
        backend.revocaSessione()
        area("area-casa").apply { sposta(1) }.fino()
        assertEquals(StatoSessione.Assente(true), foresta.statoSessione.value)
        assertEquals(listOf(Operazioni.INTERROTTA), operazioni.avvisi.value)
    }

    @Test
    fun `F-NUC-10 i comandi tornano senza aspettare la rilettura`() {
        backend.conFamiglia()
        entra()
        backend.letture = CountDownLatch(1)
        val casa = area("area-casa")
        casa.sposta(1)
        casa.fino()
        casa.sposta(1)
        casa.fino()
        assertEquals(1L, backend.letture.count)
        assertEquals("Casa", ordine()[2])
        backend.letture.countDown()
        finche("rilettura") { !foresta.lettura.value.inCorso }
        assertEquals(ordine(), foresta.lettura.value.dati!!.famiglia!!.aree.map { it.nome })
    }

    @Test
    fun `chiudere un avviso toglie solo quello`() {
        foresta = backend.foresta(DepositoFinto())
        val primo = AvvisoGenerale(R.string.errore_rete)
        val secondo = AvvisoGenerale(R.string.errore_server)
        operazioni.segnala(primo)
        operazioni.segnala(secondo)
        // Due tocchi veloci su Chiudi.
        operazioni.letto(primo)
        operazioni.letto(primo)
        assertEquals(listOf(secondo), operazioni.avvisi.value)
    }

    private fun entraConSara() {
        backend.conFamiglia(membro('S', "Sara", Colore.sole, Ruolo.amministratore))
        entra()
    }

    @Test
    fun `F-IMP-05 un 401 non prova di essere usciti dalla famiglia`() {
        entraConSara()
        val modello = MembroModello(foresta, operazioni, SavedStateHandle(), ulid('E'))
        backend.offline = true
        modello.rimuovi()
        modello.fino()
        assertEquals(R.string.errore_rete, modello.azione.value.avviso)
        backend.offline = false
        backend.revocaSessione()
        modello.rimuovi()
        modello.fino()
        assertEquals(StatoSessione.Assente(true), foresta.statoSessione.value)
        assertEquals(listOf(Operazioni.INTERROTTA), operazioni.avvisi.value)
    }

    @Test
    fun `F-IMP-05 chi si rimuove legge solo che è uscito`() {
        entraConSara()
        MembroModello(foresta, operazioni, SavedStateHandle(), ulid('E')).apply { rimuovi() }.fino()
        assertEquals(StatoSessione.Assente(false), foresta.statoSessione.value)
        assertEquals(listOf(AvvisoGenerale(R.string.uscito_testo, R.string.uscito_titolo)), operazioni.avvisi.value)
    }

    /** Ema si rimuove, la risposta tarda, Ema esce ed entra qualcun altro. */
    private fun rimozioneInRitardo(cadeLaRete: Boolean) {
        entraConSara()
        backend.modifiche = CountDownLatch(1)
        val modello = MembroModello(foresta, operazioni, SavedStateHandle(), ulid('E'))
        modello.rimuovi()
        modello.davanti(false)
        finche("richiesta arrivata") { backend.inAttesa > 0 }
        ImpostazioniModello(foresta, operazioni, google, Caricamenti(File(contesto.cacheDir, "caricamenti"), foresta, connesso = { true }, cifra = CifraFinta()) {}).apply { esci() }.fino()
        finche("uscita arrivata al server") { !backend.sessioneAperta }
        runBlocking { foresta.accedi("token-inventato") }
        backend.offline = cadeLaRete
        backend.modifiche.countDown()
        modello.fino()
        assertEquals(StatoSessione.Aperta, foresta.statoSessione.value)
        assertTrue(operazioni.avvisi.value.isEmpty())
    }

    @Test
    fun `F-IMP-05 la rimozione di chi è uscito non tocca chi entra dopo`() = rimozioneInRitardo(cadeLaRete = false)

    @Test
    fun `F-IMP-05 l'errore di chi è uscito non compare a chi entra dopo`() = rimozioneInRitardo(cadeLaRete = true)
}
