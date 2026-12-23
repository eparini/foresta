package app.foresta.famiglia

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.foresta.design.Catalogo
import app.foresta.design.TemaForesta

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // Barre sempre chiare: l'app non segue il tema scuro del telefono.
        val barre = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(barre, barre)
        super.onCreate(savedInstanceState)
        // Fase 0: il catalogo del design system. Lascia il posto all'accesso nella fase 1.
        setContent { TemaForesta { Catalogo() } }
    }
}
