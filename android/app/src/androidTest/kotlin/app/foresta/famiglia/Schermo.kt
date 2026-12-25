package app.foresta.famiglia

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.NotificationManager
import android.app.UiAutomation
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo

/** Ciò che si legge e si tocca su tutto lo schermo, tendina delle notifiche compresa. */
class Schermo(private val automa: UiAutomation) {
    init {
        automa.serviceInfo = automa.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
    }

    fun comando(testo: String) = ParcelFileDescriptor.AutoCloseInputStream(automa.executeShellCommand(testo))
        .use { it.readBytes().decodeToString() }

    private fun nodi(): List<AccessibilityNodeInfo> {
        fun sotto(nodo: AccessibilityNodeInfo): List<AccessibilityNodeInfo> =
            listOf(nodo) + (0 until nodo.childCount).mapNotNull(nodo::getChild).flatMap(::sotto)
        return automa.windows.mapNotNull { it.root }.flatMap(::sotto)
    }

    fun leggibile() = nodi().flatMap { listOfNotNull(it.text, it.contentDescription) }.map(CharSequence::toString).filter(String::isNotBlank)
    fun quante(testo: String) = nodi().count { it.text?.toString() == testo }

    /** La notifica che dice [titolo]. */
    fun tocca(titolo: String) = riga(titolo).first { it.isClickable }.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    fun scarta(titolo: String) = riga(titolo).first { nodo -> nodo.actionList.any { it.id == AccessibilityNodeInfo.ACTION_DISMISS } }
        .performAction(AccessibilityNodeInfo.ACTION_DISMISS)

    private fun riga(titolo: String) = generateSequence(nodi().first { it.text?.toString() == titolo }) { it.parent }

    fun finche(motivo: String, condizione: () -> Boolean) {
        val limite = System.nanoTime() + LIMITE * 1_000_000
        while (!condizione()) {
            check(System.nanoTime() < limite) { "Non è successo: $motivo. Si legge: ${leggibile()}" }
            Thread.sleep(100)
        }
    }

    /** Quante volte Android ha suonato o vibrato per una notifica dell'app. */
    fun suoni(pacchetto: String) = comando("logcat -b events -d -s notification_alert").lines().count { pacchetto in it }
}

/**
 * Le notifiche che Android ha messo da solo in un gruppo, compresa quella del gruppo: toccare un gruppo così
 * non apre nulla, e le toglie tutte. Lo fa un attimo dopo averle mostrate.
 */
fun NotificationManager.raggruppate(): List<String> {
    Thread.sleep(3_000)
    return activeNotifications.filter { it.overrideGroupKey != null || it.tag == "ranker_group" }.map { "${it.tag} ${it.id} ${it.overrideGroupKey}" }
}
