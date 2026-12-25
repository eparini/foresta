package app.foresta.dati

import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Lista
import app.foresta.contratto.models.ModificaVoce
import app.foresta.contratto.models.ModificheVoci
import app.foresta.contratto.models.NomeLista
import java.time.Clock
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
 */
data class StatoListe(
    val liste: List<ListaVista>? = null,
    val lettoAlle: Instant? = null,
    val inAttesa: Int = 0,
    val scarti: List<Scarto> = emptyList(),
)

/**
 * Liste condivise, che funzionano anche senza rete (F-LIS-01…08). Ogni modifica si vede subito, resta sul
 * telefono finché il server non la conferma e parte nell'ordine in cui è stata fatta. Ripeterla è sicuro.
 *
 * Con il server si parla una cosa alla volta: una lettura cominciata prima di un invio non può coprirne l'esito.
 */
class Liste internal constructor(private val foresta: Foresta, private val copia: Copia, private val orologio: Clock) {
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

    /** Protegge [interno] e [inVolo]. Non aspetta mai né la rete né il disco. */
    private val serratura = Any()
    private var interno = Interno()

    /** Le modifiche che il server può avere già ricevuto: a queste non se ne uniscono altre. */
    private var inVolo = emptySet<Long>()

    /** Solo per chi ha [rete]: la versione dell'ultimo elenco, e quando si è letto. Nulli se va riletto. */
    private var etagElenco: String? = null
    private var elencoAlle: Instant? = null

    /** Si prende prima di [serratura], mai dopo. */
    private val disco = Any()

    // Solo per chi ha [disco].
    private var listeScritte: List<Lista>? = null
    private var codaScritta: CodaListe? = null
    private var code: List<CodaDi>? = null

    private val _stato = MutableStateFlow(StatoListe())
    val stato: StateFlow<StatoListe> = _stato.asStateFlow()

    /** Ritrova ciò che era rimasto sul telefono. Senza sapere chi è dentro non fa nulla. */
    suspend fun apri(mio: Turno) {
        if (synchronized(serratura) { interno.di(mio) } || mio.utente == null) return
        withContext(Dispatchers.IO) {
            synchronized(disco) {
                if (synchronized(serratura) { interno.di(mio) }) return@withContext
                metti() // La stessa persona, ma in un'altra famiglia.
                val utente = mio.utente ?: return@withContext
                val liste = copia.leggi(mio, Copia.LISTE, ListeSalvate.serializer())
                foresta.richiedi(mio)
                controlla()
                val sua = lette().find { it.utente == utente }
                listeScritte = liste?.dati?.liste
                codaScritta = sua?.coda
                synchronized(serratura) {
                    foresta.richiedi(mio)
                    pubblica(Interno(mio, utente, liste?.dati?.liste, liste?.istante, sua?.coda ?: CodaListe(), sua?.nomi.orEmpty()))
                }
            }
        }
    }

    /**
     * Alla fine della sessione. Ciò che non è partito aspetta il rientro di chi l'ha fatto. Bloccante.
     *
     * @param uscito chi ha scelto di uscire: le sue modifiche vanno perse, come gli è stato detto.
     */
    internal fun dimentica(uscito: Utente?): Unit = synchronized(disco) {
        metti()
        synchronized(serratura) { pubblica(Interno()) }
        if (uscito != null) cambiaCode { filter { it.utente != uscito } }
    }

    /** Elimina le modifiche di chi non rientra da trenta giorni, e segna da quando manca chi non c'è. Bloccante. */
    internal fun controlla(): Unit = synchronized(disco) { cambiaCode { this } }

    /** Per chi ha [disco]: scrive la coda di chi c'è, o c'era fino a un momento fa. */
    private fun metti() {
        val ora = leggo { this }
        val utente = ora.utente ?: return
        val liste = ora.coda.attese.map { it.listaId }.toSet()
        val sua = CodaDi(utente, ora.coda, liste.associateWith { ora.nomeDi(it) })
        cambiaCode { filter { it.utente != utente } + sua }
        codaScritta = ora.coda
    }

