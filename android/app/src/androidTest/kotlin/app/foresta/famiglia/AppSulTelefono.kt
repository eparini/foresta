package app.foresta.famiglia

import android.app.Application
import android.content.Context
import androidx.test.runner.AndroidJUnitRunner
import androidx.work.Configuration
import app.foresta.dati.cifraCaricamenti
import app.foresta.famiglia.caricamento.FabbricaLavori
import java.io.File

/** Le prove sul telefono non parlano mai con un server vero. */
class Corridore : AndroidJUnitRunner() {
    override fun newApplication(caricatore: ClassLoader?, nome: String?, contesto: Context?): Application =
        super.newApplication(caricatore, AppSulTelefono::class.java.name, contesto)
}

/** L'app, con WorkManager, servizio e Keystore veri, e finti il server e lo scanner. */
class AppSulTelefono : Application(), Configuration.Provider, ConDipendenze {
    lateinit var finto: BackendFinto
        private set
    lateinit var scanner: ScannerFinto
        private set
    lateinit var postino: PostinoFinto
        private set
    override lateinit var dipendenze: Dipendenze
        private set

    /** Quella che l'app crede di vedere: spegnere quella vera taglierebbe fuori anche il server finto. */
    @Volatile
    var rete = true

    /** Con una persona già dentro e la coda vuota. */
    fun daCapo() {
        File(noBackupFilesDir, "caricamenti").deleteRecursively()
        File(noBackupFilesDir, "scansioni").deleteRecursively()
        rete = true
        finto = BackendFinto().conFamiglia()
        scanner = ScannerFinto(this)
        postino = PostinoFinto()
        val foresta = finto.foresta(DepositoFinto("refresh"))
        dipendenze = Dipendenze(foresta, GoogleFinto(), BozzeFinte(), this, { rete }, cifraCaricamenti(), scanner = scanner, postino = postino)
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(FabbricaLavori { dipendenze }).build()
}
