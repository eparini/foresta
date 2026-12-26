package app.foresta.famiglia.liste

import androidx.annotation.StringRes
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Foresta
import app.foresta.dati.ListaVista
import app.foresta.dati.Liste
import app.foresta.dati.Scarto
import app.foresta.dati.StatoListe
import app.foresta.dati.Turno
import app.foresta.dati.VoceVista
import app.foresta.famiglia.R
import app.foresta.famiglia.chat.EsitoVoce
import app.foresta.famiglia.comuni.AvvisoGenerale
import app.foresta.famiglia.comuni.Eliminato
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.comuni.campo
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** @property nome della lista per cui si è parlato, anche se intanto non c'è più. */
data class Dettate(val listaId: String, val nome: String, val voci: List<String>)

/**
 * @property aperta nulla se non ce n'è nessuna, se non si sono ancora lette, o se è [cercata].
 * @property cercata quella chiesta non è tra le liste che si conoscono. Finché [inCorso] può ancora arrivare. Non se ne
 * mostra un'altra: ciò che si scrive finirebbe lì.
 * @property rimandate il server ha chiesto di aspettare: ciò che è in attesa riparte da solo.
 * @property dettate ciò che si è sentito, da rivedere prima di aggiungerlo.
 */
data class StatoSchermoListe(
    val dati: StatoListe = StatoListe(),
    val aperta: ListaVista? = null,
    val cercata: Boolean = false,
    val errore: ErroreForesta? = null,
    val inCorso: Boolean = true,
    val rimandate: Boolean = false,
    val dettate: Dettate? = null,
    @param:StringRes val avviso: Int? = null,
)

/**
 * F-LIS-01…08. Ogni comando dice su quale lista: quella che si guarda può sparire mentre si tocca, e un'altra
 * ne prende il posto. Ogni modifica si vede subito; mentre la schermata è davanti un solo giro manda ciò che aspetta
 * e rilegge, uno dopo l'altro.
 *
 * @param iniziale la lista da aprire, se si arriva da altrove. Senza, si apre la prima.
 */
