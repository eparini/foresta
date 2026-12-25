package app.foresta.famiglia

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.ActivityManager.RecentTaskInfo
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.SemanticsMatcher
import androidx.lifecycle.SavedStateHandle
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import app.foresta.contratto.models.Origine
import app.foresta.famiglia.caricamento.CondividiActivity
import app.foresta.famiglia.caricamento.FabbricaLavori
import app.foresta.famiglia.caricamento.MotivoFerma
import app.foresta.famiglia.caricamento.chiediNotifiche
import app.foresta.famiglia.caricamento.notificheDaChiedere
import app.foresta.famiglia.nucleo.AggiungiModello
import app.foresta.famiglia.registrazione.Fase
import app.foresta.famiglia.registrazione.Interruzione
import app.foresta.famiglia.registrazione.NonRegistrata
import app.foresta.famiglia.registrazione.NotaInCorso
import app.foresta.famiglia.registrazione.NoteVocali
import app.foresta.famiglia.registrazione.ServizioRegistrazione
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAppTask
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** F-ACQ-06: la nota vocale, dal microfono alla coda. */
@RunWith(RobolectricTestRunner::class)
@Config(application = AppDiProva::class, sdk = [35], qualifiers = "w360dp-h1200dp")
class NoteVocaliTest {
    @get:Rule
    val compose = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as AppDiProva
    private val microfono get() = app.microfono
    private val note get() = app.dipendenze.noteVocali
    private val nota get() = note.nota.value!!
    private var schermo: ActivityController<MainActivity>? = null

    @Before
    fun prepara() {
        val configurazione = Configuration.Builder().setExecutor(SynchronousExecutor()).setWorkerFactory(FabbricaLavori { app.dipendenze }).build()
        WorkManagerTestInitHelper.initializeTestWorkManager(app, configurazione)
        entra()
    }

    @After
    fun chiudi() {
        schermo?.pause()?.stop()?.destroy()
        app.ferma()
        app.finto.close()
    }

    private fun entra() = runBlocking {
        app.dipendenze.foresta.avvia()
        app.dipendenze.foresta.aggiorna()
    }

    /** Il limite serve solo a non restare appesi: nessuna prova misura il tempo. */
    private fun finche(motivo: String, condizione: () -> Boolean) {
        val limite = System.nanoTime() + 30_000_000_000
        while (!condizione()) {
            gira()
            check(System.nanoTime() < limite) { "Non è successo: $motivo" }
            Thread.sleep(5)
        }
    }

    private fun gira() = shadowOf(app.mainLooper).idle()
    private fun passa(millisecondi: Long) {
        microfono.passa(millisecondi)
        gira()
    }

    private fun inizia(millisecondi: Long = 3_000) {
        gira()
        note.inizia()
        gira()
        passa(millisecondi)
    }

    private fun coda() = runBlocking { app.dipendenze.caricamenti.file.first() }
    private fun ferme() = runBlocking { app.dipendenze.scansioniFerme.mie.first() }
    private val cartella get() = File(app.noBackupFilesDir, "scansioni")
    private fun file() = cartella.list().orEmpty().map { it.split('.', limit = 4).last() }

    @Test
    fun `F-ACQ-06 si registra, e salvando segue la coda con la sua origine`() {
        inizia(62_000)
        assertEquals(NotaInCorso(Fase.ASCOLTA, 62_000, listOf(0.5f)), nota)
        assertEquals(listOf(NOME), file())
        assertTrue(note.salva())
        assertEquals(listOf("chiudi"), microfono.ultimo.fatto)
        assertNull(note.nota.value)
        finche("in coda") { coda().size == 1 && file().isEmpty() }
        app.rete = true
        runBlocking { app.dipendenze.caricamenti.carica() }
        val arrivato = app.finto.contenuti.tutti.single()
        assertEquals(Origine.registrazione, arrivato.origine)
        assertEquals(MicrofonoFinto.VOCE, String(app.finto.caricamenti.archivio.values.single().byte))
        assertEquals(NOME to "audio/ogg", coda().single().run { nome to mime })
    }

