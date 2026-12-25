package app.foresta.dati

import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Lista
import app.foresta.contratto.models.ModificaVoce
import app.foresta.contratto.models.ModificheVoci
import app.foresta.contratto.models.NomeLista
import java.io.IOException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/**
 * Ciò che si vede: le liste del server, più le modifiche non ancora arrivate.
 *
 * @property liste nullo se non si sono mai lette e non se n'è creata nessuna.
 * @property inAttesa quante modifiche il server non ha ancora confermato.
 * @property mancanti le modifiche in attesa perse, o che non si aprono da un po'.
 * @property bloccate ce ne possono essere altre, che adesso non si aprono: intanto non se ne accettano di nuove.
 */
data class StatoListe(
    val liste: List<ListaVista>? = null,
    val lettoAlle: Instant? = null,
    val inAttesa: Int = 0,
    val scarti: List<Scarto> = emptyList(),
    val mancanti: Mancanti = Mancanti(),
    val bloccate: Boolean = false,
)

/**
 * Liste condivise, che funzionano anche senza rete (F-LIS-01…08). Ogni modifica si vede subito, resta sul
 * telefono finché il server non la conferma e parte nell'ordine in cui è stata fatta. Ripeterla è sicuro.
 *
 * Con il server si parla una cosa alla volta: una lettura cominciata prima di un invio non può coprirne l'esito.
 */
