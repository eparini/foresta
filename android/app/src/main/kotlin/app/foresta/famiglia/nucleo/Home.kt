package app.foresta.famiglia.nucleo

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.foresta.contratto.models.Briefing
import app.foresta.contratto.models.ContenutoSintesi
import app.foresta.contratto.models.Famiglia
import app.foresta.contratto.models.Novita
import app.foresta.contratto.models.VoceCalendario
import app.foresta.dati.BriefingLetto
import app.foresta.dati.Lettura
import app.foresta.design.Colori
import app.foresta.design.componenti.Avatar
import app.foresta.design.componenti.Azione
import app.foresta.design.componenti.CampoChat
import app.foresta.design.componenti.Divisorio
import app.foresta.design.componenti.FasciaHome
import app.foresta.design.componenti.SchedaAzione
import app.foresta.design.componenti.SchedaElenco
import app.foresta.design.componenti.StatoVuoto
import app.foresta.famiglia.R
import app.foresta.famiglia.caricamento.PERMESSO_NOTIFICHE
import app.foresta.famiglia.caricamento.chiediNotifiche
import app.foresta.famiglia.caricamento.notificheDaChiedere
import app.foresta.famiglia.comuni.Avviso
import app.foresta.famiglia.comuni.AzioneTesto
import app.foresta.famiglia.comuni.DatiMancanti
import app.foresta.famiglia.comuni.DatiNonAggiornati
import app.foresta.famiglia.comuni.Letto
import app.foresta.famiglia.comuni.MargineElenco
import app.foresta.famiglia.comuni.NonAggiornati
import app.foresta.famiglia.comuni.Nota
import app.foresta.famiglia.comuni.RigaApribile
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.comuni.blocco
import app.foresta.famiglia.comuni.giornoPerEsteso
import app.foresta.famiglia.comuni.giornoVicino
import app.foresta.famiglia.comuni.lontanoDaiBordi
import app.foresta.famiglia.comuni.oggiCheCambia
import app.foresta.famiglia.comuni.persona
import app.foresta.famiglia.comuni.statoDi
import app.foresta.famiglia.comuni.statoLetto
import app.foresta.famiglia.contenuti.PannelloVerifica
import app.foresta.famiglia.contenuti.RispostaSalvata
import app.foresta.famiglia.contenuti.VerificaModello
import app.foresta.famiglia.proposte.Proposta
import app.foresta.famiglia.proposte.Proposte
import app.foresta.famiglia.proposte.ProposteModello
import app.foresta.famiglia.proposte.StatoProposte
import app.foresta.famiglia.proposte.VersoProposte
import app.foresta.famiglia.proposte.daMostrare
import app.foresta.famiglia.proposte.proposta
import java.time.LocalDate

/** Dove porta la home. */
class VersoHome(
    val impostazioni: () -> Unit,
    val aggiungiMembro: () -> Unit,
    val contenuto: (String) -> Unit,
    val correggi: (String) -> Unit,
    val daVerificare: () -> Unit,
    /** Un evento o un pagamento. */
    val voce: (VoceCalendario) -> Unit,
    val proposte: VersoProposte,
    /** Quando i contenuti aggiunti sono più di uno. */
    val novita: (Novita) -> Unit,
    val chiedi: () -> Unit,
    /** Nullo se il telefono non sa ascoltare. */
    val parla: (() -> Unit)?,
)

/** La richiesta delle notifiche, che si fa una volta sola. */
class InvitoNotifiche(val attiva: () -> Unit, val nonOra: () -> Unit)

