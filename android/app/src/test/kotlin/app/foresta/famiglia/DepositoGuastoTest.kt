package app.foresta.famiglia

import app.foresta.dati.DepositoCifrato
import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.ProviderException
import java.security.Security
import java.security.cert.Certificate
import java.util.Collections
import java.util.Date
import java.util.Enumeration
import javax.crypto.spec.SecretKeySpec
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** SPEC 11, F-NUC-08: un Keystore che sbaglia una volta non costa un nuovo accesso. */
@RunWith(RobolectricTestRunner::class)
class DepositoGuastoTest {
    private val deposito = DepositoCifrato(RuntimeEnvironment.getApplication())

    @Before
    fun prepara() {
        Security.addProvider(KeystoreFinto())
        ArchivioFinto.guasti = 0
        ArchivioFinto.eliminata = false
        deposito.scrivi("refresh-inventato")
    }

    @After
    fun togli() = Security.removeProvider("AndroidKeyStore")

    @Test
    fun `un guasto passeggero non elimina niente`() {
        ArchivioFinto.guasti = 1
        assertEquals("refresh-inventato", deposito.leggi())
        assertFalse(ArchivioFinto.eliminata)
    }

    @Test
    fun `dopo due guasti si torna all'accesso`() {
        ArchivioFinto.guasti = 2
        assertNull(deposito.leggi())
        assertTrue(ArchivioFinto.eliminata)
        assertNull(deposito.leggi())
    }
}

@Suppress("DEPRECATION")
private class KeystoreFinto : Provider("AndroidKeyStore", 1.0, "Solo per le prove") {
    init {
        put("KeyStore.AndroidKeyStore", ArchivioFinto::class.java.name)
    }
}

/** Una chiave sola, che non si legge per le prossime [guasti] volte. */
class ArchivioFinto : KeyStoreSpi() {
    override fun engineGetKey(alias: String?, password: CharArray?): Key {
        if (guasti > 0) {
            guasti--
            throw ProviderException("inventato")
        }
        return SecretKeySpec(ByteArray(32) { 7 }, "AES")
    }

    override fun engineDeleteEntry(alias: String?) {
        eliminata = true
    }

    override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit
    override fun engineStore(stream: OutputStream?, password: CharArray?) = Unit
    override fun engineGetCertificateChain(alias: String?): Array<Certificate>? = null
    override fun engineGetCertificate(alias: String?): Certificate? = null
    override fun engineGetCreationDate(alias: String?): Date? = null
    override fun engineSetKeyEntry(alias: String?, key: Key?, password: CharArray?, chain: Array<Certificate>?) = Unit
    override fun engineSetKeyEntry(alias: String?, key: ByteArray?, chain: Array<Certificate>?) = Unit
    override fun engineSetCertificateEntry(alias: String?, cert: Certificate?) = Unit
    override fun engineAliases(): Enumeration<String> = Collections.emptyEnumeration()
    override fun engineContainsAlias(alias: String?) = true
    override fun engineSize() = 1
    override fun engineIsKeyEntry(alias: String?) = true
    override fun engineIsCertificateEntry(alias: String?) = false
    override fun engineGetCertificateAlias(cert: Certificate?): String? = null

    companion object {
        var guasti = 0
        var eliminata = false
    }
}
