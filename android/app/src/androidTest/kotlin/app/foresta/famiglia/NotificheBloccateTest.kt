package app.foresta.famiglia

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.KeyguardManager
import android.app.NotificationManager
import android.graphics.Bitmap
import android.os.Build
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.app.NotificationCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.foresta.contratto.models.Autore
import app.foresta.famiglia.BackendFinto.Companion.ulid
import app.foresta.famiglia.caricamento.PERMESSO_NOTIFICHE
import app.foresta.famiglia.notifiche.Messaggio
import app.foresta.famiglia.notifiche.TipoAvviso
import java.io.File
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * F-NOT-04 su una schermata bloccata vera, con un PIN: ciò che si legge lo dice Android, non le proprietà della
 * notifica. Solo su un emulatore senza blocco: mette un PIN, e alla fine lo toglie.
 */
@RunWith(AndroidJUnit4::class)
class NotificheBloccateTest {
    private val strumenti = InstrumentationRegistry.getInstrumentation()
    private val automa = strumenti.uiAutomation
    private val app = strumenti.targetContext.applicationContext as AppSulTelefono
    private val gestore = app.getSystemService(NotificationManager::class.java)
    private val blocco = app.getSystemService(KeyguardManager::class.java)
    private var conPin = false

    @Before
    fun prepara() {
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish") && !blocco.isDeviceSecure)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) automa.grantRuntimePermission(app.packageName, PERMESSO_NOTIFICHE)
        automa.serviceInfo = automa.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
        app.daCapo()
        gestore.cancelAll()
        runBlocking {
            app.dipendenze.foresta.avvia()
            app.dipendenze.foresta.aggiorna()
        }
        comando("locksettings set-pin $PIN")
        conPin = true
        finche("il PIN") { blocco.isDeviceSecure }
    }

    @After
    fun chiudi() {
        if (!conPin) return
        sblocca()
        comando("locksettings clear --old $PIN")
        comando("settings delete secure $PRIVATE")
        comando("cmd statusbar collapse")
        app.dipendenze.operazioni.ambito.coroutineContext.job.cancel()
        app.finto.close()
        gestore.cancelAll()
    }

    private fun comando(testo: String) = ParcelFileDescriptor.AutoCloseInputStream(automa.executeShellCommand(testo))
        .use { it.readBytes().decodeToString() }

    private fun finche(motivo: String, condizione: () -> Boolean) {
        val limite = System.nanoTime() + LIMITE * 1_000_000
        while (!condizione()) {
            check(System.nanoTime() < limite) { "Non è successo: $motivo. Si legge: ${leggibile()}" }
            Thread.sleep(100)
        }
    }

    private fun nodi(): List<AccessibilityNodeInfo> {
        fun sotto(nodo: AccessibilityNodeInfo): List<AccessibilityNodeInfo> =
            listOf(nodo) + (0 until nodo.childCount).mapNotNull(nodo::getChild).flatMap(::sotto)
        return automa.windows.mapNotNull { it.root }.flatMap(::sotto)
    }

    private fun leggibile() = nodi().flatMap { listOfNotNull(it.text, it.contentDescription) }.map(CharSequence::toString).filter(String::isNotBlank)
    private fun quante(testo: String) = nodi().count { it.text?.toString() == testo }

    private fun blocca() {
        comando("input keyevent KEYCODE_SLEEP")
        finche("il blocco") { blocco.isDeviceLocked }
        comando("input keyevent KEYCODE_WAKEUP")
    }

    private fun sblocca() {
        finche("lo sblocco") {
            if (blocco.isDeviceLocked) {
                comando("input keyevent KEYCODE_WAKEUP")
                comando("wm dismiss-keyguard")
                Thread.sleep(1_500)
                comando("input text $PIN")
                comando("input keyevent KEYCODE_ENTER")
                Thread.sleep(1_000)
            }
            !blocco.isDeviceLocked
        }
    }

    private fun fotografa(nome: String) {
        Thread.sleep(1_500) // Le animazioni di Android.
        val immagine = automa.takeScreenshot()
        File(cartellaSchermate(app), "$nome.png").outputStream().use { immagine.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Quante volte Android ha suonato o vibrato per una notifica dell'app. */
    private fun suoni() = comando("logcat -b events -d -s notification_alert").lines().count { app.packageName in it }

    private fun arriva(titolo: String): String {
        val gruppo = app.finto.giornata.avvisa(Autore(ulid('S'), "Sara"), app.finto.contenuti.aggiungi(titolo))
        runBlocking { app.dipendenze.ricezione.ricevi(Messaggio(TipoAvviso.NUOVI_CONTENUTI, gruppo, ulid('E'))) }
        return gruppo
    }

    private fun prova(privato: Int) {
        comando("settings put secure lock_screen_show_notifications 1")
        comando("settings put secure $PRIVATE $privato")
        blocca()
        comando("logcat -b events -c")
        val gruppo = arriva("Pagella inventata")
        finche("la notifica") { gestore.activeNotifications.any { it.tag == gruppo } }
        // Arriva dopo, ed è pubblica: quando si legge questa, si leggerebbe anche l'altra.
        gestore.notify(
            CONTROLLO,
            1,
            NotificationCompat.Builder(app, TipoAvviso.PROMEMORIA.canale).setSmallIcon(R.drawable.ic_notifica).setContentTitle(CONTROLLO)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC).setSilent(true).build(),
        )
        finche("la notifica di controllo") { quante(CONTROLLO) > 0 }
        fotografa("N-Bloccato-$privato")
        val bloccato = leggibile()
        assertEquals("$bloccato", emptyList<String>(), bloccato.filter { "Sara" in it || "aggiunto" in it || "Pagella" in it })
        assertEquals(1, suoni())
        gestore.cancel(CONTROLLO, 1)

        sblocca()
        comando("cmd statusbar expand-notifications")
        finche("il titolo") { quante(TITOLO) > 0 }
        fotografa("N-Sbloccato-$privato")
        assertEquals("${leggibile()}", 1, quante(TITOLO))

        // Il tocco apre l'app, e non resta nulla.
        fun riga() = generateSequence(nodi().first { it.text?.toString() == TITOLO }) { it.parent }
        riga().first { it.isClickable }.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        finche("il contenuto") { leggibile().any { "Cosa ho letto" in it } }
        finche("la notifica tolta dal tocco") { gestore.activeNotifications.none { it.tag == gruppo } }

        // Si può anche scartare.
        val altro = arriva("Referto inventato")
        comando("cmd statusbar expand-notifications")
        finche("la seconda") { quante(TITOLO) > 0 }
        riga().first { nodo -> nodo.actionList.any { it.id == AccessibilityNodeInfo.ACTION_DISMISS } }.performAction(AccessibilityNodeInfo.ACTION_DISMISS)
        finche("la notifica scartata") { gestore.activeNotifications.none { it.tag == altro } }
        comando("cmd statusbar collapse")
    }

    @Test
    fun daBloccatoNonSiVedeConLeImpostazioniPredefinite() = prova(privato = 1)

    @Test
    fun daBloccatoNonSiVedeNascondendoIContenutiSensibili() = prova(privato = 0)

    private companion object {
        const val PIN = "1234"
        const val PRIVATE = "lock_screen_allow_private_notifications"
        const val CONTROLLO = "Notifica di controllo"
        const val TITOLO = "Sara ha aggiunto 1 contenuto"
    }
}
