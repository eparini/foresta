package app.foresta.design

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

private val Inchiostro = SolidColor(Color.Black)

private fun piena(nome: String, misura: Int, tracciato: String) =
    ImageVector.Builder(nome, misura.dp, misura.dp, misura.toFloat(), misura.toFloat())
        .addPath(addPathNodes(tracciato), pathFillType = PathFillType.EvenOdd, fill = Inchiostro)
        .build()

private fun linea(nome: String, tracciato: String, spessore: Float = 2f, misura: Int = 24, riquadro: Float = 24f) =
    ImageVector.Builder(nome, misura.dp, misura.dp, riquadro, riquadro)
        .addPath(
            addPathNodes(tracciato),
            stroke = Inchiostro,
            strokeLineWidth = spessore,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
        .build()

/** Icone a linea di navigazione e comandi. */
object Icone {
    val home = piena("home", 24, "M12 2l5 8h-2.5l4.5 8H5l4.5-8H7zM11 18h2v4h-2z")
    val calendario = linea(
        "calendario",
        "M8 5h8a4 4 0 0 1 4 4v7a4 4 0 0 1-4 4H8a4 4 0 0 1-4-4V9a4 4 0 0 1 4-4zM8 3v4M16 3v4M4 11h16",
    )
    val aggiungi = linea("aggiungi", "M12 5v14M5 12h14", 2.6f)
    val archivio = linea(
        "archivio",
        "M3 8a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v7a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z",
    )
    val liste = linea("liste", "M4 7l1.5 1.5L8 6M4 16l1.5 1.5L8 15M12 7h8M12 16h8")
    val indietro = linea("indietro", "M15 5l-7 7 7 7", 2.4f)
    val avanti = linea("avanti", "M9 5l7 7-7 7", 2.2f)
    val cerca = linea("cerca", "M4.5 11a6.5 6.5 0 1 0 13 0a6.5 6.5 0 1 0-13 0M16 16l4.5 4.5", 2.2f)
    val voce = linea("voce", "M12 3a3 3 0 0 1 3 3v5a3 3 0 0 1-6 0V6a3 3 0 0 1 3-3zM5 11a7 7 0 0 0 14 0M12 18v3")
    val spunta = linea("spunta", "M5 12.5l4.5 4.5L19 7.5", 2.6f)
    val riduci = linea("riduci", "M5 12h14", 2.6f)
    val invia = linea("invia", "M12 19V5M6 11l6-6 6 6", 2.4f)
    val cronologia = linea("cronologia", "M4 12a8 8 0 1 0 2.5-5.8L4 8.5M4 4.5v4h4M12 8v4.5l3 2")

    /** Il primo comando di `Aggiungi`, senza fondo: 52 dp. */
    val scansiona = linea(
        "scansiona",
        "M4 10V6a2 2 0 0 1 2-2h4M18 4h4a2 2 0 0 1 2 2v4M24 18v4a2 2 0 0 1-2 2h-4M10 24H6a2 2 0 0 1-2-2v-4M6 14h16",
        2.6f,
        misura = 52,
        riquadro = 28f,
    )
}

/** Icone su fondo colorato: DESIGN.md, sezione 5. Una nuova area usa [ALTRO]. */
enum class IconaVoce(val fondo: Color, val tinta: Color, tracciato: String) {
    CASA(Colori.foglia, Colori.bosco, "M9 21L20 11l11 10v9a1 1 0 0 1-1 1h-6v-7h-8v7h-6a1 1 0 0 1-1-1z"),
    AUTO(
        Colori.alba,
        Colori.bosco,
        "M11 19l2.5-6a2 2 0 0 1 2-1h9a2 2 0 0 1 2 1l2.5 6a2 2 0 0 1 1 2v7a1 1 0 0 1-1 1h-2a1 1 0 0 1-1-1v-1H14v1" +
            "a1 1 0 0 1-1 1h-2a1 1 0 0 1-1-1v-7a2 2 0 0 1 1-2zm3-1h12l-1.5-3.5h-9z",
    ),
    SALUTE(Colori.petalo, Colori.bacca, "M17 10h6v7h7v6h-7v7h-6v-7h-7v-6h7z"),
    SCUOLA(Colori.foglia, Colori.bosco, "M20 10l13 6-13 6-13-6zM12 21v5c3 4 13 4 16 0v-5l-8 4z"),
    REDDITI(Colori.alba, Colori.bosco, "M11 28h4v-8h-4zM18 28h4V12h-4zM25 28h4V17h-4z"),
    BOLLETTE(Colori.alba, Colori.bosco, "M22 8L12 22h7l-2 10 11-15h-7z"),
    NOTE(Colori.foglia, Colori.bosco, "M11 28l1-5L25 10l5 5-13 13zM22 29h8v-2h-6z"),
    ALTRO(
        Colori.foglia,
        Colori.bosco,
        "M9 20a3 3 0 1 0 6 0a3 3 0 1 0-6 0zM17 20a3 3 0 1 0 6 0a3 3 0 1 0-6 0zM25 20a3 3 0 1 0 6 0a3 3 0 1 0-6 0z",
    ),
    MENSA(
        Colori.alba,
        Colori.bosco,
        "M13 8v8a3 3 0 0 0 2 2.8V32h3V18.8a3 3 0 0 0 2-2.8V8h-2v7h-1V8h-1v7h-1V8zM24 32h3V8c-3 1-5 5-5 11h2z",
    ),
    FESTA(Colori.alba, Colori.bosco, "M20 8l3.5 8 8.5 0.8-6.4 5.7 1.9 8.5L20 26.6 12.5 31l1.9-8.5L8 16.8l8.5-0.8z"),
    DOCUMENTO(Colori.foglia, Colori.bosco, "M13 9h9l7 7v14a1 1 0 0 1-1 1H13a1 1 0 0 1-1-1V10a1 1 0 0 1 1-1z"),
    IMMAGINE(
        Colori.foglia,
        Colori.bosco,
        "M11 11h18a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H11a2 2 0 0 1-2-2V13a2 2 0 0 1 2-2zm1 14h16l-5-7-4 5-3-3z" +
            "M15 18a2 2 0 1 0 0-4 2 2 0 0 0 0 4z",
    ),
    ;

    val immagine: ImageVector = piena(name.lowercase(), 40, tracciato)
}
