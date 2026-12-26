package app.foresta.famiglia.caricamento

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.runtime.Composable
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import app.foresta.dati.Caricamenti
import app.foresta.dati.Fermo
import app.foresta.dati.FileInCarico
import app.foresta.dati.StatoCaricamento
import app.foresta.dati.StatoCoda
import app.foresta.dati.riprovabile
import app.foresta.famiglia.ConDipendenze
import app.foresta.famiglia.Dipendenze
import app.foresta.famiglia.MainActivity
import app.foresta.famiglia.R
import app.foresta.famiglia.Verso
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Che cosa dire con l'app chiusa. Solo numeri: niente nomi di file, che si leggerebbero sulla schermata bloccata (F-NOT-04). */
sealed interface AvvisoCoda {
    data class Avanzamento(val totale: Int, val fatti: Int, val percento: Int) : AvvisoCoda
    data class SenzaRete(val quanti: Int) : AvvisoCoda
    data object Riprovo : AvvisoCoda
}

/** F-ACQ-13. Contano gli invii non ancora finiti: "1 di 2 completato". Nullo se non c'è nulla da dire. */
fun avvisoDi(file: List<FileInCarico>, coda: StatoCoda, connesso: Boolean): AvvisoCoda? {
    val inAttesa = file.filter { it.stato == StatoCaricamento.IN_ATTESA }
    if (inAttesa.isEmpty()) return null
    if (!coda.inCorso) {
        return when {
            !connesso || coda.fermo == Fermo.RETE -> AvvisoCoda.SenzaRete(inAttesa.size)
            coda.fermo == Fermo.SERVIZIO -> AvvisoCoda.Riprovo
            else -> null // Sta per partire.
        }
    }
    val lotti = inAttesa.map { it.lottoId }.toSet()
    val contati = file.filter { it.lottoId in lotti && it.stato in setOf(StatoCaricamento.IN_ATTESA, StatoCaricamento.CARICATO) }
    return AvvisoCoda.Avanzamento(
        contati.size,
        contati.count { it.stato == StatoCaricamento.CARICATO },
        (contati.sumOf { it.inviati } * 100 / contati.sumOf { it.byte }.coerceAtLeast(1)).toInt(),
    )
}

/** Prima di Android 13 non esiste: `ContextCompat` guarda allora se le notifiche sono accese. */
@SuppressLint("InlinedApi")
const val PERMESSO_NOTIFICHE = Manifest.permission.POST_NOTIFICATIONS

/** F-ACQ-13. Un canale solo e senza suono (F-NOT-05). */
class Notifiche(private val contesto: Context, private val caricamenti: Caricamenti, private val connesso: () -> Boolean) {
    private val gestore = NotificationManagerCompat.from(contesto)

    /** Le schermate davanti che mostrano già l'avanzamento. */
    private val schermate = MutableStateFlow(0)
    val nascosto: Flow<Boolean> = schermate.map { it == 0 }.distinctUntilChanged()

    private val _aperture = MutableStateFlow(0)

    /** Cambia ogni volta che l'app torna davanti: ciò che Android vietava dallo sfondo ora è permesso. */
    val aperture: StateFlow<Int> = _aperture.asStateFlow()

    fun appDavanti() = _aperture.update { it + 1 }

