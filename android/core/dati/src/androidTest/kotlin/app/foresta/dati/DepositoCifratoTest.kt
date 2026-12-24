package app.foresta.dati

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.security.KeyStore
import javax.crypto.KeyGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Android Keystore esiste solo su un dispositivo: `./gradlew :core:dati:connectedDebugAndroidTest`. */
@RunWith(AndroidJUnit4::class)
class DepositoCifratoTest {
    private val contesto = InstrumentationRegistry.getInstrumentation().targetContext
    private val deposito = DepositoCifrato(contesto)
    private fun suDisco() = contesto.getSharedPreferences("sessione", Context.MODE_PRIVATE).getString("refresh", null)

    @Before
    fun svuota() = deposito.cancella()

    @Test
    fun conservaIlTokenCifrato() {
        assertNull(deposito.leggi())
        deposito.scrivi("refresh-inventato")
        val primo = suDisco()!!
        assertFalse(primo.contains("refresh-inventato"))
        assertEquals("refresh-inventato", DepositoCifrato(contesto).leggi())
        deposito.scrivi("refresh-inventato")
        assertNotEquals("ogni scrittura ha un vettore nuovo", primo, suDisco())
        deposito.cancella()
        assertNull(deposito.leggi())
    }

    @Test
    fun unDatoIllegibileValeComeAssente() {
        deposito.scrivi("refresh-inventato")
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("foresta.sessione")
        assertNull(deposito.leggi())
        assertNull(suDisco())
        contesto.getSharedPreferences("sessione", Context.MODE_PRIVATE).edit().putString("refresh", "x").commit()
        assertNull(deposito.leggi())
    }

    /** Una chiave che c'è ma non funziona, come quelle che alcuni telefoni rovinano con un aggiornamento. */
    @Test
    fun unaChiaveGuastaSiRicrea() {
        fun guasta() {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("foresta.sessione")
            KeyGenerator.getInstance("AES", "AndroidKeyStore").apply {
                init(
                    KeyGenParameterSpec.Builder("foresta.sessione", KeyProperties.PURPOSE_ENCRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_CBC).build(),
                )
            }.generateKey()
        }
        guasta()
        deposito.scrivi("refresh-inventato")
        assertEquals("refresh-inventato", deposito.leggi())
        guasta()
        assertNull(deposito.leggi())
        deposito.scrivi("refresh-inventato-2")
        assertEquals("refresh-inventato-2", DepositoCifrato(contesto).leggi())
    }
}
