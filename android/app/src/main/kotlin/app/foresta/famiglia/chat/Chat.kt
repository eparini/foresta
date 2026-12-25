package app.foresta.famiglia.chat

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.maxLength
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.foresta.contratto.models.AutoreMessaggio
import app.foresta.contratto.models.Azione as AzioneChat
import app.foresta.contratto.models.Categoria
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Famiglia
import app.foresta.contratto.models.Fonte
import app.foresta.contratto.models.Messaggio
import app.foresta.contratto.models.StatoMessaggio
import app.foresta.contratto.models.StrumentoChat
import app.foresta.contratto.models.TipoVoce
import app.foresta.contratto.models.VoceCitata
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Lettura
import app.foresta.dati.radice
import app.foresta.design.Colori
import app.foresta.design.Forme
import app.foresta.design.IconaVoce
import app.foresta.design.Icone
import app.foresta.design.Stili
import app.foresta.design.componenti.Azione
import app.foresta.design.componenti.Divisorio
import app.foresta.design.componenti.DomandaChat
import app.foresta.design.componenti.IconaSuFondo
import app.foresta.design.componenti.Pulsante
import app.foresta.design.componenti.PulsanteIcona
import app.foresta.design.componenti.Riga
import app.foresta.design.componenti.RigaErrore
import app.foresta.design.componenti.RispostaChat
import app.foresta.design.componenti.SchedaElenco
import app.foresta.design.componenti.StatoVuoto
import app.foresta.design.componenti.StilePulsante
import app.foresta.famiglia.R
import app.foresta.famiglia.comuni.Avviso
import app.foresta.famiglia.comuni.DatiMancanti
import app.foresta.famiglia.comuni.DatiNonAggiornati
import app.foresta.famiglia.comuni.NonAggiornati
import app.foresta.famiglia.comuni.LocalOggi
import app.foresta.famiglia.comuni.Nota
import app.foresta.famiglia.comuni.PaginaElenco
import app.foresta.famiglia.comuni.RigaApribile
import app.foresta.famiglia.comuni.TitoloSezione
import app.foresta.famiglia.comuni.blocco
import app.foresta.famiglia.comuni.giornoIntero
import app.foresta.famiglia.comuni.importo
import app.foresta.famiglia.comuni.importoLetto
import app.foresta.famiglia.comuni.tempo
import app.foresta.famiglia.comuni.tempoLetto
import app.foresta.famiglia.comuni.testoDi
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop

/**
 * I comandi della chat. [fonte] apre un contenuto, alla pagina o al minuto se si sanno, [voce] un evento o un pagamento.
 * [parla] è nullo se il telefono non sa ascoltare. [decidi] vero per fare ciò che dice una scheda, falso per annullarlo.
 * [risultato] è nullo se ciò che un'azione ha fatto non si può aprire.
 */
class AzioniChat(
    val indietro: () -> Unit,
    val cronologia: () -> Unit,
    val fonte: (Fonte) -> Unit,
    val voce: (VoceCitata) -> Unit,
    val decidi: (AzioneChat, Boolean) -> Unit,
    val risultato: (AzioneChat) -> (() -> Unit)?,
    val invia: () -> Unit,
    val parla: (() -> Unit)?,
    val riprova: () -> Unit,
    val richiedi: (Messaggio) -> Unit,
    val rileggi: () -> Unit,
    val nuova: () -> Unit,
    val altri: () -> Unit,
    val proponi: (String) -> Unit,
)

