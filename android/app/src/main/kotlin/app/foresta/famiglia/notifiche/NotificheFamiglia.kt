package app.foresta.famiglia.notifiche

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.annotation.StringRes
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.foresta.contratto.models.Notifica
import app.foresta.contratto.models.TipoVoce
import app.foresta.contratto.models.VoceCalendario
import app.foresta.famiglia.MainActivity
import app.foresta.famiglia.R
import app.foresta.famiglia.Verso
import app.foresta.famiglia.caricamento.PERMESSO_NOTIFICHE
import app.foresta.famiglia.comuni.giornoVicino
import app.foresta.famiglia.comuni.oggiARoma
import app.foresta.famiglia.comuni.oraDetta
import java.time.Clock
import java.time.LocalDate

/** F-NOT-05: un canale per tipo, che ognuno regola dalle impostazioni del telefono. I nomi sono quelli del contratto. */
enum class TipoAvviso(@param:StringRes val nome: Int, @param:StringRes val descrizione: Int) {
    NUOVI_CONTENUTI(R.string.nuovi_contenuti, R.string.canale_nuovi_testo),
    PROMEMORIA(R.string.canale_promemoria, R.string.canale_promemoria_testo),
    ;

    val canale = name.lowercase()
}

/** Dove porta il tocco. */
sealed interface Meta {
    data object Home : Meta
    data class Contenuto(val id: String) : Meta
    data class Gruppo(val notificaId: String) : Meta

    /** @property giorno quello della ricorrenza, se l'evento si ripete. */
    data class Voce(val tipo: TipoVoce, val id: String, val giorno: LocalDate) : Meta
}

/** Le notifiche che arrivano dalla famiglia. Quelle dei caricamenti sono altrove. */
class NotificheFamiglia(private val contesto: Context, private val orologio: () -> Clock = Clock::systemUTC) {
    private val gestore = NotificationManagerCompat.from(contesto)

    init {
        gestore.createNotificationChannelsCompat(
            TipoAvviso.entries.map {
                NotificationChannelCompat.Builder(it.canale, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                    .setName(contesto.getString(it.nome))
                    .setDescription(contesto.getString(it.descrizione))
                    .build()
            },
        )
    }

    fun accese() = gestore.areNotificationsEnabled()

    fun togliTutte() = gestore.activeNotifications.filter { it.id == ID }.forEach { gestore.cancel(it.tag, it.id) }

    /**
     * L'etichetta è quella della notifica del server: se arriva due volte resta una.
     *
     * @param dettagli nulli se il server non ha risposto.
     */
    fun mostra(messaggio: Messaggio, dettagli: Notifica?) {
        if (ContextCompat.checkSelfPermission(contesto, PERMESSO_NOTIFICHE) != PackageManager.PERMISSION_GRANTED) return
        val (titolo, testo, meta) = if (dettagli == null) generica(messaggio) else precisa(messaggio, dettagli) ?: return
        val notifica = NotificationCompat.Builder(contesto, messaggio.tipo.canale)
            .setSmallIcon(R.drawable.ic_stat_foresta)
            .setColor(contesto.getColor(R.color.bosco))
            .setContentTitle(titolo)
            .setContentText(testo)
            .setContentIntent(apri(messaggio, meta))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            // Un gruppo per ognuna. Senza, già con due Android ne fa uno suo: toccarlo non apre nulla, e le toglie tutte.
            .setGroup(messaggio.notificaId)
            // F-NOT-04: a telefono bloccato non compare. Una versione pubblica non basta: Android la usa solo per chi
            // ha scelto di nascondere i contenuti sensibili, e non è la scelta predefinita. Provato su Android 15:
            // nemmeno un riepilogo pubblico si vede, se la notifica del suo gruppo è segreta.
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .build()
        gestore.notify(messaggio.notificaId, ID, notifica)
    }

    private fun generica(messaggio: Messaggio) = Triple(
        contesto.getString(messaggio.tipo.nome),
        contesto.getString(R.string.notifica_apri),
        if (messaggio.tipo == TipoAvviso.NUOVI_CONTENUTI) Meta.Gruppo(messaggio.notificaId) else Meta.Home,
    )

    /** Nullo se intanto non c'è più nulla da dire. */
    private fun precisa(messaggio: Messaggio, dettagli: Notifica): Triple<String, String, Meta>? = when (messaggio.tipo) {
        TipoAvviso.NUOVI_CONTENUTI -> dettagli.autore?.takeIf { dettagli.quanti > 0 }?.let { autore ->
            Triple(
                contesto.resources.getQuantityString(R.plurals.ha_aggiunto, dettagli.quanti, autore.nome, dettagli.quanti),
                contesto.resources.getQuantityString(R.plurals.notifica_tocca, dettagli.quanti),
                dettagli.contenutoId?.let(Meta::Contenuto) ?: Meta.Gruppo(messaggio.notificaId),
            )
        }
        TipoAvviso.PROMEMORIA -> dettagli.voce?.let { Triple(it.titolo, quando(it), Meta.Voce(it.tipo, it.id, it.giorno)) }
    }

    /** L'importo non c'è nemmeno a telefono sbloccato (`design/anteprime/Notifiche.png`): si vede aprendo. */
    private fun quando(voce: VoceCalendario): String {
        val giorno = giornoVicino(contesto.resources, voce.giorno, oggiARoma(orologio()))
        return when (voce.tipo) {
            TipoVoce.pagamento -> contesto.getString(R.string.scade, giorno)
            TipoVoce.evento -> listOfNotNull(
                giorno.replaceFirstChar(Char::uppercase),
                voce.ora?.let { contesto.getString(R.string.alle, oraDetta(it)) },
            ).joinToString(" ")
        }
    }

    private fun apri(messaggio: Messaggio, meta: Meta): PendingIntent = PendingIntent.getActivity(
        contesto,
        0,
        Verso.Notifica(messaggio.membroId, meta).intento(contesto)
            .setIdentifier(messaggio.notificaId) // Altrimenti Android userebbe lo stesso per tutte.
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private companion object {
        /** Uguale per tutte: le distingue l'etichetta. Diverso da quelli dei caricamenti. */
        const val ID = 100
    }
}
