package app.foresta.famiglia

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ActivityScenario
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.work.Configuration
import androidx.work.ForegroundInfo
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import app.foresta.contratto.models.Origine
import app.foresta.contratto.models.StatoContenuto
import app.foresta.dati.Fermo
import app.foresta.dati.FileInCarico
import app.foresta.dati.FormatoFile
import app.foresta.dati.StatoCaricamento
import app.foresta.dati.StatoCoda
import app.foresta.dati.nuovoUlid
import app.foresta.famiglia.caricamento.AvvisoCoda
import app.foresta.famiglia.caricamento.ChiudiPersi
import app.foresta.famiglia.caricamento.CondividiActivity
import app.foresta.famiglia.caricamento.CondividiModello
import app.foresta.famiglia.caricamento.FabbricaLavori
import app.foresta.famiglia.caricamento.LAVORO_CARICAMENTI
import app.foresta.famiglia.caricamento.LavoroCaricamenti
import app.foresta.famiglia.caricamento.Notifiche
import app.foresta.famiglia.caricamento.RiprovaCaricamenti
import app.foresta.famiglia.caricamento.aggiungiDa
import app.foresta.famiglia.caricamento.avvisoDi
import app.foresta.famiglia.caricamento.ricevuto
import app.foresta.famiglia.caricamento.sorgente
import app.foresta.famiglia.nucleo.AggiungiModello
import java.io.File
import java.io.IOException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import app.foresta.famiglia.caricamento.PAUSA_MASSIMA
import app.foresta.dati.Sorgente
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** L'app, con il server finto al posto di quello vero. */
class AppDiProva : Application(), ConDipendenze {
    val finto = BackendFinto().conFamiglia()
    var deposito = DepositoFinto("refresh")
    override lateinit var dipendenze: Dipendenze
    override fun onCreate() {
        super.onCreate()
        dipendenze = nuove()
    }
    val cifra = CifraFinta()
    val postino = PostinoFinto()
    val microfono = MicrofonoFinto()

    /** Chi registra usa un'altra app, e la notifica non si vede. */
    var nascosta = false
    lateinit var scanner: ScannerFinto
    var orologio: Clock = Clock.fixed(Instant.parse("2026-12-24T10:00:00Z"), ZoneOffset.UTC)
    private fun nuove(): Dipendenze {
        scanner = ScannerFinto(this) { orologio }
        val foresta = finto.foresta(deposito)
        return finto.segui(Dipendenze(foresta, GoogleFinto(), BozzeFinte(), this, { rete }, cifra, scanner = scanner, orologioLocale = { orologio }, postino = postino, microfono = microfono, registrazioneNascosta = { nascosta }))
    }
    /** Quella che vede il telefono. */
    @Volatile
    var rete = false

    fun ferma() {
        val lavoro = dipendenze.operazioni.ambito.coroutineContext.job.apply { cancel() }
        while (!lavoro.isCompleted) { // Si chiude sul thread principale, che è questo.
            shadowOf(mainLooper).idle()
            Thread.sleep(1)
        }
    }

    /** Il processo di prima non c'è più, con tutto ciò che stava facendo. */
    fun riavvia() {
        ferma()
        dipendenze = nuove()
    }
}

/** L'app di origine. */
class AltraApp : ContentProvider() {
    override fun onCreate() = true
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?) = when (uri.lastPathSegment) {
        "ostile" -> throw IllegalStateException("inventato")
        "muta" -> null.also { muta.await() }
        else -> MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf(nomi[uri.lastPathSegment] ?: uri.lastPathSegment)) }
    }
    override fun getType(uri: Uri) = tipi[uri.lastPathSegment]
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val dati = file[uri.lastPathSegment] ?: throw java.io.FileNotFoundException()
        val copia = File.createTempFile("altra", null, context!!.cacheDir).apply { writeText(dati) }
        return ParcelFileDescriptor.open(copia, ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0

    companion object {
        const val DOVE = "com.example.altra"
        val file = mutableMapOf<String, String>()
        val nomi = mutableMapOf<String, String>()
        val tipi = mutableMapOf<String, String>()
        @Volatile
        var muta = CountDownLatch(0)
        fun indirizzo(id: String): Uri = Uri.parse("content://$DOVE/$id")
    }
}

/** F-ACQ-01, F-ACQ-10, F-ACQ-11, F-ACQ-12, F-ACQ-13, F-ACQ-15. */
@RunWith(RobolectricTestRunner::class)
@Config(application = AppDiProva::class)
class CondividiTest {
    @get:Rule
    val compose = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as AppDiProva
    private val finto get() = app.finto
    private var pannello: ActivityScenario<CondividiActivity>? = null