/** @param parlaSubito dal pulsante della voce nella home. */
@Composable
fun Chat(
    modello: ChatModello,
    voce: RiconoscimentoVocale,
    avvisoVoce: AvvisoVoce,
    lettura: Lettura,
    parlaSubito: Boolean,
    indietro: () -> Unit,
    cronologia: () -> Unit,
    fonte: (Fonte) -> Unit,
    apriVoce: (VoceCitata) -> Unit,
    risultato: (AzioneChat) -> (() -> Unit)?,
) {
    LifecycleResumeEffect(modello) {
        modello.davanti(true)
        onPauseOrDispose { modello.davanti(false) }
    }
    val stato by modello.stato.collectAsStateWithLifecycle()
    // Se Android chiude l'app senza preavviso si perde al massimo l'ultima parola.
    LaunchedEffect(modello, stato.pronta) {
        if (stato.pronta) snapshotFlow { modello.testo.text.toString() }.drop(1).collectLatest { delay(500); modello.conservaTesto() }
    }
    val utenteId = lettura.dati?.io?.utenteId.orEmpty()
    val ascolto = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { modello.sentito(EsitoVoce.di(it)) }
    var spiega by rememberSaveable { mutableStateOf(false) }
    val ascolta = {
        modello.avvisa(null)
        try {
            ascolto.launch(voce.richiesta())
        } catch (_: ActivityNotFoundException) {
            modello.avvisa(R.string.voce_non_riuscita)
        }
    }
    val parla = { if (avvisoVoce.letto(utenteId)) ascolta() else spiega = true }
    val disponibile = voce.disponibile()
    var daAprire by rememberSaveable { mutableStateOf(parlaSubito) }
    LaunchedEffect(Unit) {
        if (daAprire && disponibile) parla()
        daAprire = false
    }
    if (spiega) {
        FinestraVoce(
            continua = {
                spiega = false
                avvisoVoce.segnaLetto(utenteId)
                ascolta()
            },
            chiudi = { spiega = false },
        )
    }
    ChatContenuto(
        stato,
        modello.testo,
        lettura,
        AzioniChat(
            indietro = indietro,
            cronologia = cronologia,
            fonte = fonte,
            voce = apriVoce,
            decidi = modello::decidi,
            risultato = risultato,
            invia = modello::invia,
            parla = parla.takeIf { disponibile },
            riprova = modello::riprova,
            richiedi = modello::richiedi,
            rileggi = modello::rileggi,
            nuova = modello::nuova,
            altri = modello::altri,
            proponi = modello::proponi,
        ),
    )
}

@Composable
fun ChatContenuto(stato: StatoChat, testo: TextFieldState, lettura: Lettura, azioni: AzioniChat) {
    val scorrimento = rememberLazyListState()
    // Ciò che si aggiunge in fondo, da solo, resterebbe nascosto sotto l'ultimo messaggio che si vedeva.
    LaunchedEffect(stato.arrivo?.domanda, stato.arrivo?.interrotta) { if (stato.arrivo != null) scorrimento.scrollToItem(0) }
    Conversazione(stato, testo, lettura, azioni, scorrimento)
}

@Composable
private fun Conversazione(stato: StatoChat, testo: TextFieldState, lettura: Lettura, azioni: AzioniChat, scorrimento: LazyListState) = PaginaElenco(
    stringResource(R.string.chat_titolo),
    azioni.indietro,
    azioni = { PulsanteIcona(Icone.cronologia, stringResource(R.string.chat_cronologia), azioni.cronologia) },
    avviso = {
        if (stato.errore != null && stato.lettiAlle != null && !stato.eliminata) NonAggiornati(stato.errore, stato.lettiAlle) else DatiNonAggiornati(lettura)
    },
    // Dal basso: chi è in fondo ci resta mentre la risposta cresce, chi è risalito a rileggere non viene spostato.
    dalBasso = true,
    scorrimento = scorrimento,
    piede = {
        Avviso(stato.avviso, Modifier.fillMaxWidth())
        CampoDomanda(testo, stato.puoChiedere, azioni.invia, azioni.parla)
    },
) {
    val visibili = stato.visibili
    val famiglia = lettura.dati?.famiglia
    if (stato.eliminata) {
        blocco("eliminata") { StatoVuoto(stringResource(R.string.chat_eliminata), azione = Azione(stringResource(R.string.cronologia_nuova), azioni.nuova)) }
    }
    stato.arrivo?.let { arrivo ->
        if (arrivo.interrotta) blocco("interrotta") { Interrotta(arrivo, azioni.riprova) }
        if (!arrivo.interrotta || arrivo.testo.isNotEmpty() || arrivo.azioni.isNotEmpty()) blocco(RISPOSTA) { RispostaInArrivo(arrivo, famiglia, azioni) }
        if (arrivo.domanda != null) blocco("domanda") { DomandaChat(arrivo.domanda) }
    }
    items(visibili.asReversed(), key = { if (it.id == stato.conclusa) RISPOSTA else it.id }) { messaggio ->
        Box(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            if (messaggio.autore == AutoreMessaggio.persona) {
                DomandaChat(messaggio.testo)
            } else {
                Risposta(
                    messaggio,
                    stato,
                    famiglia,
                    appenaFinita = messaggio.id == stato.conclusa,
                    azioni,
                    richiedi = { azioni.richiedi(messaggio) }.takeIf { stato.puoChiedere && stato.arrivo == null && messaggio.id == visibili.last().id },
                )
            }
        }
    }
    when {
        !stato.letta -> if (stato.arrivo?.interrotta != false && !stato.eliminata)
            blocco("attesa") { DatiMancanti(stato.errore, stato.leggo, azioni.rileggi) }
        stato.cursore != null -> piuVecchi(stato, azioni.altri)
        stato.vuota -> blocco("vuota") { Esempi(azioni.proponi) }
    }
}