    init {
        gestore.createNotificationChannel(
            NotificationChannelCompat.Builder(CANALE, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(contesto.getString(R.string.canale_caricamenti))
                .setDescription(contesto.getString(R.string.canale_caricamenti_testo))
                .setShowBadge(false)
                .build(),
        )
    }

    fun davanti(si: Boolean) = schermate.update { if (si) it + 1 else it - 1 }

    fun osserva(ambito: CoroutineScope) = ambito.launch(Dispatchers.Default) {
        combine(caricamenti.file, caricamenti.coda, caricamenti.mancanti, nascosto) { file, coda, mancanti, nascosto ->
            if (nascosto) Triple(file, coda, mancanti.persi) else null
        }.distinctUntilChanged().conflate().collect { stato ->
            val file = stato?.first.orEmpty()
            val avviso = stato?.let { avvisoDi(file, it.second, connesso()) }
            // Mai insieme: prima si toglie, poi si mette.
            if (avviso is AvvisoCoda.Avanzamento) {
                mostra(FERMO, null)
                mostra(AVANZAMENTO, notifica(avviso))
            } else {
                mostra(AVANZAMENTO, null)
                mostra(FERMO, avviso?.let(::notifica))
            }
            val falliti = file.count { it.stato == StatoCaricamento.FALLITO }
            val riprovabili = file.any { it.stato == StatoCaricamento.FALLITO && it.causa.riprovabile }
            mostra(FALLITI, if (falliti == 0) null else falliti(falliti, riprovabili))
            val doppioni = file.count { it.stato == StatoCaricamento.DOPPIONE }
            mostra(DOPPIONI, if (doppioni == 0) null else doppioni(doppioni))
            mostra(PERSI, if (stato?.third == true) persi() else null)
            if (avviso is AvvisoCoda.Avanzamento) delay(PAUSA) // L'avanzamento cambia di continuo, e Android scarta le notifiche troppo fitte.
        }
    }

    private fun mostra(id: Int, notifica: Notification?) {
        val permesso = ContextCompat.checkSelfPermission(contesto, PERMESSO_NOTIFICHE) ==
            PackageManager.PERMISSION_GRANTED
        when {
            notifica == null -> gestore.cancel(id)
            permesso -> gestore.notify(id, notifica)
        }
    }

    /** Quella che tiene viva l'app: dev'esserci anche se nel frattempo non c'è più nulla da dire. */
    suspend fun avanzamento(): Notification {
        val avviso = avvisoDi(caricamenti.file.first(), StatoCoda(inCorso = true), connesso = true)
        return notifica(avviso ?: AvvisoCoda.Avanzamento(1, 0, 0))
    }

    private fun notifica(avviso: AvvisoCoda): Notification = when (avviso) {
        is AvvisoCoda.Avanzamento -> base(
            plurale(R.plurals.notifica_carico, avviso.totale),
            contesto.resources.getQuantityString(R.plurals.notifica_completati, avviso.fatti, avviso.fatti, avviso.totale),
        ).setProgress(100, avviso.percento, false).setCategory(NotificationCompat.CATEGORY_PROGRESS).setOngoing(true)
        is AvvisoCoda.SenzaRete ->
            base(contesto.getString(R.string.carico_senza_rete), plurale(R.plurals.notifica_partono, avviso.quanti))
        AvvisoCoda.Riprovo -> base(contesto.getString(R.string.notifica_riprovo), contesto.getString(R.string.notifica_riprovo_testo))
    }.build()

    private fun falliti(quanti: Int, riprovabili: Boolean): Notification {
        val costruttore = base(plurale(R.plurals.notifica_falliti, quanti), plurale(R.plurals.notifica_sul_telefono, quanti))
        if (riprovabili) {
            val riprova = PendingIntent.getBroadcast(
                contesto, 0, Intent(contesto, RiprovaCaricamenti::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            costruttore.addAction(0, contesto.getString(R.string.riprova), riprova)
        }
        return costruttore.build()
    }

    private fun doppioni(quanti: Int) =
        base(plurale(R.plurals.notifica_doppioni, quanti), contesto.getString(R.string.notifica_scegli)).build()

    /** Chi la scarta l'ha vista: non torna, nemmeno in Aggiungi. */
    private fun persi(): Notification {
        val chiudi = PendingIntent.getBroadcast(contesto, 0, Intent(contesto, ChiudiPersi::class.java), PendingIntent.FLAG_IMMUTABLE)
        return base(contesto.getString(R.string.notifica_persi), contesto.getString(R.string.notifica_persi_testo))
            .setDeleteIntent(chiudi).build()
    }

    private fun base(titolo: String, testo: String): NotificationCompat.Builder {
        val apri = PendingIntent.getActivity(
            contesto,
            0,
            Intent(contesto, MainActivity::class.java).setAction(Verso.AZIONE_AGGIUNGI).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(contesto, CANALE)
            .setSmallIcon(R.drawable.ic_stat_foresta)
            .setColor(contesto.getColor(R.color.bosco))
            .setContentTitle(titolo)
            .setContentText(testo)
            .setContentIntent(apri)
            .setSilent(true)
            .setOnlyAlertOnce(true)
    }

    private fun plurale(testo: Int, quanti: Int) = contesto.resources.getQuantityString(testo, quanti, quanti)

    companion object {
        const val CANALE = "caricamenti"

        /** È anche quella del servizio in primo piano: quando il lavoro finisce, Android la toglie. */
        const val AVANZAMENTO = 1
        const val FALLITI = 2
        const val DOPPIONI = 3

        /** Il lavoro è fermo e riprende da solo. Deve restare quando il servizio finisce. */
        const val FERMO = 4
        const val PERSI = 5
        private const val PAUSA = 500L
    }
}

/**
 * Vero se la rete c'è e porta davvero fuori.
 *
 * Su alcuni telefoni chiederlo lancia `SecurityException`: allora non si sa, e vale vero. Così si prova, e a dire se la
 * rete c'è è il server. Con falso la coda dei caricamenti si crederebbe sempre senza rete: un file che non passa non
 * conterebbe mai come fallito e si riproverebbe per sempre.
 */
fun Context.connesso(): Boolean = connesso(NetworkCapabilities.NET_CAPABILITY_VALIDATED)

/** Come sopra, ma può bastare una rete che ha solo [capacita]. */
fun Context.connesso(capacita: Int): Boolean {
    val reti = getSystemService(ConnectivityManager::class.java)
    return try {
        reti.getNetworkCapabilities(reti.activeNetwork)?.hasCapability(capacita) == true
    } catch (_: SecurityException) {
        true
    }
}

/** Finché la schermata è davanti l'avanzamento si vede lì, e la notifica non serve. */
@Composable
fun MostraAvanzamento(notifiche: Notifiche) = LifecycleStartEffect(notifiche) {
    notifiche.davanti(true)
    onStopOrDispose { notifiche.davanti(false) }
}

/** "Riprova" nella notifica. */
class RiprovaCaricamenti : BroadcastReceiver() {
    override fun onReceive(contesto: Context, intento: Intent) = esegui(contesto) { riprovaCaricamenti() }
}

/** La persona ha scartato la notifica dei file persi. */
class ChiudiPersi : BroadcastReceiver() {
    override fun onReceive(contesto: Context, intento: Intent) = esegui(contesto) { caricamenti.dimenticaPersi() }
}

private fun BroadcastReceiver.esegui(contesto: Context, azione: suspend Dipendenze.() -> Unit) {
    val dipendenze = (contesto.applicationContext as ConDipendenze).dipendenze
    val attesa = goAsync()
    dipendenze.operazioni.ambito.launch {
        try {
            dipendenze.azione()
        } finally {
            attesa.finish()
        }
    }
}
