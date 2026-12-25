package app.foresta.famiglia

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.media.MediaRecorder
import android.os.PowerManager
import android.view.WindowManager.LayoutParams
import app.foresta.famiglia.registrazione.MicrofonoDelTelefono
import app.foresta.famiglia.registrazione.ServizioRegistrazione
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowMediaRecorder

/** Come l'app vera, che crea le dipendenze solo quando servono. */
class AppPigra : ForestaApp() {
    val finto = BackendFinto().conFamiglia()
    private val pigre = lazy { finto.segui(Dipendenze(finto.foresta(DepositoFinto("refresh")), GoogleFinto(), BozzeFinte(), this, cifra = CifraFinta(), pianifica = {}, postino = PostinoFinto())) }
    val nate get() = pigre.isInitialized()
    override val dipendenze get() = pigre.value
}

/** Una schermata senza la riga del segno, come il pannello di Condividi. */
class SenzaRiga : Activity()

/** F-ACQ-06: quando chi registra non può accorgersene, e quando il registratore di Android smette. */
@RunWith(RobolectricTestRunner::class)
@Config(application = AppPigra::class, sdk = [35])
class SegnoTest {
    private val app = RuntimeEnvironment.getApplication() as AppPigra
    private val segno get() = app.segno
    private val gestore = app.getSystemService(NotificationManager::class.java)
    private val schermo = shadowOf(app.getSystemService(PowerManager::class.java))
    private val blocco = shadowOf(app.getSystemService(KeyguardManager::class.java))

    @Before
    fun notifiche() = shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

    private fun canale(importanza: Int) = gestore.createNotificationChannel(NotificationChannel(ServizioRegistrazione.CANALE, "Inventato", importanza))

    private fun notifica() {
        canale(NotificationManager.IMPORTANCE_LOW)
        gestore.notify(ServizioRegistrazione.NOTIFICA, Notification.Builder(app, ServizioRegistrazione.CANALE).setSmallIcon(android.R.drawable.ic_btn_speak_now).build())
    }

    @After
    fun chiudi() = app.finto.close()

    /** L'app si apre dall'icona, dalla notifica, da Aggiungi, o rinasce con lo stato di prima. */
    @Test
    fun `comunque si apra l'app davanti si vede, in un'altra app no`() {
        listOf(Intent.ACTION_MAIN, Verso.AZIONE_REGISTRA, Verso.AZIONE_AGGIUNGI).forEach { azione ->
            val schermata = Robolectric.buildActivity(MainActivity::class.java, Intent(azione)).setup()
            assertFalse(azione, segno.nascosto())
            schermata.stop()
            assertTrue(azione, segno.nascosto())
            schermata.destroy()
        }
    }

    @Test
    fun `dall'icona le dipendenze nascono a schermata cominciata, e il segno c'è già`() {
        val schermata = Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_MAIN)).create()
        assertFalse(app.nate)
        schermata.start()
        assertTrue(app.nate)
        assertFalse(app.dipendenze.registrazioneNascosta())
        schermata.stop()
        assertTrue(app.dipendenze.registrazioneNascosta())
    }

    @Test
    fun `il pannello di Condividi non ha la riga e non basta`() {
        val pannello = Robolectric.buildActivity(SenzaRiga::class.java).setup()
        assertTrue(segno.nascosto())
        val schermata = Robolectric.buildActivity(MainActivity::class.java).setup()
        pannello.stop()
        assertFalse(segno.nascosto())
        schermata.stop()
    }

    @Test
    fun `con l'app davanti si vede, in un'altra app no`() {
        val schermata = Robolectric.buildActivity(MainActivity::class.java).setup()
        assertFalse(segno.nascosto())
        schermata.pause() // Una finestra di Android sopra, o due app affiancate.
        assertFalse(segno.nascosto())
        schermata.stop()
        assertTrue(segno.nascosto())
        schermata.restart().start()
        assertFalse(segno.nascosto())
    }

    @Test
    fun `a schermo spento o bloccato non si sta usando un'altra app, dopo averlo sbloccato sì`() {
        schermo.turnScreenOn(false)
        assertFalse(segno.nascosto())
        blocco.setKeyguardLocked(true)
        schermo.turnScreenOn(true)
        assertFalse(segno.nascosto())
        blocco.setKeyguardLocked(false)
        assertTrue(segno.nascosto())
    }

    @Test
    fun `la notifica basta finché si vede`() {
        notifica()
        assertFalse(segno.nascosto())
        gestore.cancel(ServizioRegistrazione.NOTIFICA) // Scartata.
        assertTrue(segno.nascosto())
        notifica()
        shadowOf(gestore).setNotificationsEnabled(false)
        assertTrue(segno.nascosto())
    }

    @Test
    fun `un canale spento non si vede`() {
        notifica()
        gestore.deleteNotificationChannel(ServizioRegistrazione.CANALE)
        canale(NotificationManager.IMPORTANCE_NONE)
        gestore.getNotificationChannel(ServizioRegistrazione.CANALE).importance = NotificationManager.IMPORTANCE_NONE
        assertTrue(segno.nascosto())
    }

    /** Le schermate evitano la tastiera da sole: se Android spostasse anche la finestra, l'intestazione uscirebbe. */
    @Test
    fun `la tastiera non sposta la finestra`() {
        val modo = app.packageManager.getActivityInfo(ComponentName(app, MainActivity::class.java), 0).softInputMode
        assertEquals(LayoutParams.SOFT_INPUT_ADJUST_RESIZE, modo and LayoutParams.SOFT_INPUT_MASK_ADJUST)
    }

    /** Lancia una [RuntimeException] qualunque, come fa Android quando il servizio audio muore. */
    @Implements(MediaRecorder::class)
    class Rotto : ShadowMediaRecorder() {
        @Implementation
        fun getMaxAmplitude(): Int = throw RuntimeException("inventato")

        @Implementation
        fun pause(): Unit = throw RuntimeException("inventato")

        @Implementation
        fun resume(): Unit = throw RuntimeException("inventato")
    }

    @Test
    @Config(shadows = [Rotto::class])
    fun `un comando che lancia si dice come un guasto`() {
        var guasti = 0
        val presa = MicrofonoDelTelefono(app).apri(File(app.cacheDir, "inventato.ogg")) { guasti++ }!!
        presa.livello()
        presa.pausa()
        presa.riprendi()
        assertEquals(3, guasti)
        presa.chiudi()
    }
}
