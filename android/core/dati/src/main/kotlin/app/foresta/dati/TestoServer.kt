package app.foresta.dati

import java.text.Normalizer

/**
 * Vero se per il server sono la stessa domanda. Prima di salvarla la ripulisce, quindi quella che si
 * rilegge può non essere identica a quella scritta. Il contratto non dice con quale chiave è stata
 * fatta: finché non se ne conosce l'id, il testo è l'unico modo di riconoscerla.
 */
fun stessaDomanda(una: String, altra: String): Boolean = ripulita(una) == ripulita(altra)

/** Come `Riscontri.Pulisci` e `Convalida.Testo` del server: vanno cambiati insieme. */
internal fun ripulita(testo: String): String {
    val pulito = StringBuilder(testo.length)
    testo.replace("\r\n", "\n").codePoints().forEach { c ->
        when {
            c == 0x0D || c == 0x0C || c == 0x0B || c == 0x85 -> pulito.append('\n')
            c == 0x0A || c == 0x09 || c == 0x200D -> pulito.appendCodePoint(c) // U+200D tiene insieme alcune emoji.
            else -> when (Character.getType(c).toByte()) {
                Character.FORMAT -> Unit
                Character.CONTROL -> pulito.append(' ')
                Character.SURROGATE -> pulito.append('?') // Così parte dal telefono, in UTF-8.
                else -> pulito.appendCodePoint(c)
            }
        }
    }
    return Normalizer.normalize(pulito.trim(), Normalizer.Form.NFC)
}
