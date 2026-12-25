package app.foresta.famiglia.nucleo

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Invito
import app.foresta.contratto.models.Membro
import app.foresta.contratto.models.Ruolo
import app.foresta.dati.Caricamenti
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Foresta
import app.foresta.dati.Lettura
import app.foresta.dati.StatoCaricamento
import app.foresta.design.Icone
import app.foresta.design.componenti.Avatar
import app.foresta.design.componenti.AzioneDistruttiva
import app.foresta.design.componenti.CampoTesto
import app.foresta.design.componenti.Divisorio
import app.foresta.design.componenti.SchedaElenco
import app.foresta.famiglia.R
import app.foresta.famiglia.accesso.AccessoGoogle
import app.foresta.famiglia.accesso.esciDaForesta
import app.foresta.famiglia.comuni.AvatarInAttesa
import app.foresta.famiglia.comuni.Avviso
import app.foresta.famiglia.comuni.DialogoConferma
import app.foresta.famiglia.comuni.ModelloAzioni
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.comuni.Pagina
import app.foresta.famiglia.comuni.PulsanteLargo
import app.foresta.famiglia.comuni.RigaApribile
import app.foresta.famiglia.comuni.StatoAzione
import app.foresta.famiglia.comuni.TitoloSezione
import app.foresta.famiglia.comuni.persona
import app.foresta.famiglia.comuni.scadenza
import app.foresta.famiglia.comuni.statoDi
import app.foresta.famiglia.contenuti.nome
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn

/**
 * Ciò che resta indietro se si esce adesso.
 *
 * @property file anche quelli falliti o da decidere.
 * @property daSalvare note vocali e scansioni non ancora in coda.
 * @property forseListe ci sono modifiche alle liste che non si aprono: non si sa quante, né se sono sue.
 */
data class InSospeso(val file: Int = 0, val daSalvare: Int = 0, val liste: Int = 0, val forseListe: Boolean = false)

fun inSospeso(caricamenti: Caricamenti, foresta: Foresta, noteEScansioni: Flow<Int>): Flow<InSospeso> =
    combine(caricamenti.file, noteEScansioni, foresta.liste.stato) { file, daSalvare, liste ->
        InSospeso(file.count { it.stato != StatoCaricamento.CARICATO }, daSalvare, liste.inAttesa, liste.bloccate)
    }

/**
 * Vale per chi esce e per chi toglie sé stesso dalla famiglia: file e note sono di quella persona in quella
 * famiglia, le modifiche alle liste si perdono in tutti e due i casi.
 *
 * @param lascia vero per chi lascia la famiglia: rientrare con lo stesso account non basta.
 */
@Composable
fun testoUscita(inizio: String, inSospeso: InSospeso, lascia: Boolean = false): String = listOfNotNull(
    inizio,
    inSospeso.file.takeIf { it > 0 }?.let {
        pluralStringResource(if (lascia) R.plurals.rimuovi_te_in_sospeso else R.plurals.esci_in_sospeso, it, it)
    },
    inSospeso.daSalvare.takeIf { it > 0 }?.let {
        pluralStringResource(if (lascia) R.plurals.rimuovi_te_da_salvare else R.plurals.esci_da_salvare, it, it)
    },
    when {
        inSospeso.forseListe -> stringResource(R.string.esci_forse_liste)
        inSospeso.liste > 0 -> pluralStringResource(R.plurals.esci_liste, inSospeso.liste, inSospeso.liste)
        else -> null
    },
).joinToString("\n\n")

class ImpostazioniModello(
    private val foresta: Foresta,
    operazioni: Operazioni,
    private val google: AccessoGoogle,
    caricamenti: Caricamenti,
    noteEScansioni: Flow<Int> = flowOf(0),
) : ModelloAzioni(operazioni) {
    val inSospeso: StateFlow<InSospeso> = inSospeso(caricamenti, foresta, noteEScansioni).stateIn(viewModelScope, SharingStarted.Eagerly, InSospeso())

    /** F-ESP-02. Se riesce lo dice la schermata di accesso. */
    fun eliminaFamiglia(nome: String) = esegui(
        chiudeSessione = true,
        rimedio = { errore ->
            // La finestra accetta solo il nome letto: se il server lo rifiuta, intanto è cambiato.
            (errore is ErroreForesta.Rifiutato && errore.codice == CodiceErrore.dati_non_validi).also { if (it) avvisa(R.string.elimina_famiglia_nome_cambiato) }
        },
    ) { mio -> foresta.eliminaFamiglia(mio, nome) }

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
    apriEsporta: () -> Unit,
) {
    val azione by statoDi(modello)
    val inSospeso by modello.inSospeso.collectAsStateWithLifecycle()
    val contesto = LocalContext.current
    var accese by remember { mutableStateOf(true) }
    var protetto by remember { mutableStateOf(true) }
    LifecycleResumeEffect(contesto) {
        accese = NotificationManagerCompat.from(contesto).areNotificationsEnabled()
        protetto = contesto.getSystemService(KeyguardManager::class.java).isDeviceSecure
        onPauseOrDispose {}
    }
    ImpostazioniContenuto(
        lettura, indietro, apriMembro, apriInvito, aggiungi, apriAree, apriCestino, modello::esci, inSospeso, accese, contesto::apriNotifiche,
        protetto, contesto::apriSicurezza, apriEsporta, azione, modello::eliminaFamiglia,
    )
}

