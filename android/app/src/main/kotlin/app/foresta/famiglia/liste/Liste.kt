package app.foresta.famiglia.liste

import android.content.ActivityNotFoundException
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.maxLengthTrim
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.foresta.dati.ErroreForesta
import app.foresta.dati.ListaVista
import app.foresta.dati.Liste
import app.foresta.dati.Scarto
import app.foresta.dati.VoceVista
import app.foresta.design.Colori
import app.foresta.design.Forme
import app.foresta.design.Icone
import app.foresta.design.Stili
import app.foresta.design.componenti.Azione
import app.foresta.design.componenti.AzioneDistruttiva
import app.foresta.design.componenti.CampoTesto
import app.foresta.design.componenti.Divisorio
import app.foresta.design.componenti.Filtri
import app.foresta.design.componenti.Pulsante
import app.foresta.design.componenti.PulsanteIcona
import app.foresta.design.componenti.SchedaElenco
import app.foresta.design.componenti.StatoVuoto
import app.foresta.design.componenti.StilePulsante
import app.foresta.famiglia.R
import app.foresta.famiglia.chat.AvvisoVoce
import app.foresta.famiglia.chat.EsitoVoce
import app.foresta.famiglia.chat.FinestraVoce
import app.foresta.famiglia.chat.RiconoscimentoVocale
import app.foresta.famiglia.comuni.Avviso
import app.foresta.famiglia.comuni.AzioneSottolineata
import app.foresta.famiglia.comuni.DatiMancanti
import app.foresta.famiglia.comuni.DialogoConferma
import app.foresta.famiglia.comuni.NonAggiornati
import app.foresta.famiglia.comuni.Nota
import app.foresta.famiglia.comuni.PaginaElenco
import app.foresta.famiglia.comuni.SCALA_A_CAPO
import app.foresta.famiglia.comuni.blocco
import app.foresta.famiglia.contenuti.ParteScheda

class AzioniListe(
    val apri: (String) -> Unit,
    val aggiungi: () -> Boolean,
    val spunta: (VoceVista, Boolean) -> Unit,
    val correggi: (VoceVista, testo: String, quantita: String) -> Unit,
    val elimina: (VoceVista) -> Unit,
    val togliSpuntate: () -> Unit,
    val crea: (String) -> Unit,
    val rinomina: (ListaVista, String) -> Unit,
    val eliminaLista: (ListaVista) -> Unit,
    val rileggi: () -> Unit,
    val letto: (Scarto) -> Unit,
    val dettate: (List<String>?) -> Unit,
    /** Nullo se il telefono non sa ascoltare. */
    val parla: (() -> Unit)?,
)

@Composable
fun Liste(modello: ListeModello, voce: RiconoscimentoVocale, avvisoVoce: AvvisoVoce, utenteId: String) {
    LifecycleResumeEffect(modello) {
        modello.davanti(true)
        onPauseOrDispose { modello.davanti(false) }
    }
    val stato by modello.stato.collectAsStateWithLifecycle()
    val ascolto = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { modello.sentito(EsitoVoce.di(it)) }
    var spiega by rememberSaveable { mutableStateOf(false) }
    val invito = stringResource(R.string.liste_voce_invito)
    val ascolta = {
        modello.avvisa(null)
        try {
            ascolto.launch(voce.richiesta().putExtra(RecognizerIntent.EXTRA_PROMPT, invito))
        } catch (_: ActivityNotFoundException) {
            modello.avvisa(R.string.liste_voce_non_riuscita)
        }
    }
    if (spiega) {
        FinestraVoce(
            continua = {
                spiega = false
                avvisoVoce.segnaLetto(utenteId)
                ascolta()
            },
            chiudi = { spiega = false },
            testo = R.string.liste_voce_avviso_testo,
        )
    }
    ListeContenuto(
        stato,
        modello.testo,
        AzioniListe(
            apri = modello::apri,
            aggiungi = modello::aggiungi,
            spunta = modello::spunta,
            correggi = modello::correggi,
            elimina = modello::elimina,
            togliSpuntate = modello::togliSpuntate,
            crea = modello::crea,
            rinomina = modello::rinomina,
            eliminaLista = modello::eliminaLista,
            rileggi = modello::rileggi,
            letto = modello::letto,
            dettate = modello::dettate,
            parla = { if (avvisoVoce.letto(utenteId)) ascolta() else spiega = true }.takeIf { voce.disponibile() },
        ),
    )
}

