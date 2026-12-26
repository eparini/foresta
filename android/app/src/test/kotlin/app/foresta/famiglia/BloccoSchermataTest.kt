package app.foresta.famiglia

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import app.foresta.contratto.models.Colore
import app.foresta.dati.Lettura
import app.foresta.dati.StatoSessione
import app.foresta.famiglia.blocco.Blocco
import app.foresta.famiglia.blocco.EsitoSblocco
import app.foresta.famiglia.caricamento.CondividiActivity
import app.foresta.famiglia.notifiche.Meta
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** L'app con il blocco schermo, e il tempo che passa solo quando lo dice la prova. */
class AppBloccata : ForestaApp() {
    val finto = BackendFinto().conFamiglia(BackendFinto.membro('G', "Giulia", Colore.petalo))
    val telefono = SbloccoFinto()
    val microfono = MicrofonoFinto()
    var ora = 0L
    var deposito = DepositoFinto("refresh")
    private fun nuove() = lazy {
        finto.segui(
            Dipendenze(
                finto.foresta(deposito), GoogleFinto(), BozzeFinte(), this, cifra = CifraFinta(), pianifica = {}, postino = PostinoFinto(),
                microfono = microfono, servizioRegistrazione = {}, registrazioneNascosta = { false }, pianificaListe = {}, sblocco = telefono, daAcceso = { ora },
            ),
        )
    }
    private var pigre = nuove()

    /** Il processo di prima non c'è più. */
    fun riavvia() {
        pigre = nuove()
    }
    override val dipendenze get() = pigre.value
}

/** F-SIC-01…04 nella schermata vera, con il suo ciclo di vita. */
@RunWith(RobolectricTestRunner::class)
@Config(application = AppBloccata::class, sdk = [35])
class BloccoSchermataTest {
    @get:Rule
    val compose = createEmptyComposeRule()
    private val app = RuntimeEnvironment.getApplication() as AppBloccata
    private val telefono get() = app.telefono
    private var schermata: ActivityScenario<MainActivity>? = null

    @After
    fun chiudi() {
        schermata?.close()
        app.finto.close()
    }

