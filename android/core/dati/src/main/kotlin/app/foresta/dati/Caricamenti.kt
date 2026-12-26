package app.foresta.dati

import app.foresta.contratto.models.Caricamento
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Contenuto
import app.foresta.contratto.models.NuovaNota
import app.foresta.contratto.models.NuovoContenuto
import app.foresta.contratto.models.NuovoFile
import app.foresta.contratto.models.Origine
import app.foresta.contratto.models.StatoContenuto
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import okio.source

/** Un file da copiare, com'è visto dall'app di origine: niente di ciò che dice è affidabile. */
class Sorgente(
    /** Senza percorsi né caratteri di controllo, al massimo 255 caratteri. */
    val nome: String,
    val mime: String?,
    /** Se c'è, il file è già di Foresta: vedi [Caricamenti.aggiungi]. */
    val file: File?,
    /** Bloccante. Lancia [IOException] se non si può leggere. */
    val apri: () -> InputStream,
) {
    constructor(nome: String, mime: String?, apri: () -> InputStream) : this(nome, mime, null, apri)
}

sealed interface EsitoCopia {
    class Riuscita(val id: String) : EsitoCopia

    /** @property mime il tipo riconosciuto, da cui dipende il massimo. */
    class TroppoGrande(val mime: String) : EsitoCopia
    data object Vuoto : EsitoCopia
    data object NonLeggibile : EsitoCopia
    data object SenzaSpazio : EsitoCopia

    /** Android Keystore non riesce a cifrare ciò che si sa del file, nemmeno con un'altra chiave. */
    data object NonProtetto : EsitoCopia
}

/**
 * Un file com'è adesso, per chi l'ha aggiunto.
 *
 * @property contenutoId solo quando è [StatoCaricamento.CARICATO], o se il server ne ha già il record.
 */
data class FileInCarico(
    val id: String,
    val lottoId: String,
    val nota: Boolean,
    val nome: String,
    val mime: String,
    val byte: Long,
    val inviati: Long,
    val stato: StatoCaricamento,
    val causa: CausaCaricamento?,
    val contenutoId: String?,
    val esistenteId: String?,
)

/** Perché ciò che è in attesa non parte. */
enum class Fermo { RETE, SERVIZIO }

/**
 * Ciò che la persona aspettava e non vede più. Non si sa che cosa, né di chi.
 *
 * @property persi per sempre. Resta finché non lo si chiude.
 * @property illeggibili sono ancora sul telefono, che adesso non riesce ad aprirli.
 */
data class Mancanti(val persi: Boolean = false, val illeggibili: Boolean = false)

data class StatoCoda(val inCorso: Boolean = false, val fermo: Fermo? = null)

/**
 * F-ACQ-08, F-ACQ-15. I file da caricare, dalla copia privata alla conferma del server. Sopravvivono
 * alla schermata, al processo e alla sessione: ogni voce porta scritto di chi è, parte solo con il turno
 * di quella persona in quel nucleo, e gli altri non la vedono.
 *
 * Tutto sta in [cartella], che non deve finire nei backup.
 *
 * @param connesso se il telefono ha la rete: allora un'attesa scaduta non è colpa sua.
 * @param cifra per le voci, con i nomi dei file e i testi delle note. Le copie dei file non sono cifrate.
 * @param pazienza quanto un'altra app può restare ferma mentre dà un file. Può doverlo prima scaricare.
 * @param pianifica chiede che qualcuno chiami [carica], anche se l'app si chiude. Con `subito` lo vuole una
 * persona, che non aspetta la fine di una pausa tra due tentativi.
 */