@Composable
fun Home(modello: BriefingModello, verifica: VerificaModello, proposte: ProposteModello, lettura: Lettura, vai: VersoHome) {
    val azione by statoDi(verifica)
    val stato by statoLetto(modello.lettore)
    val risposto by verifica.risposto.collectAsStateWithLifecycle()
    val decise by proposte.stato.collectAsStateWithLifecycle()
    val oggi = oggiCheCambia()
    LaunchedEffect(oggi) {
        // È passata la mezzanotte con la Home davanti: agenda e scadenze sono altre.
        if (modello.lettore.stato.value.dati?.briefing?.giorno?.isBefore(oggi) == true) modello.lettore.aggiorna()
    }
    LifecycleResumeEffect(verifica, proposte) {
        onPauseOrDispose {
            verifica.dimentica()
            proposte.dimentica()
        }
    }
    val io = lettura.dati?.io?.membroId
    HomeContenuto(lettura, stato, risposto, azione, vai, verifica::rispondi, modello.lettore::aggiorna, oggi, invitoNotifiche(), decise) {
        Proposte(proposte, it, io, vai.proposte)
    }
}

/** Il momento giusto è la home, dopo aver visto il briefing: chi ha già scelto, qui o aggiungendo un file, non lo rivede. */
@Composable
private fun invitoNotifiche(): InvitoNotifiche? {
    val contesto = LocalContext.current
    var daChiedere by remember { mutableStateOf(contesto.notificheDaChiedere()) }
    val permesso = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LifecycleResumeEffect(contesto) {
        daChiedere = contesto.notificheDaChiedere()
        onPauseOrDispose {}
    }
    if (!daChiedere) return null
    fun scelto(chiedi: Boolean) {
        daChiedere = false
        if (contesto.chiediNotifiche() && chiedi) permesso.launch(PERMESSO_NOTIFICHE)
    }
    return InvitoNotifiche({ scelto(true) }, { scelto(false) })
}

/**
 * F-HOM-01, F-HOM-02: una decisione alla volta, l'agenda, i pagamenti, le novità degli altri, e il campo
 * della chat sempre in basso. L'ordine delle voci è del server (F-HOM-03).
 *
 * @param mostraProposte la proposta da decidere, se tocca a lei, con l'esito dell'ultima (F-HOM-05).
 */
@Composable
fun HomeContenuto(
    lettura: Lettura,
    stato: Letto<BriefingLetto>,
    risposto: ContenutoSintesi?,
    azione: StatoAzione,
    vai: VersoHome,
    rispondi: (ContenutoSintesi, String) -> Unit,
    riprova: () -> Unit,
    oggi: LocalDate,
    invito: InvitoNotifiche? = null,
    decise: StatoProposte = StatoProposte(),
    mostraProposte: @Composable (List<Proposta>) -> Unit,
) {
    val dati = lettura.dati ?: return
    val famiglia = dati.famiglia ?: return
    val io = dati.mioMembro ?: return
    val briefing = stato.dati?.briefing
    val decisioni = briefing?.decisioni.orEmpty().filter { d ->
        d.contenuto?.let { it.domandaVerifica != null } ?: decise.daMostrare(listOfNotNull(d.proposta())).isNotEmpty()
    }
    val solo = famiglia.membri.size == 1 && dati.amministratore
    val schermata = stringResource(R.string.home)
    Column(Modifier.fillMaxSize().semantics { paneTitle = schermata }.background(Colori.radura).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))) {
        Box(Modifier.background(Colori.alba).lontanoDaiBordi()) {
            FasciaHome(giornoPerEsteso(oggi), briefing?.frase(oggi) ?: stringResource(R.string.home_saluto, io.nome)) {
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
            if (stato.errore != null && briefing != null) NonAggiornati(stato.errore, stato.dati.lettoAlle) else DatiNonAggiornati(lettura)
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = MargineElenco) {
                // Un elenco resta fermo sulla prima riga che si vede: senza questa, una domanda arrivata dopo
                // il resto comparirebbe sopra, fuori dallo schermo.
                item("cima") { Spacer(Modifier.height(1.dp)) }
                if (briefing != null && briefing.giorno != oggi) {
                    blocco("vecchio") { Nota(stringResource(R.string.briefing_vecchio, giornoVicino(briefing.giorno, oggi))) }
                }
                if (risposto != null) blocco("risposto") { RispostaSalvata(risposto) { vai.correggi(risposto.id) } }
                if (azione.avviso != null) blocco("avviso") { Avviso(azione.avviso) }
                val prima = decisioni.firstOrNull()
                val proposta = prima?.proposta()
                if (proposta != null || decise.esito != null) blocco("proposta") { mostraProposte(listOfNotNull(proposta)) }
                if (prima != null) {
                    prima.contenuto?.let { voce ->
                        blocco("decisione") {
                            PannelloVerifica(voce, azione, { rispondi(voce, it) }, { vai.correggi(voce.id) }, { vai.contenuto(voce.id) })
                        }
                    }
                    val altre = decisioni.size + (briefing?.altreDecisioni ?: 0) - 1
                    val contenuti = (maxOf(dati.conteggi?.daVerificare ?: 0, decisioni.count { it.contenuto != null }) - if (prima.contenuto != null) 1 else 0)
                        .coerceIn(0, altre)
                    if (altre > 0) blocco("altre") { InCoda(contenuti, altre - contenuti, vai.daVerificare) }
                }
                if (solo) {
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
                if (briefing == null) {
                    blocco("attesa") { DatiMancanti(stato.errore, stato.inCorso, riprova) }
                } else {
                    voci(briefing, famiglia, oggi, vai, senzaDecisioni = decisioni.isEmpty() && risposto == null && decise.esito == null)
                }
                if (invito != null && briefing != null && !solo && decisioni.isEmpty()) blocco("notifiche") { ChiediNotifiche(invito) }
            }
            Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) { CampoChat(stringResource(R.string.chat_titolo), vai.chiedi, vai.parla) }
        }
    }
}

