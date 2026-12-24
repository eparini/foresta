package app.foresta.famiglia

import android.app.Application
import app.foresta.dati.DepositoCifrato
import app.foresta.dati.Foresta
import app.foresta.famiglia.accesso.AccessoGoogle
import app.foresta.famiglia.accesso.CredentialManagerGoogle

/** Ciò che dura quanto l'app. */
class Dipendenze(val foresta: Foresta, val google: AccessoGoogle)

class ForestaApp : Application() {
    val dipendenze by lazy {
        Dipendenze(Foresta(BuildConfig.INDIRIZZO_API, DepositoCifrato(this)), CredentialManagerGoogle(this))
    }
}
