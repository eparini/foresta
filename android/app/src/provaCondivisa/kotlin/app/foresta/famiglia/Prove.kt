package app.foresta.famiglia

import android.app.Activity
import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import java.io.File

/** Serve solo a non restare appesi: nessuna prova misura il tempo, e una macchina carica può essere molto lenta. */
const val LIMITE = 60_000L

/** Tutti i file, anche nelle sottocartelle. A differenza di `walk()` l'app può eliminarle mentre si guarda. */
fun File.fileDentro(): List<File> = listFiles()?.flatMap { it.fileDentro() } ?: if (isFile) listOf(this) else emptyList()

/**
 * Mostra [schermata] anche se Android ricrea l'activity di prova, per esempio su un emulatore appena
 * acceso: `setContent` della regola vale solo per la prima.
 */
fun ComponentActivity.mostraSempre(schermata: @Composable () -> Unit) = runOnUiThread {
    val tipo = javaClass
    application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, stato: Bundle?) {
            if (activity.javaClass == tipo) (activity as ComponentActivity).setContent(content = schermata)
        }
        override fun onActivityDestroyed(activity: Activity) {
            // Chiusa davvero, non per ricrearla: la prossima è di un'altra prova.
            if (activity.javaClass == tipo && !activity.isChangingConfigurations) application.unregisterActivityLifecycleCallbacks(this)
        }
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, stato: Bundle) = Unit
    })
    setContent(content = schermata)
}