    @Test
    fun `F-ACQ-06 F-CHA-07 F-LIS-03 chi detta mette in pausa la nota, che non perde nulla`() {
        val _ = app.dipendenze.voce.richiesta()
        assertNull("senza una nota non succede nulla", note.nota.value)
        inizia(5_000)
        val _ = app.dipendenze.voce.disponibile()
        assertEquals("chiedere se si può dettare non la ferma", Fase.ASCOLTA, nota.fase)
        val _ = app.dipendenze.voce.richiesta()
        passa(8_000)
        assertEquals(NotaInCorso(Fase.PAUSA, 5_000, listOf(0.5f), interruzione = Interruzione.DETTATURA), nota)
        assertEquals("il microfono è libero", listOf("pausa"), microfono.ultimo.fatto)
        note.riprendi()
        passa(2_000)
        assertEquals(Fase.ASCOLTA to 7_000L, nota.run { fase to durata })
        note.pausa()
        val _ = app.dipendenze.voce.richiesta()
        assertNull("l'aveva messa in pausa la persona", nota.interruzione)
        assertTrue(note.salva())
        finche("in coda") { coda().size == 1 && file().isEmpty() }
    }

    @Test
    fun `F-ACQ-06 la pausa non conta nel tempo`() {
        inizia(5_000)
        note.pausa()
        passa(60_000)
        assertEquals(NotaInCorso(Fase.PAUSA, 5_000, listOf(0.5f)), nota)
        note.pausa()
        note.riprendi()
        note.riprendi() // Un secondo tocco non fa nulla.
        passa(2_000)
        assertEquals(Fase.ASCOLTA to 7_000L, nota.fase to nota.durata)
        assertEquals(listOf("pausa", "riprendi"), microfono.ultimo.fatto)
        repeat(40) { passa(100) }
        assertEquals(NoteVocali.BARRE, nota.livelli.size)
    }

    @Test
    fun `F-ACQ-06 buttata via non resta nulla`() {
        inizia()
        note.inizia() // Ce n'è già una.
        assertEquals(1, microfono.presi.size)
        note.butta()
        finche("eliminata") { file().isEmpty() }
        assertNull(note.nota.value)
        assertEquals(listOf("chiudi"), microfono.ultimo.fatto)
        assertEquals(0, coda().size)
    }

    @Test
    fun `F-ACQ-06 una telefonata mette in pausa e non perde nulla`() {
        inizia(5_000)
        microfono.zitto = true
        passa(100) // Può essere solo un passaggio.
        microfono.zitto = false
        passa(1_000)
        microfono.zitto = true
        passa(400)
        assertEquals(Fase.ASCOLTA, nota.fase)
        passa(500)
        assertEquals(Fase.PAUSA to Interruzione.MICROFONO_OCCUPATO, nota.fase to nota.interruzione)
        microfono.zitto = false
        passa(60_000) // Finita la telefonata non si riaccende da solo.
        assertEquals(Fase.PAUSA, nota.fase)
        note.riprendi()
        assertEquals(NotaInCorso(Fase.ASCOLTA, 7_000, nota.livelli), nota)
        assertTrue(note.salva())
        finche("in coda") { coda().size == 1 }
    }

    @Test
    fun `F-ACQ-06 si avvisa prima dei sessanta minuti, e poi si ferma tenendo tutto`() {
        inizia(NoteVocali.AVVISO - 1)
        assertNull(nota.restano)
        passa(1)
        assertEquals(5, nota.restano)
        passa(NoteVocali.LIMITE - NoteVocali.AVVISO - 60_000)
        assertEquals(1, nota.restano)
        passa(59_999)
        assertEquals(Fase.ASCOLTA, nota.fase)
        passa(1)
        assertEquals(NotaInCorso(Fase.FINITA, NoteVocali.LIMITE, nota.livelli, Interruzione.LIMITE), nota)
        assertEquals(listOf("chiudi"), microfono.ultimo.fatto)
        note.riprendi()
        assertEquals(Fase.FINITA, nota.fase)
        assertTrue(note.salva())
        assertEquals(1, microfono.ultimo.fatto.size)
        finche("in coda") { coda().size == 1 }
    }

