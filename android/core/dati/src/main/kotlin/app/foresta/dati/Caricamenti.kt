package app.foresta.dati

import app.foresta.contratto.models.Caricamento
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Contenuto
import app.foresta.contratto.models.NuovaNota
import app.foresta.contratto.models.NuovoContenuto
import app.foresta.contratto.models.NuovoFile
import app.foresta.contratto.models.Origine
import app.foresta.contratto.models.StatoContenuto
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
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
    /** Se c'è, il file è già di Foresta: si sposta invece di copiarlo, e torna al suo posto se non si può tenere. */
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

data class StatoCoda(val inCorso: Boolean = false, val fermo: Fermo? = null)

/**
 * F-ACQ-08, F-ACQ-15. I file da caricare, dalla copia privata alla conferma del server. Sopravvivono
 * alla schermata, al processo e alla sessione: ogni voce porta scritto di chi è, parte solo con il turno
 * di quella persona in quel nucleo, e gli altri non la vedono.
 *
 * Tutto sta in [cartella], che non deve finire nei backup.
 *
 * @param pianifica chiede che qualcuno chiami [carica], anche se l'app si chiude.
 */
class Caricamenti(
    cartella: File,
    private val foresta: Foresta,
    private val orologio: Clock = Clock.systemUTC(),
    private val pianifica: () -> Unit,
) {
    private val archivio = ArchivioCaricamenti(cartella)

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
    private val ciclo = Mutex()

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
        voci.value ?: archivio.leggi().associateBy { it.id }.also { voci.value = it }
    }

    /** @return nullo se intanto è stata tolta. Se il telefono non riesce a scrivere vale solo in memoria. */
    private fun cambia(id: String, cambia: VoceCaricamento.() -> VoceCaricamento): VoceCaricamento? = synchronized(serratura) {
        val prima = lette()[id] ?: return null
        val dopo = prima.cambia()
        if (dopo.stato == StatoCaricamento.CARICATO) {
            archivio.elimina(id)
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

    private fun togliDove(quali: (VoceCaricamento) -> Boolean) = synchronized(serratura) {
        val via = lette().values.filter(quali).map { it.id }.toSet()
        via.forEach(archivio::elimina)
        voci.update { it.orEmpty() - via }
        inviati.update { it - via }
    }

    private fun mia(mio: Turno, id: String): VoceCaricamento? {
        foresta.richiedi(mio)
        return lette()[id]?.takeIf { it.utente == mio.utente }
    }

    /** Con [serratura]: così chi finisce il ciclo e chi aggiunge non si mancano. */
    private fun avvia() = synchronized(serratura) {
        if (_coda.value.inCorso) altro = true else pianifica()
    }

    /**
     * Da chiamare quando si sa chi è dentro: riparte ciò che aspettava. Elimina i file di chi non rientra
     * da [ATTESA_PADRONE] e quelli preparati e mai confermati.
     */
    suspend fun riprendi() = withContext(Dispatchers.IO) {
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
        if (lette().values.any { it.utente == utente && it.stato == StatoCaricamento.IN_ATTESA }) avvia()
    }

    /**
     * F-ACQ-15: copia subito e per intero. Non parte finché non si [conferma].
     *
     * @param lottoId uguale per i file dello stesso invio (F-ACQ-09).
     */
    suspend fun copia(mio: Turno, lottoId: String, origine: Origine, sorgente: Sorgente): EsitoCopia =
        copia(mio, lottoId, origine, sorgente, nota = false)

    /** F-ACQ-01: un testo condiviso diventa una nota, con le stesse garanzie di un file. */
    suspend fun copiaTesto(mio: Turno, lottoId: String, testo: String): EsitoCopia =
        copia(mio, lottoId, Origine.condivisione, Sorgente("", null) { ByteArrayInputStream(testo.encodeToByteArray()) }, nota = true)

    private suspend fun copia(mio: Turno, lottoId: String, origine: Origine, sorgente: Sorgente, nota: Boolean): EsitoCopia =
        withContext(Dispatchers.IO) {
            foresta.richiedi(mio)
            val utente = mio.utente ?: throw ErroreForesta.SessioneFinita()
            lette() // Ora, perché elimina le copie rimaste a metà.
            val id = nuovoUlid(orologio)
            var tenuta = false
            try {
                val dati = try {
                    archivio.crea(id)
                } catch (_: IOException) {
                    return@withContext EsitoCopia.SenzaSpazio
                }
                val copiato = try {
                    versa(sorgente, dati)
                } catch (_: NonScrittoIO) {
                    return@withContext EsitoCopia.SenzaSpazio
                } catch (_: IOException) {
                    return@withContext EsitoCopia.NonLeggibile
                }
                if (copiato.byte == 0L) return@withContext EsitoCopia.Vuoto
                if (copiato.byte > FormatoFile.massimo(copiato.mime)) return@withContext EsitoCopia.TroppoGrande(copiato.mime)
                val voce = VoceCaricamento(
                    id, utente, lottoId, origine, nota, sorgente.nome, copiato.mime, copiato.byte, copiato.sha256,
                    OffsetDateTime.now(orologio), UUID.randomUUID().toString(), StatoCaricamento.PREPARATO,
                )
                synchronized(serratura) {
                    foresta.richiedi(mio)
                    archivio.scrivi(voce)
                    voci.update { it.orEmpty() + (id to voce) }
                    tenuta = true
                }
                EsitoCopia.Riuscita(id)
            } catch (_: IOException) {
                EsitoCopia.SenzaSpazio
            } finally {
                if (!tenuta) {
                    sorgente.file?.let { if (!it.exists()) sposta(archivio.dati(id), it) }
                    archivio.elimina(id)
                }
            }
        }

    private class Copiato(val byte: Long, val sha256: String, val mime: String)

    private class NonScrittoIO(causa: IOException) : IOException(causa)

    /** Un blocco alla volta, e mai oltre il massimo: chi dà il file può mentire sulla dimensione o non finire mai. */
    private suspend fun versa(sorgente: Sorgente, dati: File): Copiato = coroutineScope {
        val spostato = sorgente.file != null && sposta(sorgente.file, dati)
        val entrata = try {
            if (spostato) dati.inputStream() else sorgente.apri()
        } catch (e: RuntimeException) { // Le app di origine lanciano di tutto, e arriva fin qui.
            throw IOException(e)
        }
        // Chi se ne va non resta ad aspettare un'app che non risponde.
        val guardia = launch(Dispatchers.Default) {
            try {
                awaitCancellation()
            } finally {
                chiudi(entrata)
            }
        }
        try {
            val impronta = MessageDigest.getInstance("SHA-256")
            val blocco = ByteArray(BLOCCO)
            var inizio = ByteArray(0)
            var byte = 0L
            val uscita = scrivendo { FileOutputStream(dati, spostato) } // In coda: un file spostato resta com'è.
            uscita.use {
                while (byte <= FormatoFile.MASSIMO_AUDIO) {
                    ensureActive()
                    val letti = try {
                        entrata.read(blocco)
                    } catch (e: RuntimeException) {
                        throw IOException(e)
                    }
                    if (letti < 0) break
                    if (inizio.size < FormatoFile.BYTE_INIZIALI) {
                        inizio += blocco.copyOf(minOf(letti, FormatoFile.BYTE_INIZIALI - inizio.size))
                    }
                    impronta.update(blocco, 0, letti)
                    if (!spostato) scrivendo { it.write(blocco, 0, letti) }
                    byte += letti
                }
                scrivendo { it.fd.sync() }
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

    private inline fun <T> scrivendo(blocco: () -> T): T = try {
        blocco()
    } catch (e: IOException) {
        throw NonScrittoIO(e)
    }

    /** La persona ha detto di aggiungere tutto l'invio. */
    suspend fun conferma(mio: Turno, lottoId: String) = withContext(Dispatchers.IO) {
        foresta.richiedi(mio)
        synchronized(serratura) {
            val mie = lette().values.filter { it.utente == mio.utente }
            val aperti = mie.filter { it.stato == StatoCaricamento.IN_ATTESA }.map { it.lottoId }.toSet() + lottoId
            // Gli invii finiti non contano più in "1 di 2 completato".
            togliDove { it.stato == StatoCaricamento.CARICATO && it.lottoId !in aperti }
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
                        // Forse riguarda solo questo file: se manca la rete lo dirà il prossimo.
                        if (lette().containsKey(attuale)) fermo = Fermo.RETE
                    } catch (e: ErroreForesta) {
                        currentCoroutineContext().ensureActive() // Chi è stato fermato non ha avuto un errore.
                        if (e is ErroreForesta.SessioneFinita) {
                            if (foresta.turno === mio) break
                            provate.clear()
                            continue // È entrato qualcun altro, o nessuno: `prossima` guarda i suoi.
                        }
                        fermo = if (e is ErroreForesta.ReteAssente) Fermo.RETE else Fermo.SERVIZIO
                        if (attuale == null || fermo == Fermo.RETE || (e as? ErroreForesta.Rifiutato)?.stato == 429) break
                        conta(attuale, CausaCaricamento.SERVIZIO)
                    }
                }
            } finally {
                synchronized(serratura) { _coda.value = StatoCoda(fermo = fermo) }
            }
            lette().values.any { it.utente == foresta.utente.value && it.stato == StatoCaricamento.IN_ATTESA }
        }
    }

    /** Nullo se non c'è altro da fare adesso. Da quel momento chi aggiunge un file deve pianificare di nuovo. */
    private suspend fun prossima(mio: Turno, provate: MutableSet<String>): VoceCaricamento? {
        if (mio.utente == null && mio.refresh != null && lette().isNotEmpty()) foresta.impara(mio)
        return synchronized(serratura) {
            if (altro) {
                altro = false
                provate.clear()
            }
            lette().values.filter { it.utente == mio.utente && it.stato == StatoCaricamento.IN_ATTESA && it.id !in provate }
                .minByOrNull { it.id }
                .also { if (it == null) _coda.value = StatoCoda() }
        }
    }

    private fun conta(id: String, causa: CausaCaricamento) = cambia(id) {
        if (tentativi + 1 < TENTATIVI) copy(tentativi = tentativi + 1) else copy(stato = StatoCaricamento.FALLITO, causa = causa, tentativi = 0)
    }

    private fun fallisce(id: String, causa: CausaCaricamento) = cambia(id) { copy(stato = StatoCaricamento.FALLITO, causa = causa) }

    /** Il record non c'è più, o la chiave non vale: se ne crea un altro dalla copia (F-ACQ-08). */
    private fun ricrea(id: String) = cambia(id) { copy(contenutoId = null, chiave = UUID.randomUUID().toString()) }

    /** Riprende da dove si era arrivati. Ogni passo si può ripetere. */
    private suspend fun invia(mio: Turno, da: VoceCaricamento) {
        var voce = da
        val dati = archivio.dati(voce.id)
        if (dati.length() != voce.byte) {
            fallisce(voce.id, CausaCaricamento.COPIA_ROVINATA)
            return
        }
        var ricreata = false
        while (true) {
            val contenutoId = voce.contenutoId
            var scrittura: Caricamento? = null
            if (contenutoId == null) {
                val creato = try {
                    mio.chiama { contenuti.creaContenuto(voce.chiave, corpo(voce, dati)) }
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

    private fun corpo(voce: VoceCaricamento, dati: File) = NuovoContenuto(
        voce.origine,
        lottoId = voce.lottoId,
        dataRiferimento = voce.quando,
        file = if (voce.nota) null else NuovoFile(voce.nome, voce.mime, voce.byte, voce.sha256, voce.consentiDoppione),
        nota = if (voce.nota) NuovaNota(dati.readText()) else null,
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
