package app.foresta.famiglia

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.WindowInsets
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import app.foresta.contratto.models.Area
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.Conteggi
import app.foresta.contratto.models.Invito
import app.foresta.contratto.models.InvitoRicevuto
import app.foresta.contratto.models.InvitoRicevutoMembriInner
import app.foresta.contratto.models.Membro
import app.foresta.contratto.models.NuovoMembro
import app.foresta.contratto.models.Ruolo
import app.foresta.dati.BriefingLetto
import app.foresta.dati.Dati
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Lettura
import app.foresta.famiglia.BackendFinto.Companion.membro
import app.foresta.famiglia.BackendFinto.Companion.ulid
import app.foresta.famiglia.accesso.Accesso
import app.foresta.famiglia.accesso.AccessoContenuto
import app.foresta.famiglia.accesso.Attesa
import app.foresta.famiglia.accesso.AttesaContenuto
import app.foresta.famiglia.accesso.CreaFamiglia
import app.foresta.famiglia.accesso.CreaFamigliaContenuto
import app.foresta.famiglia.accesso.InvitoContenuto
import app.foresta.famiglia.accesso.ModuloFamiglia
import app.foresta.famiglia.aree.AreaContenuto
import app.foresta.famiglia.aree.Aree
import app.foresta.famiglia.aree.AreeContenuto
import app.foresta.famiglia.comuni.DatiMancanti
import app.foresta.famiglia.comuni.Letto
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.comuni.giornoBreve
import app.foresta.famiglia.comuni.persona
import app.foresta.famiglia.comuni.scadenza
import app.foresta.famiglia.contenuti.StatoElenco
import app.foresta.famiglia.contenuti.causa
import app.foresta.famiglia.contenuti.nome
import app.foresta.famiglia.membri.CollegaContenuto
import app.foresta.famiglia.membri.InvitoMandato
import app.foresta.famiglia.membri.InvitoMandatoContenuto
import app.foresta.famiglia.membri.MembroContenuto
import app.foresta.famiglia.membri.ModuloMembro
import app.foresta.famiglia.membri.ModuloScheda
import app.foresta.famiglia.membri.NuovoMembroContenuto
import app.foresta.famiglia.nucleo.Home
import app.foresta.famiglia.nucleo.HomeContenuto
import app.foresta.famiglia.nucleo.Impostazioni
import app.foresta.famiglia.nucleo.ImpostazioniContenuto
import app.foresta.famiglia.nucleo.InSospeso
import app.foresta.famiglia.nucleo.VersoHome
import app.foresta.famiglia.proposte.VersoProposte
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config

