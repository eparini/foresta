package app.foresta.famiglia

import android.app.Application
import app.foresta.contratto.models.Membro
import app.foresta.dati.ArchivioListe
import app.foresta.dati.Foresta
import app.foresta.famiglia.comuni.Lettore
import app.foresta.famiglia.comuni.ModelloAzioni
import app.foresta.famiglia.comuni.oggiARoma
import java.nio.file.Files
import java.time.Clock
import java.time.LocalDate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.rules.ExternalResource
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** Un server finto e l'app che gli parla, per le prove dei modelli. */
class Banco : ExternalResource() {
    val backend = BackendFinto()
    lateinit var foresta: Foresta
        private set
    lateinit var dipendenze: Dipendenze
        private set
    val operazioni get() = dipendenze.operazioni
    private val contesto: Application get() = RuntimeEnvironment.getApplication()

    fun entra(vararg membri: Membro, modificheListe: ArchivioListe = ArchivioListe(Files.createTempDirectory("liste").toFile(), CifraFinta())) {
        backend.conFamiglia(*membri)
        this.modificheListe = modificheListe
        riapri()
        backend.richieste.clear()
    }

    /** Se il telefono ha la rete, per ciò che ne sa lui. */
    val rete = MutableStateFlow(true)

    /** Le letture rimaste sul telefono. */
    val copia = BozzeFinte()
    private val deposito = DepositoFinto("refresh")
    private lateinit var modificheListe: ArchivioListe

    /** Un processo nuovo sullo stesso telefono. */
    fun riapri(orologio: Clock = Clock.systemUTC()) {
        foresta = backend.foresta(deposito, copia, orologio, modificheListe)
        runBlocking {
            foresta.avvia()
            foresta.aggiorna()
        }
        dipendenze = backend.segui(Dipendenze(foresta, GoogleFinto(), BozzeFinte(), contesto, pianificaListe = {}, rete = rete)) // Senza WorkManager, che qui non parte.
        gira()
    }

    fun cambiaPersona() = runBlocking {
        foresta.esci(foresta.turno)
        foresta.accedi("token-inventato")
    }

    fun gira() = shadowOf(contesto.mainLooper).idle()

    /** Il limite serve solo a non restare appesi. */
    fun finche(motivo: String, condizione: () -> Boolean) {
        val limite = System.nanoTime() + LIMITE * 1_000_000
        while (!condizione()) {
            gira()
            check(System.nanoTime() < limite) { "Non è successo: $motivo" }
            Thread.sleep(5)
        }
    }

    fun fino(modello: ModelloAzioni) = finche("fine dell'azione") { !modello.azione.value.inCorso }

    fun fino(lettore: Lettore<*>) = finche("fine della lettura") { lettore.stato.value.run { !inCorso && (dati != null || errore != null) } }

    fun richieste(metodo: String, percorso: String) =
        backend.richieste.count { it.method == metodo && it.url.encodedPath == "/v1/$percorso" }

    override fun after() = backend.close()
}
