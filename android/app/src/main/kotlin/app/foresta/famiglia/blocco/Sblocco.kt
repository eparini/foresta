package app.foresta.famiglia.blocco

import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import app.foresta.famiglia.R

/** Solo [RIUSCITO] apre: un guasto del sensore non vale come un telefono senza blocco. */
enum class EsitoSblocco { RIUSCITO, ANNULLATO, TROPPI_TENTATIVI, NON_RIUSCITO }

/** Impronta, volto o PIN del telefono: l'app non ha un PIN suo (F-SIC-01). */
interface Sblocco {
    /** Falso se il telefono non ha un blocco schermo. Si chiede ogni volta: si mette e si toglie dalle impostazioni. */
    val serve: Boolean

    /** @return per ritirare la richiesta. */
    fun chiedi(soloPin: Boolean, esito: (EsitoSblocco) -> Unit): () -> Unit
}

class SbloccoDelTelefono(private val contesto: Context) : Sblocco {
    override val serve get() = contesto.getSystemService(KeyguardManager::class.java).isDeviceSecure

    override fun chiedi(soloPin: Boolean, esito: (EsitoSblocco) -> Unit): () -> Unit {
        val annulla = CancellationSignal()
        BiometricPrompt.Builder(contesto)
            .setTitle(contesto.getString(R.string.sblocca_titolo))
            // Da Android 11 si possono chiedere insieme. Con il PIN non è ammesso un pulsante per rinunciare: c'è Indietro.
            .setAllowedAuthenticators(if (soloPin) Authenticators.DEVICE_CREDENTIAL else Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL)
            .setConfirmationRequired(false)
            .build()
            .authenticate(
                annulla,
                contesto.mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = esito(EsitoSblocco.RIUSCITO)
                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) = esito(esitoDi(errorCode))
                },
            )
        return annulla::cancel
    }
}

internal fun esitoDi(errore: Int) = when (errore) {
    BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, BiometricPrompt.BIOMETRIC_ERROR_CANCELED -> EsitoSblocco.ANNULLATO
    BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT, BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT_PERMANENT -> EsitoSblocco.TROPPI_TENTATIVI
    else -> EsitoSblocco.NON_RIUSCITO
}
