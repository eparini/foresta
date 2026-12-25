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

    private val disco = Any()
    private var listeScritte: List<Lista>? = null
    private var codaScritta: CodaListe? = null

    private val _stato = MutableStateFlow(StatoListe())
    val stato: StateFlow<StatoListe> = _stato.asStateFlow()

    /** Ritrova ciò che era rimasto sul telefono. Senza sapere chi è dentro non fa nulla. */
    suspend fun apri(mio: Turno) {
        if (synchronized(serratura) { interno.di(mio) } || mio.utente == null) return
        withContext(Dispatchers.IO) {
            synchronized(disco) {
                if (synchronized(serratura) { interno.di(mio) }) return@withContext
                val liste = copia.leggi(mio, Copia.LISTE, ListeSalvate.serializer())
                val coda = copia.leggi(mio, Copia.CODA_LISTE, CodaListe.serializer())
                listeScritte = liste?.dati?.liste
                codaScritta = coda?.dati
                synchronized(serratura) {
                    foresta.richiedi(mio)
                    pubblica(Interno(mio, mio.utente, liste?.dati?.liste, liste?.istante, coda?.dati ?: CodaListe()))
                }
            }
        }
    }

    /** Alla fine della sessione. Dal disco le toglie [Copia]. */
    internal fun dimentica() = synchronized(serratura) { pubblica(Interno()) }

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

    /** Manda ciò che aspetta, in ordine. Finisce quando non aspetta più nulla, o con un errore. */
    suspend fun invia(mio: Turno): Unit = rete.withLock {
        apri(mio)
        svuota(mio)
    }

    /**
     * Manda ciò che aspetta e rilegge.
     *
     * @param aperta la lista che si sta guardando: si rilegge ogni volta, le altre ogni mezzo minuto.
     */
    suspend fun allinea(mio: Turno, aperta: String?): Unit = rete.withLock {
        apri(mio)
        val nonInviate = try {
            svuota(mio)
            null
        } catch (e: ErroreForesta.Rifiutato) {
            e // Un invio che il server non riesce a eseguire non deve nascondere ciò che fanno gli altri.
        }
        val prima = leggo { liste }
        val lista = prima?.find { it.id == aperta }
        if (lista == null || elencoAlle?.isAfter(orologio.instant() - ELENCO_VECCHIO) != true) {
            leggiElenco(mio, prima, aperta)
        } else {
            leggiUna(mio, lista)
        }
        nonInviate?.let { throw it }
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

    /** Per chi ha [rete]. */
    private suspend fun svuota(mio: Turno) {
        var massimo = MASSIMO_GRUPPO
        while (true) {
            foresta.richiedi(mio)
            val gruppo = synchronized(serratura) { interno.coda.gruppo(massimo).also { g -> inVolo = g.map { it.n }.toSet() } }
            if (gruppo.isEmpty()) return
            try {
                manda(mio, gruppo)
                massimo = MASSIMO_GRUPPO
            } catch (e: ErroreForesta.Rifiutato) {
                val listaId = gruppo.first().listaId
                when (e.codice) {
                    CodiceErrore.limite_raggiunto ->
                        if (gruppo.first().tipo == Attesa.Tipo.VOCE) faiPosto(mio, gruppo) else scarta(mio, listaId, Scarto.Motivo.TROPPE_LISTE)
                    CodiceErrore.non_trovato, CodiceErrore.stato_non_compatibile -> scarta(mio, listaId, Scarto.Motivo.LISTA_ELIMINATA)
                    // Tutte o nessuna: si cerca quella che non va, per non perdere le altre.
                    CodiceErrore.dati_non_validi ->
                        if (gruppo.size > 1) massimo = gruppo.size / 2 else { scartaVoci(mio, gruppo, Scarto.Motivo.NON_ACCETTATA); massimo = MASSIMO_GRUPPO }
                    else -> throw e
                }
            } finally {
                synchronized(serratura) { inVolo = emptySet() }
            }
        }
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
                coda = coda.copy(attese = coda.attese.filter { it.n !in arrivate }),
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
        ?: coda.attese.firstNotNullOfOrNull { a -> a.listaCopia?.takeIf { it.id == listaId } }?.nome.orEmpty()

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
        if (ora.coda !== codaScritta) {
            copia.scrivi(mio, Copia.CODA_LISTE, CodaListe.serializer(), ora.coda, alle)
            codaScritta = ora.coda
        }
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