    @Test
    fun `F-ACQ-06 un guasto o lo spazio finito fermano, ma ciò che c'era si salva`() {
        inizia()
        microfono.sente = false // Dopo un guasto la chiusura lancia.
        microfono.ultimo.guasto()
        gira()
        assertEquals(Fase.FINITA to Interruzione.GUASTO, nota.fase to nota.interruzione)
        assertTrue(note.salva())
        finche("in coda") { coda().size == 1 }
        microfono.sente = true
        inizia()
        note.pausa()
        microfono.spazio = 1
        passa(100)
        assertEquals(NotaInCorso(Fase.FINITA, 3_000, nota.livelli, Interruzione.SPAZIO), nota)
        note.butta()
        finche("eliminata") { file().isEmpty() }
    }

    @Test
    fun `F-ACQ-06 se un comando al microfono non riesce la nota finisce, e si salva`() {
        fun rompi(comando: () -> Unit) {
            inizia()
            comando()
            gira()
            assertEquals(NotaInCorso(Fase.FINITA, 3_000, nota.livelli, Interruzione.GUASTO), nota)
            assertEquals("chiudi", microfono.ultimo.fatto.last())
            passa(1_000)
            assertEquals(Fase.FINITA, nota.fase)
            microfono.rotto = false
            assertTrue(note.salva())
        }
        rompi {
            microfono.rotto = true
            note.pausa()
        }
        rompi {
            note.pausa()
            microfono.rotto = true
            note.riprendi()
        }
        rompi {
            microfono.rotto = true
            passa(0)
        }
        finche("in coda") { coda().size == 3 }
    }

    @Test
    fun `F-ACQ-06 in un'altra app senza notifica si mette in pausa e non riparte da sola`() {
        inizia()
        app.nascosta = true
        passa(1_000)
        app.nascosta = false // Si è solo girato il telefono.
        passa(1_000)
        app.nascosta = true
        passa(1_000)
        assertEquals(Fase.ASCOLTA, nota.fase)
        passa(1_000)
        assertEquals(Fase.PAUSA to Interruzione.NASCOSTA, nota.fase to nota.interruzione)
        assertEquals(listOf("pausa"), microfono.ultimo.fatto)
        app.nascosta = false
        passa(5_000)
        assertEquals(Fase.PAUSA, nota.fase)
        note.riprendi()
        passa(1_000)
        assertEquals(Fase.ASCOLTA to null, nota.fase to nota.interruzione)
    }

    @Test
    fun `F-ACQ-06 tolta l'app dalle recenti il microfono si spegne e la nota aspetta`() = toltaDalleRecenti(soloPannello = false)

    @Test
    fun `F-ACQ-06 vale anche per l'app aperta dal pannello di Condividi`() = toltaDalleRecenti(soloPannello = true)

    private fun toltaDalleRecenti(soloPannello: Boolean) {
        inizia()
        val servizio = Robolectric.buildService(ServizioRegistrazione::class.java).create().startCommand(0, 1)
        gira()
        assertFalse(shadowOf(servizio.get()).isStoppedBySelf)
        val attivita = app.getSystemService(ActivityManager::class.java)
        fun restano(vararg schermate: Class<out Activity>) = shadowOf(attivita).setAppTasks(
            schermate.map { schermata ->
                ShadowAppTask.newInstance().also { shadowOf(it).setTaskInfo(RecentTaskInfo().apply { baseIntent = Intent(app, schermata) }) }
            },
        )
        // Android toglie il pannello di Condividi, che tra le recenti non sta: l'app è ancora lì.
        restano(MainActivity::class.java)
        servizio.get().onTaskRemoved(Intent(app, CondividiActivity::class.java))
        gira()
        assertEquals(Fase.ASCOLTA, nota.fase)
        if (soloPannello) restano() // L'app era stata aperta da lì.
        servizio.get().onTaskRemoved(Intent(app, if (soloPannello) CondividiActivity::class.java else MainActivity::class.java))
        gira()
        assertEquals("chiudi", microfono.ultimo.fatto.last())
        assertNull(note.nota.value)
        assertTrue(shadowOf(servizio.get()).run { isStoppedBySelf && isForegroundStopped })
        assertEquals(NOME, ferme().single().nome)
        servizio.destroy()
    }

