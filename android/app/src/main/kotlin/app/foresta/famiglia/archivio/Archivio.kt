package app.foresta.famiglia.archivio

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.foresta.contratto.models.Area
import app.foresta.contratto.models.Membro
import app.foresta.dati.Lettura
import app.foresta.design.Colori
import app.foresta.design.Forme
import app.foresta.design.IconaVoce
import app.foresta.design.Icone
import app.foresta.design.Stili
import app.foresta.design.componenti.Azione
import app.foresta.design.componenti.IconaSuFondo
import app.foresta.design.componenti.Pulsante
import app.foresta.design.componenti.SchedaElenco
import app.foresta.design.componenti.StatoVuoto
import app.foresta.design.componenti.StilePulsante
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.AvatarGrande
import app.foresta.famiglia.comuni.LocalOggi
import app.foresta.famiglia.comuni.Nota
import app.foresta.famiglia.comuni.PaginaElenco
import app.foresta.famiglia.comuni.RigaApribile
import app.foresta.famiglia.comuni.SCALA_A_CAPO
import app.foresta.famiglia.comuni.TitoloConAzione
import app.foresta.famiglia.comuni.TitoloSezione
import app.foresta.famiglia.comuni.blocco
import app.foresta.famiglia.comuni.giornoVicino
import app.foresta.famiglia.comuni.persona
import app.foresta.famiglia.comuni.voce
import app.foresta.famiglia.contenuti.ElencoModello
import app.foresta.famiglia.contenuti.ElencoNonAggiornato
import app.foresta.famiglia.contenuti.RigaContenuto
import app.foresta.famiglia.contenuti.StatoElenco
import app.foresta.famiglia.contenuti.statoElenco
import app.foresta.famiglia.contenuti.voci
import java.time.LocalDate

/** Dove porta l'Archivio. */
class VersoArchivio(
    val cerca: () -> Unit,
    val gestisci: () -> Unit,
    val persona: (String) -> Unit,
    val area: (String) -> Unit,
    val note: () -> Unit,
    val contenuto: (String) -> Unit,
    val aggiungi: () -> Unit,
    val pagamenti: () -> Unit,
)

@Composable
fun Archivio(voci: ElencoModello, lettura: Lettura, vai: VersoArchivio) {
    val elenco by statoElenco(voci)
    ArchivioContenuto(lettura, elenco, vai, voci::aggiorna, voci::altre)
}

/** F-HOM-02: l'Archivio con le sole novità di una persona. Il filtro si vede e si toglie. */
@Composable
fun ArchivioNovita(voci: ElencoModello, lettura: Lettura, togli: () -> Unit, apri: (String) -> Unit) {
    val elenco by statoElenco(voci)
    ArchivioNovitaContenuto(lettura, elenco, LocalOggi.current(), togli, apri, voci::aggiorna, voci::altre)
}

@Composable
fun ArchivioNovitaContenuto(
    lettura: Lettura,
    elenco: StatoElenco,
    oggi: LocalDate,
    togli: () -> Unit,
    apri: (String) -> Unit,
    riprova: () -> Unit,
    altre: () -> Unit,
) {
    val famiglia = lettura.dati?.famiglia ?: return
    val filtro = elenco.filtro ?: return
    PaginaElenco(stringResource(R.string.archivio), null, avviso = { ElencoNonAggiornato(lettura, elenco) }) {
        blocco("filtro") {
            // Chi è uscito dalla famiglia non ha più un nome qui.
            val chi = famiglia.membri.find { it.id == filtro.autoreId }?.nome ?: stringResource(R.string.qualcuno).replaceFirstChar(Char::lowercase)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Nota(stringResource(R.string.filtro_novita, chi, giornoVicino(filtro.aggiuntiDal ?: oggi, oggi)))
                Pulsante(stringResource(R.string.togli_filtri), togli, stile = StilePulsante.CHIARO)
            }
        }
        voci(elenco, riprova, altre, vuoto = { StatoVuoto(stringResource(R.string.gruppo_vuoto)) }) { voce ->
            RigaContenuto(voce, famiglia, { apri(voce.id) })
        }
    }
}