@Composable
fun ListeContenuto(stato: StatoSchermoListe, testo: TextFieldState, azioni: AzioniListe) {
    val liste = stato.dati.liste
    val lista = stato.aperta
    var nuova by rememberSaveable { mutableStateOf(false) }
    var cambiaLista by rememberSaveable { mutableStateOf(false) }
    var voceId by rememberSaveable { mutableStateOf<String?>(null) }
    var richieste by remember { mutableIntStateOf(0) }
    var annuncio by remember { mutableStateOf("") }
    val scorrimento = rememberLazyListState()
    val attesa = when {
        stato.dati.inAttesa == 0 -> null
        stato.errore != null -> R.plurals.liste_in_attesa
        stato.rimandate -> R.plurals.liste_rimandate
        else -> null
    }
    PaginaElenco(
        stringResource(R.string.liste),
        indietro = null,
        azioni = { PulsanteIcona(Icone.aggiungi, stringResource(R.string.lista_nuova), { nuova = true }, fondo = Colori.carta) },
        avviso = { NonAggiornati(stato.errore, stato.dati.lettoAlle) },
        scorrimento = scorrimento,
        piede = lista?.let {
            {
                Annuncio(annuncio)
                Avviso(stato.avviso)
                CampoAggiungi(testo, { if (azioni.aggiungi()) richieste++ }, azioni.parla)
            }
        },
    ) {
        if (liste == null) {
            blocco("mancanti") { DatiMancanti(stato.errore, stato.inCorso, azioni.rileggi) }
            return@PaginaElenco
        }
        if (lista == null) {
            blocco("nessuna") {
                SchedaElenco { StatoVuoto(stringResource(R.string.liste_nessuna), azione = Azione(stringResource(R.string.lista_nuova)) { nuova = true }) }
            }
            return@PaginaElenco
        }
        blocco("liste") { Filtri(liste.map { it.nome }, liste.indexOfFirst { it.id == lista.id }, { azioni.apri(liste[it].id) }) }
        if (attesa != null) {
            blocco("attesa") { Nota(pluralStringResource(attesa, stato.dati.inAttesa, stato.dati.inAttesa)) }
        }
        if (lista.voci.isEmpty()) {
            blocco("vuota") { SchedaElenco { StatoVuoto(stringResource(R.string.lista_vuota)) } }
        }
        // Senza chiavi: spuntandone una la riga resta al suo posto e mostra la successiva, così né il fuoco di
        // TalkBack né lo scorrimento la seguono in fondo.
        items(lista.voci.size) { indice ->
            val voce = lista.voci[indice]
            val preso = stringResource(R.string.voce_presa, voce.testo)
            val daPrendere = stringResource(R.string.voce_da_prendere, voce.testo)
            ParteScheda(prima = indice == 0, ultima = indice == lista.voci.lastIndex) {
                if (indice > 0) Divisorio()
                RigaVoce(
                    voce,
                    cambia = {
                        annuncio = if (it) preso else daPrendere
                        azioni.spunta(voce, it)
                    },
                    modifica = { voceId = voce.id },
                )
            }
        }
        blocco("resto") { Resto(lista, azioni.togliSpuntate) { cambiaLista = true } }
    }
    MostraAggiunta(lista, richieste, scorrimento, primaDelleVoci = if (attesa == null) 1 else 2)

    if (nuova) FinestraLista(null, { nuova = false }, azioni.crea)
    if (cambiaLista && lista != null) {
        FinestraLista(lista, { cambiaLista = false }, { azioni.rinomina(lista, it) }) { azioni.eliminaLista(lista) }
    }
    lista?.voci?.find { it.id == voceId }?.let { voce -> key(voce.id) { FinestraVoceLista(voce, { voceId = null }, azioni) } }
    stato.dettate?.let { FinestraDettate(it) { riviste ->
        if (riviste != null) richieste++
        azioni.dettate(riviste)
    } }
    stato.dati.scarti.firstOrNull()?.let { FinestraScarto(it) { azioni.letto(it) } }
}

