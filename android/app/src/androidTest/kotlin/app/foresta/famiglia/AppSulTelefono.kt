package app.foresta.famiglia

import android.app.Application
import android.content.Context
import android.os.SystemClock
import androidx.test.runner.AndroidJUnitRunner
import app.foresta.dati.cifraCaricamenti
import java.io.File

/** Le prove sul telefono non parlano mai con un server vero. */
class Corridore : AndroidJUnitRunner() {
    override fun newApplication(caricatore: ClassLoader?, nome: String?, contesto: Context?): Application =
        super.newApplication(caricatore, AppSulTelefono::class.java.name, contesto)
}

/** L'app, con WorkManager, servizio e Keystore veri, e finti il server e lo scanner. Parte come quella vera. */
class AppSulTelefono : ForestaApp() {
    lateinit var finto: BackendFinto
        private set
    lateinit var scanner: ScannerFinto
        private set
    lateinit var postino: PostinoFinto
        private set
    private lateinit var pigre: Lazy<Dipendenze>

    /** Come nell'app vera nascono la prima volta che servono, anche dopo che una schermata è cominciata. */
    override val dipendenze get() = pigre.value

    /** Quella che l'app crede di vedere: spegnere quella vera taglierebbe fuori anche il server finto. */
    @Volatile
    var rete = true

    /** Millisecondi da aggiungere al tempo del telefono, per il blocco dopo cinque minuti. */
    @Volatile
    var trascorso = 0L

    /** Con una persona già dentro e la coda vuota. */
    fun daCapo() {
        File(noBackupFilesDir, "caricamenti").deleteRecursively()
        File(noBackupFilesDir, "scansioni").deleteRecursively()
        rete = true
        finto = BackendFinto().conFamiglia()
        scanner = ScannerFinto(this)
        postino = PostinoFinto()
        val foresta = finto.foresta(DepositoFinto("refresh"))
        pigre = lazy { Dipendenze(foresta, GoogleFinto(), BozzeFinte(), this, { rete }, cifraCaricamenti(), scanner = scanner, postino = postino, daAcceso = { SystemClock.elapsedRealtime() + trascorso }) }
    }
}
