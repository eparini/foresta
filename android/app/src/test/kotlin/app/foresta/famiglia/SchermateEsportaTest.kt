package app.foresta.famiglia

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.Esportazione
import app.foresta.contratto.models.Ruolo
import app.foresta.contratto.models.StatoEsportazione
import app.foresta.dati.Dati
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Lettura
import app.foresta.famiglia.accesso.AccessoContenuto
import app.foresta.famiglia.blocco.BloccataContenuto
import app.foresta.famiglia.blocco.EsitoSblocco
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.nucleo.AzioniEsporta
import app.foresta.famiglia.nucleo.EsportaContenuto
import app.foresta.famiglia.nucleo.ImpostazioniContenuto
import app.foresta.famiglia.nucleo.InSospeso
import app.foresta.famiglia.nucleo.StatoEsporta
import java.io.IOException
import java.time.Instant
import java.time.OffsetDateTime
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config

/** F-ESP-01, F-ESP-02, F-IMP-08: ciò che si vede, a 1.0 e a 2.0. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h2000dp-mdpi")
class SchermateEsportaTest(private val scala: Float) {
    @get:Rule
    val compose = createComposeRule()

    private val dati = BackendFinto().use { b ->
        b.conFamiglia(BackendFinto.membro('S', "Sara", Colore.sole, Ruolo.membro))
        Dati(b.io, b.famiglia!!, null, Instant.parse("2026-12-24T09:00:00Z"))
    }

    private fun esportazione(stato: StatoEsportazione, mancanti: Int? = null) = Esportazione(
        BackendFinto.ulid('X'), stato, OffsetDateTime.now().minusHours(1), OffsetDateTime.now().plusDays(1), 734_003_200, mancanti,
    )

    private var toccati = mutableListOf<String>()
    private val azioni = AzioniEsporta({ toccati += "prepara" }, { toccati += "salva" }, { toccati += "condividi" }, { toccati += "riprova" })

    private fun mostra(nome: String, stato: StatoEsporta, azione: StatoAzione = StatoAzione()) {
        compose.verifica(scala) { EsportaContenuto(stato.copy(lettaAlle = Instant.now()), azione, {}, azioni) }
        compose.fotografa("Esporta$nome-$scala")
    }
    private fun tocca(testo: String) = compose.onNodeWithText(testo).performClick()
    private fun cE(testo: String) = compose.onNode(hasText(testo, substring = true)).assertExists()
    private fun nonCE(testo: String) = compose.onNode(hasText(testo, substring = true)).assertDoesNotExist()

    @Test
    fun `F-ESP-01 prima dice che cosa c'è e che cosa no`() {
        mostra("Prima", StatoEsporta())
        listOf("cartelle per area", "Restano fuori il cestino", "non è protetto").forEach(::cE)
        tocca("Prepara il file")
        assertEquals(listOf("prepara"), toccati)
    }

    @Test
    fun `F-ESP-01 in preparazione non si chiede di nuovo`() {
        mostra("Attesa", StatoEsporta(esportazione(StatoEsportazione.in_preparazione)))
        cE("Lo sto preparando")
        listOf("Prepara", "Scarica").forEach(::nonCE)
    }

    @Test
    fun `F-ESP-01 pronta, con i file che mancano`() {
        mostra("Pronta", StatoEsporta(esportazione(StatoEsportazione.pronta, 2)))
        listOf("700,0 MB", "Scade domani", "2 file non si sono potuti leggere", "non è protetto").forEach(::cE)
        tocca("Scarica")
        tocca("Condividi")
        assertEquals(listOf("salva", "condividi"), toccati)
    }

    @Test
    fun `F-ESP-01 senza file mancanti non se ne parla`() {
        mostra("ProntaIntera", StatoEsporta(esportazione(StatoEsportazione.pronta, 0), salvata = true))
        nonCE("leggere e manca")
        nonCE("0 file")
        cE("salvato dove hai scelto")
    }

    @Test
    fun `F-ESP-01 mentre scarica i comandi sono spenti`() {
        mostra("Scarica", StatoEsporta(esportazione(StatoEsportazione.pronta), scaricati = 367_001_600), StatoAzione(inCorso = true))
        cE("350,0 di 700,0 MB")
        cE("Resta in questa schermata")
        compose.onNodeWithText("Scarica").assertIsNotEnabled()
        compose.onNodeWithText("Condividi").assertIsNotEnabled()
    }

    @Test
    fun `F-ESP-01 errore`() {
        mostra("Errore", StatoEsporta(esportazione(StatoEsportazione.errore)), StatoAzione(avviso = R.string.errore_troppe_richieste))
        cE("Non sono riuscito")
        tocca("Prepara di nuovo")
        assertEquals(listOf("prepara"), toccati)
    }

    @Test
    fun `F-ESP-01 scaduta`() {
        mostra("Scaduta", StatoEsporta(esportazione(StatoEsportazione.scaduta)))
        cE("è scaduto")
        nonCE("Scarica")
        tocca("Prepara di nuovo")
        assertEquals(listOf("prepara"), toccati)
    }

    @Test
    fun `F-ESP-01 se non si sa ancora se ce n'è una non si propone di prepararla`() {
        compose.verifica(scala) { EsportaContenuto(StatoEsporta(errore = ErroreForesta.ReteAssente(IOException())), StatoAzione(), {}, azioni) }
        nonCE("Prepara")
        tocca("Riprova")
        assertEquals(listOf("riprova"), toccati)
    }

    private fun impostazioni(chi: Dati = dati, azione: StatoAzione = StatoAzione(), inSospeso: InSospeso = InSospeso()) = compose.verifica(scala) {
        ImpostazioniContenuto(
            Lettura(chi), {}, {}, {}, {}, {}, {}, {}, inSospeso, protetto = false, apriEsporta = { toccati += "esporta" },
            azione = azione, eliminaFamiglia = { toccati += it },
        )
    }

    @Test
    fun `F-ESP-01 F-ESP-02 F-IMP-08 chi non è amministratore non le vede`() {
        impostazioni(dati.copy(io = dati.io.copy(ruolo = Ruolo.membro)))
        nonCE("Esporta tutto")
        nonCE("Elimina la famiglia")
    }

    @Test
    fun `F-ESP-02 prima un avviso, poi il nome da scrivere`() {
        impostazioni(inSospeso = InSospeso(file = 1))
        compose.fotografa("ImpostazioniAmministratore-$scala")
        tocca("Esporta tutto")
        assertEquals(listOf("esporta"), toccati)
        toccati.clear()
        tocca("Elimina la famiglia")
        listOf("Vuoi eliminare Casa nostra?", "Tutti perdono subito l’accesso", "non si può annullare", "entro 30 giorni", "prima usa Esporta tutto", "non è ancora partito")
            .forEach(::cE)
        compose.fotografa("EliminaAvviso-$scala")
        tocca("Continua")
        assertEquals("l'avviso da solo non basta", emptyList<String>(), toccati)
        val conferma = compose.onNodeWithText("Elimina per sempre")
        conferma.assertIsNotEnabled()
        compose.fotografa("EliminaNome-$scala")
        val campo = compose.onNode(hasSetTextAction())
        campo.performTextInput("Casa")
        conferma.assertIsNotEnabled()
        campo.performTextReplacement("  casa NOSTRA ")
        conferma.assertIsEnabled().performClick()
        assertEquals(listOf("casa NOSTRA"), toccati)
        nonCE("Scrivi il nome")
    }

    @Test
    fun `F-ESP-02 si può sempre tornare indietro, e ricominciando il nome va riscritto`() {
        impostazioni()
        tocca("Elimina la famiglia")
        nonCE("non è ancora partito")
        tocca("Annulla")
        nonCE("Vuoi eliminare")
        tocca("Elimina la famiglia")
        tocca("Continua")
        compose.onNode(hasSetTextAction()).performTextInput("Casa nostra")
        tocca("Annulla")
        tocca("Elimina la famiglia")
        tocca("Continua")
        compose.onNodeWithText("Elimina per sempre").assertIsNotEnabled()
        assertEquals(emptyList<String>(), toccati)
    }

    @Test
    fun `F-ESP-02 mentre elimina non si ripete`() {
        impostazioni(azione = StatoAzione(inCorso = true))
        compose.onNodeWithText("La sto eliminando…").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun `F-ESP-02 l'accesso dice che la famiglia non c'è più`() {
        compose.verifica(scala) { AccessoContenuto(StatoAzione(), scaduta = false, famigliaEliminata = true) {} }
        cE("La famiglia è stata eliminata")
        compose.fotografa("AccessoEliminata-$scala")
    }

    @Test
    fun `F-SIC-01 bloccata, dopo un errore`() {
        compose.verifica(scala) { BloccataContenuto(EsitoSblocco.TROPPI_TENTATIVI, null, {}, {}, {}) }
        compose.fotografa("Bloccata-$scala")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "scala {0}")
        fun scale() = listOf(1f, 2f)
    }
}
