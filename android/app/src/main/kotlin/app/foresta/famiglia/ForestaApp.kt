package app.foresta.famiglia

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.work.Configuration
import app.foresta.contratto.models.TipoVoce
import app.foresta.dati.ArchivioListe
import app.foresta.dati.BozzeCifrate
import app.foresta.dati.Caricamenti
import app.foresta.dati.Cifra
import app.foresta.dati.DepositoBozze
import app.foresta.dati.DepositoCifrato
import app.foresta.dati.ErroreForesta
import app.foresta.dati.Foresta
import app.foresta.dati.StatoSessione
import app.foresta.dati.Turno
import app.foresta.dati.cifraCaricamenti
import app.foresta.famiglia.accesso.AccessoGoogle
import app.foresta.famiglia.accesso.CredentialManagerGoogle
import app.foresta.famiglia.audio.ApriAudio
import app.foresta.famiglia.audio.AudioSulTelefono
import app.foresta.famiglia.blocco.Blocco
import app.foresta.famiglia.blocco.Sblocco
import app.foresta.famiglia.blocco.SbloccoDelTelefono
import app.foresta.famiglia.caricamento.AvvisoScanner
import app.foresta.famiglia.caricamento.FabbricaLavori
import app.foresta.famiglia.caricamento.Notifiche
import app.foresta.famiglia.caricamento.ScannerDocumenti
import app.foresta.famiglia.caricamento.ScannerGoogle
import app.foresta.famiglia.caricamento.ScansioniFerme
import app.foresta.famiglia.caricamento.avviaMlKit
import app.foresta.famiglia.caricamento.connesso
import app.foresta.famiglia.caricamento.pianificaCaricamenti
import app.foresta.famiglia.chat.AvvisoVoce
import app.foresta.famiglia.chat.RiconoscimentoVocale
import app.foresta.famiglia.chat.VoceConNota
import app.foresta.famiglia.chat.VoceDelTelefono
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.comuni.aOgniRitorno
import app.foresta.famiglia.comuni.rete
import app.foresta.famiglia.contenuti.Bozze
import app.foresta.famiglia.contenuti.FileAperti
import app.foresta.famiglia.liste.pianificaListe
import app.foresta.famiglia.notifiche.Meta
import app.foresta.famiglia.notifiche.NotificheFamiglia
import app.foresta.famiglia.notifiche.Postino
import app.foresta.famiglia.notifiche.PostinoFirebase
import app.foresta.famiglia.notifiche.Ricezione
import app.foresta.famiglia.registrazione.Microfono
import app.foresta.famiglia.registrazione.MicrofonoDelTelefono
import app.foresta.famiglia.registrazione.NoteVocali
import app.foresta.famiglia.registrazione.Segno
import app.foresta.famiglia.registrazione.ServizioRegistrazione
import app.foresta.famiglia.visore.ApriPagine
import app.foresta.famiglia.visore.ApriSulTelefono
import java.io.File
import java.time.Clock
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Dove andare appena si apre l'app, se lo si è chiesto da fuori. */
sealed interface Verso {
    data object Aggiungi : Verso

    /** La nota vocale in corso. Non accende mai il microfono. */
    data object Registra : Verso

    /** Vale solo per chi l'ha chiesto. [pagina] come in `RottaContenuto`. */
    class Contenuto(val mio: Turno, val id: String, val pagina: Int? = null) : Verso

    /** Da una notifica: vale solo per il membro a cui era arrivata. */
    class Notifica(val membroId: String, val meta: Meta) : Verso {
        fun intento(contesto: Context): Intent {
            val (dove, id) = when (meta) {
                Meta.Home -> "home" to null
                is Meta.Contenuto -> "contenuto" to meta.id
                is Meta.Gruppo -> "gruppo" to meta.notificaId
                is Meta.Voce -> meta.tipo.value to meta.id
            }
            return Intent(contesto, MainActivity::class.java).setAction(AZIONE_NOTIFICA)
                .putExtra("membroId", membroId).putExtra("dove", dove).putExtra("id", id)
                .putExtra("giorno", (meta as? Meta.Voce)?.giorno?.toString())
        }