/** Ciò che si è appena aggiunto finisce dopo le altre cose da prendere: si scorre fin lì. Non per ciò che aggiungono altri. */
@Composable
private fun MostraAggiunta(lista: ListaVista?, richieste: Int, scorrimento: LazyListState, primaDelleVoci: Int) {
    val quante = lista?.voci.orEmpty().size
    var fatte by remember { mutableIntStateOf(richieste) }
    var prima by remember { mutableIntStateOf(quante) }
    LaunchedEffect(richieste, quante) {
        if (richieste != fatte && quante > prima) {
            fatte = richieste
            val posto = primaDelleVoci + lista?.voci.orEmpty().count { !it.spuntata } - 1
            val vista = scorrimento.layoutInfo
            if (vista.visibleItemsInfo.none { it.index == posto && it.offset + it.size <= vista.viewportEndOffset }) scorrimento.animateScrollToItem(posto)
        }
        prima = quante
    }
}

/** Detto da TalkBack: chi spunta una voce non la ritrova sotto il dito. */
@Composable
private fun Annuncio(testo: String) = Box(
    Modifier.size(1.dp).semantics {
        liveRegion = LiveRegionMode.Polite
        contentDescription = testo
    },
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Resto(lista: ListaVista, togliSpuntate: () -> Unit, modifica: () -> Unit) = Column(Modifier.padding(top = if (lista.voci.isEmpty()) 0.dp else 12.dp)) {
    val mancano = lista.voci.count { !it.spuntata }
    if (lista.voci.isNotEmpty()) {
        Nota(if (mancano == 0) stringResource(R.string.lista_preso_tutto) else pluralStringResource(R.plurals.lista_mancano, mancano, mancano))
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        if (mancano < lista.voci.size) AzioneSottolineata(Azione(stringResource(R.string.lista_togli_spuntate), togliSpuntate))
        AzioneSottolineata(Azione(stringResource(R.string.lista_modifica), modifica))
    }
}

/**
 * Come `VoceLista` del design system, che non ha posto per un comando e stringe il testo se la quantità è lunga.
 */
@Composable
fun RigaVoce(voce: VoceVista, cambia: (Boolean) -> Unit, modifica: () -> Unit) = Row(verticalAlignment = Alignment.CenterVertically) {
    val statoLetto = stringResource(if (voce.spuntata) R.string.voce_stato_presa else R.string.voce_stato_da_prendere)
    val quantita = voce.quantita
    val sotto = LocalDensity.current.fontScale >= SCALA_A_CAPO || (quantita?.length ?: 0) > QUANTITA_BREVE
    Row(
        Modifier
            .weight(1f)
            .toggleable(voce.spuntata, role = Role.Checkbox, onValueChange = cambia)
            .semantics { stateDescription = statoLetto }
            .heightIn(min = 58.dp)
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(28.dp)
                .clip(Forme.casella)
                .background(if (voce.spuntata) Colori.felce else Colori.carta)
                .border(2.dp, if (voce.spuntata) Colori.felce else Colori.muschio, Forme.casella),
            contentAlignment = Alignment.Center,
        ) {
            if (voce.spuntata) Icon(Icone.spunta, null, Modifier.size(20.dp), tint = Colori.carta)
        }
        Column(Modifier.weight(1f)) {
            Text(
                voce.testo,
                style = Stili.voce,
                color = if (voce.spuntata) Colori.muschio else Colori.bosco,
                textDecoration = if (voce.spuntata) TextDecoration.LineThrough else null,
            )
            if (quantita != null && sotto) Text(quantita, style = Stili.dettaglio, color = Colori.muschio)
        }
        if (quantita != null && !sotto) Text(quantita, style = Stili.dettaglio, color = Colori.muschio)
    }
    PulsanteIcona(IconaAltro, stringResource(R.string.voce_modifica, voce.testo), modifica)
}

private const val QUANTITA_BREVE = 14