/** Agenda, pagamenti e novità in una scheda sola, come nell'anteprima. */
private fun LazyListScope.voci(briefing: Briefing, famiglia: Famiglia, oggi: LocalDate, vai: VersoHome, senzaDecisioni: Boolean) {
    val righe = (briefing.agendaDa(oggi) + briefing.pagamenti).map<VoceCalendario, @Composable () -> Unit> { voce ->
        { RigaVoce(voce, famiglia, oggi) { vai.voce(voce) } }
    } + briefing.novita.map { novita ->
        { RigaNovita(novita, famiglia) { novita.contenutoId?.let(vai.contenuto) ?: vai.novita(novita) } }
    }
    if (righe.isNotEmpty()) {
        blocco("voci") {
            SchedaElenco {
                righe.forEachIndexed { indice, riga ->
                    if (indice > 0) Divisorio()
                    riga()
                }
            }
        }
    } else if (senzaDecisioni && briefing.giorno == oggi) {
        blocco("niente") { StatoVuoto(stringResource(R.string.niente_da_segnalare)) } // F-HOM-06
    }
}

/** Le decisioni dopo la prima. I contenuti hanno il loro elenco; le proposte si vedono una alla volta. */
@Composable
private fun InCoda(contenuti: Int, proposte: Int, apriContenuti: () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    if (contenuti > 0) {
        SchedaElenco {
            RigaApribile(pluralStringResource(R.plurals.altri_da_verificare, contenuti, contenuti), altezza = 52.dp, premi = apriContenuti)
        }
    }
    if (proposte > 0) Nota(pluralStringResource(R.plurals.altre_proposte, proposte, proposte))
}

@Composable
private fun ChiediNotifiche(invito: InvitoNotifiche) = Column {
    SchedaAzione(
        stringResource(R.string.notifiche_chiedi),
        stringResource(R.string.notifiche_chiedi_testo),
        Azione(stringResource(R.string.notifiche_attiva), invito.attiva),
    )
    AzioneTesto(stringResource(R.string.non_ora), invito.nonOra)
}
