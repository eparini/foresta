package app.foresta.famiglia.accesso

import android.content.Context
import android.content.MutableContextWrapper
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import app.foresta.dati.Foresta
import app.foresta.dati.Turno
import app.foresta.famiglia.BuildConfig
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException

sealed interface EsitoGoogle {
    /** @property nome come proposta per chi crea la famiglia. Resta in memoria. */
    class Riuscito(val idToken: String, val nome: String?) : EsitoGoogle

    /**
     * Chi accede ha chiuso la finestra, oppure Google o Android l'hanno chiusa da soli, per esempio
     * per confermare l'account: l'eccezione è la stessa, e a distinguerle ci sarebbe solo il messaggio.
     */
    data object NonCompletato : EsitoGoogle
    data object NessunAccount : EsitoGoogle
    data object NonDisponibile : EsitoGoogle
    data object ReteAssente : EsitoGoogle
    data object Errore : EsitoGoogle
}

/** F-NUC-01. */
interface AccessoGoogle {
    /** @param attivita Credential Manager apre le sue finestre da qui. */
    suspend fun chiedi(attivita: Context): EsitoGoogle

    /** Dopo l'uscita, il prossimo accesso ripropone tutti gli account. */
    suspend fun dimentica()
}

/** F-IMP-08. Da lanciare in un ambito che dura più della schermata, che si chiude appena finisce la sessione. */
suspend fun esciDaForesta(mio: Turno, foresta: Foresta, google: AccessoGoogle) {
    foresta.esci(mio)
    google.dimentica()
}

class CredentialManagerGoogle(private val applicazione: Context) : AccessoGoogle {
    private val gestore = CredentialManager.create(applicazione)

    override suspend fun chiedi(attivita: Context): EsitoGoogle {
        // Accesso avviato da un pulsante: propone anche di aggiungere un account al telefono.
        val richiesta = GetCredentialRequest.Builder()
            .addCredentialOption(GetSignInWithGoogleOption.Builder(BuildConfig.GOOGLE_SERVER_CLIENT_ID).build())
            .build()
        return try {
            val credenziale = gestore.getCredential(MutableContextWrapper(attivita), richiesta).credential
            if (credenziale is CustomCredential && credenziale.type in TIPI) {
                val google = GoogleIdTokenCredential.createFrom(credenziale.data)
                EsitoGoogle.Riuscito(google.idToken, google.givenName)
            } else {
                EsitoGoogle.Errore
            }
        } catch (_: GoogleIdTokenParsingException) {
            EsitoGoogle.Errore
        } catch (e: GetCredentialException) {
            // Il messaggio può contenere l'email: non si registra.
            when {
                e is GetCredentialCancellationException -> EsitoGoogle.NonCompletato
                !connesso() -> EsitoGoogle.ReteAssente
                e is NoCredentialException -> EsitoGoogle.NessunAccount
                e is GetCredentialProviderConfigurationException -> EsitoGoogle.NonDisponibile
                e is GetCredentialUnsupportedException -> EsitoGoogle.NonDisponibile
                else -> EsitoGoogle.Errore
            }
        }
    }

    override suspend fun dimentica() {
        try {
            gestore.clearCredentialState(ClearCredentialStateRequest())
        } catch (_: ClearCredentialException) {
            // Conta solo per la scelta dell'account al prossimo accesso.
        }
    }

    private fun connesso(): Boolean {
        val reti = applicazione.getSystemService(ConnectivityManager::class.java)
        return reti.getNetworkCapabilities(reti.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }

    private companion object {
        val TIPI = setOf(
            GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL,
            GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_SIWG_CREDENTIAL,
        )
    }
}
