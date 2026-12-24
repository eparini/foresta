package app.foresta.famiglia

import android.app.Application
import app.foresta.dati.DepositoCifrato
import app.foresta.dati.Foresta
import app.foresta.famiglia.accesso.AccessoGoogle
import app.foresta.famiglia.accesso.CredentialManagerGoogle
import app.foresta.famiglia.comuni.Operazioni

/** Ciò che dura quanto l'app. */
class Dipendenze(val foresta: Foresta, val google: AccessoGoogle, val operazioni: Operazioni = Operazioni(foresta.statoSessione))

class ForestaApp : Application() {
    val dipendenze by lazy {
        Dipendenze(Foresta(BuildConfig.INDIRIZZO_API, DepositoCifrato(this)), CredentialManagerGoogle(this))
    }
}
