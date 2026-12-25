package app.foresta.famiglia.comuni

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.foresta.contratto.models.Pagamento
import app.foresta.contratto.models.StatoPagamento
import app.foresta.famiglia.R
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlinx.coroutines.delay

/** Eventi e scadenze valgono a Roma, anche se il telefono è altrove (SPEC 4.6). */
val ROMA: ZoneId = ZoneId.of("Europe/Rome")

fun oggiARoma(orologio: Clock = Clock.systemUTC()): LocalDate = LocalDate.now(orologio.withZone(ROMA))

/** Oggi per calendario e pagamenti. Le prove lo fissano. */
val LocalOggi = staticCompositionLocalOf<() -> LocalDate> { { oggiARoma() } }

/** Come [LocalOggi], anche se la mezzanotte di Roma passa con la schermata davanti. */
@Composable
fun oggiCheCambia(): LocalDate {
    val adesso by rememberUpdatedState(LocalOggi.current)
    var oggi by remember { mutableStateOf(adesso()) }
    val vita = LocalLifecycleOwner.current
    LaunchedEffect(vita) {
        vita.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // Non si calcola quando sarà mezzanotte: l'orologio del telefono può cambiare.
            while (true) {
                oggi = adesso()
                delay(OGNI_MINUTO)
            }
        }
    }
    return oggi
}

private const val OGNI_MINUTO = 60_000L

/** "giovedì 14 gennaio", con l'anno se non è quello di [oggi]. */
fun giornoIntero(giorno: LocalDate, oggi: LocalDate): String =
    giorno.format(DateTimeFormatter.ofPattern(if (giorno.year == oggi.year) "EEEE d MMMM" else "EEEE d MMMM yyyy", Locale.ITALIAN))

/** "oggi", "domani", "ieri", "lunedì 28", "lunedì 4 gennaio": mese e anno solo se servono (DESIGN 7). */
@Composable
fun giornoVicino(giorno: LocalDate, oggi: LocalDate): String = giornoVicino(LocalResources.current, giorno, oggi)

fun giornoVicino(testi: Resources, giorno: LocalDate, oggi: LocalDate): String = when (ChronoUnit.DAYS.between(oggi, giorno)) {
    0L -> testi.getString(R.string.oggi)
    1L -> testi.getString(R.string.domani)
    -1L -> testi.getString(R.string.ieri)
    else -> giorno.format(DateTimeFormatter.ofPattern("EEEE", Locale.ITALIAN)) + " " + giornoBreve(giorno, oggi)
}

/** "16.30" da "16:30" del contratto. */
fun oraDetta(ora: String): String = ora.replace(':', '.')

private val Ora = Regex("""(\d{1,2})(?:[.:](\d{2}))?""")

/** Accetta "16.30", "16:30" e "16". Nullo se non è un'ora. */
fun oraDa(testo: String): String? {
    val (ore, minuti) = Ora.matchEntire(testo.trim())?.destructured ?: return null
    val ora = ore.toInt()
    val minuto = minuti.ifEmpty { "0" }.toInt()
    if (ora > 23 || minuto > 59) return null
    return LocalTime.of(ora, minuto).format(DateTimeFormatter.ofPattern("HH:mm"))
}

/** "Scade lunedì 28 dicembre", "In ritardo, scadeva il 20 dicembre": il ritardo si dice, non è solo un colore. */
@Composable
fun scadenzaDetta(scadenza: LocalDate?, inRitardo: Boolean, oggi: LocalDate): String = when {
    scadenza == null -> stringResource(R.string.senza_scadenza)
    inRitardo -> stringResource(R.string.in_ritardo, giornoIntero(scadenza, oggi))
    else -> stringResource(R.string.scade, giornoVicino(scadenza, oggi))
}

/** In ritardo, o scade entro [GIORNI_VICINI] giorni. */
fun urgente(scadenza: LocalDate?, inRitardo: Boolean, oggi: LocalDate) =
    inRitardo || scadenza != null && !scadenza.isAfter(oggi.plusDays(GIORNI_VICINI))

/** [A] Quanto presto una scadenza si mette in evidenza. */
private const val GIORNI_VICINI = 5L

/** "Oggi", "Tra 22 giorni", "3 giorni fa". */
@Composable
fun distanza(giorno: LocalDate, oggi: LocalDate): String {
    val giorni = ChronoUnit.DAYS.between(oggi, giorno).toInt()
    return when {
        giorni == 0 -> stringResource(R.string.oggi).replaceFirstChar(Char::uppercase)
        giorni == 1 -> stringResource(R.string.domani).replaceFirstChar(Char::uppercase)
        giorni == -1 -> stringResource(R.string.ieri).replaceFirstChar(Char::uppercase)
        giorni > 0 -> pluralStringResource(R.plurals.tra_giorni, giorni, giorni)
        else -> pluralStringResource(R.plurals.giorni_fa, -giorni, -giorni)
    }
}

/** Nullo se non si conosce né l'inizio né la fine. */
@Composable
fun periodo(da: LocalDate?, a: LocalDate?, oggi: LocalDate): String? = when {
    da != null && a != null -> stringResource(R.string.periodo_da_a, data(da, oggi), data(a, oggi))
    da != null -> stringResource(R.string.periodo_da, data(da, oggi))
    a != null -> stringResource(R.string.periodo_a, data(a, oggi))
    else -> null
}

/** Il contratto assicura almeno uno dei due. */
val Pagamento.nome get() = causale ?: fornitore.orEmpty()

@StringRes
fun nomeStato(stato: StatoPagamento): Int = when (stato) {
    StatoPagamento.pagato -> R.string.pagato
    StatoPagamento.scartato -> R.string.scartato
    StatoPagamento.proposto -> R.string.da_confermare
    StatoPagamento.da_pagare -> R.string.da_pagare
}
