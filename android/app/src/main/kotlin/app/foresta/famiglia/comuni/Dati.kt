package app.foresta.famiglia.comuni

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.foresta.contratto.models.Categoria
import app.foresta.contratto.models.Famiglia
import app.foresta.contratto.models.Fonte
import app.foresta.contratto.models.Provenienza
import app.foresta.design.Colori
import app.foresta.design.IconaVoce
import app.foresta.design.Stili
import app.foresta.design.componenti.Divisorio
import app.foresta.design.componenti.IconaSuFondo
import app.foresta.design.componenti.Riga
import app.foresta.design.componenti.SchedaElenco
import app.foresta.famiglia.R

/** @property letto per TalkBack, se non va letto com'è scritto. */
class Dato(val nome: String, val valore: String, val letto: String? = null)

@Composable
fun SchedaDati(dati: List<Dato>) = SchedaElenco {
    dati.forEachIndexed { indice, dato ->
        if (indice > 0) Divisorio()
        RigaDato(dato.nome, dato.valore, dato.letto)
    }
}

/** @param letto per TalkBack, se non va letto com'è scritto. */
@Composable
fun RigaDato(nome: String, valore: String, letto: String? = null) {
    val lettura = if (letto == null) {
        Modifier.semantics(mergeDescendants = true) {}
    } else {
        Modifier.clearAndSetSemantics { contentDescription = "$nome, $letto" }
    }
    val riga = Modifier.fillMaxWidth().then(lettura).heightIn(min = 52.dp).padding(vertical = 10.dp)
    if (LocalDensity.current.fontScale >= SCALA_A_CAPO) {
        Column(riga) {
            Text(nome, color = Colori.muschio)
            Text(valore, style = Stili.voce)
        }
    } else {
        Row(riga, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Text(nome, color = Colori.muschio)
            Text(valore, Modifier.weight(1f), style = Stili.voce, textAlign = TextAlign.End)
        }
    }
}

/** "Giulia e Sara", "Tutta la famiglia". Di chi è stato rimosso il contratto dà solo l'identificativo. */
@Composable
fun nomiPersone(famiglia: Famiglia, ids: Set<String>): String {
    if (ids.isEmpty()) return stringResource(R.string.tutta_la_famiglia)
    val nomi = famiglia.membri.filter { it.id in ids }.map { it.nome }
    return elenco(if (nomi.size < ids.size) nomi + stringResource(R.string.persona_rimossa) else nomi)
}

fun nomiAree(famiglia: Famiglia, ids: Set<String>) = elenco(famiglia.aree.filter { it.id in ids }.map { it.nome })

/** "Ema, Sara e Giulia". */
fun elenco(nomi: List<String>) =
    if (nomi.size < 2) nomi.joinToString() else nomi.dropLast(1).joinToString() + " e " + nomi.last()

/** L'icona dell'area, se ce n'è una. */
fun iconaArea(famiglia: Famiglia, ids: Set<String>): IconaVoce? = famiglia.aree.find { it.id in ids }?.icona?.voce

/**
 * Un contenuto da cui arriva qualcosa: lo apre alla pagina giusta (F-CAL-10).
 *
 * @param citazione il testo da cui si è capito, mostrato così com'è.
 */
@Composable
fun RigaFonte(fonte: Fonte, citazione: String?, apri: (String, Int?) -> Unit) {
    val dettaglio = citazione?.let { "«$it»" }
    if (!fonte.disponibile) return Riga(stringResource(R.string.fonte_sparita), dettaglio = dettaglio)
    val nota = fonte.categoria == Categoria.nota
    val icona = when (fonte.categoria) {
        Categoria.nota -> IconaVoce.NOTE
        Categoria.immagine -> IconaVoce.IMMAGINE
        else -> IconaVoce.DOCUMENTO
    }
    val titolo = fonte.titolo.orEmpty()
    RigaApribile(
        if (nota) stringResource(R.string.dalla_nota, titolo) else titolo,
        dettaglio = dettaglio,
        premi = { apri(fonte.contenutoId, fonte.pagina) },
    ) { IconaSuFondo(icona) }
}

/** Sotto il suo titolo, il contenuto da cui è nato un evento o un pagamento. */
@Composable
fun Arrivo(provenienza: Provenienza, apri: (String, Int?) -> Unit) {
    TitoloSezione(stringResource(R.string.da_dove_arriva))
    SchedaElenco { RigaFonte(provenienza.fonte, provenienza.citazione, apri) }
}