    @Test
    fun `F-NUC-08 si contano la nota in corso e quelle rimaste`() {
        fun daSalvare() = runBlocking { note.daSalvare.first() }
        assertEquals(0, daSalvare())
        inizia()
        assertEquals(1, daSalvare())
        note.lascia()
        assertEquals(1, daSalvare())
        inizia()
        note.pausa()
        assertEquals(2, daSalvare())
    }

    @Test
    fun `F-ACQ-06 se non si puo cominciare si dice perche, e non resta un file`() {
        gira()
        microfono.apribile = false
        note.inizia()
        assertEquals(NonRegistrata.MICROFONO, note.errore.value)
        finche("pulita") { file().isEmpty() }
        microfono.apribile = true
        microfono.spazio = 1
        note.inizia()
        assertEquals(NonRegistrata.SPAZIO, note.errore.value)
        microfono.spazio = Long.MAX_VALUE
        cartella.deleteRecursively()
        cartella.writeText("al posto della cartella")
        note.inizia()
        assertEquals(NonRegistrata.SPAZIO, note.errore.value)
        cartella.delete()
        note.inizia()
        assertNull(note.errore.value)
        microfono.sente = false
        assertFalse(note.salva())
        assertEquals(NonRegistrata.VUOTA, note.errore.value)
        finche("pulita") { file().isEmpty() }
        assertEquals(0, coda().size)
    }

    @Test
    fun `F-ACQ-15 se Android chiude l'app la nota si ritrova, e si salva o si butta`() {
        inizia()
        app.riavvia()
        entra()
        finche("ritrovata") { ferme().size == 1 }
        assertNull(note.nota.value)
        val ferma = ferme().single()
        assertEquals(Triple(NOME, MotivoFerma.INTERROTTA, true), Triple(ferma.nome, ferma.motivo, ferma.vocale))
        note.salvaFerma(ferma)
        note.salvaFerma(ferma)
        finche("in coda") { coda().size == 1 && file().isEmpty() }
        inizia()
        app.riavvia()
        entra()
        finche("ritrovata") { ferme().size == 1 }
        note.buttaFerma(ferme().single())
        finche("buttata") { ferme().isEmpty() && file().isEmpty() }
        assertEquals(1, coda().size)
    }

    @Test
    fun `mentre si registra la nota non è tra quelle rimaste`() {
        inizia()
        runBlocking { app.dipendenze.scansioniFerme.controlla() } // Come quando si torna nell'app.
        assertEquals(0, ferme().size)
        note.salva()
        finche("in coda") { coda().size == 1 && file().isEmpty() }
        assertEquals(0, ferme().size)
    }

    @Test
    fun `una nota ritrovata ma vuota si dice`() {
        inizia()
        microfono.ultimo.file.writeText("")
        app.riavvia()
        entra()
        finche("ritrovata") { ferme().size == 1 }
        note.salvaFerma(ferme().single())
        finche("detto") { note.errore.value == NonRegistrata.VUOTA && file().isEmpty() }
    }

    @Test
    fun `F-NUC-08 chi esce mentre registra spegne il microfono, e la ritrova solo chi parlava`() {
        inizia()
        val io = app.finto.io
        val foresta = app.dipendenze.foresta
        runBlocking { foresta.esci(foresta.turno) }
        finche("ferma") { note.nota.value == null }
        assertEquals("chiudi", microfono.ultimo.fatto.last())
        fun rientra(chi: String) = runBlocking {
            app.finto.io = io.copy(utenteId = chi)
            foresta.accedi("token-inventato")
            foresta.aggiorna()
        }
        rientra(BackendFinto.ulid('V'))
        gira()
        assertEquals(0, ferme().size + coda().size)
        assertEquals(listOf(NOME), file())
        runBlocking { foresta.esci(foresta.turno) }
        rientra(io.utenteId)
        finche("ritrovata") { ferme().size == 1 }
    }