    @Before
    fun prepara() {
        AltraApp.file.clear()
        AltraApp.nomi.clear()
        AltraApp.tipi.clear()
        AltraApp.file += mapOf("Circolare gita.pdf" to "%PDF-1.7 gita", "Ricetta.jpg" to "\u0001foto inventata")
        AltraApp.tipi += mapOf("Circolare gita.pdf" to "application/pdf", "Ricetta.jpg" to "image/jpeg")
        val info = ProviderInfo().apply {
            authority = AltraApp.DOVE
            packageName = "com.example.altra"
        }
        Robolectric.buildContentProvider(AltraApp::class.java).create(info)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val configurazione = Configuration.Builder().setExecutor(SynchronousExecutor()).setWorkerFactory(FabbricaLavori { app.dipendenze }).build()
        WorkManagerTestInitHelper.initializeTestWorkManager(app, configurazione)
        // La persona è già entrata: la sessione e il nucleo sono nel deposito.
        runBlocking {
            app.dipendenze.foresta.avvia()
            app.dipendenze.foresta.aggiorna()
        }
    }

    @After
    fun chiudi() {
        pannello?.close()
        app.ferma() // Se no le sue notifiche arriverebbero nella prova dopo.
        finto.close()
    }

    private fun invio(vararg id: String) = Intent(app, CondividiActivity::class.java).setType("*/*").apply {
        if (id.size == 1) {
            setAction(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, AltraApp.indirizzo(id[0]))
        } else {
            setAction(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(id.map(AltraApp::indirizzo)))
        }
    }

    private fun condividi(intento: Intent) {
        pannello = ActivityScenario.launch(intento)
    }

    private fun quanti(cerca: SemanticsMatcher) = compose.onAllNodes(cerca).fetchSemanticsNodes(atLeastOneRootRequired = false).size
    /** Il limite serve solo a non restare appesi: nessuna prova misura il tempo. */
    private fun finche(motivo: String, condizione: () -> Boolean) {
        val limite = System.nanoTime() + 30_000_000_000
        while (!condizione()) {
            shadowOf(app.mainLooper).idle()
            check(System.nanoTime() < limite) { "Non è successo: $motivo" }
            Thread.sleep(5)
        }
    }
    private fun aspetta(testo: String) = finche(testo) { quanti(hasText(testo, substring = true)) > 0 }
    private fun tocca(testo: String) {
        val pulsante = hasText(testo) and hasClickAction() and isEnabled()
        finche(testo) { quanti(pulsante) > 0 }
        compose.onNode(pulsante).performClick()
    }

    /** Robolectric non distrugge da solo un'activity che si è chiusa. */
    private fun chiuso(): Boolean {
        val scena = pannello!!
        if (scena.state == Lifecycle.State.DESTROYED) return true
        var finisce = false
        scena.onActivity { finisce = it.isFinishing }
        if (finisce) scena.close()
        return finisce
    }
    private fun chiudiPannello() {
        tocca("Chiudi")
        finche("chiusura") { chiuso() }
    }

    /** Torna la rete: WorkManager di prova non la guarda da solo. */
    private fun reteCeLavora() {
        app.rete = true
        val lavori = WorkManager.getInstance(app)
        fun pronto() = lavori.getWorkInfosForUniqueWork(LAVORO_CARICAMENTI).get().singleOrNull { it.state == WorkInfo.State.ENQUEUED }
        finche("lavoro in attesa") { pronto() != null }
        // Quando si impara chi è dentro la coda pianifica da sola, anche tardi: un altro lavoro può prendere il posto di questo.
        finche("lavoro partito") {
            val lavoro = pronto()?.takeIf { it.runAttemptCount == 0 } ?: return@finche true
            WorkManagerTestInitHelper.getTestDriver(app)!!.setAllConstraintsMet(lavoro.id)
            false
        }
    }

    /** Il lavoro di WorkManager, con noi al posto di Android quando chiede il primo piano. */
    private fun lavora(primoPiano: (ForegroundInfo) -> Unit) = app.dipendenze.operazioni.ambito.async(Dispatchers.Default) {
        TestListenableWorkerBuilder<LavoroCaricamenti>(app).setWorkerFactory(FabbricaLavori { app.dipendenze })
            .setForegroundUpdater { _, _, info ->
                CallbackToFutureAdapter.getFuture { esito ->
                    try {
                        primoPiano(info)
                        esito.set(null)
                    } catch (e: IllegalStateException) {
                        esito.setException(e)
                    }
                    "primo piano"
                }
            }.build().doWork()
    }

    private fun identificativi() = app.getSystemService(NotificationManager::class.java).activeNotifications.map { it.id }
    private fun aggiungiEChiudi(vararg id: String) {
        condividi(invio(*id))
        tocca("Aggiungi ${id.size} file")
        aspetta("Puoi chiudere")
        chiudiPannello()
    }

    private fun coda() = runBlocking { app.dipendenze.caricamenti.file.first() }
    private fun copie() = File(app.noBackupFilesDir, "caricamenti").fileDentro()
    private fun notifiche() = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications
    private fun titoli() = notifiche().map { it.extras.getString(Notification.EXTRA_TITLE) }

