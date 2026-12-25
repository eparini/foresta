package app.foresta.famiglia.comuni

import android.view.accessibility.AccessibilityManager
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.foresta.design.Colori
import app.foresta.design.Forme
import app.foresta.design.Icone
import app.foresta.design.Stili
import app.foresta.design.componenti.RigaEsito
import app.foresta.famiglia.R
import app.foresta.famiglia.contenuti.nome
import kotlinx.coroutines.delay

enum class Scheda(@param:StringRes val nome: Int, val icona: ImageVector) {
    HOME(R.string.home, Icone.home),
    CALENDARIO(R.string.calendario, Icone.calendario),
    ARCHIVIO(R.string.archivio, Icone.archivio),
    LISTE(R.string.liste, Icone.liste),
}

/**
 * Come `BarraNavigazione` del design system, che però vuole sempre una scheda attuale: sopra Aggiungi non ce n'è
 * nessuna.
 */
@Composable
fun Barra(attuale: Scheda?, vai: (Scheda) -> Unit, aggiungi: () -> Unit) = Row(
    Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp).selectableGroup(),
    verticalAlignment = Alignment.CenterVertically,
) {
    Voce(Scheda.HOME, attuale, vai)
    Voce(Scheda.CALENDARIO, attuale, vai)
    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
        val descrizione = stringResource(R.string.aggiungi)
        Box(
            Modifier
                .size(56.dp, 52.dp)
                .clip(Forme.area)
                .background(Colori.sole)
                .clickable(role = Role.Button, onClick = aggiungi)
                .semantics { contentDescription = descrizione },
            contentAlignment = Alignment.Center,
        ) { Icon(Icone.aggiungi, null, tint = Colori.bosco) }
    }
    Voce(Scheda.ARCHIVIO, attuale, vai)
    Voce(Scheda.LISTE, attuale, vai)
}

@Composable
private fun RowScope.Voce(voce: Scheda, attuale: Scheda?, vai: (Scheda) -> Unit) {
    val tinta = if (voce == attuale) Colori.bosco else Colori.muschio
    val minimo = with(LocalDensity.current) { Stili.navigazione.fontSize.value.dp.toSp() }
    Column(
        Modifier
            .weight(1f)
            .clip(Forme.casella)
            .selectable(voce == attuale, role = Role.Tab) { vai(voce) }
            .heightIn(min = 52.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(voce.icona, null, tint = tinta)
        // DESIGN 8: con il testo ingrandito l'etichetta cresce finché c'è spazio, senza spezzarsi.
        BasicText(
            stringResource(voce.nome),
            style = Stili.navigazione.copy(color = tinta),
            maxLines = 1,
            softWrap = false,
            autoSize = TextAutoSize.StepBased(minimo, Stili.navigazione.fontSize, 0.25.sp),
        )
    }
}

/** SPEC 5: ogni eliminazione offre "Annulla". Resta il tempo che serve a chi usa TalkBack o altri aiuti. */
@Composable
fun AnnullaEliminazione(eliminato: Eliminato?, annulla: (Eliminato) -> Unit, scaduto: () -> Unit) {
    if (eliminato == null) return
    val contesto = LocalContext.current
    LaunchedEffect(eliminato) {
        val accessibilita = contesto.getSystemService(AccessibilityManager::class.java)
        val aiuti = AccessibilityManager.FLAG_CONTENT_CONTROLS or AccessibilityManager.FLAG_CONTENT_TEXT
        delay(accessibilita.getRecommendedTimeoutMillis(TEMPO_ANNULLA, aiuti).toLong())
        scaduto()
    }
    RigaEsito(
        stringResource(
            when (eliminato.tipo) {
                Eliminato.Tipo.CONTENUTO -> R.string.spostato_nel_cestino
                Eliminato.Tipo.EVENTO -> R.string.evento_eliminato
                Eliminato.Tipo.PAGAMENTO -> R.string.pagamento_eliminato
                Eliminato.Tipo.LISTA -> R.string.lista_eliminata
                Eliminato.Tipo.VOCE -> R.string.voce_eliminata
                Eliminato.Tipo.SPUNTATE -> R.string.spuntate_tolte
            },
        ),
        { annulla(eliminato) },
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

private const val TEMPO_ANNULLA = 8_000
