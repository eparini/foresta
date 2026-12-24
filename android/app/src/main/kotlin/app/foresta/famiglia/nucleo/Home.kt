package app.foresta.famiglia.nucleo

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.foresta.dati.Lettura
import app.foresta.design.Colori
import app.foresta.design.componenti.Avatar
import app.foresta.design.componenti.Azione
import app.foresta.design.componenti.FasciaHome
import app.foresta.design.componenti.StatoVuoto
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.DatiNonAggiornati
import app.foresta.famiglia.comuni.giornoPerEsteso
import app.foresta.famiglia.comuni.lontanoDaiBordi
import app.foresta.famiglia.comuni.persona
import java.time.LocalDate

/** Provvisoria: il briefing arriva con la fase della home. Porta alle impostazioni (F-IMP-01). */
@Composable
fun Home(lettura: Lettura, impostazioni: () -> Unit, aggiungiMembro: () -> Unit, oggi: LocalDate = LocalDate.now()) {
    val dati = lettura.dati ?: return
    val famiglia = dati.famiglia ?: return
    val io = dati.mioMembro ?: return
    Column(Modifier.fillMaxSize().background(Colori.radura).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))) {
        Box(Modifier.background(Colori.alba).lontanoDaiBordi()) {
            FasciaHome(giornoPerEsteso(oggi), stringResource(R.string.home_saluto, io.nome)) {
                val descrizione = stringResource(R.string.impostazioni)
                Box(
                    Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = impostazioni)
                        .semantics { contentDescription = descrizione },
                    contentAlignment = Alignment.Center,
                ) { Avatar(io.nome, io.colore.persona) }
            }
        }
        Column(Modifier.weight(1f).lontanoDaiBordi()) {
            DatiNonAggiornati(lettura)
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp)) {
                val quanti = famiglia.membri.size
                if (quanti == 1) {
                    StatoVuoto(
                        stringResource(R.string.home_solo, famiglia.nome),
                        azione = Azione(stringResource(R.string.aggiungi_membro), aggiungiMembro).takeIf { dati.amministratore },
                    )
                } else {
                    StatoVuoto(pluralStringResource(R.plurals.home_famiglia, quanti, quanti, famiglia.nome))
                }
            }
        }
    }
}