/** Schermo stretto e molto alto: l'area toccabile si misura solo sui comandi visibili. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(qualifiers = "w${SchermateTest.LARGHEZZA}dp-h3000dp-mdpi")
class SchermateTest(private val scala: Float) {
    @get:Rule
    val compose = createComposeRule()

    private val fraSeiGiorni = OffsetDateTime.now(ZoneOffset.UTC).plusDays(6)
    private val fermo = StatoAzione()
    private val giulia = membro('G', "Giulia", Colore.petalo, soprannomi = listOf("Giuli"))
    private val sara = membro('S', "Sara", Colore.sole, Ruolo.membro)
    private val dati = BackendFinto().use { b ->
        b.conFamiglia(sara, giulia)
        val inviti = listOf(
            Invito(ulid('P'), "Paola", Colore.lilla, "paola@example.com", null, fraSeiGiorni),
            Invito(ulid('Q'), "Giulia", Colore.petalo, "giulia@example.com", giulia.id, fraSeiGiorni),
        )
        Dati(
            b.io,
            b.famiglia!!.copy(inviti = inviti),
            Conteggi(mapOf("area-casa" to 1), mapOf(giulia.id to 1), 0, 0, 0),
            Instant.parse("2026-12-24T09:00:00Z"),
        )
    }

    private fun mostra(schermata: @Composable () -> Unit) = compose.mostra(scala, schermata)
    private fun verifica(schermata: @Composable () -> Unit) = compose.verifica(scala, schermata)

    @Composable
    private fun Casa(stato: Letto<BriefingLetto> = Letto()) = HomeContenuto(
        Lettura(dati), stato, null, fermo, VersoHome({}, {}, {}, {}, {}, {}, VersoProposte({}, {}, null), {}, {}, {}), { _, _ -> }, {},
        LocalDate.of(2026, 12, 25),
    ) {}

    private fun scheda(m: Membro, chi: Dati = dati): @Composable () -> Unit = {
        MembroContenuto(
            m, chi, TextFieldState(m.nome), TextFieldState(), ModuloScheda(m.colore.persona, m.ruolo), fermo,
            {}, {}, {}, {}, {}, {}, {},
        )
    }

    @Test
    fun `Accesso`() = verifica { AccessoContenuto(StatoAzione(avviso = R.string.accesso_nessun_account), false) {} }

    @Test
    fun `Accesso dopo una sessione finita`() {
        mostra { AccessoContenuto(fermo, scaduta = true) {} }
        compose.onNodeWithText("La sessione è finita. Accedi di nuovo").assertIsDisplayed()
    }

    @Test
    fun `Accesso in corso non si può ripetere`() {
        mostra { AccessoContenuto(StatoAzione(inCorso = true), false) {} }
        compose.onNodeWithText("Sto accedendo…").assertIsNotEnabled()
    }

    @Test
    fun `F-NUC-11 Invito dice che cosa vedranno tutti`() {
        val invito = InvitoRicevuto(
            ulid('P'), "Casa nostra", "Ema",
            listOf(InvitoRicevutoMembriInner("Ema", Colore.bosco), InvitoRicevutoMembriInner("Sara", Colore.sole)),
            fraSeiGiorni,
        )
        verifica { InvitoContenuto(invito, "paola@example.com", fermo, {}, {}, {}) }
        compose.onNodeWithText("Solo le tue conversazioni con Foresta restano private.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Casa nostra: Ema, Sara").assertIsDisplayed()
    }

    @Test
    fun `Attesa`() = verifica { AttesaContenuto("paola@example.com", fermo, {}, {}) }

    @Test
    fun `CreaFamiglia`() = verifica {
        CreaFamigliaContenuto(
            TextFieldState(), TextFieldState(), ModuloFamiglia(erroreNome = R.string.errore_nome_vuoto), fermo,
            { }, { _, _ -> }, {}, {}, {},
        )
    }

    @Test
    fun `Home`() = verifica { Casa() }

    @Test
    fun `F-IMP-08 chi esce con dei file in coda lo sa prima`() {
        verifica { ImpostazioniContenuto(Lettura(dati), {}, {}, {}, {}, {}, {}, {}, inSospeso = InSospeso(file = 2, liste = 3)) }
        compose.onNodeWithText("Esci").performClick()
        compose.onNode(hasText("2 file", substring = true) and hasText("3 modifiche alle liste", substring = true)).assertExists()
        compose.onNode(hasText("nota vocale", substring = true)).assertDoesNotExist()
    }

    @Test
    fun `F-NUC-08 F-ACQ-06 chi esce con una nota non salvata sa dove resta, e chi la ritrova`() {
        verifica { ImpostazioniContenuto(Lettura(dati), {}, {}, {}, {}, {}, {}, {}, inSospeso = InSospeso(file = 1, daSalvare = 2, liste = 1)) }
        compose.onNodeWithText("Esci").performClick()
        listOf(
            "Per rientrare userai", "1 file non è ancora partito", "parte quando rientri", "2 note vocali o scansioni non sono salvate",
            "restano su questo telefono", "le ritrovi solo tu, rientrando in questa famiglia", "Dopo 30 giorni si eliminano", "1 modifica alle liste",
        ).forEach { compose.onNode(hasText(it, substring = true)).assertExists() }
        compose.fotografa("ImpostazioniEsci-$scala")
    }

    @Test
    fun `F-LIS-05 chi esce mentre delle modifiche non si aprono sa che andranno perse`() {
        verifica { ImpostazioniContenuto(Lettura(dati), {}, {}, {}, {}, {}, {}, {}, inSospeso = InSospeso(liste = 3, forseListe = true)) }
        compose.onNodeWithText("Esci").performClick()
        compose.onNode(hasText("Potrebbero esserci modifiche alle liste", substring = true)).assertExists()
        compose.onNode(hasText("3 modifiche", substring = true)).assertDoesNotExist()
    }

    @Test
    fun `F-LIS-05 F-NUC-08 lo sa anche chi toglie sé stesso, con ciò che resta sul telefono`() {
        val io = dati.copy(famiglia = dati.famiglia!!.let { f -> f.copy(membri = f.membri.map { if (it.haAccount) it.copy(ruolo = Ruolo.amministratore) else it }) })
        val me = io.mioMembro!!
        mostra {
            MembroContenuto(
                me, io, TextFieldState(me.nome), TextFieldState(), ModuloScheda(me.colore.persona, me.ruolo), fermo,
                {}, {}, {}, {}, {}, {}, {}, InSospeso(file = 2, liste = 3, forseListe = true),
            )
        }
        compose.onNodeWithText("Rimuovi dalla famiglia").performScrollTo().performClick()
        listOf("partono solo se torni in questa famiglia", "Potrebbero esserci modifiche alle liste").forEach { compose.onNode(hasText(it, substring = true)).assertExists() }
        compose.onNode(hasText("3 modifiche", substring = true)).assertDoesNotExist()
    }

    @Test
    fun `F-NUC-08 anche chi toglie sé stesso sa che cosa resta indietro`() {
        val io = dati.copy(famiglia = dati.famiglia!!.let { f -> f.copy(membri = f.membri.map { if (it.haAccount) it.copy(ruolo = Ruolo.amministratore) else it }) })
        val me = io.mioMembro!!
        mostra {
            MembroContenuto(
                me, io, TextFieldState(me.nome), TextFieldState(), ModuloScheda(me.colore.persona, me.ruolo), fermo,
                {}, {}, {}, {}, {}, {}, {}, InSospeso(file = 2, daSalvare = 1, liste = 3),
            )
        }
        compose.onNodeWithText("Rimuovi dalla famiglia").performScrollTo().performClick()
        listOf(
            "Uscirai subito", "2 file non sono ancora partiti", "partono solo se torni in questa famiglia", "1 nota vocale o scansione non è salvata",
            "la ritrovi solo tu, se torni in questa famiglia", "3 modifiche alle liste non sono ancora partite: se esci vanno perse",
        ).forEach { compose.onNode(hasText(it, substring = true)).assertExists() }
        compose.onNode(hasText("quando rientri", substring = true)).assertDoesNotExist()
        compose.fotografa("MembroEsci-$scala")
    }

    @Test
    fun `F-IMP-02 Impostazioni mostra lo stato di ognuno, una volta sola`() {
        verifica { ImpostazioniContenuto(Lettura(dati), {}, {}, {}, {}, {}, {}, {}) }
        listOf("Ema", "Sara", "Giulia", "Paola").forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        compose.onNodeWithText("Amministratore").assertIsDisplayed()
        compose.onNodeWithText("Usa l’app").assertIsDisplayed()
        assertEquals(2, compose.onAllNodes(hasText("Invito in attesa", substring = true)).fetchSemanticsNodes().size)
        compose.onNodeWithText("Esporta tutto").assertExists() // Solo per l'amministratore: vedi SchermateEsportaTest.
        compose.onNodeWithText("Attive").assertExists()
    }

    @Test
    fun `F-NOT-05 le notifiche si regolano nella pagina di Android`() {
        var aperte = 0
        verifica { ImpostazioniContenuto(Lettura(dati), {}, {}, {}, {}, {}, {}, {}, notificheAccese = false, apriNotifiche = { aperte++ }) }
        compose.onNodeWithText("Spente").assertExists()
        compose.onNodeWithText("Notifiche").performClick()
        assertEquals(1, aperte)
    }

    @Test
    fun `NuovoMembro con account`() = verifica { Nuovo(ModuloMembro(erroreEmail = R.string.errore_email)) }

    @Test
    fun `NuovoMembro senza account`() {
        verifica { Nuovo(ModuloMembro(usaApp = false)) }
        compose.onNodeWithText("Aggiungi alla famiglia").assertIsDisplayed()
        compose.onNodeWithText("Email Google").assertDoesNotExist()
    }

    @Composable
    private fun Nuovo(modulo: ModuloMembro) = NuovoMembroContenuto(
        TextFieldState(), TextFieldState(), TextFieldState(), modulo,
        StatoAzione(avviso = R.string.errore_gia_presente), {}, {}, {}, {},
    )

    @Test
    fun `Collega`() = verifica { CollegaContenuto("Giulia", TextFieldState(), ModuloMembro(), fermo, {}, {}) }

    @Test
    fun `F-IMP-06 InvitoMandato condivide un testo completo`() {
        var testo = ""
        verifica { InvitoMandatoContenuto(dati.famiglia!!.inviti[0], fermo, {}, { testo = it }, {}) }
        compose.onNodeWithText("Condividi l’invito").performClick()
        assertTrue(testo, "Paola" in testo && "paola@example.com" in testo)
    }

    @Test
    fun `F-IMP-05 Membro senza account chiede conferma con il numero dei contenuti`() {
        verifica(scheda(giulia))
        compose.onNodeWithText("Ruolo").assertDoesNotExist()
        compose.onNodeWithText("Rimuovi dalla famiglia").performClick()
        compose.onNodeWithText("1 contenuto e i suoi eventi perderanno l’etichetta, ma non si cancellano.").assertIsDisplayed()
    }

    @Test
    fun `F-NUC-12 Membro con account ha la scelta del ruolo`() {
        verifica(scheda(sara))
        compose.onNodeWithText("Gestisce membri, inviti e aree", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Collega un account Google").assertDoesNotExist()
    }

    @Test
    fun `F-NUC-09 l'unico amministratore non si toglie`() {
        verifica(scheda(dati.mioMembro!!))
        compose.onNodeWithText("Rimuovi dalla famiglia").assertDoesNotExist()
        compose.onNodeWithText("È l’unico amministratore", substring = true).assertIsDisplayed()
    }

    @Test
    fun `F-IMP-07 chi non è amministratore ha solo il proprio profilo`() {
        val diSara = dati.copy(io = dati.io.copy(membroId = sara.id, ruolo = Ruolo.membro))
        verifica(scheda(sara, diSara))
        listOf("Rimuovi dalla famiglia", "Ruolo").forEach { compose.onNodeWithText(it).assertDoesNotExist() }
    }

    @Test
    fun `Aree con archiviate`() {
        val famiglia = dati.famiglia!!
        val aree = famiglia.aree.map { if (it.nome == "Auto") it.copy(archiviata = true) else it }
        verifica { AreeContenuto(Lettura(dati.copy(famiglia = famiglia.copy(aree = aree))), null, fermo, {}, {}, {}, { _, _ -> }) }
        compose.onNodeWithText("Archiviate").assertIsDisplayed()
    }

    @Test
    fun `Area`() {
        val aree = dati.famiglia!!.aree
        verifica { AreaContenuto(aree[0], aree, TextFieldState("Casa"), null, fermo, {}, {}, {}, {}) }
        compose.onNodeWithText("1 di 6").assertIsDisplayed()
        compose.onNodeWithText("Sposta su").assertIsNotEnabled()
    }

    @Test
    fun `Area protetta non si archivia`() {
        val aree = dati.famiglia!!.aree
        verifica { AreaContenuto(aree.last(), aree, TextFieldState("Altro"), null, fermo, {}, {}, {}, {}) }
        listOf("Archivia l’area", "Sposta su").forEach { compose.onNodeWithText(it).assertDoesNotExist() }
    }

    @Test
    fun `avvio fallito lascia cambiare account`() {
        var cambiato = false
        verifica { Avvio(Lettura(errore = ErroreForesta.ReteAssente(IOException())), {}, { cambiato = true }) }
        compose.onNodeWithText("Usa un altro account").performClick()
        assertTrue(cambiato)
    }

    @Test
    fun `in orizzontale i comandi stanno lontani dalla fotocamera`() {
        val lato = 100
        val bordi = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(lato, 0, lato, 0)).build()
        var schermata by mutableStateOf(0)
        mostra {
            DeviceConfigurationOverride(DeviceConfigurationOverride.WindowInsets(bordi)) {
                when (schermata) {
                    0 -> ImpostazioniContenuto(Lettura(dati), {}, {}, {}, {}, {}, {}, {})
                    1 -> Casa()
                    else -> AttesaContenuto("paola@example.com", fermo, {}, {})
                }
            }
        }
        repeat(3) {
            schermata = it
            compose.waitForIdle()
            compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().forEach { nodo ->
                // Non boundsInRoot: di una riga da raggiungere scorrendo dà un rettangolo vuoto.
                val (sinistra, destra) = nodo.positionInRoot.x to nodo.positionInRoot.x + nodo.size.width
                assertTrue("schermata $it: da $sinistra a $destra", sinistra >= lato && destra > sinistra && destra <= LARGHEZZA - lato)
            }
        }
    }

    @Test
    fun `lettura fallita con causa e Riprova`() {
        var riprovato = false
        verifica { DatiMancanti(Lettura(errore = ErroreForesta.ReteAssente(IOException())), { riprovato = true }) }
        compose.onNodeWithText("Riprova").performClick()
        assertTrue(riprovato)
    }

    @Test
    fun `le scadenze si dicono come si parla`() {
        val oggi = LocalDate.of(2026, 12, 28)
        assertEquals("30", giornoBreve(LocalDate.of(2026, 12, 30), oggi))
        assertEquals("3 gennaio 2027", giornoBreve(LocalDate.of(2027, 1, 3), oggi))
        assertEquals("2 dicembre", giornoBreve(LocalDate.of(2026, 12, 2), LocalDate.of(2026, 11, 28)))
        val testi = mutableListOf<String>()
        mostra {
            testi.clear()
            listOf(0L, 1L, 2L).forEach {
                val giorno = oggi.plusDays(it).atTime(LocalTime.NOON).atZone(ZoneId.systemDefault()).toOffsetDateTime()
                testi += scadenza(giorno, oggi)
            }
        }
        compose.waitForIdle()
        assertEquals(listOf("oggi", "domani", "il 30"), testi)
    }

    companion object {
        const val LARGHEZZA = 360

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "scala {0}")
        fun scale() = listOf(1f, 2f)
    }
}