/** La risposta che cresce e quella finita sono lo stesso elemento: così TalkBack si accorge che è cambiato. */
private const val RISPOSTA = "risposta"

private fun LazyListScope.piuVecchi(stato: StatoChat, altri: () -> Unit) = blocco("altri") {
    if (stato.erroreAltri != null) {
        SchedaElenco {
            RigaErrore(stringResource(R.string.errore_lettura), stringResource(testoDi(stato.erroreAltri) ?: R.string.errore_server), altri)
        }
    } else {
        LaunchedEffect(stato.cursore) { altri() }
        Nota(stringResource(R.string.carico_altre))
    }
}

/** Conversazione vuota: che cosa si può chiedere. Un tocco riempie il campo, non manda nulla. */
@Composable
private fun Esempi(proponi: (String) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Text(stringResource(R.string.chat_vuota), Modifier.padding(horizontal = 4.dp))
    TitoloSezione(stringResource(R.string.chat_esempi))
    SchedaElenco {
        listOf(R.string.chat_esempio_1, R.string.chat_esempio_2, R.string.chat_esempio_3).forEachIndexed { indice, esempio ->
            if (indice > 0) Divisorio()
            val domanda = stringResource(esempio)
            RigaApribile(domanda, premi = { proponi(domanda) })
        }
    }
}

/**
 * Per TalkBack è un testo fisso, che dice che cosa sta succedendo: letta a ogni pezzo sarebbe
 * incomprensibile. Quella intera arriva alla fine, con [Risposta].
 */
@Composable
private fun RispostaInArrivo(arrivo: InArrivo, famiglia: Famiglia?, azioni: AzioniChat) {
    val fase = stringResource(fase(arrivo))
    val semantica = if (arrivo.interrotta) {
        Modifier
    } else {
        Modifier.clearAndSetSemantics {
            contentDescription = fase
            liveRegion = LiveRegionMode.Polite
        }
    }
    RispostaChat(arrivo.testo.ifEmpty { fase }, semantica) {
        if (arrivo.testo.isNotEmpty() && !arrivo.interrotta && (arrivo.cerca || arrivo.riprende)) {
            Text(fase, style = Stili.dettaglio, color = Colori.muschio)
        }
        // Si decide quando la risposta è finita: finché cresce le schede si spostano sotto il dito.
        arrivo.azioni.forEach { SchedaDi(it, famiglia, abilitata = false, errore = null, decidi = {}, apri = null) }
        Fonti(arrivo.fonti, azioni.fonte)
    }
}

@StringRes
private fun fase(arrivo: InArrivo): Int = when {
    arrivo.riprende -> R.string.chat_riprendo
    arrivo.cerca -> when (arrivo.strumento) {
        StrumentoChat.leggi_contenuto -> R.string.chat_leggo
        StrumentoChat.cerca_contenuti -> R.string.chat_cerco
        StrumentoChat.cerca_eventi -> R.string.chat_cerco_eventi
        StrumentoChat.cerca_pagamenti, StrumentoChat.somma_pagamenti -> R.string.chat_cerco_pagamenti
        StrumentoChat.leggi_liste -> R.string.chat_cerco_liste
        StrumentoChat.crea_evento, StrumentoChat.crea_pagamento, StrumentoChat.crea_nota, StrumentoChat.modifica_lista,
        StrumentoChat.correggi_contenuto,
        -> R.string.chat_preparo
        null -> R.string.chat_lavoro
    }
    arrivo.testo.isNotEmpty() -> R.string.chat_scrivo
    else -> R.string.chat_lavoro
}

