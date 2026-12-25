package app.foresta.famiglia.nucleo

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.foresta.contratto.models.Invito
import app.foresta.contratto.models.Membro
import app.foresta.contratto.models.Ruolo
import app.foresta.dati.Caricamenti
import app.foresta.dati.Foresta
import app.foresta.dati.Lettura
import app.foresta.dati.StatoCaricamento
import app.foresta.design.Icone
import app.foresta.design.componenti.Avatar
import app.foresta.design.componenti.Divisorio
import app.foresta.design.componenti.SchedaElenco
import app.foresta.famiglia.R
import app.foresta.famiglia.accesso.AccessoGoogle
import app.foresta.famiglia.accesso.esciDaForesta
import app.foresta.famiglia.comuni.AvatarInAttesa
import app.foresta.famiglia.comuni.DialogoConferma
import app.foresta.famiglia.comuni.ModelloAzioni
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.comuni.Pagina
import app.foresta.famiglia.comuni.PulsanteLargo
import app.foresta.famiglia.comuni.RigaApribile
import app.foresta.famiglia.comuni.TitoloSezione
import app.foresta.famiglia.comuni.persona
import app.foresta.famiglia.comuni.scadenza
import app.foresta.famiglia.contenuti.nome
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

class ImpostazioniModello(
    private val foresta: Foresta,
    operazioni: Operazioni,
    private val google: AccessoGoogle,
    caricamenti: Caricamenti,
    noteEScansioni: Flow<Int> = flowOf(0),
) : ModelloAzioni(operazioni) {
    /** I file che restano indietro se si esce adesso: anche quelli falliti o da decidere. */
    val inSospeso: StateFlow<Int> = caricamenti.file.map { tutti -> tutti.count { it.stato != StatoCaricamento.CARICATO } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    /** Note vocali e scansioni non ancora in coda: restano sul telefono, solo per chi le ha fatte. */
    val daSalvare: StateFlow<Int> = noteEScansioni.stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    fun esci() = esegui(chiudeSessione = true) { mio -> esciDaForesta(mio, foresta, google) }
}

@Composable
fun Impostazioni(
    modello: ImpostazioniModello,
    lettura: Lettura,
    indietro: () -> Unit,
    apriMembro: (String) -> Unit,
    apriInvito: (String) -> Unit,
    aggiungi: () -> Unit,
    apriAree: () -> Unit,
    apriCestino: () -> Unit,
) {
    val inSospeso by modello.inSospeso.collectAsStateWithLifecycle()
    val daSalvare by modello.daSalvare.collectAsStateWithLifecycle()
    val contesto = LocalContext.current
    var accese by remember { mutableStateOf(true) }
    LifecycleResumeEffect(contesto) {
        accese = NotificationManagerCompat.from(contesto).areNotificationsEnabled()
        onPauseOrDispose {}
    }
    ImpostazioniContenuto(
        lettura, indietro, apriMembro, apriInvito, aggiungi, apriAree, apriCestino, modello::esci, inSospeso, accese, contesto::apriNotifiche,
        daSalvare = daSalvare,
    )
}

/** F-IMP-08, F-NOT-05: i canali si regolano nella pagina di Android. */
private fun Context.apriNotifiche() =
    startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))

/** F-IMP-02, F-IMP-07, F-IMP-08. Le voci non ancora pronte non si mostrano. */
@Composable
fun ImpostazioniContenuto(
    lettura: Lettura,
    indietro: () -> Unit,
    apriMembro: (String) -> Unit,
    apriInvito: (String) -> Unit,
    aggiungi: () -> Unit,
    apriAree: () -> Unit,
    apriCestino: () -> Unit,
    esci: () -> Unit,
    inSospeso: Int = 0,
    notificheAccese: Boolean = true,
    apriNotifiche: () -> Unit = {},
    daSalvare: Int = 0,
) {
    val dati = lettura.dati ?: return
    val famiglia = dati.famiglia ?: return
    var esce by rememberSaveable { mutableStateOf(false) }
    Pagina(stringResource(R.string.impostazioni), indietro, lettura = lettura) {
        TitoloSezione(stringResource(R.string.impostazioni_famiglia))
        SchedaElenco {
            famiglia.membri.forEachIndexed { indice, membro ->
                if (indice > 0) Divisorio()
                RigaApribile(
                    membro.nome,
                    dettaglio = statoDi(membro, dati.invitoDi(membro.id)),
                    premi = { apriMembro(membro.id) }.takeIf { dati.amministratore || membro.id == dati.io.membroId },
                ) { Avatar(membro.nome, membro.colore.persona) }
            }
            // Chi collega un account a un membro che c'è già compare una volta sola, sopra.
            famiglia.inviti.filter { i -> famiglia.membri.none { it.id == i.membroId } }.forEach { invito ->
                Divisorio()
                RigaApribile(
                    invito.nome,
                    dettaglio = stringResource(R.string.stato_invito, scadenza(invito.scadeIl)),
                    premi = { apriInvito(invito.id) }.takeIf { dati.amministratore },
                ) { AvatarInAttesa(invito.nome) }
            }
        }
        if (dati.amministratore) PulsanteLargo(stringResource(R.string.aggiungi_membro), aggiungi, icona = Icone.aggiungi)
        TitoloSezione(stringResource(R.string.impostazioni_app))
        SchedaElenco {
            if (dati.amministratore) {
                RigaApribile(
                    stringResource(R.string.aree),
                    valore = famiglia.aree.count { !it.archiviata }.toString(),
                    altezza = 52.dp,
                    premi = apriAree,
                )
                Divisorio()
            }
            RigaApribile(
                stringResource(R.string.cestino),
                valore = dati.conteggi?.cestino?.toString(),
                altezza = 52.dp,
                premi = apriCestino,
            )
            Divisorio()
            RigaApribile(
                stringResource(R.string.notifiche),
                valore = stringResource(if (notificheAccese) R.string.notifiche_attive else R.string.notifiche_spente),
                altezza = 52.dp,
                premi = apriNotifiche,
            )
            Divisorio()
            RigaApribile(stringResource(R.string.esci), altezza = 52.dp, premi = { esce = true })
        }
    }
    if (esce) {
        DialogoConferma(
            stringResource(R.string.esci_titolo),
            listOfNotNull(
                stringResource(R.string.esci_testo),
                if (inSospeso > 0) pluralStringResource(R.plurals.esci_in_sospeso, inSospeso, inSospeso) else null,
                if (daSalvare > 0) pluralStringResource(R.plurals.esci_da_salvare, daSalvare, daSalvare) else null,
            ).joinToString("\n\n"),
            stringResource(R.string.esci),
            true, // Uscire è l'unica azione di questa schermata.
            esci,
        ) { esce = false }
    }
}

@Composable
private fun statoDi(membro: Membro, invito: Invito?): String = when {
    invito != null -> stringResource(R.string.stato_invito, scadenza(invito.scadeIl))
    !membro.haAccount -> stringResource(R.string.stato_senza_account)
    membro.ruolo == Ruolo.amministratore -> stringResource(R.string.stato_amministratore)
    else -> stringResource(R.string.stato_usa_app)
}
