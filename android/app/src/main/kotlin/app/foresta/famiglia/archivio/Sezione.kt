package app.foresta.famiglia.archivio

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import app.foresta.contratto.models.Categoria
import app.foresta.contratto.models.StatoContenuto
import app.foresta.dati.FiltroContenuti
import app.foresta.dati.Lettura
import app.foresta.design.componenti.Azione
import app.foresta.design.componenti.Filtri
import app.foresta.design.componenti.Pulsante
import app.foresta.design.componenti.StatoVuoto
import app.foresta.design.componenti.StilePulsante
import app.foresta.famiglia.R
import app.foresta.famiglia.calendario.VersoCalendario
import app.foresta.famiglia.comuni.FamigliaNonAggiornata
import app.foresta.famiglia.comuni.Letto
import app.foresta.famiglia.comuni.NonAggiornati
import app.foresta.famiglia.comuni.PaginaElenco
import app.foresta.famiglia.comuni.blocco
import app.foresta.famiglia.comuni.statoLetto
import app.foresta.famiglia.contenuti.ElencoModello
import app.foresta.famiglia.contenuti.RigaContenuto
import app.foresta.famiglia.contenuti.StatoElenco
import app.foresta.famiglia.contenuti.statoElenco
import app.foresta.famiglia.contenuti.voci
import app.foresta.famiglia.membri.NonCePiu

/** Che cosa raccoglie una sezione. */
sealed interface Raccolta {
    data class Persona(val id: String) : Raccolta
    data class DiArea(val id: String) : Raccolta
    data object Note : Raccolta
    data object DaVerificare : Raccolta
}

fun filtroDi(raccolta: Raccolta) = when (raccolta) {
    is Raccolta.Persona -> FiltroContenuti(membroId = raccolta.id)
    is Raccolta.DiArea -> FiltroContenuti(areaId = raccolta.id)
    Raccolta.Note -> FiltroContenuti(categoria = Categoria.nota)
    Raccolta.DaVerificare -> FiltroContenuti(stati = listOf(StatoContenuto.da_verificare))
}

/** Una pillola: l'identificativo non cambia se si rinominano o si riordinano le aree. */
private class FiltroSezione(val id: String, val nome: String, val filtro: FiltroContenuti)

@Composable
fun Sezione(
    raccolta: Raccolta,
    voci: ElencoModello,
    lettura: Lettura,
    indietro: () -> Unit,
    apri: (String) -> Unit,
    aggiungi: () -> Unit,
    modifica: () -> Unit,
    arrivo: InArrivoModello,
    versoArrivo: VersoCalendario,
    pagamenti: () -> Unit,
) {
    val elenco by statoElenco(voci)
    val famiglia = lettura.dati?.famiglia
    val diQualcosa = raccolta is Raccolta.Persona || raccolta is Raccolta.DiArea
    val prossime = if (diQualcosa) statoLetto(arrivo.prossime).value else null
    var scelta by rememberSaveable { mutableStateOf(TUTTO) }
    SezioneContenuto(
        raccolta, lettura, elenco, scelta, { id, filtro -> scelta = id; voci.filtra(filtro) },
        indietro, apri, aggiungi, modifica, voci::aggiorna, voci::altre, prossime,
    ) {
        if (prossime != null && famiglia != null) inArrivo(prossime, famiglia, arrivo.prossime::aggiorna, versoArrivo, pagamenti)
    }
}

private const val TUTTO = ""
private const val NOTE = "note"

