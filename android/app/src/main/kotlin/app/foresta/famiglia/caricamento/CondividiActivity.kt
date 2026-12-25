package app.foresta.famiglia.caricamento

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.foresta.design.TemaForesta
import app.foresta.famiglia.ConDipendenze
import app.foresta.famiglia.MainActivity
import app.foresta.famiglia.blocco.oscuraRecenti
import kotlinx.coroutines.delay

/** F-ACQ-11. Sta sopra l'app di origine: chiudendola si torna lì. */
class CondividiActivity : ComponentActivity() {
    private val dipendenze get() = (application as ConDipendenze).dipendenze
    private val modello by viewModels<CondividiModello> {
        viewModelFactory {
            initializer {
                CondividiModello(dipendenze, createSavedStateHandle(), ricevuto(intent), intent.type)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        oscuraRecenti()
        setContent {
            TemaForesta {
                val stato by modello.stato.collectAsStateWithLifecycle()
                val permesso = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
                MostraAvanzamento(dipendenze.notifiche)
                PannelloCondividi(
                    stato,
                    aggiungi = {
                        modello.aggiungi()
                        if (chiediNotifiche()) permesso.launch(PERMESSO_NOTIFICHE)
                    },
                    chiudi = { if (!stato.confermo) finish() },
                    apriForesta = ::apriForesta,
                    azioni = AzioniCarico(
                        apri = { file ->
                            // F-ACQ-10: vale anche per l'app, che si apre subito dopo.
                            dipendenze.blocco.sblocca {
                                modello.apre(file)
                                apriForesta()
                            }
                        },
                        aggiungiComunque = modello::aggiungiComunque,
                        riprova = modello::riprova,
                        togli = modello::togli,
                    ),
                )
                BackHandler(stato.confermo) {}
                // Tolti tutti, o finito tutto mentre l'app era chiusa: non c'è altro da mostrare.
                val finito = stato.confermato && !stato.preparo && stato.file.isEmpty()
                LaunchedEffect(finito) { if (finito) finish() }
                // F-ACQ-11. Conta solo il tempo in cui il pannello è davvero davanti.
                val ciclo = LocalLifecycleOwner.current
                LaunchedEffect(stato.concluso) {
                    if (!stato.concluso) return@LaunchedEffect
                    ciclo.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                        delay(CHIUSURA)
                        if (!conTalkBack()) finish()
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        dipendenze.notifiche.appDavanti() // Come in MainActivity: anche qui si chiedono le notifiche.
    }

    override fun onDestroy() {
        if (isFinishing) modello.chiuso()
        super.onDestroy()
    }

    private fun conTalkBack() = getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled

    private fun apriForesta() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        finish()
    }

    companion object {
        const val CHIUSURA = 3_000L
    }
}
