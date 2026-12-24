package app.foresta.famiglia

import android.app.Application
import android.content.Context
import androidx.test.runner.AndroidJUnitRunner
import androidx.work.Configuration
import app.foresta.famiglia.caricamento.FabbricaLavori
import java.io.File

/** Le prove sul telefono non parlano mai con un server vero. */
class Corridore : AndroidJUnitRunner() {
    override fun newApplication(caricatore: ClassLoader?, nome: String?, contesto: Context?): Application =
        super.newApplication(caricatore, AppSulTelefono::class.java.name, contesto)
}

/** L'app, con WorkManager vero, e finti il server e lo scanner. */
class AppSulTelefono : Application(), Configuration.Provider, ConDipendenze {
    lateinit var finto: BackendFinto
        private set
    lateinit var scanner: ScannerFinto
        private set
    override lateinit var dipendenze: Dipendenze
        private set

    /** Con una persona già dentro e la coda vuota. */
    fun daCapo() {
        File(noBackupFilesDir, "caricamenti").deleteRecursively()
        finto = BackendFinto().conFamiglia()
        scanner = ScannerFinto(this)
        dipendenze = Dipendenze(finto.foresta(DepositoFinto("refresh")), GoogleFinto(), BozzeFinte(), this, scanner = scanner)
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(FabbricaLavori { dipendenze }).build()
}