/** F-SEZ-01, F-SEZ-05. */
@Composable
fun ArchivioContenuto(lettura: Lettura, elenco: StatoElenco, vai: VersoArchivio, riprova: () -> Unit, altre: () -> Unit) {
    val dati = lettura.dati ?: return
    val famiglia = dati.famiglia ?: return
    val conteggi = dati.conteggi
    // Un'area archiviata resta un'etichetta dei contenuti di prima: si mostra solo se ne ha.
    val aree = famiglia.aree.filter { !it.archiviata || (conteggi?.perArea?.get(it.id) ?: 0) > 0 }
    PaginaElenco(stringResource(R.string.archivio), null, avviso = { ElencoNonAggiornato(lettura, elenco, sempre = true) }) {
        blocco("cerca") { Cerca(vai.cerca) }
        blocco("persone") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TitoloConAzione(stringResource(R.string.persone), Azione(stringResource(R.string.gestisci), vai.gestisci))
                Persone(famiglia.membri, vai.persona)
            }
        }
        blocco("aree") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TitoloSezione(stringResource(R.string.aree))
                val note = Riquadro(stringResource(R.string.note), IconaVoce.NOTE, conteggi?.note, vai.note)
                val (altro, scelte) = aree.partition { it.protetta }
                fun riquadro(area: Area) =
                    Riquadro(area.nome, area.icona.voce, conteggi?.let { it.perArea[area.id] ?: 0 }) { vai.area(area.id) }
                Riquadri(scelte.map(::riquadro) + note + altro.map(::riquadro))
            }
        }
        blocco("pagamenti") {
            SchedaElenco {
                RigaApribile(stringResource(R.string.pagamenti_e_spese), premi = vai.pagamenti) { IconaSuFondo(IconaVoce.REDDITI) }
            }
        }
        blocco("ultimi") { TitoloSezione(stringResource(R.string.ultimi_arrivi)) }
        voci(elenco, riprova, altre, vuoto = {
            StatoVuoto(stringResource(R.string.archivio_vuoto), azione = Azione(stringResource(R.string.aggiungi_primo), vai.aggiungi))
        }) { voce -> RigaContenuto(voce, famiglia, { vai.contenuto(voce.id) }) }
    }
}

@Composable
private fun Cerca(apri: () -> Unit) = Row(
    Modifier
        .fillMaxWidth()
        .clip(CircleShape)
        .background(Colori.carta)
        .clickable(role = Role.Button, onClick = apri)
        .heightIn(min = 52.dp)
        .padding(horizontal = 18.dp, vertical = 8.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Icon(Icone.cerca, null, Modifier.size(22.dp), tint = Colori.bosco)
    Text(stringResource(R.string.cerca_esempio), color = Colori.muschio)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Persone(membri: List<Membro>, apri: (String) -> Unit) {
    val perRiga = if (LocalDensity.current.fontScale >= SCALA_A_CAPO) 2 else 4
    FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = perRiga, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        membri.forEach { membro ->
            Column(
                Modifier
                    .weight(1f)
                    .clip(Forme.area)
                    .clickable(role = Role.Button) { apri(membro.id) }
                    .padding(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                AvatarGrande(membro.nome, membro.colore.persona, misura = 60.dp)
                Text(membro.nome, style = Stili.voce, textAlign = TextAlign.Center)
            }
        }
        // L'ultima riga tiene le stesse colonne delle altre.
        repeat((perRiga - membri.size % perRiga) % perRiga) { Spacer(Modifier.weight(1f)) }
    }
}

/** @property quanti nullo se il server non lo ha detto. */
private class Riquadro(val nome: String, val icona: IconaVoce, val quanti: Int?, val apri: () -> Unit)

@Composable
private fun Riquadri(riquadri: List<Riquadro>) {
    val colonne = if (LocalDensity.current.fontScale >= SCALA_A_CAPO) 1 else 2
    riquadri.chunked(colonne).forEach { riga ->
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            riga.forEach { RigaRiquadro(it, Modifier.weight(1f).fillMaxHeight()) }
            repeat(colonne - riga.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun RigaRiquadro(riquadro: Riquadro, modifier: Modifier) {
    val quanti = riquadro.quanti?.let { pluralStringResource(R.plurals.contenuti, it, it) }
    Row(
        modifier
            .clip(Forme.area)
            .background(Colori.carta)
            .clickable(role = Role.Button, onClick = riquadro.apri)
            .heightIn(min = 60.dp)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconaSuFondo(riquadro.icona)
        Text(riquadro.nome, Modifier.weight(1f), style = Stili.voce)
        if (quanti != null) {
            Text(
                riquadro.quanti.toString(),
                Modifier.clearAndSetSemantics { contentDescription = quanti },
                color = Colori.muschio,
            )
        }
    }
}