    @Test
    fun `F-ACQ-11 anteprima, avanzamento e conferma, poi si chiude da solo`() {
        condividi(invio("Circolare gita.pdf", "Ricetta.jpg"))
        aspetta("Persona e area le riconosco io.")
        compose.fotografa("B-Condividi1")
        assertEquals(4, copie().size) // Già al sicuro, prima di rispondere.
        assertEquals(0, finto.contenuti.tutti.size)
        AltraApp.file.clear() // Il permesso è finito, o il file non c'è più.
        tocca("Aggiungi 2 file")
        aspetta("Puoi chiudere")
        compose.fotografa("B-Condividi2")
        reteCeLavora()
        aspetta("Aggiunti 2 file")
        compose.fotografa("B-Condividi3")
        assertEquals(emptyList<File>(), copie())
        assertEquals(setOf(StatoContenuto.in_elaborazione), finto.contenuti.tutti.map { it.stato }.toSet())
        assertEquals(setOf(Origine.condivisione), finto.contenuti.tutti.map { it.origine }.toSet())
        assertFalse(chiuso())
        compose.mainClock.advanceTimeBy(3_100)
        shadowOf(app.mainLooper).idleFor(3_100, TimeUnit.MILLISECONDS)
        finche("chiusura") { chiuso() }
    }

    @Test
    fun `F-ACQ-11 con TalkBack il pannello resta`() {
        val accessibilita = app.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
        shadowOf(accessibilita).setTouchExplorationEnabled(true)
        condividi(invio("Ricetta.jpg"))
        tocca("Aggiungi 1 file")
        aspetta("Puoi chiudere")
        reteCeLavora()
        aspetta("Aggiunto 1 file")
        compose.mainClock.advanceTimeBy(10_000)
        shadowOf(app.mainLooper).idleFor(10, TimeUnit.SECONDS)
        assertFalse(chiuso())
        chiudiPannello()
    }

    @Test
    fun `F-ACQ-15 chi annulla non lascia nulla`() {
        condividi(invio("Ricetta.jpg"))
        tocca("Annulla")
        finche("chiusura") { chiuso() && copie().isEmpty() }
        assertEquals(0, coda().size)
    }

    private fun modello(salvato: SavedStateHandle) = CondividiModello(app.dipendenze, salvato, app.ricevuto(invio("Ricetta.jpg")), "image/jpeg")

    /** Quello che Android conserva quando chiude l'app: le copie dei valori, non gli oggetti. */
    private fun SavedStateHandle.dopoLaMorte(senza: String? = null) =
        SavedStateHandle(keys().filter { it != senza }.associateWith { get<Any>(it) })

    @Test
    fun `F-ACQ-15 l'app uccisa col pannello aperto ritrova le copie, non l'app di origine`() {
        val prima = SavedStateHandle()
        val primo = modello(prima)
        finche("copia") { !primo.stato.value.preparo && primo.stato.value.file.size == 1 }
        AltraApp.file.clear()
        app.riavvia()
        val secondo = modello(prima.dopoLaMorte())
        finche("ritrovata") { !secondo.stato.value.preparo && secondo.stato.value.file.size == 1 }
        assertEquals(emptyList<Any>(), secondo.stato.value.rifiutati)
        secondo.aggiungi()
        finche("conferma") { secondo.stato.value.confermato }
        assertEquals(StatoCaricamento.IN_ATTESA, coda().single().stato)
    }

    @Test
    fun `F-ACQ-15 uccisa a meta copia ricomincia, senza doppioni`() {
        val prima = SavedStateHandle()
        val primo = modello(prima)
        finche("copia") { !primo.stato.value.preparo }
        app.riavvia()
        val secondo = modello(prima.dopoLaMorte(senza = "copiato"))
        finche("ritrovata") { !secondo.stato.value.preparo && secondo.stato.value.file.size == 1 }
        assertEquals(2, copie().size)
    }

    @Test
    fun `F-ACQ-15 uccisa appena dopo la conferma non chiede e non aggiunge di nuovo`() {
        val prima = SavedStateHandle()
        val primo = modello(prima)
        finche("copia") { !primo.stato.value.preparo && primo.stato.value.file.size == 1 }
        primo.aggiungi()
        finche("conferma") { primo.stato.value.confermato }
        app.riavvia()
        val secondo = modello(prima.dopoLaMorte(senza = "confermato"))
        finche("confermato") { secondo.stato.value.confermato && !secondo.stato.value.preparo }
        secondo.chiuso() // Non è una rinuncia.
        shadowOf(app.mainLooper).idle()
        assertEquals(StatoCaricamento.IN_ATTESA, coda().single().stato)
    }

    @Test
    fun `F-ACQ-12 F-ACQ-13 chiuso il pannello lo dice una notifica, senza nomi`() {
        condividi(invio("Circolare gita.pdf", "Ricetta.jpg"))
        tocca("Aggiungi 2 file")
        aspetta("Puoi chiudere")
        assertEquals(emptyList<String>(), titoli())
        chiudiPannello()
        finche("notifica") { titoli() == listOf("In attesa della rete") }
        finche("tutti e due") {
            notifiche().single().extras.getString(Notification.EXTRA_TEXT) == "2 file partono appena torna la connessione"
        }
        assertFalse(notifiche().any { "Ricetta" in it.extras.toString() || "gita" in it.extras.toString() })
        app.riavvia() // E il processo finisce.
        reteCeLavora()
        finche("arrivati") { finto.caricamenti.accettati.size == 2 }
        finche("notifica tolta") { titoli().isEmpty() }
    }

