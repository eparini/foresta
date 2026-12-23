package app.foresta.design

import androidx.compose.ui.graphics.Color

/** Token di DESIGN.md, sezione 2. */
object Colori {
    val bosco = Color(0xFF17402C)
    val boscoMedio = Color(0xFF2B5A42)
    val felce = Color(0xFF3A7D54)
    val muschio = Color(0xFF4D6656)
    val radura = Color(0xFFEAF1DE)
    val foglia = Color(0xFFD5E8CF)
    val linea = Color(0xFFE0E9D3)
    val carta = Color(0xFFFFFFFF)
    val alba = Color(0xFFFBE9B4)
    val sole = Color(0xFFF8BF3C)
    val bacca = Color(0xFFA3283F)
    val petalo = Color(0xFFF6D3D8)
    val nebbia = Color(0xFFCFE6D2)
    val esito = Color(0xFFCFE3BD)
}

/** Colori delle persone. I nomi coincidono con `Colore` del contratto API. */
enum class ColorePersona(val nome: String, val fondo: Color, val testo: Color) {
    BOSCO("Bosco", Colori.bosco, Colori.carta),
    SOLE("Sole", Colori.sole, Colori.bosco),
    PETALO("Petalo", Colori.petalo, Colori.bacca),
    GERMOGLIO("Germoglio", Color(0xFFB9D9AE), Colori.bosco),
    CIELO("Cielo", Color(0xFFA9CBE0), Colori.bosco),
    LILLA("Lilla", Color(0xFFDCC6EA), Colori.bosco),
}
