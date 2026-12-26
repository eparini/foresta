package app.foresta.famiglia

import android.app.Application
import android.hardware.biometrics.BiometricPrompt
import app.foresta.famiglia.blocco.Blocco
import app.foresta.famiglia.blocco.EsitoSblocco
import app.foresta.famiglia.blocco.esitoDi
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** F-SIC-01, F-SIC-02: quando serve sbloccare, e quando no. */
class BloccoTest {
    private var ora = 50_000L
    private val telefono = SbloccoFinto()
    private val blocco = Blocco(telefono) { ora }
    private val chiuso get() = blocco.chiuso.value

    private fun apriESblocca() {
        blocco.davanti()
        blocco.proponi()
        telefono.rispondi()
        assertFalse(chiuso)
    }

    /** @return ciò che risponde [Blocco.davanti]. */
    private fun dietroPer(millisecondi: Long): Boolean {
        blocco.dietro()
        ora += millisecondi
        return blocco.davanti()
    }

    @Test
    fun `F-SIC-01 all'apertura si chiede una volta sola`() {
        assertTrue(chiuso)
        assertFalse("era già chiuso: non c'è nulla da coprire", blocco.davanti())
        blocco.proponi()
        blocco.proponi()
        assertEquals(1, telefono.richieste.size)
        assertFalse(telefono.richieste.single().soloPin)
        telefono.rispondi()
        assertFalse(chiuso)
    }

    @Test
    fun `F-SIC-01 chi rinuncia resta fuori, e la richiesta non torna da sola finché non riapre`() {
        blocco.davanti()
        blocco.proponi()
        telefono.rispondi(EsitoSblocco.ANNULLATO)
        blocco.proponi()
        assertTrue(chiuso)
        assertNull("non è un errore", blocco.errore.value)
        assertEquals(1, telefono.richieste.size)
        dietroPer(1_000)
        blocco.proponi()
        assertEquals(2, telefono.richieste.size)
    }

    @Test
    fun `F-SIC-01 troppi tentativi o un guasto non aprono, e si puo riprovare o usare il PIN`() {
        listOf(EsitoSblocco.TROPPI_TENTATIVI, EsitoSblocco.NON_RIUSCITO).forEach { esito ->
            blocco.davanti()
            blocco.sblocca()
            telefono.rispondi(esito)
            assertTrue("$esito", chiuso)
            assertEquals(esito, blocco.errore.value)
            blocco.sblocca()
            assertFalse(telefono.richieste.last().soloPin)
            telefono.rispondi(esito)
            assertTrue("$esito", chiuso)
            blocco.sblocca(soloPin = true)
            assertTrue(telefono.richieste.last().soloPin)
            telefono.rispondi()
            assertFalse("$esito", chiuso)
            assertNull(blocco.errore.value)
            blocco.chiudi()
        }
    }

    @Test
    fun `F-SIC-01 solo rinunciare non è un errore, e nessun errore di Android apre`() {
        val annullati = listOf(BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, BiometricPrompt.BIOMETRIC_ERROR_CANCELED)
        val troppi = listOf(BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT, BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT_PERMANENT)
        (0..30).forEach {
            val atteso = when (it) {
                in annullati -> EsitoSblocco.ANNULLATO
                in troppi -> EsitoSblocco.TROPPI_TENTATIVI
                else -> EsitoSblocco.NON_RIUSCITO // Anche sensore occupato o assente, e telefono senza PIN.
            }
            assertEquals("$it", atteso, esitoDi(it))
        }
    }

    @Test
    fun `F-SIC-01 senza blocco schermo si apre senza chiedere`() {
        telefono.serve = false
        blocco.davanti()
        assertFalse(chiuso)
        assertFalse(dietroPer(Blocco.ATTESA))
        assertFalse(chiuso)
        assertTrue(telefono.richieste.isEmpty())
    }

    @Test
    fun `F-SIC-01 chi accede senza blocco schermo entra, anche se l'app era già aperta`() {
        telefono.serve = false
        blocco.davanti()
        blocco.chiudi() // Come uscendo.
        assertTrue(chiuso)
        blocco.proponi()
        assertFalse(chiuso)
    }

    @Test
    fun `F-SIC-01 il blocco schermo tolto mentre l'app è dietro`() {
        blocco.davanti()
        telefono.serve = false
        dietroPer(1_000)
        assertFalse("era chiusa, e non c'è più nulla da chiedere", chiuso)
        blocco.chiudi()
        telefono.serve = true
        apriESblocca()
        telefono.serve = false
        assertFalse(dietroPer(Blocco.ATTESA))
        assertFalse(chiuso)
    }

