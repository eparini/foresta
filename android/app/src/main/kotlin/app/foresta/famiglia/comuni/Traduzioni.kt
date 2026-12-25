package app.foresta.famiglia.comuni

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.IconaArea
import app.foresta.design.ColorePersona
import app.foresta.design.IconaVoce
import app.foresta.famiglia.R
import java.time.Clock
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

/** Le date della famiglia sono a Roma, dovunque sia il telefono. */
fun oggiARoma(orologio: Clock): LocalDate = LocalDate.now(orologio.withZone(ZoneId.of("Europe/Rome")))

/** "oggi", "domani", "ieri", "lunedì 28", "lunedì 4 gennaio": mese e anno solo se servono (DESIGN 7). */
@Composable
fun giornoVicino(giorno: LocalDate, oggi: LocalDate): String = giornoVicino(LocalResources.current, giorno, oggi)

fun giornoVicino(testi: Resources, giorno: LocalDate, oggi: LocalDate): String = when (ChronoUnit.DAYS.between(oggi, giorno)) {
    0L -> testi.getString(R.string.oggi)
    1L -> testi.getString(R.string.domani)
    -1L -> testi.getString(R.string.ieri)
    else -> giorno.format(DateTimeFormatter.ofPattern("EEEE", Locale.ITALIAN)) + " " + giornoBreve(giorno, oggi)
}

/** "alle 14.20", "ieri alle 14.20", "il 18 dicembre alle 14.20". */
@Composable
fun momento(istante: Instant, oggi: LocalDate = LocalDate.now()): String {
    val ora = stringResource(R.string.alle, orario(istante))
    val giorno = istante.atZone(ZoneId.systemDefault()).toLocalDate()
    return when (ChronoUnit.DAYS.between(giorno, oggi)) {
        0L -> ora
        1L -> stringResource(R.string.ieri) + " " + ora
        else -> stringResource(R.string.il_giorno, data(giorno, oggi)) + " " + ora
    }
}

fun OffsetDateTime.giorno(): LocalDate = atZoneSameInstant(ZoneId.systemDefault()).toLocalDate()

/** "oggi", "domani", "ieri", "18 dicembre": da solo, non dopo un verbo. */
@Composable
fun giornoDetto(giorno: LocalDate, oggi: LocalDate = LocalDate.now()): String =
    when (ChronoUnit.DAYS.between(oggi, giorno)) {
        0L -> stringResource(R.string.oggi)
        1L -> stringResource(R.string.domani)
        -1L -> stringResource(R.string.ieri)
        else -> data(giorno, oggi)
    }

/** "18 dicembre", con l'anno se non è quello di [oggi]. */
fun data(giorno: LocalDate, oggi: LocalDate = LocalDate.now()): String =
    giorno.format(DateTimeFormatter.ofPattern(if (giorno.year == oggi.year) "d MMMM" else "d MMMM yyyy", Locale.ITALIAN))

/** "84,30 €". Lo spazio non va a capo. */
fun importo(centesimi: Long, valuta: String?): String =
    cifre(centesimi) + "\u00A0" + if (valuta == null || valuta == "EUR") "€" else valuta

/** "1.234,50". */
fun cifre(centesimi: Long): String = String.format(Locale.ITALIAN, "%,d,%02d", centesimi / 100, centesimi % 100)

/** Per TalkBack: "84 euro e 30" (DESIGN 8). */
fun importoLetto(centesimi: Long, valuta: String?): String {
    val moneta = if (valuta == null || valuta == "EUR") "euro" else valuta
    return "${centesimi / 100} $moneta" + if (centesimi % 100 == 0L) "" else " e ${centesimi % 100}"
}

private val Importo = Regex("""(\d{1,3}(?:\.\d{3})+|\d+)(?:,(\d{1,2}))?|(\d+)\.(\d{1,2})""")

/** Accetta "84,30", "84.30", "1.234,50" e "84 €". Nullo se non è un importo. */
fun centesimiDa(testo: String): Long? {
    val (intero, decimali, interoPunto, decimaliPunto) =
        Importo.matchEntire(testo.filterNot { it.isWhitespace() || it == '\u00A0' || it == '€' })?.destructured ?: return null
    val euro = (intero + interoPunto).replace(".", "").takeIf { it.length <= 12 } ?: return null
    return euro.toLong() * 100 + (decimali + decimaliPunto).padEnd(2, '0').toLong()
}