    /** Per chi ha [disco]. */
    private fun lette() = code ?: copia.leggiDiTutti(Copia.CODA_LISTE, CodeSalvate.serializer())?.code.orEmpty().also { code = it }

    /** Per chi ha [disco]. */
    private fun cambiaCode(cambia: List<CodaDi>.() -> List<CodaDi>) {
        val adesso = orologio.millis()
        val dentro = foresta.turno.utente
        val nuove = lette().cambia()
            .filter { it.coda.attese.isNotEmpty() || it.coda.scarti.isNotEmpty() }
            .filter { it.senzaPadroneDal == null || it.senzaPadroneDal >= adesso - Caricamenti.ATTESA_PADRONE.toMillis() }
            .map { it.copy(senzaPadroneDal = if (it.utente == dentro) null else it.senzaPadroneDal ?: adesso) }
        if (nuove == code) return
        code = nuove
        copia.scriviDiTutti(Copia.CODA_LISTE, CodeSalvate.serializer(), CodeSalvate(nuove).takeIf { nuove.isNotEmpty() })
    }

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

    suspend fun aggiungi(mio: Turno, listaId: String, testi: List<String>) {
        val puliti = testi.map { it.inRiga(MASSIMO_TESTO) }.filter { it.isNotEmpty() }
        accoda(mio, *puliti.map { voce(listaId, ModificaVoce(nuovoUlid(orologio), testo = it)).copy(nuova = true) }.toTypedArray())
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
        apri(mio)
        svuota(mio)
    }

    /**
     * Manda ciò che aspetta e rilegge.
     *
     * @param aperta la lista che si sta guardando: si rilegge ogni volta, le altre ogni mezzo minuto.
     * @return come [invia].
     */
    suspend fun allinea(mio: Turno, aperta: String?): Boolean = rete.withLock {
        apri(mio)
        var nonInviate: ErroreForesta? = null
        val inviate = try {
            svuota(mio)
        } catch (e: ErroreForesta.Rifiutato) {
            nonInviate = e // Un invio che il server non riesce a eseguire non deve nascondere ciò che fanno gli altri.
            false
        }
        val prima = leggo { liste }
        val lista = prima?.find { it.id == aperta }
        if (lista == null || elencoAlle?.isAfter(orologio.instant() - ELENCO_VECCHIO) != true) {
            leggiElenco(mio, prima, aperta)
        } else {
            leggiUna(mio, lista)
        }
        nonInviate?.let { throw it }
        inviate
    }