/** Tre punti. Da portare tra le `Icone` del design system. */
private val IconaAltro: ImageVector = ImageVector.Builder("altro", 24.dp, 24.dp, 24f, 24f)
    .addPath(
        addPathNodes("M12 7a1.8 1.8 0 1 0 0-3.6a1.8 1.8 0 0 0 0 3.6zM12 13.8a1.8 1.8 0 1 0 0-3.6a1.8 1.8 0 0 0 0 3.6zM12 20.6a1.8 1.8 0 1 0 0-3.6a1.8 1.8 0 0 0 0 3.6z"),
        fill = SolidColor(Colori.bosco),
    )
    .build()

/** Dopo ogni voce il campo si svuota e la tastiera resta, per la prossima. Con il campo vuoto c'è il microfono. */
@Composable
private fun CampoAggiungi(testo: TextFieldState, aggiungi: () -> Unit, parla: (() -> Unit)?) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Colori.carta).heightIn(min = 56.dp).padding(end = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    val etichetta = stringResource(R.string.lista_aggiungi)
    BasicTextField(
        testo,
        Modifier.weight(1f).semantics { contentDescription = etichetta },
        inputTransformation = InputTransformation.maxLengthTrim(Liste.MASSIMO_TESTO),
        textStyle = Stili.testo.copy(color = Colori.bosco),
        lineLimits = TextFieldLineLimits.SingleLine,
        // Con una sua azione il tasto non chiude la tastiera.
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
        onKeyboardAction = { aggiungi() },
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
        testo.text.isNotBlank() -> PulsanteIcona(Icone.aggiungi, stringResource(R.string.lista_aggiungi_scritta), aggiungi, fondo = Colori.sole)
        parla != null -> PulsanteIcona(Icone.voce, stringResource(R.string.lista_parla), parla, fondo = Colori.foglia)
    }
}

private fun TextFieldState.va(massimo: Int) = text.isNotBlank() && text.length <= massimo

@Composable
private fun troppoLungo(campo: TextFieldState, massimo: Int) =
    if (campo.text.length > massimo) stringResource(R.string.troppo_lungo, massimo) else null

private val Maiuscola = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)

/** @param lista nulla se è nuova. */
@Composable
private fun FinestraLista(lista: ListaVista?, chiudi: () -> Unit, salva: (String) -> Unit, elimina: (() -> Unit)? = null) {
    val nome = rememberTextFieldState(lista?.nome.orEmpty())
    var conferma by rememberSaveable { mutableStateOf(false) }
    if (conferma && lista != null && elimina != null) {
        return DialogoConferma(
            stringResource(R.string.lista_elimina_titolo, lista.nome),
            stringResource(R.string.lista_elimina_testo),
            stringResource(R.string.elimina),
            confermabile = true,
            confermato = elimina,
            chiudi = chiudi,
        )
    }
    Modulo(
        stringResource(if (lista == null) R.string.lista_nuova else R.string.lista_modifica),
        stringResource(if (lista == null) R.string.lista_crea else R.string.salva),
        nome.va(Liste.MASSIMO_NOME),
        { salva(nome.text.toString()) },
        chiudi,
    ) {
        CampoTesto(stringResource(R.string.lista_nome), nome, errore = troppoLungo(nome, Liste.MASSIMO_NOME), tastiera = Maiuscola)
        if (lista != null) AzioneDistruttiva(stringResource(R.string.lista_elimina), { conferma = true })
    }
}

@Composable
private fun FinestraVoceLista(voce: VoceVista, chiudi: () -> Unit, azioni: AzioniListe) {
    // Com'era all'apertura: se intanto qualcuno la cambia, non si rimanda indietro ciò che non si è toccato.
    val primaTesto = rememberSaveable { voce.testo }
    val primaQuantita = rememberSaveable { voce.quantita.orEmpty() }
    val testo = rememberTextFieldState(voce.testo)
    val quantita = rememberTextFieldState(voce.quantita.orEmpty())
    Modulo(
        stringResource(R.string.voce_modifica_titolo),
        stringResource(R.string.salva),
        testo.va(Liste.MASSIMO_TESTO) && quantita.text.length <= Liste.MASSIMO_QUANTITA,
        { azioni.correggi(voce.copy(testo = primaTesto, quantita = primaQuantita.ifEmpty { null }), testo.text.toString(), quantita.text.toString()) },
        chiudi,
    ) {
        CampoTesto(stringResource(R.string.voce_testo), testo, errore = troppoLungo(testo, Liste.MASSIMO_TESTO), tastiera = Maiuscola)
        CampoTesto(stringResource(R.string.voce_quantita), quantita, errore = troppoLungo(quantita, Liste.MASSIMO_QUANTITA), esempio = stringResource(R.string.voce_quantita_esempio))
        AzioneDistruttiva(stringResource(R.string.voce_elimina), { chiudi(); azioni.elimina(voce) })
    }
}