class Liste internal constructor(
    private val foresta: Foresta,
    private val copia: Copia,
    private val archivio: ArchivioListe?,
    private val orologio: Clock,
) {
    /** Tutto ciò che si sa, di una sola persona in un solo nucleo. */
    private data class Interno(
        val turno: Turno? = null,
        val utente: Utente? = null,
        val liste: List<Lista>? = null,
        val lettoAlle: Instant? = null,
        val coda: CodaListe = CodaListe(),
        val nomi: Map<String, String> = emptyMap(),
    )

    private val rete = Mutex()

    /** Le modifiche restano nell'ordine dei tocchi anche se la prima aspetta il disco: [disco] non dà la precedenza a nessuno. */
    private val fila = Mutex()

    /** Protegge [interno] e [inVolo]. Non aspetta mai né la rete né il disco. */
    private val serratura = Any()

    /** Cambia solo con [disco]. */
    private var interno = Interno()

    /** Le modifiche che il server può avere già ricevuto: a queste non se ne uniscono altre. */
    private var inVolo = emptySet<Long>()

    /** Solo per chi ha [rete]: la versione dell'ultimo elenco, e quando si è letto. Nulli se va riletto. */
    private var etagElenco: String? = null
    private var elencoAlle: Instant? = null

    /** Quante volte si è chiesto di rileggere, e quante ne ha già viste l'ultimo elenco. */
    private val richieste = AtomicInteger()
    private var viste = 0

    private val _cambiamenti = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Una lista può essere appena cambiata per un'azione della chat: chi le ha davanti rilegge senza aspettare. */
    val cambiamenti: SharedFlow<Unit> = _cambiamenti.asSharedFlow()

    /** Si prende prima di [serratura], mai dopo. */
    private val disco = Any()

    // Solo per chi ha [disco].
    private var listeScritte: List<Lista>? = null

    /** Ciò che c'è sul disco. Nullo finché [ritrova] non riesce a leggerlo: allora non si scrive, e non si accettano modifiche. */
    private var code: List<CodaDi>? = null

    /** Quante volte di fila non si è riusciti, e da quando, in millisecondi. */
    private var guasti = 0
    private var guastoDal = 0L

    private val _stato = MutableStateFlow(StatoListe())
    val stato: StateFlow<StatoListe> = _stato.asStateFlow()

    /** Ritrova ciò che era rimasto sul telefono. Senza sapere chi è dentro non fa nulla. */
    suspend fun apri(mio: Turno) {
        if (leggo { di(mio) } || mio.utente == null) return
        conDisco {
            val utente = mio.utente ?: return@conDisco
            if (leggo { di(mio) }) return@conDisco
            conserva() // La stessa persona, ma in un'altra famiglia.
            foresta.richiedi(mio)
            controlla()
            val liste = copia.leggi(mio, Copia.LISTE, ListeSalvate.serializer())
            listeScritte = liste?.dati?.liste
            val sua = code?.find { it.utente == utente }
            synchronized(serratura) {
                foresta.richiedi(mio)
                pubblica(Interno(mio, utente, liste?.dati?.liste, liste?.istante, sua?.coda ?: CodaListe(), sua?.nomi.orEmpty()))
            }
        }
    }

    /**
     * Alla fine della sessione. Ciò che non è partito aspetta il rientro di chi l'ha fatto. Bloccante.
     *
     * @param uscito chi ha scelto di uscire: le sue modifiche vanno perse, come gli è stato detto.
     */
    internal fun dimentica(uscito: Utente?): Unit = synchronized(disco) {
        conserva()
        synchronized(serratura) { pubblica(Interno()) }
        // Se adesso non si aprono si toglieranno appena si aprono, anche dopo un riavvio.
        if (uscito != null && !(ritrova() && cambiaCode { filter { it.utente != uscito } })) {
            archivio?.segnaUscito(uscito)
            code = null
        }
    }

    /** Il nucleo non c'è più. Bloccante. @return falso se adesso non si aprono: allora ne può restare qualcuna. */
    internal fun eliminaNucleo(famigliaId: String): Boolean = synchronized(disco) {
        (ritrova() && cambiaCode { filter { it.utente.famigliaId != famigliaId } })
            .also { if (it && code?.isEmpty() == true) archivio?.eliminaChiave() }
    }

    /** Elimina le modifiche di chi non rientra da trenta giorni, e segna da quando manca chi non c'è. Bloccante. */
    internal fun controlla(): Unit = synchronized(disco) { val _ = ritrova() && cambiaCode { this } }

    /** Chi usa l'app sa che qualcosa è andato perso. */
    suspend fun dimenticaPerse() = conDisco {
        archivio?.dimenticaPerse()
        ripubblica()
    }

    /** Se il guasto del telefono non passa, solo una persona può rinunciarci. Prima si prova un'ultima volta. */
    suspend fun eliminaIlleggibili() = conDisco {
        if (ritrova()) return@conDisco
        try {
            archivio?.elimina()
        } catch (_: IOException) {
            return@conDisco
        }
        ritrova()
    }

    private suspend fun <T> conDisco(fai: () -> T): T = withContext(NonCancellable + Dispatchers.IO) { synchronized(disco) { fai() } }

    // Da qui in poi per chi ha [disco].

    /**
     * Il solo che legge le modifiche dal disco: chi le trovasse senza unirle a ciò che si vede, alla prossima scrittura
     * le coprirebbe. Un guasto passeggero non deve durare fino al prossimo avvio. @return falso se dura ancora.
     */
    private fun ritrova(): Boolean {
        if (code != null) return true
        val lette = if (archivio == null) emptyList() else archivio.leggi()
        code = lette
        if (lette != null) {
            guasti = 0
        } else if (guasti++ == 0) {
            guastoDal = orologio.millis()
        }
        synchronized(serratura) {
            val sua = lette?.find { it.utente == interno.utente }?.takeIf { interno.turno?.let { t -> interno.di(t) } == true }
            // Intanto può essersi scoperto che una lista non c'è più.
            pubblica(if (sua == null) interno else interno.copy(coda = sua.coda.copy(scarti = (sua.coda.scarti + interno.coda.scarti).distinct()), nomi = sua.nomi))
        }
        return lette != null
    }

    /** Un guasto di pochi secondi non è un motivo per rinunciare a delle modifiche. */
    private val duraDaTempo get() = code == null && guasti >= GUASTI && orologio.millis() - guastoDal >= GUASTO_LUNGO.toMillis()

    /** @return falso se le modifiche in attesa non sono sul disco. */
    private fun Interno.metti(): Boolean {
        val chi = utente ?: return true
        val sua = CodaDi(chi, coda, coda.attese.map { it.listaId }.toSet().associateWith { nomeDi(it) })
        return cambiaCode { filter { it.utente != chi } + sua }
    }

    private fun conserva() = leggo { this }.metti()

    /** @return falso se il disco è rimasto com'era. */
    private fun cambiaCode(cambia: List<CodaDi>.() -> List<CodaDi>): Boolean {
        val prima = code ?: return false
        val adesso = orologio.millis()
        val dentro = foresta.turno.utente
        val nuove = prima.cambia()
            .filter { it.coda.attese.isNotEmpty() || it.coda.scarti.isNotEmpty() }
            .filter { it.senzaPadroneDal == null || it.senzaPadroneDal >= adesso - Caricamenti.ATTESA_PADRONE.toMillis() }
            .map { it.copy(senzaPadroneDal = if (it.utente == dentro) null else it.senzaPadroneDal ?: adesso) }
        if (nuove == prima) return true
        try {
            archivio?.scrivi(nuove)
        } catch (_: IOException) {
            return false
        }
        code = nuove
        return true
    }

    // Fin qui.

    /** @return l'identificativo della lista nuova. */
    suspend fun crea(mio: Turno, nome: String): String = nuovoUlid(orologio).also { id ->
        accoda(mio, Attesa(listaId = id, tipo = Attesa.Tipo.NOME, nome = nome.inRiga(MASSIMO_NOME), nuova = true))
    }

    suspend fun rinomina(mio: Turno, id: String, nome: String) =
        accoda(mio, Attesa(listaId = id, tipo = Attesa.Tipo.NOME, nome = nome.inRiga(MASSIMO_NOME)))

    suspend fun elimina(mio: Turno, id: String) = accoda(mio, Attesa(listaId = id, tipo = Attesa.Tipo.ELIMINA))

    /** @param lista com'era quando è stata eliminata. */
    suspend fun ripristina(mio: Turno, lista: ListaVista) =
        accoda(mio, Attesa(listaId = lista.id, tipo = Attesa.Tipo.RIPRISTINA, listaCopia = lista))

    suspend fun aggiungi(mio: Turno, listaId: String, testi: List<String>, quantita: String? = null) {
        val puliti = testi.map { it.inRiga(MASSIMO_TESTO) }.filter { it.isNotEmpty() }
        accoda(mio, *puliti.map { voce(listaId, ModificaVoce(nuovoUlid(orologio), testo = it, quantita = quantita?.inRiga(MASSIMO_QUANTITA))).copy(nuova = true) }.toTypedArray())
    }

    /** Solo ciò che è cambiato: il resto può averlo cambiato qualcun altro (F-LIS-07). @param quantita vuota per toglierla. */
    suspend fun modifica(mio: Turno, listaId: String, voceId: String, testo: String? = null, quantita: String? = null, spuntata: Boolean? = null) =
        accoda(mio, voce(listaId, ModificaVoce(voceId, testo?.inRiga(MASSIMO_TESTO), quantita?.inRiga(MASSIMO_QUANTITA), spuntata)))

    suspend fun togli(mio: Turno, listaId: String, voci: List<VoceVista>) =
        accoda(mio, *voci.map { voce(listaId, ModificaVoce(it.id, eliminata = true)) }.toTypedArray())

    /** @param voci com'erano quando sono state tolte. */
    suspend fun rimetti(mio: Turno, listaId: String, voci: List<VoceVista>) =
        // Dall'ultima: tra le spuntate ognuna torna in cima.
        accoda(mio, *voci.reversed().map { voce(listaId, ModificaVoce(it.id, eliminata = false)).copy(voceCopia = it) }.toTypedArray())

    /** Chi usa l'app sa che queste modifiche non sono arrivate. */
    suspend fun letto(mio: Turno, scarto: Scarto) = cambia(mio) { copy(coda = coda.copy(scarti = coda.scarti - scarto)) }

    /** Manda ciò che aspetta, in ordine. @return falso se il server ha chiesto di rimandare: non è un errore, e niente va perso. */
    suspend fun invia(mio: Turno): Boolean = rete.withLock {
        // Dopo un riavvio può non essere noto di chi è la sessione: prima di dire che non c'è niente si chiede.
        if (mio.utente == null && conDisco { ritrova(); code?.isNotEmpty() != false }) foresta.impara(mio)
        pronte(mio)
        svuota(mio)
    }

    private suspend fun pronte(mio: Turno) {
        apri(mio)
        if (leggo { di(mio) }) conDisco { val _ = ritrova() }
    }

    /**
     * Manda ciò che aspetta e rilegge.
     *
     * @param aperta la lista che si sta guardando: si rilegge ogni volta, le altre ogni mezzo minuto.
     * @return come [invia].
     */
    suspend fun allinea(mio: Turno, aperta: String?): Boolean = rete.withLock {
        pronte(mio)
        var nonInviate: ErroreForesta? = null
        val inviate = try {
            svuota(mio)
        } catch (e: ErroreForesta.Rifiutato) {
            nonInviate = e // Un invio che il server non riesce a eseguire non deve nascondere ciò che fanno gli altri.
            false
        }
        val prima = leggo { liste }
        val lista = prima?.find { it.id == aperta }
        if (lista == null || viste != richieste.get() || elencoAlle?.isAfter(orologio.instant() - ELENCO_VECCHIO) != true) {
            leggiElenco(mio, prima, aperta)
        } else {
            leggiUna(mio, lista)
        }
        nonInviate?.let { throw it }
        inviate
    }

    /**
     * F-CHA-05. Un'azione della chat può averne creata, cambiata o tolta una. Le modifiche in attesa restano: si
     * rilegge ciò che ha il server, e ci si rimettono sopra.
     */
    internal fun forseCambiate(mio: Turno) {
        if (foresta.turno !== mio) return
        richieste.incrementAndGet()
        // Se non riesce, le rilegge tutte chi le aprirà.
        if (_cambiamenti.subscriptionCount.value > 0) {
            _cambiamenti.tryEmit(Unit)
        } else {
            val _ = foresta.inDisparte { val _ = allinea(mio, null) }
        }
    }

    private suspend fun leggiElenco(mio: Turno, prima: List<Lista>?, aperta: String?) {
        val chieste = richieste.get()
        var etag: String? = null
        val lette = seDiverso {
            foresta.leggiInSessione(mio) { liste.elencaListe(etagElenco.takeIf { prima != null }).also { etag = it.headers()["ETag"] } }
        }?.liste
        cambia(mio) { copy(liste = lette ?: liste, lettoAlle = orologio.instant()) }
        elencoAlle = orologio.instant()
        viste = chieste
        if (lette == null) return
        etagElenco = etag
        prima.orEmpty().filter { p -> lette.none { it.id == p.id } }.forEach { sparita(mio, it, siGuarda = it.id == aperta) }
    }

    private suspend fun leggiUna(mio: Turno, lista: Lista) {
        val letta = try {
            seDiverso { foresta.leggiInSessione(mio) { liste.leggiLista(lista.id, lista.etag) } }
        } catch (e: ErroreForesta.Rifiutato) {
            if (e.codice != CodiceErrore.non_trovato) throw e
            sparita(mio, lista, siGuarda = true)
            return
        }
        cambia(mio) { copy(liste = if (letta == null) liste else liste.orEmpty().con(letta), lettoAlle = orologio.instant()) }
    }

    /** Eliminata da qualcun altro. Se la stiamo eliminando o ripristinando noi, decide l'esito di quella richiesta. */
    private suspend fun sparita(mio: Turno, lista: Lista, siGuarda: Boolean) {
        val sue = leggo { coda.attese.filter { it.listaId == lista.id } }
        if (sue.any { it.tipo == Attesa.Tipo.ELIMINA || it.tipo == Attesa.Tipo.RIPRISTINA }) return
        if (siGuarda || sue.isNotEmpty()) {
            scarta(mio, lista.id, Scarto.Motivo.LISTA_ELIMINATA, lista.nome)
        } else {
            cambia(mio) { copy(liste = liste?.filter { it.id != lista.id }) }
        }
    }

    /** Per chi ha [rete]. @return come [invia]. */
    private suspend fun svuota(mio: Turno): Boolean {
        var massimo = MASSIMO_GRUPPO
        while (true) {
            foresta.richiedi(mio)
            if (leggo { coda.nonPrimaDi }?.nelFuturo(orologio.millis()) == true) return false
            // Con [disco]: chi sta unendo due modifiche non deve credere ferma quella che parte.
            val gruppo = conDisco {
                synchronized(serratura) { interno.coda.gruppo(massimo, orologio.millis()).also { g -> inVolo = g.map { it.n }.toSet() } }
            }
            if (gruppo.isEmpty()) return stato.value.run { inAttesa == 0 && !bloccate }
            try {
                massimo = mandaORimedia(mio, gruppo)
            } catch (e: ErroreForesta.Rifiutato) {
                massimo = MASSIMO_GRUPPO
                when (e.stato) {
                    // Per esempio `scritture_in_corso`: nulla è stato salvato, e si ripete uguale.
                    503, 429 -> rimanda(mio, e.riprovaDopo ?: CodaListe.PAUSA)
                    408, 502, 504 -> throw e // Non risponde Foresta, ma chi le sta davanti.
                    else -> rinvia(mio, gruppo)
                }
            } catch (_: ErroreForesta.Imprevisto) {
                massimo = MASSIMO_GRUPPO
                rinvia(mio, gruppo)
            } finally {
                synchronized(serratura) { inVolo = emptySet() }
            }
        }
    }

    /** @return quante modifiche al massimo mandare insieme la prossima volta. */
    private suspend fun mandaORimedia(mio: Turno, gruppo: List<Attesa>): Int {
        try {
            manda(mio, gruppo)
        } catch (e: ErroreForesta.Rifiutato) {
            when (e.codice) {
                CodiceErrore.limite_raggiunto -> when {
                    gruppo.first().tipo == Attesa.Tipo.VOCE -> faiPosto(mio, gruppo)
                    leggo { coda.attese.any { it.tipo == Attesa.Tipo.ELIMINA } } -> throw e // Sta per farsi posto.
                    else -> scarta(mio, gruppo.first().listaId, Scarto.Motivo.TROPPE_LISTE)
                }
                CodiceErrore.non_trovato, CodiceErrore.stato_non_compatibile -> verifica(mio, gruppo)
                // Tutte o nessuna: si cerca quella che non va, per non perdere le altre.
                CodiceErrore.dati_non_validi -> if (gruppo.size > 1) return gruppo.size / 2 else scartaVoci(mio, gruppo, Scarto.Motivo.NON_ACCETTATA)
                else -> throw e
            }
        }
        return MASSIMO_GRUPPO
    }

    private suspend fun rimanda(mio: Turno, pausa: Duration) = cambia(mio) {
        copy(coda = coda.copy(nonPrimaDi = orologio.millis() + pausa.coerceIn(CodaListe.PAUSA_MINIMA, CodaListe.PAUSA_MASSIMA).toMillis()))
    }

    /** Il guasto riguarda solo questa lista: le altre non aspettano. */
    private suspend fun rinvia(mio: Turno, gruppo: List<Attesa>, rifiuto: Boolean = false) =
        cambia(mio) { copy(coda = coda.rinvia(gruppo.first().listaId, orologio.millis(), rifiuto)) }

    /** Il server dice che la lista non c'è: ciò che aspetta si perde solo se rileggendola è vero. */
    private suspend fun verifica(mio: Turno, gruppo: List<Attesa>) {
        val id = gruppo.first().listaId
        val attuale = try {
            foresta.leggiInSessione(mio) { liste.leggiLista(id) }
        } catch (e: ErroreForesta.Rifiutato) {
            if (e.codice != CodiceErrore.non_trovato) throw e
            return scarta(mio, id, Scarto.Motivo.LISTA_ELIMINATA)
        }
        cambia(mio) { copy(liste = liste.orEmpty().con(attuale)) }
        val rifiuti = (leggo { coda.rinvii[id]?.rifiuti } ?: 0) + 1
        if (rifiuti < MASSIMO_RIFIUTI) rinvia(mio, gruppo, rifiuto = true) else scartaVoci(mio, gruppo, Scarto.Motivo.NON_ACCETTATA)
    }

    private suspend fun manda(mio: Turno, gruppo: List<Attesa>) {
        val prima = gruppo.first()
        val id = prima.listaId
        val lista = when (prima.tipo) {
            Attesa.Tipo.NOME -> foresta.leggiInSessione(mio) { liste.salvaLista(id, NomeLista(prima.nome.orEmpty())) }
            Attesa.Tipo.VOCE -> foresta.leggiInSessione(mio) { liste.modificaVoci(id, ModificheVoci(gruppo.mapNotNull { it.voce })) }
            Attesa.Tipo.RIPRISTINA -> foresta.leggiInSessione(mio) { liste.ripristinaLista(id) }
            Attesa.Tipo.ELIMINA -> {
                try {
                    foresta.leggiInSessione(mio) { liste.eliminaLista(id) }
                } catch (e: ErroreForesta.Rifiutato) {
                    if (e.codice != CodiceErrore.non_trovato) throw e // Non c'è già più.
                }
                null
            }
        }
        if (prima.tipo != Attesa.Tipo.VOCE) elencoAlle = null
        val arrivate = gruppo.map { it.n }.toSet()
        cambia(mio) {
            copy(
                liste = if (lista == null) liste?.filter { it.id != id } else liste.orEmpty().con(lista),
                coda = coda.arrivate(arrivate),
            )
        }
    }

    /** F-LIS-08. La lista è piena, forse per ciò che hanno aggiunto altri: restano fuori le ultime aggiunte che non ci stanno. */
    private suspend fun faiPosto(mio: Turno, gruppo: List<Attesa>) {
        val id = gruppo.first().listaId
        val attuale = foresta.leggiInSessione(mio) { liste.leggiLista(id) }
        cambia(mio) { copy(liste = liste.orEmpty().con(attuale)) }
        val presenti = attuale.voci.map { it.id }.toSet()
        val aggiunte = gruppo.filter { it.aggiunge && it.voceId !in presenti }.mapNotNull { it.voceId }.distinct().toMutableList()
        if (aggiunte.isEmpty()) return scartaVoci(mio, gruppo, Scarto.Motivo.NON_ACCETTATA)
        val fuori = mutableSetOf<String>()
        do {
            fuori += aggiunte.removeAt(aggiunte.lastIndex)
            val voci = vista(listOf(attuale), gruppo.filter { it.voceId !in fuori }).single().voci.size
        } while (voci > MASSIMO_VOCI && aggiunte.isNotEmpty())
        scartaVoci(mio, leggo { coda.attese.filter { it.listaId == id && it.voceId in fuori } }, Scarto.Motivo.LISTA_PIENA)
    }

    private suspend fun scartaVoci(mio: Turno, perse: List<Attesa>, motivo: Scarto.Motivo) {
        val quali = perse.map { it.n }.toSet()
        cambia(mio) { copy(coda = coda.senza(quali, Scarto(motivo, nomeDi(perse.first().listaId), perse.testi()))) }
    }

    /** La lista non c'è più, o non è mai nata: con lei se ne va tutto ciò che la riguardava. */
    private suspend fun scarta(mio: Turno, listaId: String, motivo: Scarto.Motivo, nome: String? = null) = cambia(mio) {
        val sue = coda.attese.filter { it.listaId == listaId }
        copy(
            liste = liste?.filter { it.id != listaId },
            coda = coda.senza(sue.map { it.n }.toSet(), Scarto(motivo, nomeDi(listaId).ifEmpty { nome.orEmpty() }, sue.testi())),
        )
    }

    private fun Interno.nomeDi(listaId: String) = coda.attese.lastOrNull { it.listaId == listaId && it.tipo == Attesa.Tipo.NOME }?.nome
        ?: liste?.find { it.id == listaId }?.nome
        ?: coda.attese.firstNotNullOfOrNull { a -> a.listaCopia?.takeIf { it.id == listaId } }?.nome
        ?: nomi[listaId].orEmpty()

    /** Lancia [ErroreForesta.CopiaNonScritta] o [ErroreForesta.ListeBloccate], e non cambia nulla, se il telefono non riesce a conservarle. */
    private suspend fun accoda(mio: Turno, vararg nuove: Attesa) =
        fila.withLock { cambia(mio, daConservare = true) { copy(coda = nuove.fold(coda) { c, n -> c.con(n, inVolo) }) } }

    /**
     * Prima si scrive, poi si vede. Lancia [ErroreForesta.SessioneFinita] se intanto è uscito: la modifica di una
     * persona non passa a chi entra dopo.
     *
     * @param daConservare falso per ciò che dice il server: se non si riesce a scriverlo, dopo un riavvio si ripete.
     */
    private suspend fun cambia(mio: Turno, daConservare: Boolean = false, cambia: Interno.() -> Interno) {
        apri(mio)
        conDisco {
            val siAprono = ritrova()
            val dopo = synchronized(serratura) {
                foresta.richiedi(mio)
                if (!interno.di(mio)) throw ErroreForesta.SessioneFinita()
                interno.cambia()
            }
            if (daConservare && !siAprono) throw ErroreForesta.ListeBloccate()
            // Prima la risposta, poi la coda: se l'app si chiude in mezzo, una modifica già arrivata si ripete.
            if (dopo.liste != null && dopo.liste !== listeScritte) {
                copia.scrivi(mio, Copia.LISTE, ListeSalvate.serializer(), ListeSalvate(dopo.liste), dopo.lettoAlle ?: Instant.EPOCH)
                listeScritte = dopo.liste
            }
            if (!dopo.metti() && daConservare) throw ErroreForesta.CopiaNonScritta(IOException())
            synchronized(serratura) { pubblica(dopo) }
        }
    }

    private fun Interno.di(mio: Turno) = turno === mio && utente == mio.utente

    private fun <T> leggo(che: Interno.() -> T): T = synchronized(serratura) { interno.che() }

    /** Con [disco] e [serratura]. */
    private fun pubblica(nuovo: Interno) {
        interno = nuovo
        val viste = vista(nuovo.liste.orEmpty(), nuovo.coda.attese)
        _stato.value = StatoListe(
            viste.takeIf { nuovo.liste != null || it.isNotEmpty() },
            nuovo.lettoAlle,
            nuovo.coda.attese.size,
            nuovo.coda.scarti,
            if (nuovo.utente == null) Mancanti() else Mancanti(persi = archivio?.perse == true, illeggibili = duraDaTempo),
            bloccate = nuovo.utente != null && code == null,
        )
    }

    private fun ripubblica() = synchronized(serratura) { pubblica(interno) }

    companion object {
        /** F-LIS-08 [A], come sul server. */
        const val MASSIMO_LISTE = 30
        const val MASSIMO_VOCI = 300

        // Dal contratto.
        const val MASSIMO_NOME = 60
        const val MASSIMO_TESTO = 200
        const val MASSIMO_QUANTITA = 40
        private const val MASSIMO_GRUPPO = 300

        /** Quante volte si crede al server che rifiuta una modifica a una lista che c'è: poi la si scarta, e lo si dice. */
        private const val MASSIMO_RIFIUTI = 5

        /** [A] Dopo quanti tentativi, e in quanto tempo, si permette di rinunciare alle modifiche che non si aprono. */
        private const val GUASTI = 5
        private val GUASTO_LUNGO: Duration = Duration.ofMinutes(2)
        private val ELENCO_VECCHIO: Duration = Duration.ofSeconds(30)
    }
}

@Serializable
internal class ListeSalvate(val liste: List<Lista>)

private fun voce(listaId: String, voce: ModificaVoce) = Attesa(listaId = listaId, tipo = Attesa.Tipo.VOCE, voce = voce)

/** Come lo terrà il server, su una riga sola. */
private fun String.inRiga(massimo: Int): String = ripulita(replace('\n', ' ')).tagliato(massimo).trim()

/** Senza spezzare un'emoji. */
private fun String.tagliato(massimo: Int) = if (length <= massimo) this else take(if (this[massimo - 1].isHighSurrogate()) massimo - 1 else massimo)

private fun List<Lista>.con(lista: Lista) = if (any { it.id == lista.id }) map { if (it.id == lista.id) lista else it } else this + lista

/** @return nullo se nulla è cambiato (304). */
private suspend fun <T : Any> seDiverso(leggi: suspend () -> T): T? = try {
    leggi()
} catch (e: ErroreForesta.Rifiutato) {
    if (e.stato == 304) null else throw e
}
