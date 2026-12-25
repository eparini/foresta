package app.foresta.famiglia.chat

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.foresta.contratto.models.Azione
import app.foresta.contratto.models.AzioneCorrezione
import app.foresta.contratto.models.AzioneLista
import app.foresta.contratto.models.CampoCorretto
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Famiglia
import app.foresta.contratto.models.NuovaNota
import app.foresta.contratto.models.NuovoEvento
import app.foresta.contratto.models.NuovoPagamento
import app.foresta.contratto.models.Ripetizione
import app.foresta.contratto.models.StatoAzione
import app.foresta.contratto.models.TipoAzione
import app.foresta.contratto.models.TipoDocumento
import app.foresta.contratto.models.TipoEvento
import app.foresta.dati.ErroreForesta
import app.foresta.dati.conosciuta
import app.foresta.design.Colori
import app.foresta.design.Forme
import app.foresta.design.Stili
import app.foresta.design.componenti.Pulsante
import app.foresta.design.componenti.StilePulsante
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.Dato
import app.foresta.famiglia.comuni.LocalOggi
import app.foresta.famiglia.comuni.SCALA_A_CAPO
import app.foresta.famiglia.comuni.cifre
import app.foresta.famiglia.comuni.importo
import app.foresta.famiglia.comuni.data
import app.foresta.famiglia.comuni.elenco
import app.foresta.famiglia.comuni.giornoIntero
import app.foresta.famiglia.comuni.importo
import app.foresta.famiglia.comuni.importoLetto
import app.foresta.famiglia.comuni.nomiAree
import app.foresta.famiglia.comuni.nomiPersone
import app.foresta.famiglia.comuni.oraDetta
import app.foresta.famiglia.comuni.periodo
import app.foresta.famiglia.comuni.testoDi
import app.foresta.famiglia.contenuti.nome
import java.time.LocalDate

/**
 * Ciò che la chat propone di fare, o ha fatto (F-CHA-04, F-CHA-05, F-CHA-06). Tutto viene dai campi di [azione], che
 * il server ha convalidato: mai dal testo della risposta.
 *
 * @param abilitata falso mentre una decisione su questa scheda è in corso, o la risposta sta ancora arrivando.
 * @param decidi vero per eseguirla, o rifarla; falso per annullarla, o rinunciare.
 * @param apri nullo se il risultato non si può aprire.
 */