/** Ciò che si è sentito, una cosa per campo. */
@Composable
private fun FinestraDettate(sentite: List<String>, finito: (List<String>?) -> Unit) {
    val campi = sentite.map { rememberTextFieldState(it) }
    var tolte by rememberSaveable { mutableStateOf(emptyList<Int>()) }
    val restano = campi.withIndex().filter { it.index !in tolte }
    val quante = restano.count { it.value.text.isNotBlank() }
    Modulo(
        stringResource(R.string.dettate_titolo),
        if (quante == 0) stringResource(R.string.lista_aggiungi_scritta) else pluralStringResource(R.plurals.dettate_aggiungi, quante, quante),
        quante > 0 && restano.all { it.value.text.length <= Liste.MASSIMO_TESTO },
        { finito(restano.map { it.value.text.toString() }) },
        { finito(null) },
        chiudiDopo = false,
    ) {
        restano.forEachIndexed { posto, (indice, campo) ->
            key(indice) {
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CampoTesto(stringResource(R.string.dettate_voce, posto + 1), campo, Modifier.weight(1f), errore = troppoLungo(campo, Liste.MASSIMO_TESTO), tastiera = Maiuscola)
                    PulsanteIcona(Icone.riduci, stringResource(R.string.dettate_togli, campo.text), { tolte = tolte + indice }, Modifier.padding(bottom = 2.dp))
                }
            }
        }
    }
}

@Composable
private fun FinestraScarto(scarto: Scarto, letto: () -> Unit) {
    val spiegazione = when (scarto.motivo) {
        Scarto.Motivo.LISTA_ELIMINATA -> stringResource(R.string.scarto_eliminata, scarto.lista)
        Scarto.Motivo.LISTA_PIENA -> stringResource(R.string.scarto_piena, scarto.lista, Liste.MASSIMO_VOCI)
        Scarto.Motivo.TROPPE_LISTE -> stringResource(R.string.scarto_troppe, scarto.lista, Liste.MASSIMO_LISTE)
        Scarto.Motivo.NON_ACCETTATA -> stringResource(R.string.scarto_non_accettata, scarto.lista)
    }
    AlertDialog(
        onDismissRequest = letto,
        confirmButton = { Pulsante(stringResource(R.string.chiudi), letto) },
        title = {
            val titolo = if (scarto.motivo == Scarto.Motivo.LISTA_ELIMINATA) R.string.scarto_eliminata_titolo else R.string.scarto_titolo
            Text(stringResource(titolo), Modifier.semantics { heading() }, style = Stili.titoloDecisione)
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(spiegazione, style = Stili.testo, color = Colori.bosco)
                if (scarto.voci.isNotEmpty()) {
                    Text(stringResource(R.string.scarto_voci, scarto.voci.joinToString()), style = Stili.testo, color = Colori.bosco)
                }
            }
        },
        shape = Forme.scheda,
        containerColor = Colori.carta,
    )
}

@Composable
private fun Modulo(
    titolo: String,
    conferma: String,
    confermabile: Boolean,
    confermato: () -> Unit,
    chiudi: () -> Unit,
    chiudiDopo: Boolean = true,
    campi: @Composable () -> Unit,
) = AlertDialog(
    onDismissRequest = chiudi,
    confirmButton = {
        Pulsante(
            conferma,
            {
                confermato()
                if (chiudiDopo) chiudi()
            },
            stile = StilePulsante.AZIONE,
            abilitato = confermabile,
        )
    },
    dismissButton = { Pulsante(stringResource(R.string.annulla), chiudi) },
    title = { Text(titolo, Modifier.semantics { heading() }, style = Stili.titoloDecisione) },
    text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) { campi() }
    },
    shape = Forme.scheda,
    containerColor = Colori.radura,
)