    @Test
    fun `F-ACQ-13 se un file fallisce si puo riprovare dalla notifica`() {
        finto.guasti += List(5) { 503 }
        condividi(invio("Ricetta.jpg"))
        tocca("Aggiungi 1 file")
        aspetta("Puoi chiudere")
        chiudiPannello()
        repeat(5) { runBlocking { app.dipendenze.caricamenti.carica() } }
        finche("notifica") { titoli() == listOf("1 file non caricato") }
        val riprova = notifiche().single().actions.single()
        assertEquals("Riprova", riprova.title)
        assertEquals(RiprovaCaricamenti::class.java.name, shadowOf(riprova.actionIntent).savedIntent.component!!.className)
        runBlocking { app.dipendenze.riprovaCaricamenti() }
        assertEquals(StatoCaricamento.IN_ATTESA, coda().single().stato)
        reteCeLavora()
        finche("arrivato") { finto.caricamenti.accettati.size == 1 }
    }

    @Test
    fun `F-ACQ-15 i file persi si dicono anche con una notifica, che scartata non torna`() {
        aggiungiEChiudi("Ricetta.jpg")
        app.ferma()
        app.cifra.chiave = 2 // La chiave di prima non c'è più.
        app.riavvia()
        finche("notifica") { titoli() == listOf("Alcuni file in attesa sono andati persi") }
        val notifica = notifiche().single()
        assertFalse("Ricetta" in notifica.extras.toString())
        val modello = AggiungiModello(app.dipendenze, SavedStateHandle())
        finche("in Aggiungi") { modello.stato.value.mancanti.persi }
        assertEquals(ChiudiPersi::class.java.name, shadowOf(notifica.deleteIntent).savedIntent.component!!.className)
        app.sendBroadcast(Intent(app, ChiudiPersi::class.java))
        finche("notifica tolta") { titoli().isEmpty() && !modello.stato.value.mancanti.persi }
        app.riavvia()
        assertEquals(0, coda().size)
        assertFalse(app.dipendenze.caricamenti.mancanti.value.persi)
    }