@Composable
internal fun SchedaDi(
    azione: Azione,
    famiglia: Famiglia?,
    abilitata: Boolean,
    errore: ErroreForesta?,
    decidi: (Boolean) -> Unit,
    apri: (() -> Unit)?,
) {
    val conosciuta = azione.conosciuta
    val fatta = azione.stato == StatoAzione.eseguita
    val fondo = if (azione.stato == StatoAzione.annullata) Colori.radura else Colori.foglia
    Column(
        Modifier.fillMaxWidth().clip(Forme.campo).background(fondo).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val apribile = apri != null && fatta && azione.risultatoId != null
        val riassunto = if (conosciuta) riassunto(azione) else stringResource(R.string.azione_sconosciuta_testo)
        Column(
            Modifier.fillMaxWidth()
                .then(if (apribile) Modifier.clickable(role = Role.Button, onClick = apri).heightIn(min = 48.dp) else Modifier)
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        ) {
            Text(stringResource(if (conosciuta) titolo(azione) else R.string.azione_sconosciuta), style = Stili.voce)
            if (azione.stato != StatoAzione.da_confermare || !conosciuta) riassunto?.let { Text(it, style = Stili.dettaglio) }
            if (conosciuta && fatta && azione.risultatoId == null) Text(stringResource(R.string.azione_sparita), style = Stili.dettaglio)
        }
        if (!conosciuta) return@Column
        if (azione.stato == StatoAzione.da_confermare) Dati(azione, famiglia)
        azione.correzione?.let { c -> c.campi.forEach { Correzione(it) } }
        if (errore != null) spiega(errore, fatta)?.let {
            Text(stringResource(it), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = Stili.dettaglio)
        }
        Comandi(azione.stato, abilitata, decidi)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Comandi(stato: StatoAzione, abilitati: Boolean, decidi: (Boolean) -> Unit) =
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (stato) {
            StatoAzione.da_confermare -> {
                val largo = if (LocalDensity.current.fontScale >= SCALA_A_CAPO) Modifier.fillMaxWidth() else Modifier.weight(1f)
                Pulsante(stringResource(R.string.azione_conferma), { decidi(true) }, largo, StilePulsante.AZIONE, abilitati)
                Pulsante(stringResource(R.string.lascia_stare), { decidi(false) }, stile = StilePulsante.CHIARO, abilitato = abilitati)
            }
            StatoAzione.eseguita -> Pulsante(stringResource(R.string.annulla), { decidi(false) }, stile = StilePulsante.CHIARO, abilitato = abilitati)
            StatoAzione.annullata -> Pulsante(stringResource(R.string.ripristina), { decidi(true) }, stile = StilePulsante.CHIARO, abilitato = abilitati)
        }
    }

/** Annullata può essere un'azione disfatta, o mai fatta: il contratto non lo dice, quindi il testo vale per tutte e due. */
@StringRes
private fun titolo(azione: Azione): Int {
    val (chiede, fatta, annullata) = when (azione.tipo) {
        TipoAzione.crea_evento -> Triple(R.string.azione_evento, R.string.azione_evento_fatta, R.string.azione_evento_annullata)
        TipoAzione.crea_pagamento -> Triple(R.string.azione_pagamento, R.string.azione_pagamento_fatta, R.string.azione_pagamento_annullata)
        TipoAzione.crea_nota -> Triple(R.string.azione_nota, R.string.azione_nota_fatta, R.string.azione_nota_annullata)
        TipoAzione.modifica_lista ->
            if (azione.lista?.nuova == true) {
                Triple(R.string.azione_lista_nuova, R.string.azione_lista_nuova_fatta, R.string.azione_lista_nuova_annullata)
            } else {
                Triple(R.string.azione_lista, R.string.azione_lista_fatta, R.string.azione_lista_annullata)
            }
        TipoAzione.correggi_contenuto -> Triple(R.string.azione_correzione, R.string.azione_correzione_fatta, R.string.azione_correzione_annullata)
    }
    return when (azione.stato) {
        StatoAzione.da_confermare -> chiede
        StatoAzione.eseguita -> fatta
        StatoAzione.annullata -> annullata
    }
}

/** Una riga: di che cosa si parla. */
@Composable
private fun riassunto(azione: Azione): String? {
    val oggi = LocalOggi.current()
    azione.evento?.let { return listOfNotNull(it.titolo, giornoIntero(it.giorno, oggi), it.ora?.let(::oraDetta)).joinToString() }
    azione.pagamento?.let { return listOfNotNull(it.causale ?: it.fornitore, importo(it.importoCentesimi, null)).joinToString() }
    azione.nota?.let { return it.testo.trim().lines().first() }
    azione.lista?.let { l -> return l.nome + ": " + elenco(l.aggiunte.map { it.testo } + l.spuntate) }
    return azione.correzione?.let { it.titolo ?: stringResource(R.string.chat_fonte_sparita) }
}

@Composable
private fun Dati(azione: Azione, famiglia: Famiglia?) {
    azione.evento?.let { return Elenco(dati(it, famiglia)) }
    azione.pagamento?.let { return Elenco(dati(it, famiglia)) }
    azione.nota?.let { return Nota(it, famiglia) }
    azione.lista?.let { return Elenco(dati(it)) }
    azione.correzione?.let { return Elenco(dati(it)) }
}

@Composable
private fun dati(evento: NuovoEvento, famiglia: Famiglia?): List<Dato> {
    val oggi = LocalOggi.current()
    val inizio = giornoIntero(evento.giorno, oggi) + evento.ora?.let { ", " + oraDetta(it) }.orEmpty()
    val fine = listOfNotNull(evento.giornoFine?.let { giornoIntero(it, oggi) }, evento.oraFine?.let(::oraDetta)).joinToString()
    return listOfNotNull(
        Dato(stringResource(R.string.titolo), evento.titolo),
        evento.tipo?.takeIf { it != TipoEvento.evento }?.let {
            Dato(stringResource(R.string.tipo), stringResource(if (it == TipoEvento.scadenza) R.string.scadenza else R.string.promemoria))
        },
        Dato(stringResource(R.string.giorno), inizio),
        Dato(stringResource(R.string.azione_fine), fine).takeIf { fine.isNotEmpty() },
        evento.ripetizione?.let { Dato(stringResource(R.string.si_ripete), ripetizione(it, oggi)) },
    ) + etichette(evento.personeIds, evento.areeIds, famiglia)
}

@Composable
private fun ripetizione(ripetizione: Ripetizione, oggi: LocalDate): String {
    val ogni = stringResource(
        when (ripetizione.ogni) {
            Ripetizione.Ogni.settimana -> R.string.ogni_settimana
            Ripetizione.Ogni.mese -> R.string.ogni_mese
            Ripetizione.Ogni.anno -> R.string.ogni_anno
        },
    )
    return ripetizione.finoAl?.let { stringResource(R.string.ripete_fino_al, ogni, giornoIntero(it, oggi)) } ?: ogni
}

@Composable
private fun dati(pagamento: NuovoPagamento, famiglia: Famiglia?): List<Dato> {
    val oggi = LocalOggi.current()
    return listOfNotNull(
        pagamento.causale?.let { Dato(stringResource(R.string.causale), it) },
        pagamento.fornitore?.let { Dato(stringResource(R.string.fornitore), it) },
        pagamento.importoCentesimi.let { Dato(stringResource(R.string.importo), importo(it, null), importoLetto(it, null)) },
        pagamento.scadenza?.let { Dato(stringResource(R.string.scadenza), giornoIntero(it, oggi)) },
        periodo(pagamento.periodoDa, pagamento.periodoA, oggi)?.let { Dato(stringResource(R.string.periodo), it) },
        pagamento.pagato?.let { p ->
            Dato(
                stringResource(R.string.pagato),
                listOfNotNull(p.pagatoIl?.let { giornoIntero(it, oggi) }, p.pagatoDa?.let { id -> famiglia?.membri?.find { it.id == id }?.nome })
                    .joinToString().ifEmpty { stringResource(R.string.azione_pagato_si) },
            )
        },
    ) + etichette(pagamento.personeIds, setOf(pagamento.areaId), famiglia)
}

@Composable
private fun etichette(persone: Set<String>?, aree: Set<String>?, famiglia: Famiglia?): List<Dato> {
    if (famiglia == null) return emptyList()
    val nomi = nomiAree(famiglia, aree.orEmpty())
    return listOfNotNull(
        Dato(stringResource(R.string.per_chi), nomiPersone(famiglia, persone.orEmpty())),
        Dato(stringResource(R.string.area), nomi).takeIf { nomi.isNotEmpty() },
    )
}

@Composable
private fun Nota(nota: NuovaNota, famiglia: Famiglia?) {
    Text(nota.testo)
    Elenco(etichette(nota.personeIds, nota.areeIds, famiglia))
}

@Composable
private fun dati(lista: AzioneLista): List<Dato> = listOf(Dato(stringResource(R.string.azione_lista_nome), lista.nome)) +
    lista.aggiunte.map { v -> Dato(stringResource(R.string.azione_aggiungo), listOfNotNull(v.testo, v.quantita?.ifEmpty { null }).joinToString()) } +
    lista.spuntate.map { Dato(stringResource(R.string.azione_spunto), it) }

@Composable
private fun dati(correzione: AzioneCorrezione): List<Dato> =
    listOf(Dato(stringResource(R.string.azione_contenuto), correzione.titolo ?: stringResource(R.string.chat_fonte_sparita)))

/** Più fitto di `SchedaDati`: sta dentro una risposta. Il valore sotto il nome, così un titolo lungo si legge intero. */
@Composable
private fun Elenco(dati: List<Dato>) = dati.forEach { dato ->
    val lettura = dato.letto?.let { "${dato.nome}, $it" }
    Column(
        if (lettura == null) Modifier.semantics(mergeDescendants = true) {} else Modifier.clearAndSetSemantics { contentDescription = lettura },
    ) {
        Text(dato.nome, style = Stili.dettaglio)
        Text(dato.valore, style = Stili.voce)
    }
}

/** F-CHA-04: com'è e come diventa. */
@Composable
private fun Correzione(campo: CampoCorretto) = Column(Modifier.semantics(mergeDescendants = true) {}) {
    val nome = when (campo.campo) {
        "titolo" -> R.string.titolo
        "tipoDocumento" -> R.string.tipo
        "riassunto" -> R.string.riassunto
        "personeIds" -> R.string.per_chi
        "areeIds" -> R.string.area
        "dataDocumento" -> R.string.data_documento
        "fornitore" -> R.string.fornitore
        "importoCentesimi" -> R.string.importo
        "scadenza" -> R.string.scadenza
        "periodoDa" -> R.string.inizio_periodo
        "periodoA" -> R.string.fine_periodo
        "testo" -> R.string.testo
        else -> null
    }
    Text(nome?.let { stringResource(it) } ?: campo.campo, style = Stili.dettaglio)
    Text(stringResource(R.string.correzione_prima, valore(campo, campo.prima)), style = Stili.dettaglio)
    Text(stringResource(R.string.correzione_dopo, valore(campo, campo.dopo)), style = Stili.voce)
}

/** Ciò che non si sa tradurre si mostra com'è: chi decide deve vedere il dato vero. Un importo senza valuta resta senza: non si suppone che siano euro. */
@Composable
private fun valore(campo: CampoCorretto, testo: String?): String {
    if (testo.isNullOrEmpty()) return stringResource(if (campo.campo == "personeIds") R.string.tutta_la_famiglia else R.string.correzione_vuoto)
    return when (campo.campo) {
        "importoCentesimi" -> testo.toLongOrNull()?.let { if (campo.valuta == null) cifre(it) else importo(it, campo.valuta) }
        "dataDocumento", "scadenza", "periodoDa", "periodoA" -> runCatching { LocalDate.parse(testo) }.getOrNull()?.let { data(it, LocalOggi.current()) }
        "tipoDocumento" -> TipoDocumento.entries.find { it.value == testo }?.let { stringResource(it.nome) }
        else -> testo
    } ?: testo
}

@StringRes
private fun spiega(errore: ErroreForesta, fatta: Boolean): Int? = when (errore.codice) {
    CodiceErrore.azione_superata -> if (fatta) R.string.azione_superata_annulla else R.string.azione_superata_conferma
    CodiceErrore.non_trovato -> R.string.azione_non_trovata
    else -> testoDi(errore)
}
