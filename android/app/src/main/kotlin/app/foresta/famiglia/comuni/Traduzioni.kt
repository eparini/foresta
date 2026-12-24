package app.foresta.famiglia.comuni

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.IconaArea
import app.foresta.design.ColorePersona
import app.foresta.design.IconaVoce
import app.foresta.famiglia.R
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

val Colore.persona get() = ColorePersona.valueOf(value.uppercase())
val ColorePersona.contratto get() = Colore.valueOf(name.lowercase())
val IconaArea.voce get() = IconaVoce.valueOf(value.uppercase())

private val Orario = DateTimeFormatter.ofPattern("HH.mm", Locale.ITALIAN)
private val GiornoSettimana = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ITALIAN)

fun orario(istante: Instant, fuso: ZoneId = ZoneId.systemDefault()): String = istante.atZone(fuso).format(Orario)

fun giornoPerEsteso(giorno: LocalDate): String = giorno.format(GiornoSettimana).replaceFirstChar(Char::uppercase)

/** "30", "3 gennaio" o "3 gennaio 2027": mese e anno solo se servono (DESIGN 7). */
fun giornoBreve(giorno: LocalDate, oggi: LocalDate): String = giorno.format(
    DateTimeFormatter.ofPattern(
        when {
            giorno.year != oggi.year -> "d MMMM yyyy"
            giorno.month != oggi.month -> "d MMMM"
            else -> "d"
        },
        Locale.ITALIAN,
    ),
)

/** "oggi", "domani", "il 30": segue sempre "scade". */
@Composable
fun scadenza(istante: OffsetDateTime, oggi: LocalDate = LocalDate.now()): String {
    val giorno = istante.atZoneSameInstant(ZoneId.systemDefault()).toLocalDate()
    return when (ChronoUnit.DAYS.between(oggi, giorno)) {
        0L -> stringResource(R.string.oggi)
        1L -> stringResource(R.string.domani)
        else -> stringResource(R.string.il_giorno, giornoBreve(giorno, oggi))
    }
}
