package app.foresta.famiglia.accesso

import android.content.Context
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.geometry.Offset
import app.foresta.dati.Foresta
import app.foresta.design.Colori
import app.foresta.design.Stili
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.Avviso
import app.foresta.famiglia.comuni.ModelloAzioni
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.comuni.PaginaAlba
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.comuni.statoDi

class AccessoModello(
    private val foresta: Foresta,
    operazioni: Operazioni,
    private val google: AccessoGoogle,
    private val ricordaNome: (String?) -> Unit,
) : ModelloAzioni(operazioni) {
    fun accedi(attivita: Context) = esegui(continua = false) {
        when (val esito = google.chiedi(attivita)) {
            is EsitoGoogle.Riuscito -> {
                ricordaNome(esito.nome)
                foresta.accedi(esito.idToken)
            }
            EsitoGoogle.NonCompletato -> avvisa(R.string.accesso_non_completato)
            EsitoGoogle.NessunAccount -> avvisa(R.string.accesso_nessun_account)
            EsitoGoogle.NonDisponibile -> avvisa(R.string.accesso_non_disponibile)
            EsitoGoogle.ReteAssente -> avvisa(R.string.errore_rete)
            EsitoGoogle.Errore -> avvisa(R.string.accesso_errore)
        }
    }
}

@Composable
fun Accesso(modello: AccessoModello, scaduta: Boolean, famigliaEliminata: Boolean) {
    val stato by statoDi(modello)
    val attivita = LocalActivity.current
    AccessoContenuto(stato, scaduta, famigliaEliminata) { if (attivita != null) modello.accedi(attivita) }
}

@Composable
fun AccessoContenuto(stato: StatoAzione, scaduta: Boolean, famigliaEliminata: Boolean = false, accedi: () -> Unit) = PaginaAlba(
    piede = {
        Avviso(stato.avviso ?: R.string.accesso_scaduto.takeIf { scaduta && !stato.inCorso })
        if (famigliaEliminata) Text(stringResource(R.string.accesso_famiglia_eliminata), Modifier.fillMaxWidth(), style = Stili.testo)
        PulsanteGoogle(
            stringResource(if (stato.inCorso) R.string.accesso_in_corso else R.string.accesso_google),
            accedi,
            abilitato = !stato.inCorso,
        )
        Text(
            stringResource(R.string.accesso_invitato),
            Modifier.padding(horizontal = 8.dp).padding(top = 4.dp, bottom = 10.dp),
            style = Stili.dettaglio,
            textAlign = TextAlign.Center,
        )
    },
) {
    Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Marchio()
        Text(
            stringResource(R.string.app_name),
            Modifier.semantics { heading() },
            style = Stili.titoloSchermata.copy(fontSize = 46.sp, lineHeight = 46.sp),
        )
        Text(
            stringResource(R.string.accesso_descrizione),
            Modifier.widthIn(max = 300.dp),
            style = Stili.testo.copy(fontSize = 20.sp, lineHeight = 27.sp),
        )
    }
}

private const val LATO_MARCHIO = 36f

@Composable
private fun Marchio() {
    val albero = remember { PathParser().parsePathString("M18 6l7 10h-3.5l6 10h-19l6-10H11zM16.5 26h3v4h-3z").toPath() }
    Canvas(Modifier.size(88.dp)) {
        scale(size.width / LATO_MARCHIO, pivot = Offset.Zero) {
            drawRoundRect(Colori.bosco, size = size / (size.width / LATO_MARCHIO), cornerRadius = CornerRadius(11f))
            drawPath(albero, Colori.sole)
        }
    }
}

private val GoogleSans = FontFamily(Font(R.font.google_sans_medium, FontWeight.Medium))

/**
 * Linee guida di Google (developers.google.com/identity/branding-guidelines): tema chiaro, G
 * originale a colori, Google Sans Medium. Le misure ufficiali (alto 40, G 20, testo 14/20, margini
 * 12-10-12) sono ingrandite tutte di 1,2 per arrivare a 48 dp.
 */
@Composable
fun PulsanteGoogle(testo: String, premi: () -> Unit, modifier: Modifier = Modifier, abilitato: Boolean = true) = Row(
    modifier
        .fillMaxWidth()
        .clip(CircleShape)
        .background(Color.White)
        .border(1.dp, Color(0xFF747775), CircleShape)
        .clickable(enabled = abilitato, role = Role.Button, onClick = premi)
        .heightIn(min = 48.dp)
        .padding(horizontal = 14.4.dp, vertical = 8.dp),
    horizontalArrangement = Arrangement.Center,
    verticalAlignment = Alignment.CenterVertically,
) {
    Image(painterResource(R.drawable.google_g), contentDescription = null, Modifier.size(24.dp))
    Spacer(Modifier.width(12.dp))
    Text(
        testo,
        style = TextStyle(fontFamily = GoogleSans, fontWeight = FontWeight.Medium, fontSize = 16.8.sp, lineHeight = 24.sp),
        color = Color(0xFF1F1F1F),
    )
}