/** F-SEZ-01, F-SEZ-02, F-SEZ-05. @param sopra ciò che viene prima dei contenuti: vedi [inArrivo], che mostra [prossime]. */
@Composable
fun SezioneContenuto(
    raccolta: Raccolta,
    lettura: Lettura,
    elenco: StatoElenco,
    scelta: String,
    scegli: (String, FiltroContenuti) -> Unit,
    indietro: () -> Unit,
    apri: (String) -> Unit,
    aggiungi: () -> Unit,
    modifica: () -> Unit,
    riprova: () -> Unit,
    altre: () -> Unit,
    prossime: Letto<List<Prossima>>? = null,
    sopra: LazyListScope.() -> Unit = {},
) {
    val dati = lettura.dati ?: return
    val famiglia = dati.famiglia ?: return
    val membro = (raccolta as? Raccolta.Persona)?.let { r -> famiglia.membri.find { it.id == r.id } }
    val area = (raccolta as? Raccolta.DiArea)?.let { r -> famiglia.aree.find { it.id == r.id } }
    val titolo = when (raccolta) {
        is Raccolta.Persona -> membro?.nome ?: return NonCePiu(indietro)
        is Raccolta.DiArea -> area?.nome ?: return NonCePiu(indietro)
        Raccolta.Note -> stringResource(R.string.note)
        Raccolta.DaVerificare -> stringResource(R.string.da_verificare)
    }
    val quanti = when (raccolta) {
        is Raccolta.Persona -> dati.conteggi?.let { it.perMembro[raccolta.id] ?: 0 }
        is Raccolta.DiArea -> dati.conteggi?.let { it.perArea[raccolta.id] ?: 0 }
        Raccolta.Note -> dati.conteggi?.note
        Raccolta.DaVerificare -> null
    }
    val base = filtroDi(raccolta)
    val tutto = quanti?.let { stringResource(R.string.tutto_numero, it) } ?: stringResource(R.string.tutto)
    val note = FiltroSezione(NOTE, stringResource(R.string.note), base.copy(categoria = Categoria.nota))
    val persone = famiglia.membri.map { FiltroSezione(it.id, it.nome, base.copy(membroId = it.id)) }
    val filtri = when (raccolta) {
        is Raccolta.Persona ->
            famiglia.aree.filter { !it.archiviata }.map { FiltroSezione(it.id, it.nome, base.copy(areaId = it.id)) } + note
        is Raccolta.DiArea -> persone + note
        Raccolta.Note -> persone
        Raccolta.DaVerificare -> emptyList()
    }.let { if (it.isEmpty()) it else listOf(FiltroSezione(TUTTO, tutto, base)) + it }
    // Dopo un riavvio dell'app, o se il filtro scelto non c'è più, l'elenco segue la pillola accesa.
    val attivo = filtri.find { it.id == scelta } ?: filtri.firstOrNull()
    LaunchedEffect(attivo?.id) { if (attivo != null && attivo.filtro != elenco.filtro) scegli(attivo.id, attivo.filtro) }
    val modificabile = area != null && dati.amministratore ||
        membro != null && (dati.amministratore || membro.id == dati.io.membroId)
    PaginaElenco(
        titolo,
        indietro,
        azioni = {
            if (modificabile) Pulsante(stringResource(R.string.modifica), modifica, stile = StilePulsante.CHIARO)
        },
        avviso = { SezioneNonAggiornata(lettura, elenco, prossime, conFiltri = attivo != null) },
    ) {
        sopra()
        if (attivo != null) {
            blocco("filtri") {
                Filtri(filtri.map { it.nome }, filtri.indexOf(attivo), { scegli(filtri[it].id, filtri[it].filtro) })
            }
        }
        voci(elenco, riprova, altre, vuoto = { Vuota(raccolta, titolo, elenco.filtro == base, aggiungi) }) { voce ->
            RigaContenuto(voce, famiglia, { apri(voce.id) }, persona = membro != null)
        }
    }
}

/**
 * Una riga sola anche qui: vale per ciò che si vede, quindi con la data più vecchia. Se non si vede nulla non c'è.
 *
 * @param conFiltri mostrano persone, aree e un conteggio, e possono spingere fuori dallo schermo l'errore dell'elenco.
 */
@Composable
private fun SezioneNonAggiornata(lettura: Lettura, elenco: StatoElenco, prossime: Letto<*>?, conFiltri: Boolean) {
    if (elenco.voci == null && prossime?.dati == null) {
        // L'errore di "In arrivo" sta sopra i filtri: basta quello.
        if (conFiltri && prossime?.errore == null) FamigliaNonAggiornata(lettura, elenco.errore)
        return
    }
    val vecchie = listOf(
        lettura.errore to lettura.dati?.lettiAlle,
        elenco.errore to elenco.lettiAlle.takeIf { elenco.voci != null },
        prossime?.errore to prossime?.alle.takeIf { prossime?.dati != null },
    ).filter { (errore, alle) -> errore != null && alle != null }
    vecchie.minByOrNull { (_, alle) -> alle!! }?.let { (errore, alle) -> NonAggiornati(errore, alle) }
}

@Composable
private fun Vuota(raccolta: Raccolta, titolo: String, senzaFiltri: Boolean, aggiungi: () -> Unit) = when {
    raccolta == Raccolta.DaVerificare -> StatoVuoto(stringResource(R.string.niente_da_verificare))
    !senzaFiltri -> StatoVuoto(stringResource(R.string.niente_con_filtro))
    raccolta == Raccolta.Note ->
        StatoVuoto(stringResource(R.string.nessuna_nota), azione = Azione(stringResource(R.string.scrivi_prima), aggiungi))
    else -> StatoVuoto(
        stringResource(R.string.sezione_vuota, titolo),
        azione = Azione(stringResource(R.string.aggiungi_primo), aggiungi),
    )
}