/** Il testo è testo e basta: niente link, immagini, HTML o markdown (SPEC 8.6). */
@Composable
private fun Risposta(
    messaggio: Messaggio,
    stato: StatoChat,
    famiglia: Famiglia?,
    appenaFinita: Boolean,
    azioni: AzioniChat,
    richiedi: (() -> Unit)?,
) {
    val altro: @Composable () -> Unit = {
        messaggio.azioni.orEmpty().forEach { azione ->
            SchedaDi(
                azione,
                famiglia,
                abilitata = azione.id !in stato.inDecisione,
                errore = stato.erroriAzione[azione.id],
                decidi = { azioni.decidi(azione, it) },
                apri = azioni.risultato(azione),
            )
        }
        Citati(messaggio, azioni)
    }
    val semantica = if (appenaFinita) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier
    if (messaggio.stato != StatoMessaggio.errore) {
        // In corso è la risposta a una domanda fatta da un altro telefono.
        val testo = messaggio.testo.ifEmpty { stringResource(R.string.chat_lavoro) }
        return RispostaChat(testo, semantica, messaggio.evidenza) { altro() }
    }
    Column(semantica, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Ciò che è stato fatto resta fatto, anche se poi la risposta non è riuscita.
        val preparata = stringResource(R.string.chat_a_meta).takeIf { !messaggio.azioni.isNullOrEmpty() }
        (messaggio.testo.ifEmpty { null } ?: preparata)?.let { RispostaChat(it) { altro() } }
        SchedaElenco {
            val titolo = stringResource(R.string.chat_non_riuscita)
            val causa = stringResource(causa(messaggio.codiceErrore))
            if (richiedi != null) RigaErrore(titolo, causa, richiedi) else Riga(titolo, dettaglio = causa)
        }
    }
}

@Composable
private fun Interrotta(arrivo: InArrivo, riprova: () -> Unit) = SchedaElenco {
    val errore = arrivo.errore
    val radice = errore?.radice
    val titolo = when {
        arrivo.scaduta -> R.string.chat_scaduta
        arrivo.ferma -> R.string.chat_non_partita
        else -> R.string.chat_in_sospeso
    }
    val causa = when {
        arrivo.scaduta -> R.string.chat_scaduta_testo
        errore == null || radice == null -> R.string.chat_non_partita_testo
        errore is ErroreForesta.EsitoIncerto && !arrivo.ferma && radice.codice !in SPIEGATI -> R.string.chat_in_sospeso_testo
        radice is ErroreForesta.Rifiutato -> causa(radice.codice)
        else -> testoDi(radice) ?: R.string.errore_server
    }
    Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) { RigaErrore(stringResource(titolo), stringResource(causa), riprova) }
}

/** Si dicono anche quando non si sa se la domanda è stata presa: riprovare subito non serve. */
private val SPIEGATI = setOf(CodiceErrore.tetto_ai_raggiunto, CodiceErrore.chat_non_disponibile)

@StringRes
private fun causa(codice: CodiceErrore?): Int = when (codice) {
    CodiceErrore.tetto_ai_raggiunto -> R.string.chat_tetto
    CodiceErrore.chat_non_disponibile -> R.string.chat_non_disponibile
    CodiceErrore.risposta_in_corso -> R.string.chat_altra_in_corso
    CodiceErrore.troppe_richieste -> R.string.errore_troppe_richieste
    CodiceErrore.scritture_in_corso -> R.string.errore_scritture_in_corso
    CodiceErrore.dati_non_validi -> R.string.chat_domanda_non_valida
    CodiceErrore.non_trovato -> R.string.chat_sparita
    else -> R.string.errore_server
}

/** Ciò che è servito per rispondere: i contenuti letti, poi eventi e pagamenti trovati (F-CHA-01, F-CHA-02). */
@Composable
private fun Citati(messaggio: Messaggio, azioni: AzioniChat) {
    Fonti(messaggio.fonti, azioni.fonte)
    messaggio.voci.orEmpty().forEach { VoceUsata(it, azioni.voce) }
}

@Composable
private fun VoceUsata(voce: VoceCitata, apri: (VoceCitata) -> Unit) = Column {
    Divisorio()
    val disponibile = voce.disponibile && voce.titolo != null
    val evento = voce.tipo == TipoVoce.evento
    Riga(
        if (disponibile) voce.titolo.orEmpty() else stringResource(if (evento) R.string.chat_evento_sparito else R.string.chat_pagamento_sparito),
        if (disponibile) Modifier.semantics { role = Role.Button } else Modifier,
        dettaglio = if (disponibile) dettaglio(voce, ::importo) else stringResource(R.string.chat_voce_sparita_testo),
        lettura = if (disponibile && voce.importoCentesimi != null) voce.titolo + ", " + dettaglio(voce, ::importoLetto) else null,
        premi = { apri(voce) }.takeIf { disponibile },
    ) { IconaSuFondo(if (evento) IconaVoce.FESTA else IconaVoce.REDDITI) }
}