        companion object {
            /** Chiunque può aprire l'app con questa azione: porta solo identificativi, e ciò che si vede resta di chi è dentro. */
            const val AZIONE_NOTIFICA = "app.foresta.famiglia.NOTIFICA"

            fun da(intento: Intent): Notifica? {
                val id = intento.getStringExtra("id")
                val dove = intento.getStringExtra("dove")
                val meta = when {
                    id == null -> Meta.Home
                    dove == "contenuto" -> Meta.Contenuto(id)
                    dove == "gruppo" -> Meta.Gruppo(id)
                    else -> Meta.Voce(
                        TipoVoce.entries.find { it.value == dove } ?: return null,
                        id,
                        runCatching { LocalDate.parse(intento.getStringExtra("giorno")) }.getOrNull() ?: return null,
                    )
                }
                return Notifica(intento.getStringExtra("membroId") ?: return null, meta)
            }
        }
    }

    companion object {
        /** Non porta dati: chiunque può aprire l'app con questa azione. */
        const val AZIONE_AGGIUNGI = "app.foresta.famiglia.AGGIUNGI"
        const val AZIONE_REGISTRA = "app.foresta.famiglia.REGISTRA"
    }
}

/** Ciò che dura quanto l'app. */
class Dipendenze(
    val foresta: Foresta,
    val google: AccessoGoogle,
    deposito: DepositoBozze,
    /** Dell'applicazione, non di una schermata. */
    val contesto: Context,
    connesso: () -> Boolean = contesto::connesso,
    cifra: Cifra = cifraCaricamenti(),
    pianifica: (Boolean) -> Unit = { subito -> pianificaCaricamenti(contesto, subito) },
    val scanner: ScannerDocumenti = ScannerGoogle(contesto),
    voce: RiconoscimentoVocale = VoceDelTelefono(contesto, contesto.getString(R.string.voce_invito)),
    val pagine: ApriPagine = ApriSulTelefono(contesto),
    /** Si chiede ogni volta: il fuso del telefono può cambiare mentre l'app è aperta. */
    val orologioLocale: () -> Clock = Clock::systemDefaultZone,
    postino: Postino = PostinoFirebase(contesto),
    val audio: ApriAudio = AudioSulTelefono(contesto),
    microfono: Microfono = MicrofonoDelTelefono(contesto),
    servizioRegistrazione: () -> Unit = { ServizioRegistrazione.avvia(contesto) },
    /** Il segno nasce con l'app, prima di queste dipendenze. */
    val registrazioneNascosta: () -> Boolean = { (contesto.applicationContext as ForestaApp).segno.nascosto() },
    pianificaListe: () -> Unit = { pianificaListe(contesto) },
    sblocco: Sblocco = SbloccoDelTelefono(contesto),
    daAcceso: () -> Long = SystemClock::elapsedRealtime,
    rete: Flow<Boolean> = contesto.rete(),
) {
    val blocco = Blocco(sblocco, daAcceso)
    val operazioni = Operazioni(foresta)
    val bozze = Bozze(deposito, operazioni.ambito)
    val file = FileAperti(contesto)

    /** Le copie non finiscono nei backup né su un altro telefono (SPEC 11). */
    val caricamenti = Caricamenti(File(contesto.noBackupFilesDir, "caricamenti"), foresta, connesso = connesso, cifra = cifra, pianifica = pianifica)
    val avvisoScanner = AvvisoScanner(contesto)
    val avvisoVoce = AvvisoVoce(contesto)
    val scansioniFerme = ScansioniFerme(File(contesto.noBackupFilesDir, "scansioni"), foresta, scanner, caricamenti, orologioLocale)
    val noteVocali = NoteVocali(
        foresta, scansioniFerme, microfono, operazioni.ambito, orologioLocale, { contesto.getString(R.string.nota_vocale_nome, it) }, servizioRegistrazione,
        registrazioneNascosta,
    )
    val voce: RiconoscimentoVocale = VoceConNota(voce, noteVocali)
    val notifiche = Notifiche(contesto, caricamenti, connesso)
    val ricezione = Ricezione(contesto, foresta, postino, NotificheFamiglia(contesto, orologioLocale))
    val verso = MutableStateFlow<Verso?>(null)

    init {
        operazioni.ambito.launch { rete.aOgniRitorno(foresta::reteTornata) }
        operazioni.ambito.launch { foresta.statoSessione.collect { if (it is StatoSessione.Assente) blocco.chiudi() } }
        operazioni.ambito.launch { foresta.uscite.collect { bozze.dimenticaTesto(it) } }
        operazioni.ambito.launch { bozze.eliminaScadute(orologioLocale().instant()) }
        operazioni.ambito.launch { cancellaNucleiEliminati() }
        operazioni.ambito.launch(Dispatchers.IO) {
            file.svuota() // Ciò che era rimasto dall'ultima volta, anche se la sessione è già aperta.
            foresta.statoSessione.collect { if (it != StatoSessione.Aperta) file.svuota() }
        }
        operazioni.ambito.launch {
            scanner.svuota(soloVecchie = true)
            // Senza nessuno dentro, ciò che lo scanner non ha consegnato non è più di nessuno.
            foresta.statoSessione.collect { if (it is StatoSessione.Assente) scanner.svuota() }
        }
        operazioni.ambito.launch { combine(foresta.statoSessione, foresta.utente, ::Pair).collect { scansioniFerme.controlla() } }
        // F-ACQ-08: quando si sa chi è entrato, riparte ciò che aveva lasciato. Se nessuno ha aperto l'app, l'ha svegliata Android.
        operazioni.ambito.launch {
            combine(foresta.statoSessione, foresta.utente, ::Pair).collect { caricamenti.riprendi(persona = notifiche.aperture.value > 0) }
        }
        // F-LIS-05: le modifiche alle liste rimaste sul telefono, o appena fatte senza rete, partono anche ad app chiusa.
        operazioni.ambito.launch {
            combine(foresta.statoSessione, foresta.utente, ::Pair).collect {
                try {
                    foresta.liste.apri(foresta.turno)
                } catch (_: ErroreForesta.SessioneFinita) {
                    // È appena uscito.
                }
            }
        }
        operazioni.ambito.launch { foresta.liste.stato.map { it.inAttesa > 0 || it.bloccate }.distinctUntilChanged().collect { if (it) pianificaListe() } }
        notifiche.osserva(operazioni.ambito)
        ricezione.osserva(operazioni.ambito, notifiche.aperture)
    }

    /**
     * F-ESP-02. Ognuno una volta per avvio: ciò che adesso non si apre, o si sta ancora scrivendo, si riprova
     * al prossimo. File aperti, scansioni non consegnate e notifiche spariscono già con la sessione.
     */
    private suspend fun cancellaNucleiEliminati() {
        val fatti = mutableSetOf<String>()
        foresta.daCancellare.collect { nuclei ->
            if (nuclei.isNotEmpty()) foresta.avvia() // Prima bisogna sapere chi è dentro: le sue copie non si toccano.
            nuclei.filter { fatti.add(it.famigliaId) }.forEach { nucleo ->
                bozze.elimina(nucleo.famigliaId, nucleo.utenteId)
                foresta.cancella(nucleo) {
                    val file = caricamenti.eliminaNucleo(nucleo.famigliaId)
                    val ferme = scansioniFerme.eliminaNucleo(nucleo.famigliaId)
                    file && ferme
                }
            }
        }
    }

    suspend fun riprovaCaricamenti() = try {
        foresta.avvia()
        caricamenti.riprova(foresta.turno)
    } catch (_: ErroreForesta) {
        // Non c'è più nessuno: i file aspettano che rientri.
    }
}