/** F-IMP-08, F-NOT-05: i canali si regolano nella pagina di Android. */
private fun Context.apriNotifiche() =
    startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))

/** F-SIC-01: il blocco schermo è di Android, l'app lo usa soltanto. */
private fun Context.apriSicurezza() = startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))

/** F-IMP-02, F-IMP-07, F-IMP-08. */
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
    inSospeso: InSospeso = InSospeso(),
    notificheAccese: Boolean = true,
    apriNotifiche: () -> Unit = {},
    protetto: Boolean = true,
    apriSicurezza: () -> Unit = {},
    apriEsporta: () -> Unit = {},
    azione: StatoAzione = StatoAzione(),
    eliminaFamiglia: (nome: String) -> Unit = {},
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
            RigaApribile(
                stringResource(R.string.blocco),
                dettaglio = if (protetto) null else stringResource(R.string.blocco_spento_testo),
                valore = stringResource(if (protetto) R.string.blocco_attivo else R.string.blocco_spento),
                altezza = 52.dp,
                premi = apriSicurezza,
            )
            if (dati.amministratore) {
                Divisorio()
                RigaApribile(stringResource(R.string.esporta), altezza = 52.dp, premi = apriEsporta)
            }
            Divisorio()
            RigaApribile(stringResource(R.string.esci), altezza = 52.dp, premi = { esce = true })
        }
        Avviso(azione.avviso)
        if (dati.amministratore) EliminaFamiglia(famiglia.nome, inSospeso, azione, eliminaFamiglia)
    }
    if (esce) {
        DialogoConferma(
            stringResource(R.string.esci_titolo),
            testoUscita(stringResource(R.string.esci_testo), inSospeso),
            stringResource(R.string.esci),
            true, // Uscire è l'unica azione di questa schermata.
            esci,
        ) { esce = false }
    }
}

/** F-ESP-02: in fondo, lontana dal pulsante principale, e con due conferme. */
@Composable
private fun EliminaFamiglia(nome: String, inSospeso: InSospeso, azione: StatoAzione, elimina: (String) -> Unit) {
    var avvisa by rememberSaveable { mutableStateOf(false) }
    var chiedeNome by rememberSaveable { mutableStateOf(false) }
    AzioneDistruttiva(
        stringResource(if (azione.inCorso) R.string.elimina_famiglia_in_corso else R.string.elimina_famiglia),
        { avvisa = true },
        Modifier.fillMaxWidth(),
        abilitata = !azione.inCorso,
    )
    if (avvisa) {
        DialogoConferma(
            stringResource(R.string.elimina_famiglia_titolo, nome),
            listOfNotNull(
                stringResource(R.string.elimina_famiglia_testo),
                stringResource(R.string.elimina_famiglia_prima),
                stringResource(R.string.elimina_famiglia_sospeso).takeIf { inSospeso != InSospeso() },
            ).joinToString("\n\n"),
            stringResource(R.string.elimina_famiglia_continua),
            !azione.inCorso,
            { chiedeNome = true },
        ) { avvisa = false }
    }
    if (chiedeNome) {
        val campo = rememberTextFieldState()
        DialogoConferma(
            stringResource(R.string.elimina_famiglia_nome_titolo),
            stringResource(R.string.elimina_famiglia_nome_testo, nome),
            stringResource(R.string.elimina_famiglia_per_sempre),
            !azione.inCorso && stessoNome(campo.text, nome),
            { elimina(campo.text.trim().toString()) },
            scelta = { CampoTesto(stringResource(R.string.elimina_famiglia_nome), campo) },
        ) { chiedeNome = false }
    }
}

/** Come il server: spazi ai bordi e maiuscole non contano. */
private fun stessoNome(scritto: CharSequence, nome: String) = scritto.trim().toString().equals(nome.trim(), ignoreCase = true)

@Composable
private fun statoDi(membro: Membro, invito: Invito?): String = when {
    invito != null -> stringResource(R.string.stato_invito, scadenza(invito.scadeIl))
    !membro.haAccount -> stringResource(R.string.stato_senza_account)
    membro.ruolo == Ruolo.amministratore -> stringResource(R.string.stato_amministratore)
    else -> stringResource(R.string.stato_usa_app)
}