    @Test
    fun `F-SIC-01 il blocco schermo messo mentre l'app è dietro vale come se ci fosse sempre stato`() {
        telefono.serve = false
        blocco.davanti()
        telefono.serve = true
        assertFalse(dietroPer(Blocco.ATTESA - 1))
        assertFalse(chiuso)
        assertTrue(dietroPer(Blocco.ATTESA))
        assertTrue(chiuso)
    }

    @Test
    fun `F-SIC-01 il blocco schermo tolto con la richiesta davanti`() {
        blocco.davanti()
        blocco.proponi()
        telefono.rispondi(EsitoSblocco.NON_RIUSCITO)
        assertTrue(chiuso)
        telefono.serve = false
        blocco.sblocca()
        assertFalse(chiuso)
    }

    @Test
    fun `F-SIC-02 dopo cinque minuti dietro si chiude, prima no`() {
        assertEquals(5 * 60_000L, Blocco.ATTESA)
        apriESblocca()
        assertFalse(dietroPer(Blocco.ATTESA - 1))
        assertFalse("il conto riparte ogni volta", dietroPer(Blocco.ATTESA - 1))
        assertFalse(chiuso)
        assertTrue(dietroPer(Blocco.ATTESA))
        assertTrue(chiuso)
        blocco.proponi()
        assertEquals(2, telefono.richieste.size)
    }

    @Test
    fun `F-SIC-02 con l'app davanti non si chiude mai, nemmeno girando il telefono`() {
        apriESblocca()
        ora += 10 * Blocco.ATTESA
        assertFalse(blocco.davanti()) // La schermata nuova prima che finisca la vecchia.
        blocco.dietro()
        ora += 10 * Blocco.ATTESA
        assertFalse(dietroPer(0))
        assertFalse(chiuso)
    }

    @Test
    fun `F-SIC-01 chi esce lascia chiuso, e uno sblocco chiesto prima non vale per chi entra dopo`() {
        blocco.davanti()
        blocco.sblocca()
        val prima = telefono.richieste.single()
        blocco.chiudi()
        assertTrue(prima.ritirata)
        prima.rispondi(EsitoSblocco.RIUSCITO)
        assertTrue(chiuso)
        blocco.proponi()
        assertEquals(2, telefono.richieste.size)
    }

    @Test
    fun `F-ACQ-10 sbloccare dal pannello apre anche l'app, per cinque minuti`() {
        var fatto = 0
        blocco.sblocca { fatto++ }
        assertEquals(0, fatto)
        telefono.rispondi(EsitoSblocco.TROPPI_TENTATIVI)
        assertEquals(0, fatto)
        blocco.sblocca { fatto++ }
        telefono.rispondi()
        assertEquals(1, fatto)
        assertFalse(chiuso)
        ora += Blocco.ATTESA
        assertTrue(blocco.davanti())
    }

    @Test
    fun `F-ACQ-10 l'app rimasta dietro da un'ora si apre subito dopo lo sblocco dal pannello`() {
        apriESblocca()
        blocco.dietro()
        ora += 60 * 60_000
        blocco.sblocca()
        telefono.rispondi()
        ora += 1_000
        assertFalse(blocco.davanti())
        assertFalse(chiuso)
    }
}

/** F-SIC-02: l'orologio che usa l'app, e non quello delle altre prove. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class OrologioDelBloccoTest {
    private val backend = BackendFinto()

    @After
    fun chiudi() = backend.close()

    /** Qui il tempo da quando il telefono è acceso avanza da solo, senza l'ora: come se qualcuno l'avesse riportata indietro. */
    @Test
    fun `F-SIC-02 i cinque minuti si contano da quando il telefono è acceso, non dall'ora`() {
        val telefono = SbloccoFinto()
        val app = RuntimeEnvironment.getApplication()
        val blocco = backend.segui(
            Dipendenze(backend.foresta(DepositoFinto("refresh")), GoogleFinto(), BozzeFinte(), app, pianifica = {}, postino = PostinoFinto(), pianificaListe = {}, sblocco = telefono),
        ).blocco
        blocco.davanti()
        blocco.proponi()
        telefono.rispondi()
        blocco.dietro()
        shadowOf(app.mainLooper).idleFor(Duration.ofMillis(Blocco.ATTESA - 60_000))
        assertFalse(blocco.davanti())
        blocco.dietro()
        shadowOf(app.mainLooper).idleFor(Duration.ofMillis(Blocco.ATTESA))
        assertTrue(blocco.davanti())
        assertTrue(blocco.chiuso.value)
    }
}
