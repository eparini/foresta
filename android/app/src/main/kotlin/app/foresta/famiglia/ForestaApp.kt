package app.foresta.famiglia

import android.app.Application
import android.content.Context
import app.foresta.dati.BozzeCifrate
import app.foresta.dati.DepositoBozze
import app.foresta.dati.DepositoCifrato
import app.foresta.dati.Foresta
import app.foresta.dati.StatoSessione
import app.foresta.famiglia.accesso.AccessoGoogle
import app.foresta.famiglia.accesso.CredentialManagerGoogle
import app.foresta.famiglia.comuni.Operazioni
import app.foresta.famiglia.contenuti.Bozze
import app.foresta.famiglia.contenuti.FileAperti
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Ciò che dura quanto l'app. */
class Dipendenze(val foresta: Foresta, val google: AccessoGoogle, deposito: DepositoBozze, contesto: Context) {
    val operazioni = Operazioni(foresta.statoSessione)
    val bozze = Bozze(deposito, operazioni.ambito)
    val file = FileAperti(contesto)

    init {
        // Lo stato di partenza conta come una sessione finita: all'avvio si toglie ciò che era rimasto.
        operazioni.ambito.launch(Dispatchers.IO) {
            foresta.statoSessione.collect { if (it != StatoSessione.Aperta) file.svuota() }
        }
    }
}

class ForestaApp : Application() {
    val dipendenze by lazy {
        Dipendenze(
            Foresta(BuildConfig.INDIRIZZO_API, DepositoCifrato(this)),
            CredentialManagerGoogle(this),
            BozzeCifrate(this),
            this,
        )
    }
}