class ListeModello(
    private val foresta: Foresta,
    private val operazioni: Operazioni,
    private val salvato: SavedStateHandle,
    iniziale: String? = null,
) : ViewModel() {
    private data class Giro(val errore: ErroreForesta? = null, val finito: Boolean = false, val rimandate: Boolean = false)

    private val giro = MutableStateFlow(Giro())
    private val avviso = MutableStateFlow<Int?>(null)
    private val scelta = salvato.getStateFlow(SCELTA, iniziale)

    /** Quella scelta va ritrovata sul server: finché non c'è non se ne apre un'altra al suo posto. */
    private val cerca = salvato.getStateFlow(CERCA, iniziale != null)
    private val dettate = salvato.getStateFlow<ArrayList<String>?>(DETTATE, null)

    val testo: TextFieldState = salvato.campo("testo")

    val stato: StateFlow<StatoSchermoListe> =
        combine(foresta.liste.stato, combine(scelta, cerca, ::Pair), giro, dettate, avviso) { dati, (scelta, cerca), giro, dettate, avviso ->
            val aperta = aperta(dati, scelta, cerca)
            StatoSchermoListe(
                dati, aperta, cerca && aperta == null, giro.errore, !giro.finito, giro.rimandate, dettate?.let { Dettate(it[0], it[1], it.drop(2)) },
                // Passato il guasto non è più vero.
                avviso.takeUnless { it == R.string.liste_bloccate_modifica && !dati.bloccate },
            )
        }.stateIn(viewModelScope, SharingStarted.Eagerly, StatoSchermoListe())

    private fun aperta(dati: StatoListe, scelta: String?, cerca: Boolean) =
        dati.liste?.let { liste -> liste.find { it.id == scelta } ?: if (cerca) null else liste.firstOrNull() }
    private val aperta get() = aperta(foresta.liste.stato.value, scelta.value, cerca.value)

    /** Com'è adesso, se c'è ancora. */
    private fun attuale(id: String) = foresta.liste.stato.value.liste?.find { it.id == id }

    private var seguito: Job? = null

    /** C'è qualcosa da mandare, o un'altra lista da leggere: il prossimo giro non aspetta. */
    private val sveglia = Channel<Unit>(Channel.CONFLATED)

    fun davanti(davanti: Boolean) {
        val prima = seguito
        seguito?.cancel()
        // Mentre non la si guardava può essere sparita: nessuno l'ha detto.
        scelta.value?.takeIf { davanti }?.let {
            salvato[CERCA] = true
            if (attuale(it) == null) giro.value = Giro()
        }
        seguito = if (!davanti) null else viewModelScope.launch {
            launch { foresta.liste.cambiamenti.collect { val _ = sveglia.trySend(Unit) } }
            launch { foresta.ritorni.collect { val _ = sveglia.trySend(Unit) } }
            segui()
        }
        // Ciò che è appena stato cambiato parte lo stesso; se manca la rete ci pensa WorkManager.
        if (!davanti && prima != null && foresta.liste.stato.value.inAttesa > 0) manda(foresta.turno)
    }

    private suspend fun segui() {
        val mio = foresta.turno
        var attesa = CADENZA
        while (true) {
            var rimandate = false
            val errore = try {
                foresta.liste.apri(mio) // Prima di tutto ciò che c'è sul telefono, che dice anche quale lista leggere.
                // Cercandola si rilegge l'elenco intero.
                rimandate = !foresta.liste.allinea(mio, if (cerca.value) null else aperta?.id)
                ritrovata()
                null
            } catch (e: ErroreForesta) {
                e
            }
            // Anche dalla barra: se l'app viene ricreata, ciò che è scritto a metà era per questa lista.
            if (scelta.value == null) salvato[SCELTA] = aperta?.id
            giro.value = Giro(errore, finito = true, rimandate)
            attesa = if (errore == null) CADENZA else minOf(attesa * 2, ATTESA_MASSIMA)
            withTimeoutOrNull(attesa) { sveglia.receive() }
        }
    }

    /** L'elenco è appena stato riletto. */
    private fun ritrovata() {
        val id = scelta.value ?: return
        when {
            attuale(id) != null -> salvato[CERCA] = false
            !cerca.value -> salvato[SCELTA] = aperta?.id // È sparita mentre la si guardava, e lo si è detto.
        }
    }

    private fun manda(mio: Turno) = operazioni.ambito.launch {
        try {
            val _ = foresta.liste.invia(mio)
        } catch (_: ErroreForesta) {
            // Resta in attesa.
        }
    }

    /**
     * Anche se la schermata si chiude, e nell'ordine dei tocchi.
     *
     * @param fallita il telefono non riesce a conservare la modifica: ciò che è scritto non deve andare perso.
     * @param fatta la modifica è al sicuro.
     */
    private fun cambia(fallita: () -> Unit = {}, fatta: () -> Unit = {}, fai: suspend Liste.(Turno) -> Unit) {
        val mio = foresta.turno
        operazioni.ambito.launch {
            try {
                foresta.liste.fai(mio)
            } catch (_: ErroreForesta.SessioneFinita) {
                return@launch // Si torna all'accesso.
            } catch (e: ErroreForesta) {
                val perche = if (e is ErroreForesta.ListeBloccate) R.string.liste_bloccate_modifica else R.string.lista_non_salvata
                if (seguito == null) operazioni.segnala(AvvisoGenerale(perche)) else avviso.value = perche
                fallita()
                return@launch
            }
            fatta()
            if (seguito == null) manda(mio) else sveglia.trySend(Unit)
        }
    }

    private var inFinestra = false

    /** Come [cambia], per ciò che si conferma in una finestra: si chiude solo a cose fatte, e un secondo tocco non conta. */
    private fun conferma(chiudi: () -> Unit, fai: suspend Liste.(Turno) -> Unit) {
        if (inFinestra) return
        inFinestra = true
        avviso.value = null
        cambia(fallita = { inFinestra = false }, fatta = { inFinestra = false; chiudi() }, fai)
    }

    fun rileggi() {
        giro.value = Giro()
        val _ = sveglia.trySend(Unit)
    }

    fun apri(id: String) {
        salvato[SCELTA] = id
        salvato[CERCA] = false
        avviso.value = null
        val _ = sveglia.trySend(Unit)
    }

    /** Quella scelta non c'è più: si passa alle altre solo se lo sceglie la persona, o se l'ha eliminata lei. */
    fun vediLeAltre() {
        salvato[SCELTA] = null
        salvato[CERCA] = false
    }

    /** @return falso se il campo resta com'è. */
    fun aggiungi(lista: ListaVista): Boolean {
        val scritto = testo.text.toString()
        if (scritto.isBlank() || !ciStanno(lista.id, 1)) return false
        testo.clearText()
        cambia(fallita = { testo.edit { replace(0, 0, if (length == 0) scritto else "$scritto ") } }) { aggiungi(it, lista.id, listOf(scritto)) }
        return true
    }

    private fun ciStanno(listaId: String, quante: Int): Boolean {
        val lista = attuale(listaId) ?: return false
        val ciStanno = lista.voci.size + quante <= Liste.MASSIMO_VOCI
        avviso.value = if (ciStanno) null else R.string.lista_piena
        return ciStanno
    }

    fun spunta(lista: ListaVista, voce: VoceVista, spuntata: Boolean) = cambia { modifica(it, lista.id, voce.id, spuntata = spuntata) }

    /** @param prima com'era quando si è aperta: ciò che non si è toccato non si manda, può averlo cambiato qualcun altro. */
    fun correggi(lista: ListaVista, prima: VoceVista, testo: String, quantita: String, chiudi: () -> Unit) {
        // Se qualcuno l'ha appena eliminata la finestra resta, e lo dice.
        if (attuale(lista.id)?.voci.orEmpty().none { it.id == prima.id }) return
        val nuovo = testo.trim().takeIf { it.isNotEmpty() && it != prima.testo }
        val quanto = quantita.trim().takeIf { it != prima.quantita.orEmpty() }
        if (nuovo == null && quanto == null) chiudi() else conferma(chiudi) { modifica(it, lista.id, prima.id, nuovo, quanto) }
    }

    /** Una voce eliminata da un altro mentre la si correggeva. */
    fun aggiungiComeNuova(lista: ListaVista, testo: String, quantita: String, chiudi: () -> Unit) {
        if (ciStanno(lista.id, 1)) conferma(chiudi) { aggiungi(it, lista.id, listOf(testo), quantita.trim().ifEmpty { null }) }
    }

    fun elimina(lista: ListaVista, voce: VoceVista) = togli(lista, listOf(voce), Eliminato.Tipo.VOCE)

    fun togliSpuntate(lista: ListaVista) {
        val spuntate = lista.voci.filter { it.spuntata }
        if (spuntate.isNotEmpty()) togli(lista, spuntate, Eliminato.Tipo.SPUNTATE)
    }

    private fun togli(lista: ListaVista, voci: List<VoceVista>, tipo: Eliminato.Tipo) = cambia(
        fatta = { operazioni.eliminato(Eliminato(tipo, voci.first().id) { cambia { rimetti(it, lista.id, voci) } }) },
    ) { togli(it, lista.id, voci) }

    fun crea(nome: String, chiudi: () -> Unit) {
        if (foresta.liste.stato.value.liste.orEmpty().size >= Liste.MASSIMO_LISTE) {
            avviso.value = R.string.troppe_liste
            return
        }
        conferma(chiudi) { apri(crea(it, nome)) }
    }

    fun rinomina(lista: ListaVista, nome: String, chiudi: () -> Unit) {
        val attuale = attuale(lista.id) ?: return
        if (nome.trim() == attuale.nome) chiudi() else conferma(chiudi) { rinomina(it, lista.id, nome) }
    }

    fun eliminaLista(lista: ListaVista) {
        if (attuale(lista.id) == null) return
        cambia(
            fatta = {
                if (scelta.value == lista.id) vediLeAltre() // L'ha tolta chi la guardava: non c'è da cercarla.
                operazioni.eliminato(
                    Eliminato(Eliminato.Tipo.LISTA, lista.id) { cambia(fatta = { apri(lista.id) }) { ripristina(it, lista) } },
                )
            },
        ) { elimina(it, lista.id) }
    }

    fun letto(scarto: Scarto) = cambia { letto(it, scarto) }

    fun avvisa(@StringRes testo: Int?) {
        avviso.value = testo
    }

    /** Si sta per parlare: ciò che si sentirà è per questa lista, qualunque cosa succeda intanto. */
    fun ascolta(lista: ListaVista) {
        salvato[ASCOLTO] = arrayListOf(lista.id, lista.nome)
        avviso.value = null
    }

    fun sentito(esito: EsitoVoce) {
        avviso.value = when (esito) {
            is EsitoVoce.Sentito -> {
                val per = salvato.get<ArrayList<String>>(ASCOLTO)
                if (per != null) salvato[DETTATE] = ArrayList(per + coseDette(esito.testo))
                null
            }
            EsitoVoce.Annullato -> null
            EsitoVoce.NonCapito -> R.string.liste_voce_non_capita
            EsitoVoce.SenzaRete -> R.string.liste_voce_senza_rete
            EsitoVoce.NonRiuscito -> R.string.liste_voce_non_riuscita
        }
    }

    /**
     * Restano finché non sono state aggiunte davvero.
     *
     * @param riviste nullo se si rinuncia.
     */
    fun dettate(riviste: List<String>?, aggiunte: () -> Unit = {}) {
        val per = dettate.value ?: return
        val buone = riviste.orEmpty().filter { it.isNotBlank() }
        when {
            buone.isEmpty() -> {
                salvato[DETTATE] = null
                avviso.value = null
            }
            // La lista per cui si è parlato non c'è più: si propone un'altra, e si aspetta un altro sì.
            attuale(per[0]) == null -> {
                (aperta ?: foresta.liste.stato.value.liste?.firstOrNull())?.let { salvato[DETTATE] = ArrayList(listOf(it.id, it.nome) + per.drop(2)) }
                avviso.value = R.string.dettate_altra_lista
            }
            ciStanno(per[0], buone.size) -> conferma({ salvato[DETTATE] = null; if (aperta == null) apri(per[0]); aggiunte() }) { aggiungi(it, per[0], buone) }
        }
    }

    fun chiudiPerse() {
        operazioni.ambito.launch { foresta.liste.dimenticaPerse() }
    }

    fun eliminaIlleggibili() {
        operazioni.ambito.launch { foresta.liste.eliminaIlleggibili() }
    }

    companion object {
        /** F-LIS-04: ciò che fanno gli altri si vede entro 5 secondi. */
        const val CADENZA = 4_000L
        const val ATTESA_MASSIMA = 30_000L
        private const val SCELTA = "lista"
        private const val CERCA = "cerca"
        private const val DETTATE = "dettate"
        private const val ASCOLTO = "ascolto"
    }
}

private val STACCO = Regex("""\s*(?:,(?!\d)|[;\n]|\.\s)\s*(?:ed?\s+)?|\s+ed?\s+""", RegexOption.IGNORE_CASE)

/** "Latte, pane e uova" sono tre cose. "Sale e pepe" diventano due: per questo si rivedono prima di aggiungerle. */
fun coseDette(testo: String): List<String> = testo.trim().trimEnd('.').split(STACCO)
    .map { it.trim().replaceFirstChar(Char::titlecase).take(Liste.MASSIMO_TESTO) }.filter { it.isNotEmpty() }