    private suspend fun leggiElenco(mio: Turno, prima: List<Lista>?, aperta: String?) {
        var etag: String? = null
        val lette = seDiverso {
            foresta.leggiInSessione(mio) { liste.elencaListe(etagElenco.takeIf { prima != null }).also { etag = it.headers()["ETag"] } }
        }?.liste
        cambia(mio) { copy(liste = lette ?: liste, lettoAlle = orologio.instant()) }
        elencoAlle = orologio.instant()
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
            if (rimandate()) return false
            val gruppo = synchronized(serratura) { interno.coda.gruppo(massimo).also { g -> inVolo = g.map { it.n }.toSet() } }
            if (gruppo.isEmpty()) return true
            try {
                massimo = mandaORimedia(mio, gruppo)
            } catch (e: ErroreForesta.Rifiutato) {
                if (e.stato != 503) throw e
                rimanda(mio, e.riprovaDopo ?: PAUSA) // Per esempio `scritture_in_corso`: nulla è stato salvato, e si ripete uguale.
                return false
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
                CodiceErrore.limite_raggiunto ->
                    if (gruppo.first().tipo == Attesa.Tipo.VOCE) faiPosto(mio, gruppo) else scarta(mio, gruppo.first().listaId, Scarto.Motivo.TROPPE_LISTE)
                CodiceErrore.non_trovato, CodiceErrore.stato_non_compatibile -> verifica(mio, gruppo)
                // Tutte o nessuna: si cerca quella che non va, per non perdere le altre.
                CodiceErrore.dati_non_validi -> if (gruppo.size > 1) return gruppo.size / 2 else scartaVoci(mio, gruppo, Scarto.Motivo.NON_ACCETTATA)
                else -> throw e
            }
        }
        return MASSIMO_GRUPPO
    }

    /** Se il server ha chiesto di aspettare, e non è ancora ora. Un'attesa impossibile viene da un orologio spostato. */
    private fun rimandate(): Boolean {
        val manca = (leggo { coda.nonPrimaDi } ?: return false) - orologio.millis()
        return manca in 1..PAUSA_MASSIMA.toMillis()
    }

    private suspend fun rimanda(mio: Turno, pausa: Duration, rifiuti: Int = leggo { coda.rifiuti }) =
        cambia(mio) { copy(coda = coda.copy(nonPrimaDi = orologio.millis() + pausa.coerceIn(PAUSA_MINIMA, PAUSA_MASSIMA).toMillis(), rifiuti = rifiuti)) }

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
        val rifiuti = leggo { coda.rifiuti } + 1
        if (rifiuti < MASSIMO_RIFIUTI) rimanda(mio, PAUSA.multipliedBy(rifiuti.toLong()), rifiuti) else scartaVoci(mio, gruppo, Scarto.Motivo.NON_ACCETTATA)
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

    private suspend fun accoda(mio: Turno, vararg nuove: Attesa) = cambia(mio) { copy(coda = nuove.fold(coda) { c, n -> c.con(n, inVolo) }) }

    /** Lancia [ErroreForesta.SessioneFinita] se intanto è uscito: la modifica di una persona non passa a chi entra dopo. */
    private suspend fun cambia(mio: Turno, cambia: Interno.() -> Interno) {
        apri(mio)
        synchronized(serratura) {
            foresta.richiedi(mio)
            if (!interno.di(mio)) throw ErroreForesta.SessioneFinita()
            pubblica(interno.cambia())
        }
        withContext(NonCancellable + Dispatchers.IO) { salva() }
    }

    /** Scrive l'ultima versione, non quella di chi chiama: così l'ordine delle scritture non conta. */
    private fun salva(): Unit = synchronized(disco) {
        val ora = leggo { this }
        val mio = ora.turno?.takeIf { ora.di(it) } ?: return
        val alle = ora.lettoAlle ?: Instant.EPOCH
        // Prima la risposta, poi la coda: se l'app si chiude in mezzo, una modifica già arrivata si ripete.
        if (ora.liste != null && ora.liste !== listeScritte) {
            copia.scrivi(mio, Copia.LISTE, ListeSalvate.serializer(), ListeSalvate(ora.liste), alle)
            listeScritte = ora.liste
        }
        if (ora.coda !== codaScritta) metti()
    }

    private fun Interno.di(mio: Turno) = turno === mio && utente == mio.utente

    private fun <T> leggo(che: Interno.() -> T): T = synchronized(serratura) { interno.che() }

    private fun pubblica(nuovo: Interno) {
        interno = nuovo
        val viste = vista(nuovo.liste.orEmpty(), nuovo.coda.attese)
        _stato.value = StatoListe(viste.takeIf { nuovo.liste != null || it.isNotEmpty() }, nuovo.lettoAlle, nuovo.coda.attese.size, nuovo.coda.scarti)
    }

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

        /** Prima di ripetere, se il server non dice quanto aspettare. */
        private val PAUSA: Duration = Duration.ofSeconds(5)
        private val PAUSA_MINIMA: Duration = Duration.ofSeconds(1)
        private val PAUSA_MASSIMA: Duration = Duration.ofHours(1)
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
