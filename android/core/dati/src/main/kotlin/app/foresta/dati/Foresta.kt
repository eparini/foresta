package app.foresta.dati

import app.foresta.contratto.apis.AccessoApi
import app.foresta.contratto.apis.ServizioApi
import app.foresta.contratto.models.Area
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Conteggi
import app.foresta.contratto.models.EliminazioneFamiglia
import app.foresta.contratto.models.Famiglia
import app.foresta.contratto.models.Invito
import app.foresta.contratto.models.Io
import app.foresta.contratto.models.Membro
import app.foresta.contratto.models.ModificaArea
import app.foresta.contratto.models.ModificaMembro
import app.foresta.contratto.models.NuovaArea
import app.foresta.contratto.models.NuovaFamiglia
import app.foresta.contratto.models.NuovoInvito
import app.foresta.contratto.models.NuovoMembro
import app.foresta.contratto.models.OrdineAree
import app.foresta.contratto.models.RefreshToken
import app.foresta.contratto.models.Ruolo
import java.io.File
import java.io.IOException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.KSerializer
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.create

/** @property conteggi assenti se l'API non li dà: chi li mostra ne fa a meno. */
data class Dati(val io: Io, val famiglia: Famiglia?, val conteggi: Conteggi?, val lettiAlle: Instant) {
    val amministratore get() = io.ruolo == Ruolo.amministratore
    val mioMembro get() = famiglia?.membri?.find { it.id == io.membroId }

    /** F-NUC-09: a questa persona non si può togliere il ruolo né l'appartenenza. */
    fun unicoAmministratore(membroId: String) =
        famiglia?.membri?.filter { it.ruolo == Ruolo.amministratore }?.singleOrNull()?.id == membroId

    fun invitoDi(membroId: String) = famiglia?.inviti?.find { it.membroId == membroId }
}

/** [errore] riguarda l'ultima lettura: con [dati] presenti sono quelli di prima. */
data class Lettura(val dati: Dati? = null, val inCorso: Boolean = false, val errore: ErroreForesta? = null)

/**
 * Accesso ai dati di Foresta: sessione, profilo, nucleo. Tiene una copia in memoria di ciò che ha
 * letto. Ogni funzione che fallisce lancia [ErroreForesta].
 *
 * @param copia dove resta ciò che serve ad aprire l'app senza rete (F-HOM-04). Nullo se non deve restare.
 * @param eliminati la cartella dove si segna quali nuclei cancellare (F-ESP-02). Nullo se vale solo in memoria.
 * @param modificheListe dove aspettano le modifiche alle liste (F-LIS-05). Nullo se non devono restare.
 * @param pausa fra due controlli di una risposta della chat: le prove non aspettano davvero.
 */