    private fun apri(intento: Intent = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_MAIN)) {
        schermata = ActivityScenario.launch(intento)
    }

    private fun quanti(cerca: SemanticsMatcher) = compose.onAllNodes(cerca).fetchSemanticsNodes(atLeastOneRootRequired = false).size
    private fun aspetta(cerca: SemanticsMatcher) = compose.waitUntil(LIMITE) {
        shadowOf(app.mainLooper).idle()
        quanti(cerca) > 0
    }
    private fun tocca(cerca: SemanticsMatcher) {
        val comando = cerca and hasClickAction() and isEnabled()
        aspetta(comando)
        val nodo = compose.onAllNodes(comando)[0]
        val _ = runCatching { nodo.performScrollTo() }
        nodo.performClick()
    }

    private val bloccata = hasText("Foresta è bloccata", substring = true)

    /** Nulla di ciò che sta in Foresta, in nessuna finestra. */
    private fun nullaSiVede() {
        aspetta(bloccata)
        compose.waitForIdle()
        listOf("Ema", "Giulia", "Casa nostra", "Bollette", "Saggio").forEach { assertEquals(it, 0, quanti(hasText(it, substring = true))) }
        assertEquals("finestre", 0, quanti(isDialog()))
    }

    private fun sblocca() {
        compose.waitUntil(LIMITE) {
            shadowOf(app.mainLooper).idle()
            telefono.richieste.isNotEmpty()
        }
        compose.runOnUiThread { telefono.rispondi() }
    }

    private fun dietroPer(millisecondi: Long) {
        schermata!!.moveToState(Lifecycle.State.CREATED)
        app.ora += millisecondi
        schermata!!.moveToState(Lifecycle.State.RESUMED)
    }

    private fun entra() {
        apri()
        sblocca()
        aspetta(hasText("Ciao, Ema"))
        telefono.richieste.clear()
    }

    @Test
    fun `F-SIC-01 all'apertura non si vede nulla finché non si sblocca`() {
        apri()
        compose.waitUntil(LIMITE) {
            shadowOf(app.mainLooper).idle()
            app.dipendenze.foresta.lettura.value.dati != null
        }
        nullaSiVede() // Anche con i dati già arrivati.
        assertEquals(1, telefono.richieste.size)
        compose.runOnUiThread { telefono.rispondi(EsitoSblocco.ANNULLATO) }
        nullaSiVede()
        tocca(hasText("Sblocca"))
        assertEquals(2, telefono.richieste.size)
        compose.runOnUiThread { telefono.rispondi() }
        aspetta(hasText("Ciao, Ema"))
        assertEquals(0, quanti(bloccata))
    }

    @Test
    fun `F-SIC-01 dopo troppi tentativi resta chiusa e offre il PIN`() {
        apri()
        aspetta(bloccata)
        assertEquals(0, quanti(hasText("Usa il PIN del telefono")))
        compose.runOnUiThread { telefono.rispondi(EsitoSblocco.TROPPI_TENTATIVI) }
        aspetta(hasText("Troppi tentativi", substring = true))
        nullaSiVede()
        tocca(hasText("Usa il PIN del telefono"))
        assertTrue(telefono.richieste.last().soloPin)
        compose.runOnUiThread { telefono.rispondi() }
        aspetta(hasText("Ciao, Ema"))
    }

    @Test
    fun `F-SIC-01 senza blocco schermo si apre subito, e Impostazioni lo dice`() {
        telefono.serve = false
        apri()
        aspetta(hasText("Ciao, Ema"))
        assertTrue(telefono.richieste.isEmpty())
        tocca(hasContentDescription("Impostazioni", substring = true))
        aspetta(hasText("Questo telefono non ha un blocco schermo", substring = true)) // Quello di Robolectric.
        tocca(hasText("Blocco con impronta o PIN", substring = true))
        assertEquals(android.provider.Settings.ACTION_SECURITY_SETTINGS, shadowOf(app).nextStartedActivity.action)
    }

    @Test
    fun `F-SIC-02 dopo cinque minuti si copre tutto prima di disegnare, e poi si torna dov'era`() {
        entra()
        app.dipendenze.verso.value = Verso.Aggiungi
        tocca(hasText("Scrivi nota"))
        aspetta(hasSetTextAction())
        compose.onAllNodes(hasSetTextAction())[0].performTextInput("Saggio inventato")
        dietroPer(Blocco.ATTESA - 1)
        aspetta(hasText("Saggio inventato"))
        assertTrue(telefono.richieste.isEmpty())
        dietroPer(Blocco.ATTESA)
        nullaSiVede()
        sblocca()
        aspetta(hasText("Saggio inventato"))
    }

    /** Il quadro che Android disegna appena si torna, prima che Compose sappia che è chiusa. */
    @Test
    fun `F-SIC-02 tornando non resta visibile nulla nemmeno per un quadro, finestre comprese`() {
        entra()
        tocca(hasContentDescription("Impostazioni", substring = true))
        tocca(hasText("Esci"))
        aspetta(isDialog())
        schermata!!.moveToState(Lifecycle.State.CREATED)
        app.ora += Blocco.ATTESA
        schermata!!.onActivity { attivita ->
            val radice = attivita.window.decorView
            val prima = WindowInspector.getGlobalWindowViews().filter { it !== radice }
            assertTrue("la finestra di conferma", prima.isNotEmpty())
            compose.mainClock.autoAdvance = false
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().callActivityOnStart(attivita)
            assertEquals(View.INVISIBLE, attivita.findViewById<View>(android.R.id.content).visibility)
            prima.forEach { assertEquals(View.INVISIBLE, it.visibility) }
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().callActivityOnStop(attivita)
            compose.mainClock.autoAdvance = true
        }
        schermata!!.moveToState(Lifecycle.State.RESUMED)
        nullaSiVede()
        schermata!!.onActivity { assertEquals(View.VISIBLE, it.findViewById<View>(android.R.id.content).visibility) }
        sblocca()
        aspetta(isDialog()) // La domanda di prima, com'era.
    }

    @Test
    fun `F-SIC-01 F-ESP-02 se la sessione finisce da bloccata si passa all'accesso senza scoprire nulla`() {
        val fuori = StatoSessione.Assente(scaduta = true)
        assertTrue("la schermata è ancora quella di prima", protetta(true, fuori, StatoRadice.Dentro("m")))
        assertTrue(protetta(true, StatoSessione.Aperta, StatoRadice.Avvio(Lettura())))
        assertFalse(protetta(true, fuori, StatoRadice.Fuori(true)))
        assertFalse(protetta(false, StatoSessione.Aperta, StatoRadice.Dentro("m")))
        apri()
        nullaSiVede()
        app.finto.eliminaAltrove()
        // Non si aspetta qui: una lettura della schermata può essere in corso su questo stesso thread.
        app.dipendenze.operazioni.ambito.launch(Dispatchers.IO) { app.dipendenze.foresta.aggiorna() }
        aspetta(hasText("La famiglia è stata eliminata", substring = true))
        assertEquals(0, quanti(bloccata))
    }

    @Test
    fun `F-SIC-01 girando il telefono da bloccata resta bloccata, da aperta resta aperta`() {
        apri()
        aspetta(bloccata)
        schermata!!.recreate()
        nullaSiVede()
        assertEquals("la richiesta davanti è ancora quella", 1, telefono.richieste.size)
        sblocca()
        aspetta(hasText("Ciao, Ema"))
        schermata!!.recreate()
        aspetta(hasText("Ciao, Ema"))
        assertEquals(1, telefono.richieste.size)
    }

    @Test
    fun `F-SIC-01 se Android ha chiuso il processo si sblocca di nuovo, e si torna alla schermata di prima`() {
        val intento = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
        val prima = Robolectric.buildActivity(MainActivity::class.java, intento).setup()
        sblocca()
        tocca(hasContentDescription("Impostazioni", substring = true))
        aspetta(hasText("La tua famiglia"))
        val salvato = Bundle()
        prima.pause().stop().saveInstanceState(salvato).destroy()
        telefono.richieste.clear()
        app.riavvia()
        val dopo = Robolectric.buildActivity(MainActivity::class.java, intento).create(salvato).start().restoreInstanceState(salvato).resume().visible()
        nullaSiVede()
        sblocca()
        aspetta(hasText("La tua famiglia"))
        dopo.pause().stop().destroy()
    }

    @Test
    fun `F-SIC-01 da una notifica si va al contenuto solo dopo lo sblocco`() {
        val intento = Verso.Notifica(BackendFinto.ulid('E'), Meta.Gruppo(BackendFinto.ulid('N'))).intento(app)
        apri(intento)
        nullaSiVede()
        assertTrue("aspetta lo sblocco", app.dipendenze.verso.value is Verso.Notifica)
        sblocca()
        compose.waitUntil(LIMITE) {
            shadowOf(app.mainLooper).idle()
            app.dipendenze.verso.value == null
        }
        assertEquals(0, quanti(bloccata))
    }

    @Test
    fun `F-SIC-01 uscire e rientrare chiede di nuovo lo sblocco`() {
        entra()
        runBlocking { app.dipendenze.foresta.esci(app.dipendenze.foresta.turno) }
        aspetta(hasText("Accedi con Google"))
        assertTrue("per accedere non serve", telefono.richieste.isEmpty())
        tocca(hasText("Accedi con Google"))
        nullaSiVede()
        sblocca()
        aspetta(hasText("Ciao, Ema"))
    }

    @Test
    fun `F-ACQ-06 bloccandosi la nota vocale continua, il segno resta, e da lì ci si torna`() {
        entra()
        shadowOf(app).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        compose.runOnUiThread { app.dipendenze.noteVocali.inizia() }
        app.microfono.passa(5_000)
        dietroPer(Blocco.ATTESA)
        nullaSiVede()
        app.microfono.passa(2_000)
        shadowOf(app.mainLooper).idle()
        assertEquals(7, app.dipendenze.noteVocali.nota.value!!.secondi)
        assertFalse("mai fermata", "pausa" in app.microfono.ultimo.fatto || "chiudi" in app.microfono.ultimo.fatto)
        tocca(hasText("Sto registrando", substring = true))
        nullaSiVede()
        sblocca()
        aspetta(hasText("Ti ascolto"))
        assertEquals(1, app.microfono.presi.size)
    }

    @Test
    fun `F-SIC-03 le app recenti non mostrano nulla`() {
        apri()
        schermata!!.onActivity { assertEquals("si può fotografare lo schermo", 0, it.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) }
    }

    @Test
    @Config(sdk = [32])
    fun `F-SIC-03 prima di Android 13 la finestra è sicura`() {
        assertEquals(32, Build.VERSION.SDK_INT)
        apri()
        schermata!!.onActivity { assertTrue(it.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) }
    }

    @Test
    fun `F-SIC-04 il pannello di Condividi si usa senza sblocco, e non dice nulla di ciò che c'è`() {
        val invio = Intent(app, CondividiActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Ricetta inventata")
        ActivityScenario.launch<CondividiActivity>(invio).use {
            tocca(hasText("Aggiungi la nota"))
            aspetta(hasText("Chiudi"))
            compose.waitForIdle()
            listOf("Ema", "Giulia", "Casa nostra", "Bollette").forEach { assertEquals(it, 0, quanti(hasText(it, substring = true))) }
            assertTrue(telefono.richieste.isEmpty())
            assertTrue("l'app resta chiusa", app.dipendenze.blocco.chiuso.value)
        }
    }
}
