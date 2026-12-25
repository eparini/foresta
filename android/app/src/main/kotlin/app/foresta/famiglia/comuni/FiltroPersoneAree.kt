package app.foresta.famiglia.comuni

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import app.foresta.contratto.models.Famiglia
import app.foresta.dati.FiltroVoci
import app.foresta.design.componenti.Azione
import app.foresta.design.componenti.Filtri
import app.foresta.famiglia.R

/** Persona e area di calendario e pagamenti (F-CAL-01). Chiuso è una riga sola, che dice che cosa si sta guardando. */
@Composable
fun FiltroPersoneAree(famiglia: Famiglia, filtro: FiltroVoci, cambia: (FiltroVoci) -> Unit) {
    var aperto by rememberSaveable { mutableStateOf(false) }
    val scelti = listOfNotNull(
        famiglia.membri.find { it.id == filtro.membroId }?.nome,
        famiglia.aree.find { it.id == filtro.areaId }?.nome,
    )
    val attivo = filtro != FiltroVoci()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TitoloConAzione(
            if (attivo) stringResource(R.string.solo_filtro, scelti.joinToString()) else stringResource(R.string.tutta_la_famiglia),
            Azione(stringResource(if (aperto) R.string.chiudi_filtri else R.string.filtra)) { aperto = !aperto },
        )
        if (!aperto) return@Column
        val membri = famiglia.membri
        Etichetta(stringResource(R.string.persone))
        Filtri(
            listOf(stringResource(R.string.tutte_le_persone)) + membri.map { it.nome },
            membri.indexOfFirst { it.id == filtro.membroId } + 1,
            { cambia(filtro.copy(membroId = membri.getOrNull(it - 1)?.id)) },
        )
        val aree = famiglia.aree.filter { !it.archiviata || it.id == filtro.areaId }
        Etichetta(stringResource(R.string.aree))
        Filtri(
            listOf(stringResource(R.string.tutte_le_aree)) + aree.map { it.nome },
            aree.indexOfFirst { it.id == filtro.areaId } + 1,
            { cambia(filtro.copy(areaId = aree.getOrNull(it - 1)?.id)) },
        )
    }
}

/** Il filtro resta se Android chiude l'app. */
var SavedStateHandle.filtroVoci: FiltroVoci
    get() = FiltroVoci(get("membro"), get("area"))
    set(valore) {
        set("membro", valore.membroId)
        set("area", valore.areaId)
    }
