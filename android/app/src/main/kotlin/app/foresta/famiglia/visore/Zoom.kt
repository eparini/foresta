package app.foresta.famiglia.visore

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

/**
 * L'ingrandimento allarga le pagine dentro l'elenco, che continua a scorrere in verticale da sé.
 * Qui si tiene lo spostamento orizzontale e si fa in modo che il punto sotto le dita resti fermo.
 */
class Zoom(private val elenco: LazyListState, scala: Float = 1f, x: Float = 0f, private var larga: Int = 0) {
    var scala by mutableFloatStateOf(scala)
        private set
    var x by mutableFloatStateOf(x)
        private set

    /** Lo spazio in cui si vedono le pagine. */
    var spazio by mutableStateOf(IntSize.Zero)
        private set

    /**
     * Se il telefono è stato girato, le pagine cambiano misura: si resta sullo stesso punto. Va detto prima
     * di misurare l'elenco: con lo scorrimento di prima, su pagine più basse, passerebbe a quella dopo.
     */
    fun disponi(nuovo: IntSize) {
        if (spazio == nuovo) return
        spazio = nuovo
        if (larga != 0 && larga != nuovo.width) {
            val k = nuovo.width / larga.toFloat()
            x = entro(x * k)
            elenco.requestScrollToItem(elenco.firstVisibleItemIndex, (elenco.firstVisibleItemScrollOffset * k).roundToInt())
        }
        larga = nuovo.width
    }

    val puoIngrandire get() = scala < MASSIMO
    val puoRidurre get() = scala > 1f
    private val centro get() = Offset(spazio.width / 2f, spazio.height / 2f)

    fun ingrandisci() = muovi(PASSO, centro)

    fun riduci() = muovi(1 / PASSO, centro)

    fun doppioTocco(dove: Offset) = muovi(if (puoRidurre) 1 / scala else DOPPIO_TOCCO, dove)

    fun muovi(fattore: Float, dove: Offset, spostamento: Offset = Offset.Zero) {
        val nuova = (scala * fattore).coerceIn(1f, MASSIMO).let { if (it < 1.01f) 1f else it }
        val k = nuova / scala
        scala = nuova
        x = entro((x + dove.x) * k - dove.x - spostamento.x)
        val y = (elenco.firstVisibleItemScrollOffset + dove.y) * k - dove.y - spostamento.y
        elenco.requestScrollToItem(elenco.firstVisibleItemIndex, y.roundToInt())
    }

    /** @return quanto si è spostato davvero. */
    fun scorri(delta: Float): Float {
        val prima = x
        x = entro(x - delta)
        return prima - x
    }

    private fun entro(x: Float) = x.coerceIn(0f, spazio.width * (scala - 1))

    companion object {
        const val MASSIMO = 5f
        private const val PASSO = 1.5f
        private const val DOPPIO_TOCCO = 2.5f

        fun custode(elenco: LazyListState) = listSaver<Zoom, Any>(
            save = { listOf(it.scala, it.x, it.larga) },
            restore = { Zoom(elenco, it[0] as Float, it[1] as Float, it[2] as Int) },
        )
    }
}

/** Con due dita, prima dell'elenco: altrimenti le prenderebbe per scorrere. */
internal suspend fun PointerInputScope.pizzico(zoom: Zoom) = awaitEachGesture {
    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
    do {
        val evento = awaitPointerEvent(PointerEventPass.Initial)
        if (evento.changes.count { it.pressed && it.previousPressed } >= 2) {
            zoom.muovi(evento.calculateZoom(), evento.calculateCentroid(), evento.calculatePan())
            evento.changes.forEach { it.consume() }
        }
    } while (evento.changes.any { it.pressed })
}