class Caricamenti(
    cartella: File,
    private val foresta: Foresta,
    private val orologio: Clock = Clock.systemUTC(),
    private val connesso: () -> Boolean,
    cifra: Cifra = cifraCaricamenti(),
    private val pazienza: Duration = Duration.ofMinutes(2),
    private val pianifica: (subito: Boolean) -> Unit,
) {
    private val archivio = ArchivioCaricamenti(cartella, cifra)

    /** Senza il token: l'URL è già firmato. I rinvii non si seguono: il file va solo dove ha detto l'API. */
    private val client = foresta.client.newBuilder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(20, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()

    private val serratura = Any()

    /** Si cambia solo con [serratura], insieme al disco. Nulla finché non si è letto. */
    private val voci = MutableStateFlow<Map<String, VoceCaricamento>?>(null)
    private val inviati = MutableStateFlow<Map<String, Long>>(emptyMap())
    private val _coda = MutableStateFlow(StatoCoda())
    val coda: StateFlow<StatoCoda> = _coda.asStateFlow()

    /** Qualcosa è cambiato mentre [carica] girava: prima di finire deve riguardare tutto. */
    private var altro = false

    /** Una persona ha chiesto di ripartire, e nessun giro è ancora cominciato da allora. */
    private var chiesto = false

    /** Questo giro l'ha chiesto una persona. */
    private var suRichiesta = false

    /** I file per cui questo giro ha già contato un tentativo. */
    private val contati = mutableSetOf<String>()
    private val ciclo = Mutex()

    private val _mancanti = MutableStateFlow(Mancanti())

    /** Si sa dopo aver letto il disco: vedi [file]. */
    val mancanti: StateFlow<Mancanti> = _mancanti.asStateFlow()

    /** I contenuti che si stanno eliminando: vedi [Contenuti.eliminando]. */
    private val inEliminazione = MutableStateFlow<Set<String>>(emptySet())

    /** Quelli di chi è dentro, dal più vecchio. Il primo valore arriva dopo aver letto il disco. */
    val file: Flow<List<FileInCarico>> = combine(voci.filterNotNull(), inviati, foresta.utente) { tutte, inviati, utente ->
        tutte.values.filter { it.utente == utente }.map { it.vista(inviati[it.id]) }
    }.distinctUntilChanged().onStart { withContext(Dispatchers.IO) { lette() } }

    init {
        foresta.contenuti.eliminando = { contenutoId, elimina ->
            inEliminazione.update { it + contenutoId }
            try {
                elimina()
                withContext(Dispatchers.IO) { togliDove { it.contenutoId == contenutoId } }
            } finally {
                inEliminazione.update { it - contenutoId }
            }
        }
    }

    private fun VoceCaricamento.vista(inviati: Long?) = FileInCarico(
        id, lottoId, nota, nome, mime, byte, if (stato == StatoCaricamento.CARICATO) byte else inviati ?: 0, stato, causa, contenutoId, esistenteId,
    )

    // Da qui in poi le funzioni con `Bloccante` si chiamano su Dispatchers.IO.

    private fun lette(): Map<String, VoceCaricamento> = synchronized(serratura) {
        voci.value ?: archivio.leggi().associateBy { it.id }.also {
            voci.value = it
            guardaMancanti()
        }
    }

    /** Un guasto passeggero alla prima lettura non deve nascondere i file fino al prossimo avvio. */
    private fun rileggi() = synchronized(serratura) {
        lette()
        val ritrovate = archivio.rileggi().associateBy { it.id }
        if (ritrovate.isNotEmpty()) voci.update { it.orEmpty() + ritrovate }
        guardaMancanti()
    }

    /** Con [serratura]. */
    private fun guardaMancanti() {
        _mancanti.value = Mancanti(archivio.persi, archivio.illeggibili)
    }

    /**
     * La persona ha rinunciato ai file che il telefono non riesce ad aprire. Prima si prova un'ultima
     * volta: quelli che adesso si leggono restano.
     */
    suspend fun eliminaIlleggibili() = withContext(Dispatchers.IO) {
        synchronized(serratura) {
            rileggi()
            archivio.eliminaIlleggibili()
            guardaMancanti()
        }
    }

    /** La persona ha visto che qualcosa è andato perso: non si dice più. */
    suspend fun dimenticaPersi() = withContext(Dispatchers.IO) {
        synchronized(serratura) {
            archivio.dimenticaPersi()
            guardaMancanti()
        }
    }

    /** @return nullo se intanto è stata tolta. Se il telefono non riesce a scrivere vale solo in memoria. */
    private fun cambia(id: String, cambia: VoceCaricamento.() -> VoceCaricamento): VoceCaricamento? = synchronized(serratura) {
        val prima = lette()[id] ?: return null
        val dopo = prima.cambia()
        if (dopo.stato == StatoCaricamento.CARICATO) {
            eliminaDalDisco(prima)
        } else if (dopo != prima) {
            try {
                archivio.scrivi(dopo)
            } catch (_: IOException) {
                // Dopo un riavvio si riparte da prima, e la stessa chiave evita i doppioni.
            }
        }
        voci.update { it.orEmpty() + (id to dopo) }
        dopo
    }

    /** Con [serratura]. */
    private fun eliminaDalDisco(voce: VoceCaricamento) {
        archivio.elimina(voce.id)
        val altre = lette().values.any { it.lottoId == voce.lottoId && it.id != voce.id && it.stato != StatoCaricamento.CARICATO }
        if (!altre) archivio.eliminaConferma(voce.lottoId)
    }

    private fun togliDove(quali: (VoceCaricamento) -> Boolean) = synchronized(serratura) {
        val via = lette().values.filter(quali).map {
            eliminaDalDisco(it)
            voci.update { prima -> prima.orEmpty() - it.id }
            it.id
        }.toSet()
        inviati.update { it - via }
    }

    /**
     * F-ESP-02: il nucleo non c'è più. Si può ripetere.
     *
     * @return falso se può essere rimasto qualcosa: ciò che adesso non si legge non si sa di chi è.
     */
    suspend fun eliminaNucleo(famigliaId: String): Boolean = withContext(Dispatchers.IO) {
        synchronized(serratura) {
            rileggi()
            togliDove { it.utente.famigliaId == famigliaId }
            val altre = archivio.altreOltre(lette().keys)
            if (!altre && lette().isEmpty()) archivio.eliminaChiave()
            !altre
        }
    }

    private fun mia(mio: Turno, id: String): VoceCaricamento? {
        foresta.richiedi(mio)
        return lette()[id]?.takeIf { it.utente == mio.utente }
    }

    /** Con [serratura]: così chi finisce il ciclo e chi aggiunge non si mancano. */
    private fun avvia(persona: Boolean = true) = synchronized(serratura) {
        if (persona) chiesto = true
        if (_coda.value.inCorso) altro = true else pianifica(persona)
    }

    /**
     * Da chiamare quando si sa chi è dentro: riparte ciò che aspettava. Elimina i file di chi non rientra
     * da [ATTESA_PADRONE] e quelli preparati e mai confermati.
     *
     * @param persona vero se qualcuno ha l'app davanti: si riparte subito, senza consumare tentativi. Falso
     * se Android l'ha svegliata da sola: allora la pausa tra due tentativi continua.
     */
    suspend fun riprendi(persona: Boolean) = withContext(Dispatchers.IO) {
        rileggi()
        val adesso = OffsetDateTime.now(orologio)
        val utente = foresta.utente.value
        togliDove { it.stato == StatoCaricamento.PREPARATO && it.quando < adesso - ATTESA_CONFERMA }
        // Non si sa ancora chi c'è: può essere proprio il padrone.
        if (utente == null && foresta.statoSessione.value !is StatoSessione.Assente) return@withContext
        togliDove {
            it.utente != utente && it.senzaPadroneDal != null && it.senzaPadroneDal < adesso - ATTESA_PADRONE
        }
        lette().values.forEach { voce ->
            if (voce.utente == utente) {
                if (voce.senzaPadroneDal != null) cambia(voce.id) { copy(senzaPadroneDal = null) }
            } else if (voce.senzaPadroneDal == null) {
                cambia(voce.id) { copy(senzaPadroneDal = adesso) }
            }
        }
        if (lette().values.any { it.utente == utente && it.stato == StatoCaricamento.IN_ATTESA }) avvia(persona)
    }

    /**
     * F-ACQ-15: copia subito e per intero. Non parte finché non si [conferma].
     *
     * @param lottoId uguale per i file dello stesso invio (F-ACQ-09).
     */
    suspend fun copia(mio: Turno, lottoId: String, origine: Origine, sorgente: Sorgente): EsitoCopia =
        prepara(mio, lottoId, origine) { id ->
            accettata(sorgente, versa(sorgente, archivio.dati(id)))
        }

    /**
     * Come [copia] e [conferma] insieme, per un file che è già di Foresta e che la persona ha già detto di
     * aggiungere. Si sposta per ultimo: finché la voce non è scritta resta dov'è, quindi se non riesce si può
     * riprovare. Se l'app si chiude tra i due passi la voce dice che il file si è rovinato, e nulla sparisce in silenzio.
     */
    suspend fun aggiungi(mio: Turno, lottoId: String, origine: Origine, sorgente: Sorgente): EsitoCopia = withContext(Dispatchers.IO) {
        val esito = prepara(mio, lottoId, origine, StatoCaricamento.IN_ATTESA) { id ->
            accettata(sorgente, versa(sorgente, null)) {
                val dati = archivio.dati(id)
                if (sorgente.file == null || !sposta(sorgente.file, dati)) versa(sorgente, dati)
            }
        }
        if (esito is EsitoCopia.Riuscita) {
            synchronized(serratura) {
                dimenticaFiniti(mio, lottoId)
                avvia()
            }
        }
        esito
    }

    private fun accettata(sorgente: Sorgente, letto: Copiato, dopoLaVoce: (suspend () -> Unit)? = null): DaCaricare {
        if (letto.byte == 0L) throw NonPresa(EsitoCopia.Vuoto)
        if (letto.byte > FormatoFile.massimo(letto.mime)) throw NonPresa(EsitoCopia.TroppoGrande(letto.mime))
        return DaCaricare(sorgente.nome, letto.mime, letto.byte, letto.sha256, dopoLaVoce = dopoLaVoce)
    }

    /** Con [serratura]. Gli invii finiti non contano più in "1 di 2 completato". */
    private fun dimenticaFiniti(mio: Turno, lottoId: String) {
        val aperti = lette().values.filter { it.utente == mio.utente && it.stato == StatoCaricamento.IN_ATTESA }.map { it.lottoId }.toSet() + lottoId
        togliDove { it.stato == StatoCaricamento.CARICATO && it.lottoId !in aperti }
    }

    /** F-ACQ-01: un testo condiviso diventa una nota, con le stesse garanzie di un file. */
    suspend fun copiaTesto(mio: Turno, lottoId: String, testo: String): EsitoCopia =
        prepara(mio, lottoId, Origine.condivisione) { DaCaricare("", "text/plain", testo.encodeToByteArray().size.toLong(), "", testo) }

    private class DaCaricare(
        val nome: String,
        val mime: String,
        val byte: Long,
        val sha256: String,
        val testo: String? = null,
        /** L'ultimo passo per mettere al suo posto la copia, se non c'è già. */
        val dopoLaVoce: (suspend () -> Unit)? = null,
    )

    private class NonPresa(val esito: EsitoCopia) : IOException()

    private suspend fun prepara(mio: Turno, lottoId: String, origine: Origine, stato: StatoCaricamento = StatoCaricamento.PREPARATO, copia: suspend (id: String) -> DaCaricare): EsitoCopia =
        withContext(Dispatchers.IO) {
            foresta.richiedi(mio)
            val utente = mio.utente ?: throw ErroreForesta.SessioneFinita()
            lette() // Ora, perché elimina le copie rimaste a metà.
            val id = nuovoUlid(orologio)
            var tenuta = false
            try {
                synchronized(serratura) { archivio.crea(id) } // Vedi [eliminaNucleo]: da qui la chiave serve.
                val copiato = copia(id)
                val voce = VoceCaricamento(
                    id, utente, lottoId, origine, copiato.testo != null, copiato.nome, copiato.mime, copiato.byte, copiato.sha256,
                    OffsetDateTime.now(orologio), UUID.randomUUID().toString(), stato, testo = copiato.testo,
                )
                copiato.dopoLaVoce?.let {
                    archivio.scrivi(voce)
                    it()
                }
                synchronized(serratura) {
                    foresta.richiedi(mio)
                    if (copiato.dopoLaVoce == null) archivio.scrivi(voce)
                    voci.update { it.orEmpty() + (id to voce) }
                    tenuta = true
                }
                EsitoCopia.Riuscita(id)
            } catch (e: NonPresa) {
                e.esito
            } catch (_: NonCifrataIO) {
                EsitoCopia.NonProtetto
            } catch (_: IOException) {
                EsitoCopia.SenzaSpazio
            } finally {
                if (!tenuta) archivio.elimina(id)
            }
        }

    private class Copiato(val byte: Long, val sha256: String, val mime: String)

    /**
     * Un blocco alla volta, e mai oltre il massimo: chi dà il file può mentire sulla dimensione o non finire mai.
     *
     * @param dati nullo per leggere soltanto.
     */
    private suspend fun versa(sorgente: Sorgente, dati: File?): Copiato = coroutineScope {
        // Un file già di Foresta non aspetta nessuno, nemmeno quando altre app sono bloccate.
        val nostro = sorgente.file != null
        val entrata = leggendo { if (nostro) sorgente.apri() else chiediAltraApp(pazienza, seTardi = ::chiudi) { sorgente.apri() } }
        val letti = AtomicLong()
        // Chi se ne va non resta ad aspettare un'app che non risponde, e nemmeno chi resta aspetta per sempre.
        // Comincia subito: annullata prima di cominciare non chiuderebbe nulla.
        val guardia = launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) {
            try {
                do {
                    val prima = letti.get()
                    delay(pazienza.toMillis())
                } while (nostro || letti.get() != prima)
            } finally {
                chiudi(entrata)
            }
        }
        try {
            val impronta = MessageDigest.getInstance("SHA-256")
            val blocco = ByteArray(BLOCCO)
            var inizio = ByteArray(0)
            var byte = 0L
            dati?.outputStream().use {
                while (byte <= FormatoFile.MASSIMO_AUDIO) {
                    ensureActive()
                    val nuovi = leggendo { entrata.read(blocco) }
                    if (nuovi < 0) break
                    if (inizio.size < FormatoFile.BYTE_INIZIALI) {
                        inizio += blocco.copyOf(minOf(nuovi, FormatoFile.BYTE_INIZIALI - inizio.size))
                    }
                    impronta.update(blocco, 0, nuovi)
                    it?.write(blocco, 0, nuovi)
                    byte += nuovi
                    letti.set(byte)
                }
                it?.fd?.sync()
            }
            Copiato(byte, impronta.digest().toHexString(), FormatoFile.riconosci(inizio, sorgente.mime, sorgente.nome))
        } finally {
            guardia.cancel()
        }
    }

    /** Non occupa altro spazio, nemmeno per un momento. Falso se non si può, per esempio tra due dischi. */
    private fun sposta(da: File, a: File) = try {
        Files.move(da.toPath(), a.toPath(), StandardCopyOption.ATOMIC_MOVE)
        true
    } catch (_: IOException) {
        false
    }

    private fun chiudi(entrata: InputStream) = try {
        entrata.close()
    } catch (_: Exception) {
        // Non serve più.
    }

    /** Se fallisce la colpa è dell'altra app, non dello spazio. */
    private inline fun <T> leggendo(blocco: () -> T): T = try {
        blocco()
    } catch (_: IOException) {
        throw NonPresa(EsitoCopia.NonLeggibile)
    } catch (e: CancellationException) {
        throw e
    } catch (_: RuntimeException) {
        throw NonPresa(EsitoCopia.NonLeggibile)
    }

    /**
     * La persona ha detto di aggiungere tutto l'invio. Riesce per tutti i file o per nessuno.
     *
     * @throws ErroreForesta.CopiaNonScritta se il telefono non riesce a scriverlo: non è confermato nulla.
     */
    suspend fun conferma(mio: Turno, lottoId: String) = withContext(Dispatchers.IO) {
        foresta.richiedi(mio)
        synchronized(serratura) {
            val mie = lette().values.filter { it.utente == mio.utente }
            try {
                if (mie.none { it.lottoId == lottoId }) throw IOException("Copie sparite")
                archivio.scriviConferma(lottoId)
            } catch (e: IOException) {
                throw ErroreForesta.CopiaNonScritta(e)
            }
            // Da qui è deciso: lo stato di ogni voce si può perdere, si ricava dalla conferma.
            dimenticaFiniti(mio, lottoId)
            mie.filter { it.lottoId == lottoId && it.stato == StatoCaricamento.PREPARATO }
                .forEach { cambia(it.id) { copy(stato = StatoCaricamento.IN_ATTESA) } }
            avvia()
        }
    }

    /** La persona ha rinunciato prima di aggiungere. */
    suspend fun rinuncia(lottoId: String) = withContext(Dispatchers.IO) {
        togliDove { it.lottoId == lottoId && it.stato == StatoCaricamento.PREPARATO }
    }

    /** F-ACQ-10. È una creazione diversa, quindi con un'altra chiave. */
    suspend fun aggiungiComunque(mio: Turno, id: String) = withContext(Dispatchers.IO) {
        val voce = mia(mio, id) ?: return@withContext
        if (voce.stato != StatoCaricamento.DOPPIONE) return@withContext
        cambia(id) { copy(stato = StatoCaricamento.IN_ATTESA, consentiDoppione = true, chiave = UUID.randomUUID().toString()) }
        avvia()
    }

    /** F-ACQ-13. */
    suspend fun riprova(mio: Turno) = withContext(Dispatchers.IO) {
        foresta.richiedi(mio)
        lette().values.filter { it.utente == mio.utente && it.stato == StatoCaricamento.FALLITO && it.causa.riprovabile }
            .forEach { cambia(it.id) { copy(stato = StatoCaricamento.IN_ATTESA, causa = null, tentativi = 0) } }
        avvia()
    }

    /** Non si carica più. Ciò che il server ne ha già si elimina, se si riesce: se no ci pensa lui in un giorno. */
    suspend fun togli(mio: Turno, id: String) = withContext(Dispatchers.IO) {
        val voce = mia(mio, id) ?: return@withContext
        togliDove { it.id == id }
        val contenutoId = voce.contenutoId.takeIf { voce.stato != StatoCaricamento.CARICATO } ?: return@withContext
        try {
            mio.chiama { cestino.eliminaContenuto(contenutoId) }
        } catch (_: ErroreForesta) {
            // Vedi sopra.
        }
    }

    /**
     * Carica tutto ciò che si può, un file alla volta. Se è già in corso aspetta che finisca.
     *
     * @return vero se resta qualcosa da riprovare più tardi.
     */
    suspend fun carica(): Boolean = withContext(Dispatchers.IO) {
        ciclo.withLock {
            synchronized(serratura) {
                altro = false
                suRichiesta = chiesto
                chiesto = false
                contati.clear()
                _coda.value = StatoCoda(inCorso = true)
            }
            var fermo: Fermo? = null
            try {
                foresta.avvia()
                val provate = mutableSetOf<String>()
                while (true) {
                    val mio = foresta.turno
                    var attuale: String? = null
                    try {
                        val voce = prossima(mio, provate) ?: break
                        attuale = voce.id
                        provate += voce.id
                        invia(mio, voce)
                    } catch (_: ScritturaInterrotta) {
                        if (attuale == null || !lette().containsKey(attuale)) continue // Tolto apposta.
                        val risponde = connesso() && risponde()
                        fermo = perche()
                        if (!risponde) {
                            rimanda(attuale)
                            break
                        }
                        conta(attuale, CausaCaricamento.SERVIZIO)
                    } catch (e: ErroreForesta) {
                        currentCoroutineContext().ensureActive() // Chi è stato fermato non ha avuto un errore.
                        if (e is ErroreForesta.SessioneFinita) {
                            if (foresta.turno === mio) break
                            provate.clear()
                            continue // È entrato qualcun altro, o nessuno: `prossima` guarda i suoi.
                        }
                        val stato = (e as? ErroreForesta.Rifiutato)?.stato
                        // 502, 503 e 504 li dà anche ciò che sta davanti al server, quando il server non c'è.
                        val risponde = when {
                            e is ErroreForesta.ReteAssente -> connesso() && risponde()
                            stato in 502..504 -> risponde()
                            else -> true
                        }
                        fermo = if (risponde) Fermo.SERVIZIO else perche()
                        if (!risponde && attuale != null) rimanda(attuale)
                        if (!risponde || attuale == null || stato == 429) break
                        conta(attuale, CausaCaricamento.SERVIZIO)
                    }
                }
            } finally {
                synchronized(serratura) { _coda.value = StatoCoda(fermo = fermo) }
            }
            lette().values.any { it.utente == foresta.utente.value && it.stato == StatoCaricamento.IN_ATTESA }
        }
    }

    /**
     * Se Foresta risponde ad altro, il guasto è di quel file, e conta come tentativo. Se no gli altri non
     * avrebbero miglior sorte: ci si ferma, e si riprova finché serve. Il telefono può accorgersi tardi di
     * non avere più rete, quindi non basta [connesso].
     */
    private suspend fun risponde() = foresta.risponde().also { currentCoroutineContext().ensureActive() }

    private fun perche() = if (connesso()) Fermo.SERVIZIO else Fermo.RETE

    /** Nullo se non c'è altro da fare adesso. Da quel momento chi aggiunge un file deve pianificare di nuovo. */
    private suspend fun prossima(mio: Turno, provate: MutableSet<String>): VoceCaricamento? {
        if (mio.utente == null && mio.refresh != null && lette().isNotEmpty()) foresta.impara(mio)
        return synchronized(serratura) {
            if (altro) {
                altro = false
                provate.clear()
            }
            lette().values.filter { it.utente == mio.utente && it.stato == StatoCaricamento.IN_ATTESA && it.id !in provate }
                .minWithOrNull(compareBy({ it.rimandata }, { it.id }))
                .also { if (it == null) _coda.value = StatoCoda() }
        }
    }

    /**
     * Ha fermato il giro: al prossimo va in fondo. Può essere proprio lui a far tacere il server, e senza
     * questo gli altri non partirebbero mai. Sta nella voce, così vale anche dopo una chiusura dell'app.
     */
    private fun rimanda(id: String) = synchronized(serratura) {
        val ultimo = lette().values.maxOfOrNull { it.rimandata } ?: 0
        cambia(id) { copy(rimandata = ultimo + 1) }
    }

    /**
     * Al massimo un tentativo per giro. Riaprire l'app o aggiungere altro fa ripartire subito, ma non
     * consuma quelli che restano a un file già andato male.
     */
    private fun conta(id: String, causa: CausaCaricamento) = cambia(id) {
        when {
            tentativi > 0 && (suRichiesta || chiesto) || !contati.add(id) -> this
            tentativi + 1 < TENTATIVI -> copy(tentativi = tentativi + 1)
            else -> copy(stato = StatoCaricamento.FALLITO, causa = causa, tentativi = 0)
        }
    }

    private fun fallisce(id: String, causa: CausaCaricamento) = cambia(id) { copy(stato = StatoCaricamento.FALLITO, causa = causa) }

    /** Il record non c'è più, o la chiave non vale: se ne crea un altro dalla copia (F-ACQ-08). */
    private fun ricrea(id: String) = cambia(id) { copy(contenutoId = null, chiave = UUID.randomUUID().toString()) }

    /** Riprende da dove si era arrivati. Ogni passo si può ripetere. */
    private suspend fun invia(mio: Turno, da: VoceCaricamento) {
        var voce = da
        val dati = archivio.dati(voce.id)
        if (!voce.nota && dati.length() != voce.byte) {
            fallisce(voce.id, CausaCaricamento.COPIA_ROVINATA)
            return
        }
        var ricreata = false
        while (true) {
            val contenutoId = voce.contenutoId
            var scrittura: Caricamento? = null
            if (contenutoId == null) {
                if (voce.nota) {
                    if (voce.tentata) giaCreata(mio, voce)?.let { return concludi(mio, voce, it) }
                    voce = cambia(voce.id) { copy(tentata = true) } ?: return
                }
                val creato = try {
                    mio.chiama { contenuti.creaContenuto(voce.chiave, corpo(voce)) }
                } catch (e: ErroreForesta.Rifiutato) {
                    when (e.codice) {
                        CodiceErrore.file_gia_presente -> cambia(voce.id) { copy(stato = StatoCaricamento.DOPPIONE, esistenteId = e.esistenteId) }
                        CodiceErrore.file_troppo_grande -> fallisce(voce.id, CausaCaricamento.TROPPO_GRANDE)
                        CodiceErrore.dati_non_validi -> fallisce(voce.id, CausaCaricamento.NON_ACCETTATO)
                        CodiceErrore.stato_non_compatibile, CodiceErrore.chiave_riutilizzata -> {
                            if (ricreata) throw e
                            ricreata = true
                            voce = ricrea(voce.id) ?: return
                            continue
                        }
                        else -> throw e
                    }
                    return
                }
                voce = cambia(voce.id) { copy(contenutoId = creato.contenuto.id) } ?: return
                // Una nota, o un file già arrivato con questa stessa chiave.
                if (creato.contenuto.stato != StatoContenuto.in_caricamento) return concludi(mio, voce, creato.contenuto)
                scrittura = creato.caricamento
            }
            val id = voce.contenutoId!!
            try {
                if (scrittura == null) {
                    // Può essere già arrivato tutto, con la risposta persa.
                    completa(mio, id)?.let { return concludi(mio, voce, it) }
                    scrittura = mio.chiama { contenuti.rinnovaCaricamento(id) }
                }
                if (!scrivi(mio, voce, dati, scrittura) &&
                    !scrivi(mio, voce, dati, mio.chiama { contenuti.rinnovaCaricamento(id) })
                ) {
                    conta(voce.id, CausaCaricamento.SERVIZIO)
                    return
                }
                completa(mio, id)?.let { return concludi(mio, voce, it) }
                val intatta = improntaDi(dati) == voce.sha256
                if (intatta) conta(voce.id, CausaCaricamento.NON_ACCETTATO) else fallisce(voce.id, CausaCaricamento.COPIA_ROVINATA)
                return
            } catch (e: ErroreForesta.Rifiutato) {
                if (e.stato != 404 || ricreata) throw e
                // Lo si sta eliminando apposta: se poi non riesce, si riprova al prossimo giro.
                if (id in inEliminazione.value) return
                ricreata = true
                voce = ricrea(voce.id) ?: return
            }
        }
    }

    /**
     * Il server ricorda una chiave per 24 ore: dopo, ripetere una creazione dalla risposta persa farebbe
     * una seconda nota. Un file no, perché si riconosce dall'impronta. Una nota è sola nel suo invio.
     */
    private suspend fun giaCreata(mio: Turno, voce: VoceCaricamento): Contenuto? {
        val trovata = listOf(false, true).firstNotNullOfOrNull { cestino ->
            mio.chiama { contenuti.elencaContenuti(lottoId = voce.lottoId, cestino = cestino) }.voci.firstOrNull()
        }
        return trovata?.let { mio.chiama { contenuti.leggiContenuto(it.id) } }
    }

    private fun corpo(voce: VoceCaricamento) = NuovoContenuto(
        voce.origine,
        lottoId = voce.lottoId,
        dataRiferimento = voce.quando,
        file = if (voce.nota) null else NuovoFile(voce.nome, voce.mime, voce.byte, voce.sha256, voce.consentiDoppione),
        nota = voce.testo?.let(::NuovaNota),
    )

    /** Nullo se il server non ha il file, o ne ha uno diverso: va scritto. */
    private suspend fun completa(mio: Turno, contenutoId: String): Contenuto? = try {
        mio.chiama { contenuti.completaCaricamento(contenutoId) }
    } catch (e: ErroreForesta.Rifiutato) {
        if (e.codice != CodiceErrore.file_mancante && e.codice != CodiceErrore.file_non_corrispondente) throw e
        null
    }

    /** @return falso se l'archivio rifiuta: di solito l'URL è scaduto. */
    private suspend fun scrivi(mio: Turno, voce: VoceCaricamento, dati: File, dove: Caricamento): Boolean = try {
        val richiesta = Request.Builder().url(dove.url.toString()).put(Corpo(mio, voce.id, dati, voce.byte))
        dove.intestazioni.forEach { (nome, valore) -> richiesta.header(nome, valore) }
        client.newCall(richiesta.build()).annullabile { it.isSuccessful }
    } catch (e: IOException) {
        currentCoroutineContext().ensureActive()
        foresta.richiedi(mio)
        throw ScritturaInterrotta(e)
    } catch (e: IllegalArgumentException) {
        throw ErroreForesta.Imprevisto(e)
    } finally {
        inviati.update { it - voce.id }
    }

    private class ScritturaInterrotta(causa: IOException) : Exception(null, causa)

    /** Legge la copia mentre la invia, un blocco alla volta. Si ferma se chi l'ha aggiunta esce o la toglie. */
    private inner class Corpo(val mio: Turno, val id: String, val dati: File, val byte: Long) : RequestBody() {
        /** Il tipo è tra le intestazioni da inviare così come sono. */
        override fun contentType() = null
        override fun contentLength() = byte
        override fun writeTo(sink: BufferedSink) = dati.source().use {
            var scritti = 0L
            while (true) {
                if (foresta.turno !== mio || voci.value?.containsKey(id) != true) throw IOException("Fermato")
                val letti = it.read(sink.buffer, BLOCCO.toLong())
                if (letti < 0) break
                sink.emitCompleteSegments()
                scritti += letti
                inviati.update { prima -> prima + (id to scritti) }
            }
        }
    }

    private fun concludi(mio: Turno, voce: VoceCaricamento, contenuto: Contenuto) {
        cambia(voce.id) { copy(stato = StatoCaricamento.CARICATO, contenutoId = contenuto.id) }
        foresta.contenuti.annuncia(mio, Cambiamento(contenuto.id, contenuto))
        foresta.rileggiDopo(mio, conConteggi = true)
    }

    private fun improntaDi(dati: File): String = dati.inputStream().use {
        val impronta = MessageDigest.getInstance("SHA-256")
        val blocco = ByteArray(BLOCCO)
        while (true) {
            val letti = it.read(blocco)
            if (letti < 0) break
            impronta.update(blocco, 0, letti)
        }
        impronta.digest().toHexString()
    }

    companion object {
        /** Dopo questi tentativi si chiede alla persona. Con l'attesa tra uno e l'altro fanno qualche minuto. */
        const val TENTATIVI = 5
        val ATTESA_PADRONE: Duration = Duration.ofDays(30)
        val ATTESA_CONFERMA: Duration = Duration.ofHours(1)
        private const val BLOCCO = 64 * 1024
    }
}

val CausaCaricamento?.riprovabile get() = this == CausaCaricamento.SERVIZIO || this == CausaCaricamento.NON_ACCETTATO

private const val ALFABETO = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
private val casuale = SecureRandom()

/** ULID: ordinato nel tempo, come gli identificativi del contratto. */
fun nuovoUlid(orologio: Clock = Clock.systemUTC()): String {
    val istante = orologio.millis()
    val tempo = CharArray(10) { ALFABETO[(istante shr (45 - 5 * it) and 31).toInt()] }
    return String(tempo) + String(CharArray(16) { ALFABETO[casuale.nextInt(32)] })
}