/** "Pagamento, giovedì 28 gennaio, 214,60 €, da confermare": una proposta non è ancora nei totali. */
@Composable
private fun dettaglio(voce: VoceCitata, soldi: (Long, String?) -> String): String = listOfNotNull(
    stringResource(if (voce.tipo == TipoVoce.evento) R.string.evento else R.string.pagamento),
    voce.giorno?.let { giornoIntero(it, LocalOggi.current()) },
    voce.importoCentesimi?.let { soldi(it, voce.valuta) },
    stringResource(R.string.da_confermare).lowercase().takeIf { voce.daConfermare },
).joinToString()

/** F-CHA-02. Se la fonte dice la pagina, il documento si apre lì. */
@Composable
private fun Fonti(fonti: List<Fonte>, apri: (Fonte) -> Unit) {
    if (fonti.isEmpty()) return
    Column {
        fonti.forEach { fonte ->
            Divisorio()
            val disponibile = fonte.disponibile && fonte.titolo != null
            Riga(
                if (disponibile) fonte.titolo.orEmpty() else stringResource(R.string.chat_fonte_sparita),
                if (disponibile) Modifier.semantics { role = Role.Button } else Modifier,
                dettaglio = if (disponibile) {
                    dettaglio(fonte, ::tempo)
                } else {
                    stringResource(R.string.chat_fonte_sparita_testo)
                },
                lettura = fonte.secondo?.takeIf { disponibile }?.let { fonte.titolo + ", " + dettaglio(fonte, ::tempoLetto) },
                premi = { apri(fonte) }.takeIf { disponibile },
            ) { IconaSuFondo(icona(fonte.categoria)) }
        }
    }
}

/** "PDF, pagina 1", "OGG, da 2:05", o la parte che si sa. */
@Composable
private fun dettaglio(fonte: Fonte, tempo: (Int) -> String): String? {
    val formato = fonte.estensione?.uppercase(Locale.ROOT)
    fonte.secondo?.let {
        return if (formato == null) stringResource(R.string.chat_minuto, tempo(it)) else stringResource(R.string.chat_formato_minuto, formato, tempo(it))
    }
    val pagina = fonte.pagina ?: return formato
    return if (formato == null) stringResource(R.string.chat_pagina, pagina) else stringResource(R.string.chat_formato_pagina, formato, pagina)
}

/** Come nell'archivio: per l'audio non c'è ancora un'icona sua. */
private fun icona(categoria: Categoria?): IconaVoce = when (categoria) {
    Categoria.nota -> IconaVoce.NOTE
    Categoria.immagine -> IconaVoce.IMMAGINE
    Categoria.documento, Categoria.audio, null -> IconaVoce.DOCUMENTO
}

/** Con qualcosa di scritto il microfono lascia il posto a Invia. */
@Composable
private fun CampoDomanda(testo: TextFieldState, abilitato: Boolean, invia: () -> Unit, parla: (() -> Unit)?) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Colori.carta).heightIn(min = 56.dp).padding(end = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    val etichetta = stringResource(R.string.chat_scrivi)
    BasicTextField(
        testo,
        Modifier.weight(1f).semantics { contentDescription = etichetta },
        inputTransformation = InputTransformation.maxLength(ChatModello.MASSIMO),
        textStyle = Stili.testo.copy(color = Colori.bosco),
        lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 5),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        cursorBrush = SolidColor(Colori.bosco),
        decorator = { interno ->
            Box(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 20.dp, top = 12.dp, end = 8.dp, bottom = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (testo.text.isEmpty()) Text(etichetta, Modifier.clearAndSetSemantics {}, color = Colori.muschio)
                interno()
            }
        },
    )
    when {
        testo.text.isNotBlank() -> if (abilitato) PulsanteIcona(Icone.invia, stringResource(R.string.chat_invia), invia, fondo = Colori.sole)
        parla != null -> PulsanteIcona(Icone.voce, stringResource(R.string.chat_parla), parla, fondo = Colori.foglia)
    }
}

/** Prima della prima volta: la voce può uscire dal telefono, e non verso Foresta. */
@Composable
fun FinestraVoce(continua: () -> Unit, chiudi: () -> Unit, @StringRes testo: Int = R.string.voce_avviso_testo) = AlertDialog(
    onDismissRequest = chiudi,
    confirmButton = { Pulsante(stringResource(R.string.continua), continua, stile = StilePulsante.AZIONE) },
    dismissButton = { Pulsante(stringResource(R.string.annulla), chiudi) },
    title = { Text(stringResource(R.string.voce_avviso), Modifier.semantics { heading() }, style = Stili.titoloDecisione) },
    text = {
        Text(stringResource(testo), Modifier.verticalScroll(rememberScrollState()), style = Stili.testo, color = Colori.bosco)
    },
    shape = Forme.scheda,
    containerColor = Colori.carta,
)