/** L'applicazione, per chi la trova da un `Context`. */
interface ConDipendenze {
    val dipendenze: Dipendenze
}

open class ForestaApp : Application(), Configuration.Provider, ConDipendenze {
    lateinit var segno: Segno
        private set

    override fun onCreate() {
        super.onCreate()
        // Sono i processi che leggono PDF e foto: qui non deve partire nient'altro.
        if (getProcessName() != packageName) return
        // Non con le dipendenze: aprendo l'app dall'icona nascono quando la schermata è già cominciata.
        segno = Segno(this)
        // Se Android ha chiuso l'app con lo scanner davanti, al rientro ricrea per prima l'activity di
        // ML Kit, che senza questo lancia. Prima di Continua lo scanner non può essere davanti.
        if (AvvisoScanner(this).lettoDaQualcuno()) avviaMlKit(this)
    }

    override val dipendenze by lazy {
        Dipendenze(
            Foresta(
                BuildConfig.INDIRIZZO_API,
                DepositoCifrato(this),
                copia = BozzeCifrate(this, "copia"),
                modificheListe = ArchivioListe(File(noBackupFilesDir, "liste")),
                eliminati = File(noBackupFilesDir, "nuclei"),
            ),
            CredentialManagerGoogle(this),
            BozzeCifrate(this),
            this,
        )
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(FabbricaLavori { dipendenze }).build()
}