class Foresta(
    private val indirizzo: String,
    deposito: DepositoToken,
    private val orologio: Clock = Clock.systemUTC(),
    client: OkHttpClient = OkHttpClient(),
    pausa: suspend (Long) -> Unit = { delay(it) },
    copia: DepositoBozze? = null,
    modificheListe: ArchivioListe? = null,
    eliminati: File? = null,
) {
    private val eliminati = NucleiEliminati(eliminati)
    private val _lettura = MutableStateFlow(Lettura())
    val lettura: StateFlow<Lettura> = _lettura.asStateFlow()

    // Il server può impiegare 10 secondi ad avviarsi (SPEC 12).
    internal val client = client.newBuilder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val formato = FormatoJson.asConverterFactory("application/json".toMediaType())
    private fun retrofit(client: Call.Factory) =
        Retrofit.Builder().baseUrl(indirizzo).callFactory(client).addConverterFactory(formato).build()

    private val copia = Copia(copia, orologio) { turno }
    private val sessione = GestoreSessione(this.client, ::retrofit, deposito, this.eliminati) { uscito ->
        _lettura.value = Lettura()
        dimenticaCopia(uscito)
    }

    /** Quello di adesso: da prendere al momento del tocco e passare a ciò che si chiede. */
    val turno: Turno get() = sessione.corrente

    /** Ciò che nessuno aspetta: riletture dopo una modifica e sessioni da chiudere sul server dopo l'uscita. */
    private val ambito = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val contenuti = Contenuti(this, client)
    val conversazioni = Conversazioni(this, pausa)
    val giornata = Giornata(this, this.copia, orologio)
    val avvisi = Avvisi(this)
    val voci = Voci(this)
    val liste = Liste(this, this.copia, modificheListe, orologio)

    val esportazioni = Esportazioni(this, this.copia, client, orologio)

    private val servizio: ServizioApi = retrofit(this.client).create()

    /** Vero se il server c'è e risponde, qualunque sia la sessione. */
    internal suspend fun risponde(): Boolean = try {
        esito { servizio.verificaSalute() }
        true
    } catch (_: ErroreForesta) {
        false
    }

    val statoSessione: StateFlow<StatoSessione> get() = sessione.stato

    /** Chi è dentro, e in quale nucleo. Resta noto anche senza rete e dopo un riavvio. */
    val utente: StateFlow<Utente?> get() = sessione.utente

    private val _uscite = MutableSharedFlow<String>(extraBufferCapacity = 64)

    private val _ritorni = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** La rete mancava ed è tornata: chi mostra qualcosa rilegge, anche se nessuna lettura era fallita. */
    val ritorni: SharedFlow<Unit> = _ritorni.asSharedFlow()

    /** Lo dice chi ascolta il telefono. */
    fun reteTornata() {
        val _ = _ritorni.tryEmit(Unit)
    }

    /** L'`utenteId` di chi ha scelto di uscire, da qualunque schermata. Non quando la sessione scade da sola. */
    val uscite: SharedFlow<String> = _uscite.asSharedFlow()

    /** Dopo, [lettura] ha già ciò che si era letto l'ultima volta. */
    suspend fun avvia() = withContext(Dispatchers.IO) {
        sessione.leggiDeposito()
        val mio = turno
        if (statoSessione.value is StatoSessione.Assente) {
            copia.cancella()
            liste.controlla()
        }
        if (mio.utente == null || lettura.value.dati != null) return@withContext
        val salvata = copia.leggi(mio, Copia.CASA, CasaSalvata.serializer()) ?: return@withContext
        val dati = salvata.dati.run { Dati(io, famiglia, conteggi, salvata.istante) }
        pubblica(mio) { if (this.dati == null) copy(dati = dati) else this }
    }

    suspend fun accedi(idToken: String) = withContext(Dispatchers.IO) { sessione.accedi(idToken) }

    /** Immediato: la sessione sul server si chiude dopo e, senza rete, scadrà da sola. Se [mio] è già finito non fa nulla. */
    suspend fun esci(mio: Turno) {
        val chiuso = chiudi(mio) ?: return
        ambito.launch {
            try {
                sessione.congeda(chiuso) { accesso, refresh -> con(accesso).esci(RefreshToken(refresh)).code() }
            } catch (_: IOException) {
                // Vedi sopra.
            } catch (_: IllegalArgumentException) {
                // Risposta illeggibile: come senza rete.
            }
        }
    }

    /** Per scelta di chi è dentro. */
    private suspend fun chiudi(mio: Turno): Turno? {
        val chi = mio.utente?.utenteId ?: lettura.value.dati?.io?.utenteId // Dopo, non si sa più.
        return withContext(NonCancellable + Dispatchers.IO) {
            sessione.chiudi(scaduta = false, mio)?.also { if (chi != null) _uscite.tryEmit(chi) }
        }
    }

    /** Il client di una sessione già chiusa. */
    private fun con(accesso: String): AccessoApi = retrofit(
        client.newBuilder().addInterceptor {
            it.proceed(it.request().newBuilder().header("Authorization", "Bearer $accesso").build())
        }.build(),
    ).create()

    /**
     * L'esito, anche negativo, è in [lettura].
     *
     * @param seVecchi non rilegge ciò che è stato letto da meno di mezzo minuto.
     */
    suspend fun aggiorna(seVecchi: Boolean = false) {
        val attuale = _lettura.value
        val recenti = attuale.errore == null &&
            attuale.dati?.lettiAlle?.isAfter(orologio.instant() - Duration.ofSeconds(30)) == true
        if (seVecchi && recenti) return
        try {
            rileggi(turno, conConteggi = true)
        } catch (_: ErroreForesta) {
            // Già in `lettura`.
        }
    }

    suspend fun creaFamiglia(mio: Turno, chiave: String, corpo: NuovaFamiglia) = aTurno(mio) {
        crea(mio) { famiglie.creaFamiglia(chiave, corpo) }
        rileggiNelTurno(mio, conConteggi = true) // Serve il proprio profilo aggiornato. Se manca la rete, ripetere con la stessa chiave è sicuro.
    }

    suspend fun accettaInvito(mio: Turno, id: String) = aTurno(mio) {
        chiamaERileggi(mio) { inviti.accettaInvito(id) }
        rileggiNelTurno(mio, conConteggi = true)
    }

    suspend fun rifiutaInvito(mio: Turno, id: String) = aTurno(mio) {
        chiamaERileggi(mio) { inviti.rifiutaInvito(id) }
        rileggiNelTurno(mio)
    }

    suspend fun creaMembro(mio: Turno, chiave: String, corpo: NuovoMembro): Membro = cambia(mio) {
        crea(mio) { famiglie.creaMembro(chiave, corpo) }
            .also { applica(mio) { copy(membri = membri.con(it, Membro::id)) } }
    }

    /** @param etag della versione da cui è partito chi modifica. Vale anche se dopo sono cambiate solo cose sue. */
    suspend fun modificaMembro(mio: Turno, id: String, etag: String, corpo: ModificaMembro): Membro = cambia(mio) {
        val attuale = mio.etagAttuale(id, etag)
        chiamaERileggi(mio) { famiglie.modificaMembro(id, attuale, corpo) }
            .also { applica(mio, mia = Versione(id, attuale)) { copy(membri = membri.con(it, Membro::id)) } }
    }

    /** Chi rimuove sé stesso esce anche dall'app: il server ha già revocato la sessione. */
    suspend fun rimuoviMembro(mio: Turno, id: String) {
        if (id == lettura.value.dati?.io?.membroId) {
            rimuoviSeStesso(mio, id)
        } else {
            cambia(mio) {
                chiamaERileggi(mio) { famiglie.rimuoviMembro(id) }
                applica(mio) {
                    copy(membri = membri.filter { it.id != id }, inviti = inviti.filter { it.membroId != id })
                }
            }
        }
    }

    private suspend fun rimuoviSeStesso(mio: Turno, id: String) = aTurno(mio) {
        chiamaERileggi(mio) { famiglie.rimuoviMembro(id) }
        // La risposta può arrivare quando è già entrato qualcun altro: la sua sessione non si tocca.
        chiudi(mio) ?: throw ErroreForesta.SessioneFinita()
    }

    /**
     * F-ESP-02. Non si annulla. Se riesce, o se era già successo, la sessione è finita e [daCancellare] dice che
     * cosa resta sul telefono.
     */
    suspend fun eliminaFamiglia(mio: Turno, nomeConferma: String): Unit = aTurno(mio) {
        try {
            crea(mio) { famiglie.eliminaFamiglia(EliminazioneFamiglia(nomeConferma)) }
        } catch (e: ErroreForesta.SessioneFinita) {
            // Con la prima risposta persa, ripetere dà `famiglia_eliminata`.
            if (mio.eliminato) return@aTurno
            throw e
        }
        withContext(NonCancellable + Dispatchers.IO) { val _ = sessione.chiudi(scaduta = false, mio, eliminato = true) }
    }

    /** I nuclei di cui cancellare tutto ciò che è rimasto qui. Resta anche dopo un riavvio, finché non si è finito. */
    val daCancellare: StateFlow<List<NucleoEliminato>> get() = eliminati.restano

    /**
     * Le modifiche alle liste e le copie lette. Si può ripetere.
     *
     * @param altro il resto: vero se non è rimasto nulla.
     */
    suspend fun cancella(nucleo: NucleoEliminato, altro: suspend () -> Boolean) {
        val restoFatto = altro()
        withContext(Dispatchers.IO) {
            if (turno.refresh == null) {
                copia.cancella()
                copia.eliminaChiave()
            }
            if (liste.eliminaNucleo(nucleo.famigliaId) && restoFatto) eliminati.finito(nucleo.famigliaId)
        }
    }

    suspend fun creaInvito(mio: Turno, chiave: String, corpo: NuovoInvito): Invito = cambia(mio) {
        crea(mio) { inviti.creaInvito(chiave, corpo) }
            .also { applica(mio) { copy(inviti = inviti.con(it, Invito::id)) } }
    }

    suspend fun revocaInvito(mio: Turno, id: String): Unit = cambia(mio) {
        chiamaERileggi(mio) { inviti.revocaInvito(id) }
        applica(mio) { copy(inviti = inviti.filter { it.id != id }) }
    }

    suspend fun creaArea(mio: Turno, chiave: String, corpo: NuovaArea): Area = cambia(mio) {
        crea(mio) { aree.creaArea(chiave, corpo) }
            .also { applica(mio) { copy(aree = aree.con(it, Area::id)) } }
    }

    /** @param etag come in [modificaMembro]. */
    suspend fun modificaArea(mio: Turno, id: String, etag: String, corpo: ModificaArea): Area = cambia(mio) {
        val attuale = mio.etagAttuale(id, etag)
        chiamaERileggi(mio) { aree.modificaArea(id, attuale, corpo) }
            .also { applica(mio, mia = Versione(id, attuale)) { copy(aree = aree.con(it, Area::id)) } }
    }

    /**
     * @param ordine dalle aree com'è il nucleo quando tocca a questa modifica, agli id di tutte quelle
     * attive nell'ordine voluto: così due spostamenti di fila si sommano.
     */
    suspend fun ordinaAree(mio: Turno, ordine: (List<Area>) -> List<String>): List<Area> = cambia(mio) {
        val ids = ordine(_lettura.value.dati?.famiglia?.aree.orEmpty())
        chiamaERileggi(mio) { aree.ordinaAree(OrdineAree(ids.toSet())) }.also { applica(mio) { copy(aree = it) } }
    }

    /**
     * Chi modifica applica la risposta alla copia locale. Poi si rilegge, senza farlo aspettare: una
     * modifica può cambiare anche altre risorse, e i loro etag.
     */
    internal suspend fun <T> cambia(mio: Turno, conConteggi: Boolean = false, modifica: suspend () -> T): T =
        aTurno(mio, modifica).also { rileggiDopo(mio, conConteggi) }

    /** Una risposta che arriva dopo la fine della sessione non è di chi è entrato dopo. */
    internal suspend fun <T> leggiInSessione(mio: Turno, chiamata: suspend Api.() -> Response<T>): T {
        currentCoroutineContext()[DallaCopia]?.let { throw it.motivo } // Questa risposta non si conserva.
        return try {
            mio.chiama(chiamata).also { richiedi(mio) }
        } catch (e: ErroreForesta) {
            richiedi(mio)
            throw e
        }
    }

    /** Come [leggiInSessione], e la risposta resta sul telefono per [dallaCopia], se è [conservabile]. */
    internal suspend fun <T> leggiEConserva(
        mio: Turno,
        risposta: Risposta,
        tipo: KSerializer<T>,
        conservabile: (T) -> Boolean = { true },
        chiamata: suspend Api.() -> Response<T>,
    ): T {
        val dallaCopia = currentCoroutineContext()[DallaCopia]
        if (dallaCopia != null) {
            val salvata = withContext(Dispatchers.IO) { copia.leggi(mio, risposta, tipo) } ?: throw dallaCopia.motivo
            richiedi(mio)
            dallaCopia.usata(salvata.istante)
            return salvata.dati
        }
        val chiesta = orologio.instant()
        val versione = mio.versione
        val letta = try {
            leggiInSessione(mio, chiamata)
        } catch (e: ErroreForesta.Rifiutato) {
            if (e.codice == CodiceErrore.non_trovato) withContext(Dispatchers.IO) { copia.togli(mio, risposta) }
            throw e
        }
        withContext(Dispatchers.IO) {
            if (!conservabile(letta)) {
                copia.togli(mio, risposta)
            } else if (mio.versione == versione) { // Altrimenti può essere di prima di una modifica.
                copia.scrivi(mio, risposta, tipo, letta, chiesta)
            }
        }
        return letta
    }

    /**
     * Ripete [leggi] con le risposte rimaste sul telefono. Nullo se ne manca una, o se il server ha risposto che quei
     * dati non si possono vedere.
     *
     * @param motivo perché il server non li ha dati.
     */
    suspend fun <T : Any> dallaCopia(motivo: ErroreForesta, leggi: suspend () -> T): Ricordato<T>? {
        val rifiutati = motivo is ErroreForesta.SessioneFinita ||
            motivo is ErroreForesta.Rifiutato && motivo.stato < 500 && motivo.stato != 429
        if (rifiutati) return null
        val copie = DallaCopia(motivo)
        return try {
            val dati = withContext(copie) { leggi() }
            copie.alle?.let { Ricordato(dati, it) }
        } catch (_: ErroreForesta) {
            null
        }
    }

    /**
     * Dopo una modifica: le risposte chieste prima mostrerebbero ciò che non c'è più. Chi chiama aspetta che siano
     * sparite, così non tornano nemmeno se l'app si chiude subito dopo; ma non più di [ATTESA_PULIZIA].
     */
    internal suspend fun dimentica(mio: Turno, ids: Set<String>, vararg tutte: Risposta.Tipo, briefing: Boolean = false) {
        val adesso = orologio.instant()
        val pulizia = inDisparte { copia.dimentica(mio, adesso, ids, tutte.toSet(), briefing) }
        withContext(Dispatchers.IO) { val _ = withTimeoutOrNull(ATTESA_PULIZIA) { pulizia.join() } }
    }

    /** Se intanto la sessione è finita, l'operazione non passa a quella di chi è entrato dopo. */
    internal suspend fun <T> aTurno(mio: Turno, operazione: suspend () -> T): T = mio.modifiche.withLock {
        richiedi(mio)
        try {
            operazione()
        } finally {
            mio.versione++
        }
    }

    /** Lancia [ErroreForesta.SessioneFinita] se il turno non è più quello di adesso. */
    fun richiedi(mio: Turno) {
        if (turno !== mio) throw ErroreForesta.SessioneFinita()
    }

    private fun pubblica(mio: Turno, cambia: Lettura.() -> Lettura) =
        _lettura.update { if (turno === mio) it.cambia() else it }

    private fun applica(mio: Turno, mia: Versione? = null, cambia: Famiglia.() -> Famiglia) {
        val prima = _lettura.value.dati?.famiglia ?: return
        val dopo = prima.cambia()
        mio.confronta(prima, dopo, mia)
        pubblica(mio) { copy(dati = dati?.copy(famiglia = dopo)) }
    }

    /** Un rifiuto dice spesso che la copia locale è vecchia (412, 404, 409, 410): si rilegge subito. */
    internal suspend fun <T> chiamaERileggi(mio: Turno, chiamata: suspend Api.() -> Response<T>): T = try {
        mio.chiama(chiamata)
    } catch (e: ErroreForesta.Rifiutato) {
        if (e.stato in 403..412) {
            try {
                rileggiNelTurno(mio)
            } catch (_: ErroreForesta) {
                // Conta l'errore di partenza.
            }
        }
        throw e
    }

    /** Se l'esito è ignoto, o se il server chiede di ripetere perché scrivono in troppi, riprova una volta: [chiamata] porta la stessa `Idempotency-Key`, quindi non crea doppioni. */
    internal suspend fun <T> crea(mio: Turno, chiamata: suspend Api.() -> Response<T>): T = try {
        chiamaERileggi(mio, chiamata)
    } catch (prima: ErroreForesta) {
        if (prima.senzaEffetto && prima !is ErroreForesta.ReteAssente && prima.codice != CodiceErrore.scritture_in_corso) throw prima
        withContext(Dispatchers.IO) { delay(PAUSA) }
        richiedi(mio)
        try {
            chiamaERileggi(mio, chiamata)
        } catch (dopo: ErroreForesta) {
            // Con la stessa chiave un rifiuto vale anche per il primo tentativo, tranne quelli [daRipetere].
            val chiarito = dopo.senzaEffetto && (prima.senzaEffetto || dopo !is ErroreForesta.ReteAssente && !dopo.daRipetere)
            if (chiarito) throw dopo
            rileggiDopo(mio)
            throw ErroreForesta.EsitoIncerto(dopo)
        }
    }

    /** Non fa aspettare chi chiama, che non saprà se non riesce. */
    internal fun inDisparte(fai: suspend () -> Unit): Job = ambito.launch {
        try {
            fai()
        } catch (_: ErroreForesta) {
            // Lo dice chi chiama.
        }
    }

    /** Non fa aspettare chi chiama. */
    internal fun rileggiDopo(mio: Turno, conConteggi: Boolean = false) {
        val _ = inDisparte { rileggi(mio, conConteggi) } // Un errore è già in `lettura`: si riprova alla prossima schermata.
    }

    /** Non fa aspettare le modifiche: se intanto ce n'è stata una, ciò che ha letto può essere vecchio e rilegge. */
    private suspend fun rileggi(mio: Turno, conConteggi: Boolean = false) = mio.letture.withLock {
        leggendo(mio) {
            do {
                val versione = mio.versione
                val letti = leggi(mio, conConteggi)
                val validi = mio.modifiche.withLock {
                    (versione == mio.versione).also { if (it) sostituisci(mio, letti) }
                }
            } while (!validi)
        }
    }

    /** Per chi ha già il turno. */
    private suspend fun rileggiNelTurno(mio: Turno, conConteggi: Boolean = false) =
        leggendo(mio) { sostituisci(mio, leggi(mio, conConteggi)) }

    private suspend fun leggendo(mio: Turno, lettura: suspend () -> Unit) {
        richiedi(mio)
        // Senza dati un nuovo tentativo mostra il caricamento; con i dati resta l'avviso di prima.
        pubblica(mio) { copy(inCorso = true, errore = errore.takeIf { dati != null }) }
        try {
            lettura()
        } catch (e: ErroreForesta) {
            pubblica(mio) { copy(errore = e) }
            throw e
        } finally {
            pubblica(mio) { copy(inCorso = false) }
        }
    }

    /** Per sapere di chi è la sessione quando non lo si è potuto conservare. */
    internal suspend fun impara(mio: Turno) {
        val _ = leggi(mio, conConteggi = false)
    }

    private suspend fun leggi(mio: Turno, conConteggi: Boolean): Dati {
        val io = mio.chiama { accesso.leggiIo() }
        val famiglia = if (io.membroId == null) null else mio.chiama { famiglie.leggiFamiglia() }
        val conteggi = if (conConteggi && famiglia != null) leggiConteggi(mio) else _lettura.value.dati?.conteggi
        withContext(Dispatchers.IO) { sessione.impara(mio, famiglia?.let { Utente(io.utenteId, it.id) }) }
        return Dati(io, famiglia, conteggi, orologio.instant())
    }

    private suspend fun sostituisci(mio: Turno, letti: Dati) {
        mio.confronta(_lettura.value.dati?.famiglia, letti.famiglia)
        pubblica(mio) { Lettura(letti) }
        withContext(Dispatchers.IO) {
            if (letti.famiglia == null) {
                if (turno === mio) dimenticaCopia(uscito = null)
            } else {
                copia.scrivi(mio, Copia.CASA, CasaSalvata.serializer(), CasaSalvata(letti.io, letti.famiglia, letti.conteggi), letti.lettiAlle)
            }
        }
    }

    private fun dimenticaCopia(uscito: Utente?) {
        liste.dimentica(uscito)
        copia.cancella()
    }

    private suspend fun leggiConteggi(mio: Turno): Conteggi? = try {
        mio.chiama { contenuti.leggiConteggi() }
    } catch (_: ErroreForesta) {
        null
    }
}

private const val PAUSA = 1_000L

/** Su un telefono lento, o con il Keystore occupato, la pulizia continua da sola. */
private const val ATTESA_PULIZIA = 2_000L

private fun <T> List<T>.con(elemento: T, id: (T) -> String): List<T> =
    if (any { id(it) == id(elemento) }) map { if (id(it) == id(elemento)) elemento else it } else this + elemento