    @Test
    fun `una nota senza spazio per la coda resta, e Aggiungi la mostra`() {
        inizia()
        val coda = File(app.noBackupFilesDir, "caricamenti").apply { deleteRecursively() }
        coda.writeText("al posto della cartella")
        assertTrue(note.salva())
        val modello = AggiungiModello(app.dipendenze, SavedStateHandle())
        finche("ferma") { modello.stato.value.ferme.size == 1 }
        assertEquals(MotivoFerma.SPAZIO, modello.stato.value.ferme.single().motivo)
        coda.delete()
        modello.riprovaScansione(modello.stato.value.ferme.single())
        finche("in coda") { modello.stato.value.let { it.file.size == 1 && it.ferme.isEmpty() } }
        assertEquals(NOME, coda().single().nome)
    }

    private fun avvisi() = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications
        .map { it.extras.getString(Notification.EXTRA_TITLE) to it.extras.getString(Notification.EXTRA_TEXT) }

    @Test
    fun `F-ACQ-06 il servizio in primo piano segue la nota e finisce con lei`() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        inizia()
        val intento = shadowOf(app).nextStartedService
        assertEquals(ServizioRegistrazione::class.java.name, intento.component!!.className)
        val servizio = Robolectric.buildService(ServizioRegistrazione::class.java, intento).create().startCommand(0, 1)
        val ombra = shadowOf(servizio.get())
        gira()
        assertEquals(ServizioRegistrazione.NOTIFICA, ombra.lastForegroundNotificationId)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE, servizio.get().foregroundServiceType)
        // Niente nome della nota: si legge anche a schermo bloccato (F-NOT-04).
        assertEquals(listOf<Pair<String?, String?>>("Sto registrando una nota vocale" to "Tocca per tornarci"), avvisi())
        note.pausa()
        gira()
        assertEquals("Nota vocale in pausa", avvisi().single().first)
        note.riprendi()
        passa(NoteVocali.AVVISO)
        assertEquals("Restano meno di 5 minuti", avvisi().single().second)
        assertFalse(ombra.isStoppedBySelf)
        note.salva()
        gira()
        assertTrue(ombra.isStoppedBySelf && ombra.isForegroundStopped)
        servizio.destroy()
    }

    @Test
    fun `se la nota e gia finita il servizio parte lo stesso e si ferma`() {
        val servizio = Robolectric.buildService(ServizioRegistrazione::class.java).create().startCommand(0, 1)
        gira()
        assertEquals(ServizioRegistrazione.NOTIFICA, shadowOf(servizio.get()).lastForegroundNotificationId)
        assertTrue(shadowOf(servizio.get()).isStoppedBySelf)
        servizio.destroy()
    }

    private fun apri(azione: String, notifiche: Boolean = true): ActivityController<MainActivity> {
        if (notifiche) shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        return Robolectric.buildActivity(MainActivity::class.java, Intent(azione)).setup().also { schermo = it }
    }

    private fun quanti(cerca: SemanticsMatcher) = compose.onAllNodes(cerca).fetchSemanticsNodes().size
    private fun aspetta(cerca: SemanticsMatcher) = finche("sullo schermo ${cerca.description}") { quanti(cerca) > 0 }
    private fun tocca(cerca: SemanticsMatcher) {
        aspetta(cerca and hasClickAction() and isEnabled())
        compose.onNode(cerca and hasClickAction()).performClick()
    }

    @Test
    fun `F-ACQ-06 il permesso si chiede la prima volta, e se è negato per sempre si va alle impostazioni`() {
        val attivita = apri(Verso.AZIONE_AGGIUNGI).get()
        tocca(hasText("Registra"))
        aspetta(hasContentDescription("Comincia a registrare"))
        finche("richiesta") { shadowOf(attivita).lastRequestedPermission?.requestedPermissions?.toList() == listOf(Manifest.permission.RECORD_AUDIO) }
        fun rispondi(si: Boolean) = shadowOf(attivita).lastRequestedPermission.let {
            if (si) shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
            // Senza, Android annullerebbe la richiesta dopo: crede ancora aperta questa.
            ReflectionHelpers.setField(Activity::class.java, attivita, "mHasCurrentPermissionsRequest", false)
            attivita.onRequestPermissionsResult(it.requestCode, it.requestedPermissions, intArrayOf(if (si) 0 else -1))
        }
        shadowOf(app.packageManager).setShouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO, true)
        rispondi(false)
        aspetta(hasText("mi serve il microfono", substring = true))
        assertEquals(0, quanti(hasText("Apri le impostazioni")))
        shadowOf(app.packageManager).setShouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO, false)
        tocca(hasContentDescription("Comincia a registrare"))
        rispondi(false)
        tocca(hasText("Apri le impostazioni"))
        assertEquals("package:${app.packageName}", shadowOf(app).nextStartedActivity.dataString)
        assertEquals(0, microfono.presi.size)
        tocca(hasContentDescription("Comincia a registrare"))
        rispondi(true)
        aspetta(hasText("Ti ascolto"))
        assertEquals(1, microfono.presi.size)
    }

    private fun senzaNotifiche(): MainActivity {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val attivita = apri(Verso.AZIONE_AGGIUNGI, notifiche = false).get()
        tocca(hasText("Registra"))
        aspetta(hasText("una notifica ti ricorda che il microfono è acceso", substring = true))
        assertEquals(0, microfono.presi.size)
        return attivita
    }

    @Test
    fun `F-ACQ-06 le notifiche si chiedono prima della prima registrazione, e chi le nega registra lo stesso`() {
        app.chiediNotifiche() // Già chieste per gli avvisi: qui servono ad altro.
        val attivita = senzaNotifiche()
        tocca(hasText("Continua"))
        finche("richiesta") { shadowOf(attivita).lastRequestedPermission?.requestedPermissions?.toList() == listOf(Manifest.permission.POST_NOTIFICATIONS) }
        assertEquals("non ancora", 0, microfono.presi.size)
        val richiesta = shadowOf(attivita).lastRequestedPermission
        attivita.onRequestPermissionsResult(richiesta.requestCode, richiesta.requestedPermissions, intArrayOf(-1))
        aspetta(hasText("Ti ascolto"))
        note.butta()
        tocca(hasContentDescription("Comincia a registrare"))
        aspetta(hasText("Ti ascolto"))
        assertEquals("si chiede una volta", 2, microfono.presi.size)
    }

    @Test
    fun `F-ACQ-06 chi non vuole le notifiche ora registra subito`() {
        senzaNotifiche()
        tocca(hasText("Non ora"))
        aspetta(hasText("Ti ascolto"))
        assertFalse(app.notificheDaChiedere())
    }

    @Test
    fun `F-ACQ-06 si comincia da soli una volta sola, anche se Android ricrea la schermata`() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        apri(Verso.AZIONE_AGGIUNGI)
        tocca(hasText("Registra"))
        aspetta(hasText("Ti ascolto"))
        note.butta() // Come dopo la chiusura dell'app: la schermata c'è, la nota no.
        aspetta(hasText("Tocca e parla"))
        schermo!!.recreate()
        aspetta(hasText("Tocca e parla"))
        assertEquals(1, microfono.presi.size)
    }

    @Test
    fun `F-ACQ-06 dalla notifica il microfono non si accende da solo`() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        apri(Verso.AZIONE_REGISTRA)
        aspetta(hasText("Tocca e parla"))
        assertEquals(0, microfono.presi.size)
    }

    private companion object {
        const val NOME = "Nota vocale 2026-12-24 10.00.ogg"
    }
}