    @Test
    fun `F-ACQ-15 una nota che il telefono non riesce a proteggere non si dice senza spazio`() {
        app.cifra.guasta = true
        condividi(Intent(app, CondividiActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Testo inventato"))
        aspetta("Il telefono non riesce a proteggere il file")
    }

    /** La pausa tra due tentativi cresce anche se Android chiude e risveglia l'app; una persona non l'aspetta. */
    @Test
    fun `F-ACQ-08 il lavoro si sostituisce solo se l'app e davanti`() {
        aggiungiEChiudi("Ricetta.jpg")
        fun lavoro() = WorkManager.getInstance(app).getWorkInfosForUniqueWork(LAVORO_CARICAMENTI).get().single { !it.state.isFinished }.id
        val prima = lavoro()
        app.riavvia()
        val coda = app.dipendenze.caricamenti
        runBlocking { app.dipendenze.foresta.avvia() }
        repeat(3) {
            shadowOf(app.mainLooper).idle()
            runBlocking { coda.riprendi(persona = false) }
        }
        assertEquals(prima, lavoro())
        runBlocking { coda.riprendi(persona = true) }
        assertNotEquals(prima, lavoro())
        val aperta = lavoro()
        // Entrare di nuovo con l'app davanti fa ripartire subito.
        app.dipendenze.notifiche.appDavanti()
        runBlocking { app.dipendenze.foresta.esci(app.dipendenze.foresta.turno) }
        shadowOf(app.mainLooper).idle() // Chi osserva la sessione vede l'uscita.
        runBlocking {
            app.dipendenze.foresta.accedi("token-inventato")
            app.dipendenze.foresta.aggiorna()
        }
        finche("ripartito") { lavoro() != aperta }
    }

    @Test
    fun `F-ACQ-10 un doppione si dice, e si puo aggiungere comunque`() {
        condividi(invio("Ricetta.jpg"))
        tocca("Aggiungi 1 file")
        aspetta("Puoi chiudere")
        reteCeLavora()
        aspetta("Aggiunto 1 file")
        pannello!!.close()
        condividi(invio("Ricetta.jpg"))
        tocca("Aggiungi 1 file")
        aspetta("Puoi chiudere")
        reteCeLavora()
        aspetta("C’è già in Foresta")
        compose.fotografa("B-Doppione")
        assertEquals(0, quanti(hasText("Aggiungi 1 file")))
        tocca("Aggiungi comunque")
        reteCeLavora()
        aspetta("Aggiunto 1 file")
        assertEquals(2, finto.contenuti.tutti.size)
    }

    @Test
    fun `F-ACQ-10 aprire quello esistente chiede lo sblocco`() {
        val guardia = app.getSystemService(android.app.KeyguardManager::class.java)
        condividi(invio("Ricetta.jpg"))
        tocca("Aggiungi 1 file")
        aspetta("Puoi chiudere")
        reteCeLavora()
        aspetta("Aggiunto 1 file")
        pannello!!.close()
        shadowOf(guardia).setIsDeviceSecure(true)
        condividi(invio("Ricetta.jpg"))
        tocca("Aggiungi 1 file")
        aspetta("Puoi chiudere")
        reteCeLavora()
        tocca("Apri quello esistente")
        shadowOf(app.mainLooper).idle()
        assertNull("senza sblocco non si apre nulla", app.dipendenze.verso.value)
        assertNull(shadowOf(app).peekNextStartedActivity())
        shadowOf(guardia).setIsDeviceSecure(false)
        tocca("Apri quello esistente")
        finche("apertura") { app.dipendenze.verso.value != null }
        assertEquals(finto.contenuti.tutti.single().id, (app.dipendenze.verso.value as Verso.Contenuto).id)
        assertEquals(MainActivity::class.java.name, shadowOf(app).nextStartedActivity.component!!.className)
    }

    /** Se si ricreasse, la risposta di uno sblocco in corso arriverebbe a un pannello che non c'è più. */
    @Test
    fun `F-ACQ-10 girare il telefono non ricrea il pannello`() {
        val giro = Robolectric.buildActivity(CondividiActivity::class.java, invio("Ricetta.jpg")).setup()
        val prima = giro.get()
        giro.configurationChange(android.content.res.Configuration(app.resources.configuration).apply {
            orientation = android.content.res.Configuration.ORIENTATION_LANDSCAPE
            screenWidthDp = 914
            screenHeightDp = 411
            smallestScreenWidthDp = 410
        })
        assertSame(prima, giro.get())
        giro.pause().stop().destroy()
    }

    @Test
    fun `F-ACQ-01 un testo condiviso diventa una nota`() {
        condividi(Intent(app, CondividiActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Riunione giovedì"))
        tocca("Aggiungi la nota")
        aspetta("Puoi chiudere")
        reteCeLavora()
        aspetta("Nota aggiunta")
        assertEquals("Riunione giovedì", finto.contenuti.tutti.single().testo)
    }

    @Test
    fun `senza nessuno dentro non si copia nulla`() {
        app.deposito = DepositoFinto(null)
        app.riavvia()
        condividi(invio("Ricetta.jpg"))
        aspetta("Prima entra in Foresta")
        assertEquals(emptyList<File>(), copie())
        tocca("Apri Foresta")
        assertEquals(MainActivity::class.java.name, shadowOf(app).nextStartedActivity.component!!.className)
    }

    @Test
    fun `senza rete ma con la sessione aperta si aggiunge lo stesso`() {
        finto.offline = true
        app.riavvia()
        condividi(invio("Ricetta.jpg"))
        tocca("Aggiungi 1 file")
        aspetta("Puoi chiudere")
        assertEquals(1, coda().size)
    }

    @Test
    fun `chi esce col pannello aperto non lascia file a chi entra`() {
        condividi(invio("Ricetta.jpg"))
        aspetta("Aggiungi 1 file")
        val foresta = app.dipendenze.foresta
        runBlocking { foresta.esci(foresta.turno) }
        finto.io = finto.io.copy(utenteId = BackendFinto.ulid('V'))
        runBlocking {
            foresta.accedi("token-inventato")
            foresta.aggiorna()
        }
        finche("sparito") { quanti(hasText("Ricetta.jpg")) == 0 }
        assertEquals(0, coda().size)
        assertEquals(0, finto.contenuti.tutti.size)
    }

    @Test
    fun `F-ACQ-02 F-ACQ-03 si dice che cosa non si legge e che cosa non si prende`() {
        AltraApp.file += mapOf("Modello.odt" to "testo", "Vuoto.pdf" to "", "Vocale.opus" to "OggS")
        condividi(invio("Modello.odt", "Vuoto.pdf", "Vocale.opus", "Sparito.pdf"))
        aspetta("Aggiungi 2 file")
        assertEquals(1, quanti(hasText("Lo conservo, ma non ne leggo il testo", substring = true)))
        aspetta("Il file è vuoto")
        aspetta("Non riesco a leggerlo dall’altra app")
        compose.fotografa("B-CondividiMisto")
    }

    @Test
    fun `F-ACQ-03 al massimo trenta file`() {
        val nomi = List(FormatoFile.FILE_MASSIMI + 3) { "File $it.txt" }
        AltraApp.file += nomi.associateWith { "testo $it" }
        condividi(invio(*nomi.toTypedArray()))
        tocca("Aggiungi 30 file")
        assertTrue(coda().size <= 30)
    }

    @Test
    fun `gli indirizzi che puntano a Foresta, o a un file, non si aprono`() {
        fun presi(vararg indirizzi: String) =
            app.ricevuto(Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(indirizzi.map(Uri::parse)))).file
        val suo = "content://${AltraApp.DOVE}/x"
        assertEquals(
            listOf(Uri.parse(suo)),
            presi(
                "file:///data/data/${app.packageName}/shared_prefs/sessione.xml",
                "content://${app.packageName}.file/aperti/x",
                "content://0@${app.packageName}.file/aperti/x",
                "content://${app.packageName}.androidx-startup/x",
                "android.resource://${app.packageName}/1",
                "https://example.com/x",
                "content:///x",
                suo,
                suo,
            ),
        )
    }

    @Test
    fun `gli extra di un'app ostile non fermano il pannello`() {
        val strani = Intent(Intent.ACTION_SEND_MULTIPLE).putStringArrayListExtra(Intent.EXTRA_STREAM, arrayListOf("non", "indirizzi"))
        assertEquals(0, app.ricevuto(strani).file.size)
        assertEquals(0, app.ricevuto(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, 7)).file.size)
        assertEquals(0, app.ricevuto(Intent(Intent.ACTION_VIEW).putExtra(Intent.EXTRA_STREAM, AltraApp.indirizzo("x"))).file.size)
        condividi(strani.setClass(app, CondividiActivity::class.java))
        aspetta("Non ho ricevuto niente da aggiungere")
        pannello!!.close()
        condividi(Intent(app, CondividiActivity::class.java).setAction(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "a".repeat(50_001)))
        aspetta("Chiudi")
        assertEquals(emptyList<File>(), copie())
    }

    @Test
    fun `il nome non esce dalla cartella e il guasto dell'altra app non passa`() {
        AltraApp.nomi["a"] = "../../shared_prefs/sessione.xml"
        AltraApp.nomi["b"] = "x".repeat(100_000) + ".pdf"
        val a = runBlocking { app.sorgente(AltraApp.indirizzo("a"), null) }.nome
        assertFalse(a, '/' in a || a.startsWith("."))
        val b = runBlocking { app.sorgente(AltraApp.indirizzo("b"), null) }.nome
        assertTrue(b, b.length <= 255 && b.endsWith(".pdf"))
        val ostile = runBlocking { app.sorgente(AltraApp.indirizzo("ostile"), "image/png") }
        assertEquals("image/png", ostile.mime)
        assertTrue(runCatching { ostile.apri() }.exceptionOrNull() is IOException)
    }

    @Test
    fun `F-ACQ-02 F-ACQ-03 i file scelti in Aggiungi partono da soli, uno a uno`() {
        val nomi = List(32) { "File $it.txt" }
        AltraApp.file += nomi.associateWith { "testo $it" }
        val modello = AggiungiModello(app.dipendenze, SavedStateHandle())
        modello.scelti(nomi.map(AltraApp::indirizzo))
        finche("copie") { modello.stato.value.copio == 0 && modello.stato.value.file.size == 30 }
        assertTrue(modello.stato.value.oltre)
        assertEquals(setOf(StatoCaricamento.IN_ATTESA), modello.stato.value.file.map { it.stato }.toSet())
        modello.scelti(listOf(AltraApp.indirizzo("Sparito.pdf")))
        finche("rifiuto") { modello.stato.value.rifiutati.map { it.nome } == listOf("Sparito.pdf") }
        assertFalse(modello.stato.value.oltre)
        reteCeLavora()
        finche("arrivati") { finto.caricamenti.accettati.size == 30 }
        assertEquals(1, finto.contenuti.tutti.map { it.lottoId }.toSet().size)
        assertEquals(setOf(Origine.file), finto.contenuti.tutti.map { it.origine }.toSet())
        finche("coda vuota") { modello.stato.value.file.isEmpty() }
    }

    /** WorkManager da solo arriverebbe a cinque ore. */
    @Test
    fun `F-ACQ-08 la pausa tra due giri non passa la mezz'ora`() {
        runBlocking {
            val turno = app.dipendenze.foresta.turno
            val lotto = nuovoUlid()
            app.dipendenze.caricamenti.copia(turno, lotto, Origine.file, Sorgente("a.txt", null) { "a".byteInputStream() })
            app.dipendenze.caricamenti.conferma(turno, lotto)
        }
        val lavori = WorkManager.getInstance(app)
        lavori.cancelUniqueWork(LAVORO_CARICAMENTI).result.get()
        finto.spento = true
        app.rete = true
        fun giro(numero: Int) = runBlocking {
            TestListenableWorkerBuilder<LavoroCaricamenti>(app).setWorkerFactory(FabbricaLavori { app.dipendenze })
                .setRunAttemptCount(numero - 1).build().doWork()
        }
        fun aperti() = lavori.getWorkInfosForUniqueWork(LAVORO_CARICAMENTI).get().filter { !it.state.isFinished }
        assertEquals(ListenableWorker.Result.retry(), giro(59)) // Dopo 29 minuti e mezzo.
        assertEquals(0, aperti().size)
        assertEquals(ListenableWorker.Result.success(), giro(60))
        val primo = aperti().single()
        assertEquals(PAUSA_MASSIMA.toMillis(), primo.initialDelayMillis)
        // Anche quello dopo, che riparte a contare da zero.
        val prova = WorkManagerTestInitHelper.getTestDriver(app)!!
        prova.setInitialDelayMet(primo.id)
        prova.setAllConstraintsMet(primo.id)
        finche("un altro") { aperti().singleOrNull()?.let { it.id != primo.id } == true }
        assertEquals(PAUSA_MASSIMA.toMillis(), aperti().single().initialDelayMillis)
    }

    @Test
    fun `il lavoro non porta dati e riprova finche resta qualcosa`() {
        condividi(invio("Ricetta.jpg"))
        tocca("Aggiungi 1 file")
        aspetta("Puoi chiudere")
        val lavoro = WorkManager.getInstance(app).getWorkInfosForUniqueWork(LAVORO_CARICAMENTI).get().single()
        assertEquals(0, lavoro.progress.keyValueMap.size + lavoro.outputData.keyValueMap.size)
        finto.offline = true
        fun esegui() = runBlocking {
            TestListenableWorkerBuilder<LavoroCaricamenti>(app).setWorkerFactory(FabbricaLavori { app.dipendenze }).build().doWork()
        }
        assertEquals(ListenableWorker.Result.retry(), esegui())
        finto.offline = false
        assertEquals(ListenableWorker.Result.success(), esegui())
        assertEquals(1, finto.caricamenti.accettati.size)
    }

    @Test
    fun `F-ACQ-15 se la conferma non si scrive il pannello lo dice e resta`() {
        condividi(invio("Ricetta.jpg"))
        aspetta("Aggiungi 1 file")
        val intralcio = File(app.noBackupFilesDir, "caricamenti/${coda().single().lottoId}.confermato.nuova").apply { mkdirs() }
        tocca("Aggiungi 1 file")
        aspetta("Non riesco a salvare il file sul telefono")
        compose.fotografa("B-CondividiNonScritto")
        assertFalse(chiuso())
        assertEquals(StatoCaricamento.PREPARATO, coda().single().stato)
        intralcio.delete()
        tocca("Aggiungi 1 file")
        aspetta("Puoi chiudere")
        assertEquals(StatoCaricamento.IN_ATTESA, coda().single().stato)
    }

    @Test
    fun `F-ACQ-02 F-ACQ-15 un file scelto che non si riesce a confermare si dice, e non resta a meta`() {
        val lotto = nuovoUlid()
        File(app.noBackupFilesDir, "caricamenti/$lotto.confermato.nuova").mkdirs()
        val coda = app.dipendenze.caricamenti
        val no = runBlocking { coda.aggiungiDa(app, app.dipendenze.foresta.turno, lotto, Origine.file, AltraApp.indirizzo("Ricetta.jpg")) }
        assertEquals("Ricetta.jpg" to R.string.rifiutato_spazio, no?.nome to no?.motivo)
        assertEquals(0, coda().size)
        assertEquals(emptyList<File>(), copie())
    }

    @Test
    fun `F-ACQ-01 il testo che accompagna un file non si prende, e si dice`() {
        condividi(invio("Ricetta.jpg").putExtra(Intent.EXTRA_TEXT, "Testo inventato"))
        aspetta("Aggiungo solo i file")
        tocca("Aggiungi 1 file")
        aspetta("Puoi chiudere")
        assertFalse(coda().any { it.nota })
        pannello!!.close()
        condividi(invio("Circolare gita.pdf"))
        aspetta("Aggiungi 1 file")
        assertEquals(0, quanti(hasText("Aggiungo solo i file", substring = true)))
    }

    @Test
    fun `F-ACQ-15 un'app che non dice il nome non si aspetta per sempre`() {
        AltraApp.muta = CountDownLatch(1)
        try {
            val senzaNome = runBlocking { app.sorgente(AltraApp.indirizzo("muta"), "image/png", Duration.ofMillis(20)) }
            assertEquals("image/png", senzaNome.mime)
            condividi(invio("muta"))
            tocca("Annulla")
            finche("chiusura") { chiuso() }
            assertEquals(0, coda().size)
        } finally {
            AltraApp.muta.countDown()
        }
    }

    @Test
    fun `F-ACQ-08 F-ACQ-13 il primo piano si chiede quando il pannello si chiude, e di nuovo quando l'app torna davanti`() {
        finto.modifiche = CountDownLatch(1)
        condividi(invio("Ricetta.jpg"))
        tocca("Aggiungi 1 file")
        aspetta("Puoi chiudere")
        val chieste = AtomicInteger()
        val avute = AtomicInteger()
        val lavoro = lavora {
            assertEquals(Notifiche.AVANZAMENTO, it.notificationId)
            if (chieste.incrementAndGet() == 1) throw IllegalStateException("Android non vuole")
            avute.incrementAndGet()
        }
        finche("invio") { finto.inAttesa == 1 }
        assertEquals("con il pannello davanti non serve", 0, chieste.get())
        chiudiPannello()
        finche("chiesto") { chieste.get() == 1 }
        app.dipendenze.notifiche.appDavanti()
        finche("ottenuto") { avute.get() == 1 }
        finto.modifiche.countDown()
        finche("finito") { lavoro.isCompleted }
        assertEquals(1, finto.caricamenti.accettati.size)
    }

    @Test
    fun `F-ACQ-11 con il pannello in sottofondo non si chiude da solo`() {
        condividi(invio("Ricetta.jpg"))
        tocca("Aggiungi 1 file")
        aspetta("Puoi chiudere")
        reteCeLavora()
        aspetta("Aggiunto 1 file")
        pannello!!.moveToState(Lifecycle.State.STARTED)
        compose.mainClock.advanceTimeBy(10_000)
        shadowOf(app.mainLooper).idleFor(10, TimeUnit.SECONDS)
        assertFalse(chiuso())
        pannello!!.moveToState(Lifecycle.State.RESUMED)
        compose.mainClock.advanceTimeBy(3_100)
        shadowOf(app.mainLooper).idleFor(3_100, TimeUnit.MILLISECONDS)
        finche("chiusura") { chiuso() }
    }

    @Test
    fun `F-ACQ-13 senza il permesso delle notifiche si carica lo stesso, e si chiede una volta sola`() {
        shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false) // Android lo fa da solo.
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        fun chiesti(): List<String> {
            var chiesti = emptyList<String>()
            pannello!!.onActivity { chiesti = shadowOf(it).lastRequestedPermission?.requestedPermissions.orEmpty().toList() }
            return chiesti
        }
        condividi(invio("Ricetta.jpg"))
        aspetta("Aggiungi 1 file")
        assertEquals(emptyList<String>(), chiesti())
        tocca("Aggiungi 1 file")
        aspetta("Puoi chiudere")
        assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), chiesti())
        repeat(20) { shadowOf(app.mainLooper).idle().also { Thread.sleep(5) } }
        assertEquals("senza permesso il telefono non si registra", emptyList<String>(), app.postino.chiamate)
        chiudiPannello()
        condividi(invio("Circolare gita.pdf"))
        tocca("Aggiungi 1 file")
        aspetta("Puoi chiudere")
        assertEquals(emptyList<String>(), chiesti())
        chiudiPannello()
        reteCeLavora()
        finche("arrivati") { finto.caricamenti.accettati.size == 2 && copie().isEmpty() }
        assertEquals(emptyList<String>(), titoli())
    }

    /** La domanda di Android copre l'app senza nasconderla: `onStart` non arriva. */
    private fun permetti(scena: ActivityScenario<*>) {
        shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)
        scena.moveToState(Lifecycle.State.STARTED)
        shadowOf(app.mainLooper).idle()
        assertEquals(emptyList<String>(), app.postino.chiamate)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(true)
        scena.moveToState(Lifecycle.State.RESUMED)
        finche("la registrazione") { app.postino.chiamate == listOf("iscrivi") }
    }

    @Test
    fun `F-NOT-01 appena si danno le notifiche il telefono si registra, dal pannello e dall'app`() {
        val gestore = shadowOf(app.getSystemService(NotificationManager::class.java))
        gestore.setNotificationsEnabled(false)
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        condividi(invio("Ricetta.jpg"))
        aspetta("Aggiungi 1 file")
        permetti(pannello!!)
        pannello!!.close()
        app.postino.chiamate.clear()
        app.riavvia()
        runBlocking {
            app.dipendenze.foresta.avvia()
            app.dipendenze.foresta.aggiorna()
        }
        gestore.setNotificationsEnabled(false)
        ActivityScenario.launch(MainActivity::class.java).use(::permetti)
    }

    /** Con il servizio vero lo prova `PrimoPianoTest`, sul telefono. */
    @Test
    fun `F-ACQ-13 l'avviso di quando e fermo e l'avanzamento non stanno insieme`() {
        aggiungiEChiudi("Ricetta.jpg")
        finche("fermo") { identificativi() == listOf(Notifiche.FERMO) }
        finto.modifiche = CountDownLatch(1)
        app.rete = true
        val lavoro = lavora { }
        finche("riparte") { identificativi() == listOf(Notifiche.AVANZAMENTO) }
        finto.offline = true
        app.rete = false
        finto.modifiche.countDown()
        finche("si ferma") { lavoro.isCompleted && identificativi() == listOf(Notifiche.FERMO) }
        assertEquals(listOf("In attesa della rete"), titoli())
        finto.offline = false
        app.rete = true
        val ultimo = lavora { }
        finche("coda vuota") { ultimo.isCompleted && identificativi().isEmpty() }
    }

    @Test
    fun `F-ACQ-13 che cosa dice la notifica`() {
        fun f(stato: StatoCaricamento, inviati: Long = 0, lotto: String = "a") =
            FileInCarico("$stato$inviati$lotto", lotto, false, "x", "image/png", 100, inviati, stato, null, null, null)
        val attesa = f(StatoCaricamento.IN_ATTESA, 22)
        val fatto = f(StatoCaricamento.CARICATO, 100)
        val corso = StatoCoda(inCorso = true)
        assertEquals(AvvisoCoda.Avanzamento(2, 1, 61), avvisoDi(listOf(attesa, fatto, f(StatoCaricamento.CARICATO, 100, "b")), corso, true))
        assertNull(avvisoDi(listOf(fatto, f(StatoCaricamento.DOPPIONE), f(StatoCaricamento.PREPARATO)), corso, true))
        assertNull("sta per partire", avvisoDi(listOf(attesa), StatoCoda(), true))
        assertEquals(AvvisoCoda.SenzaRete(1), avvisoDi(listOf(attesa), StatoCoda(), false))
        assertEquals(AvvisoCoda.SenzaRete(1), avvisoDi(listOf(attesa), StatoCoda(fermo = Fermo.RETE), true))
        assertEquals(AvvisoCoda.Riprovo, avvisoDi(listOf(attesa), StatoCoda(fermo = Fermo.SERVIZIO), true))
    }
}
