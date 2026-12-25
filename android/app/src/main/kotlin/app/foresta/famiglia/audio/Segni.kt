package app.foresta.famiglia.audio

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.foresta.design.Colori

/** Pulsante tondo: le due barre se [attivo], altrimenti il triangolo. Il design system non ha ancora queste icone. */
@Composable
internal fun PulsanteTondo(attivo: Boolean, descrizione: String, misura: Dp, premi: () -> Unit) = Box(
    Modifier.size(misura).clip(CircleShape).background(Colori.bosco).clickable(role = Role.Button, onClick = premi)
        .semantics { contentDescription = descrizione },
    contentAlignment = Alignment.Center,
) {
    Canvas(Modifier.size(misura * 0.4f)) {
        val lato = size.width
        if (attivo) {
            val barra = Size(lato * 0.28f, lato * 0.8f)
            drawRect(Colori.carta, Offset(lato * 0.14f, lato * 0.1f), barra)
            drawRect(Colori.carta, Offset(lato * 0.58f, lato * 0.1f), barra)
        } else {
            val triangolo = Path().apply {
                moveTo(lato * 0.22f, lato * 0.08f)
                lineTo(lato * 0.92f, lato * 0.5f)
                lineTo(lato * 0.22f, lato * 0.92f)
                close()
            }
            drawPath(triangolo, Colori.carta)
        }
    }
}
