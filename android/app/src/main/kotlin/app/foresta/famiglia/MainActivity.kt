package app.foresta.famiglia

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import app.foresta.design.TemaForesta
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val dipendenze get() = (application as ConDipendenze).dipendenze

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        // Barre sempre chiare: l'app non segue il tema scuro del telefono.
        val barre = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(barre, barre)
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) guarda(intent)
        setContent { TemaForesta { Radice(dipendenze) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        guarda(intent)
    }

    override fun onStart() {
        super.onStart()
        // F-ACQ-08: chi riapre l'app non aspetta la fine di una pausa tra due tentativi.
        dipendenze.operazioni.ambito.launch { dipendenze.caricamenti.riprendi(persona = true) }
    }

    override fun onResume() {
        super.onResume()
        dipendenze.notifiche.appDavanti() // Anche quando si chiude la richiesta delle notifiche, che ferma l'app senza nasconderla.
    }

    private fun guarda(intento: Intent) {
        when (intento.action) {
            Verso.AZIONE_AGGIUNGI -> dipendenze.verso.value = Verso.Aggiungi
            Verso.AZIONE_REGISTRA -> dipendenze.verso.value = Verso.Registra
            Verso.Notifica.AZIONE_NOTIFICA -> Verso.Notifica.da(intento)?.let { dipendenze.verso.value = it }
        }
    }
}
