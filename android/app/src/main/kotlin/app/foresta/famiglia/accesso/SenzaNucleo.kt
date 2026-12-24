package app.foresta.famiglia.accesso

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.foresta.contratto.models.InvitoRicevuto
import app.foresta.dati.Foresta
import app.foresta.design.Colori
import app.foresta.design.Forme
import app.foresta.design.Stili
import app.foresta.design.componenti.StilePulsante
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.AvatarGrande
import app.foresta.famiglia.comuni.Avviso
import app.foresta.famiglia.comuni.AzioneTesto
import app.foresta.famiglia.comuni.DialogoConferma
import app.foresta.famiglia.comuni.ModelloAzioni
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.comuni.PaginaAlba
import app.foresta.famiglia.comuni.PulsanteLargo
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.comuni.statoDi
import app.foresta.famiglia.comuni.TitoloGrande
import app.foresta.famiglia.comuni.persona
import app.foresta.famiglia.comuni.testoDi

/** F-NUC-02, F-NUC-11. Dopo ogni risposta il profilo si rilegge e la radice cambia schermata. */
class InvitoModello(private val foresta: Foresta, operazioni: Operazioni, private val google: AccessoGoogle) : ModelloAzioni(operazioni) {
    fun accetta(id: String) = esegui(rimedio = ::segnalaRifiuto) { foresta.accettaInvito(it, id) }
    fun rifiuta(id: String) = esegui(rimedio = ::segnalaRifiuto) { foresta.rifiutaInvito(it, id) }
    fun controlla() = esegui {
        foresta.aggiorna()
        foresta.lettura.value.errore?.let { avvisa(testoDi(it)) }
    }
    fun cambiaAccount() = esegui(chiudeSessione = true) { mio -> esciDaForesta(mio, foresta, google) }
}

@Composable
fun Invito(modello: InvitoModello, invito: InvitoRicevuto, email: String) {
    val stato by statoDi(modello)
    InvitoContenuto(invito, email, stato, { modello.accetta(invito.id) }, { modello.rifiuta(invito.id) }, modello::cambiaAccount)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InvitoContenuto(
    invito: InvitoRicevuto,
    email: String,
    stato: StatoAzione,
    accetta: () -> Unit,
    rifiuta: () -> Unit,
    cambiaAccount: () -> Unit,
) {
    var chiede by rememberSaveable { mutableStateOf(false) }
    PaginaAlba(
        piede = {
            Avviso(stato.avviso)
            PulsanteLargo(stringResource(R.string.invito_entra), accetta, abilitato = !stato.inCorso)
            AzioneTesto(stringResource(R.string.invito_rifiuta), { chiede = true }, abilitata = !stato.inCorso)
            AzioneTesto(stringResource(R.string.cambia_account), cambiaAccount, abilitata = !stato.inCorso)
        },
    ) {
        FlowRow(Modifier.padding(start = 4.dp), horizontalArrangement = Arrangement.spacedBy((-10).dp)) {
            invito.membri.forEach {
                AvatarGrande(
                    it.nome,
                    it.colore.persona,
                    Modifier.background(Colori.alba, CircleShape).padding(4.dp),
                    misura = 56.dp,
                )
            }
        }
        Text(
            if (invito.invitatoDa.isBlank()) {
                stringResource(R.string.invito_titolo_anonimo)
            } else {
                stringResource(R.string.invito_titolo, invito.invitatoDa)
            },
            Modifier.padding(horizontal = 4.dp).semantics { heading() },
            style = TitoloGrande,
        )
        Text(
            stringResource(R.string.invito_membri, invito.famigliaNome, invito.membri.joinToString { it.nome }),
            Modifier.padding(horizontal = 4.dp),
        )
        Column(
            Modifier.fillMaxWidth().clip(Forme.scheda).background(Colori.carta).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(conInizio(stringResource(R.string.invito_vedrai), stringResource(R.string.invito_vedrai_cosa)))
            Text(conInizio(stringResource(R.string.invito_vedranno), stringResource(R.string.invito_vedranno_cosa)))
        }
        Text(stringResource(R.string.invito_account, email), Modifier.padding(horizontal = 4.dp), style = Stili.dettaglio)
    }
    if (chiede) {
        DialogoConferma(
            stringResource(R.string.invito_rifiuta_titolo),
            stringResource(R.string.invito_rifiuta_testo),
            stringResource(R.string.invito_rifiuta_conferma),
            !stato.inCorso,
            rifiuta,
        ) { chiede = false }
    }
}

private fun conInizio(evidenza: String, resto: String) = buildAnnotatedString {
    withStyle(SpanStyle(fontWeight = Stili.voce.fontWeight)) { append(evidenza) }
    append(" ")
    append(resto)
}

/** F-NUC-03: né inviti né permesso di creare una famiglia. */
@Composable
fun Attesa(modello: InvitoModello, email: String) {
    val stato by statoDi(modello)
    AttesaContenuto(email, stato, modello::controlla, modello::cambiaAccount)
}

@Composable
fun AttesaContenuto(email: String, stato: StatoAzione, controlla: () -> Unit, cambiaAccount: () -> Unit) = PaginaAlba(
    piede = {
        Avviso(stato.avviso)
        PulsanteLargo(
            stringResource(R.string.attesa_controlla),
            controlla,
            stile = StilePulsante.PRINCIPALE,
            abilitato = !stato.inCorso,
        )
        AzioneTesto(stringResource(R.string.cambia_account), cambiaAccount, abilitata = !stato.inCorso)
    },
) {
    Text(
        stringResource(R.string.attesa_titolo),
        Modifier.padding(horizontal = 4.dp).semantics { heading() },
        style = TitoloGrande,
    )
    Text(stringResource(R.string.attesa_testo), Modifier.padding(horizontal = 4.dp))
    Text(stringResource(R.string.invito_account, email), Modifier.padding(horizontal = 4.dp), style = Stili.dettaglio)
}
