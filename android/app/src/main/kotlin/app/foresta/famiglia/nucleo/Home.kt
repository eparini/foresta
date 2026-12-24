package app.foresta.famiglia.nucleo

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.foresta.contratto.models.ContenutoSintesi
import app.foresta.dati.Lettura
import app.foresta.design.Colori
import app.foresta.design.componenti.Avatar
import app.foresta.design.componenti.Azione
import app.foresta.design.componenti.CampoChat
import app.foresta.design.componenti.FasciaHome
import app.foresta.design.componenti.SchedaElenco
import app.foresta.design.componenti.StatoVuoto
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.Avviso
import app.foresta.famiglia.comuni.AzioneTesto
import app.foresta.famiglia.comuni.MargineElenco
import app.foresta.famiglia.comuni.RigaApribile
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.comuni.TitoloSezione
import app.foresta.famiglia.comuni.blocco
import app.foresta.famiglia.comuni.giornoPerEsteso
import app.foresta.famiglia.comuni.lontanoDaiBordi
import app.foresta.famiglia.comuni.persona
import app.foresta.famiglia.comuni.statoDi
import app.foresta.famiglia.contenuti.ElencoModello
import app.foresta.famiglia.contenuti.ElencoNonAggiornato
import app.foresta.famiglia.contenuti.PannelloVerifica
import app.foresta.famiglia.contenuti.RigaContenuto
import app.foresta.famiglia.contenuti.RispostaSalvata
import app.foresta.famiglia.contenuti.StatoElenco
import app.foresta.famiglia.contenuti.VerificaModello
import app.foresta.famiglia.contenuti.nome
import app.foresta.famiglia.contenuti.statoElenco
import app.foresta.famiglia.contenuti.voci
import java.time.LocalDate

/** Dove porta la home. */
class VersoHome(
    val impostazioni: () -> Unit,
    val aggiungiMembro: () -> Unit,
    val aggiungi: () -> Unit,
    val contenuto: (String) -> Unit,
    val correggi: (String) -> Unit,
    val daVerificare: () -> Unit,
    val archivio: () -> Unit,
    val chiedi: () -> Unit,
    /** Nullo se il telefono non sa ascoltare. */
    val parla: (() -> Unit)?,
)

@Composable
fun Home(verifica: VerificaModello, incerti: ElencoModello, ultimi: ElencoModello, lettura: Lettura, vai: VersoHome) {
    val azione by statoDi(verifica)
    val daVerificare by statoElenco(incerti)
    val arrivi by statoElenco(ultimi)
    val risposto by verifica.risposto.collectAsStateWithLifecycle()
    LifecycleResumeEffect(verifica) { onPauseOrDispose { verifica.dimentica() } }
    HomeContenuto(lettura, daVerificare, arrivi, risposto, azione, vai, verifica::rispondi, ultimi::aggiorna)
}

/**
 * Contenuti da verificare, ultimi arrivi e il campo della chat, sempre in basso. Il briefing, che si
 * apre anche senza rete, arriva con la sua fase.
 */
@Composable
fun HomeContenuto(
    lettura: Lettura,
    daVerificare: StatoElenco,
    arrivi: StatoElenco,
    risposto: ContenutoSintesi?,
    azione: StatoAzione,
    vai: VersoHome,
    rispondi: (ContenutoSintesi, String) -> Unit,
    riprova: () -> Unit,
    oggi: LocalDate = LocalDate.now(),
) {
    val dati = lettura.dati ?: return
    val famiglia = dati.famiglia ?: return
    val io = dati.mioMembro ?: return
    val incerti = daVerificare.voci.orEmpty()
    Column(Modifier.fillMaxSize().background(Colori.radura).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))) {
        Box(Modifier.background(Colori.alba).lontanoDaiBordi()) {
            FasciaHome(giornoPerEsteso(oggi), stringResource(R.string.home_saluto, io.nome)) {
                val descrizione = stringResource(R.string.impostazioni)
                Box(
                    Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = vai.impostazioni)
                        .semantics { contentDescription = descrizione },
                    contentAlignment = Alignment.Center,
                ) { Avatar(io.nome, io.colore.persona) }
            }
        }
        Column(Modifier.weight(1f).lontanoDaiBordi()) {
            ElencoNonAggiornato(lettura, arrivi)
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = MargineElenco) {
                // Un elenco resta fermo sulla prima riga che si vede: senza questa, una domanda arrivata dopo
                // gli altri contenuti comparirebbe sopra, fuori dallo schermo.
                item("cima") { Spacer(Modifier.height(1.dp)) }
                if (risposto != null) blocco("risposto") { RispostaSalvata(risposto) { vai.correggi(risposto.id) } }
                if (azione.avviso != null) blocco("avviso") { Avviso(azione.avviso) }
                incerti.firstOrNull()?.let { voce ->
                    blocco("decisione") {
                        PannelloVerifica(voce, azione, { rispondi(voce, it) }, { vai.correggi(voce.id) }, { vai.contenuto(voce.id) })
                    }
                }
                val altri = maxOf(dati.conteggi?.daVerificare ?: 0, incerti.size) - 1
                if (incerti.isNotEmpty() && altri > 0) {
                    blocco("altri") {
                        SchedaElenco {
                            RigaApribile(
                                pluralStringResource(R.plurals.altri_da_verificare, altri, altri),
                                altezza = 52.dp,
                                premi = vai.daVerificare,
                            )
                        }
                    }
                }
                if (famiglia.membri.size == 1 && dati.amministratore) {
                    blocco("soli") {
                        SchedaElenco {
                            RigaApribile(
                                stringResource(R.string.aggiungi_membro),
                                dettaglio = stringResource(R.string.home_solo, famiglia.nome),
                                premi = vai.aggiungiMembro,
                            )
                        }
                    }
                }
                blocco("ultimi") { TitoloSezione(stringResource(R.string.ultimi_arrivi)) }
                // Le altre pagine stanno nell'archivio.
                voci(arrivi.copy(cursore = null), riprova, {}, vuoto = {
                    StatoVuoto(stringResource(R.string.home_vuota), azione = Azione(stringResource(R.string.aggiungi_primo), vai.aggiungi))
                }) { voce -> RigaContenuto(voce, famiglia, { vai.contenuto(voce.id) }) }
                if (arrivi.cursore != null) blocco("tutto") { AzioneTesto(stringResource(R.string.vedi_archivio), vai.archivio) }
            }
            Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) { CampoHome(vai.chiedi, vai.parla) }
        }
    }
}

/** Apre la conversazione. `CampoChat` ha sempre il microfono: senza riconoscimento vocale si disegna qui. */
@Composable
private fun CampoHome(chiedi: () -> Unit, parla: (() -> Unit)?) {
    val suggerimento = stringResource(R.string.chat_titolo)
    if (parla != null) return CampoChat(suggerimento, chiedi, parla)
    Box(
        Modifier
            .fillMaxWidth()
            .clip(CircleShape)
            .background(Colori.carta)
            .clickable(role = Role.Button, onClick = chiedi)
            .heightIn(min = 56.dp)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(suggerimento, color = Colori.muschio)
    }
}
