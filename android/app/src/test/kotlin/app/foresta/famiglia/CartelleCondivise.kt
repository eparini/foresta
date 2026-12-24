package app.foresta.famiglia

import androidx.core.content.FileProvider
import java.io.File
import org.junit.rules.ExternalResource

/**
 * Per le prove che danno un file a un'altra app. FileProvider ricorda in un campo statico le cartelle
 * che può condividere; Robolectric ne dà di nuove a ogni prova, ma le classi restano. Senza questa
 * regola passa solo la prima prova che lo usa. Nell'app le cartelle non cambiano.
 */
class CartelleCondivise : ExternalResource() {
    override fun before() {
        val ricordate = FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }.get(null) as MutableMap<*, *>
        ricordate.clear()
    }

    companion object {
        /** FileProvider confronta i percorsi con "/": su Windows non trova la cartella, in CI sì. */
        val funzionano = File.separatorChar == '/'
    }
}
