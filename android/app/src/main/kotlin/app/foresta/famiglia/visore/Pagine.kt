package app.foresta.famiglia.visore

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.foresta.dati.FormatoFile
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** @property testo vuoto se non ce n'è, nullo se non si può sapere. */
class PaginaVista(val immagine: ImageBitmap, val testo: String?)

/** Un documento aperto. Si usa dal thread principale. */
interface Pagine {
    val quante: Int

    /** Nullo se non si riesce a mostrarla. */
    suspend fun pagina(indice: Int, larghezza: Int): PaginaVista?

    fun chiudi()
}

class NonMostrabile(val guasto: Guasto) : Exception()

fun interface ApriPagine {
    /** @throws NonMostrabile */
    suspend fun apri(file: File, mime: String): Pagine
}

class ApriSulTelefono(private val contesto: Context) : ApriPagine {
    override suspend fun apri(file: File, mime: String): Pagine {
        val isolato = Isolato(contesto, file, foto = FormatoFile.immagine(mime), heic = FormatoFile.heic(mime))
        try {
            coroutineScope {
                var aperto = false
                // Se la lettura si blocca, chi se ne va la interrompe.
                val guardia = launch {
                    try {
                        awaitCancellation()
                    } finally {
                        if (!aperto) isolato.chiudi()
                    }
                }
                isolato.apri()
                aperto = true
                guardia.cancel()
            }
        } catch (e: Throwable) {
            isolato.chiudi()
            throw e
        }
        return isolato
    }
}

/** Il documento letto da [LettoreServizio]. Una richiesta alla volta: chi scorre veloce non ne accumula. */
private class Isolato(
    private val contesto: Context,
    private val file: File,
    private val foto: Boolean,
    private val heic: Boolean,
) : Pagine {
    private val coda = Mutex()
    private var legame: Legame? = null
    private var chiuso = false

    override var quante = 0
        private set

    suspend fun apri() {
        coda.withLock {
            try {
                collega()
            } catch (_: RemoteException) {
                throw NonMostrabile(Guasto.INTERROTTO)
            }
        }
    }

    override suspend fun pagina(indice: Int, larghezza: Int): PaginaVista? = coda.withLock {
        try {
            // Android può aver chiuso il lettore mentre l'app era in secondo piano: se ne apre un altro.
            val lettore = legame?.takeIf { it.vivo } ?: collega()
            lettore.chiedi { it.vista(indice, larghezza) }
        } catch (_: RemoteException) {
            null // Questa pagina lo ha fatto cadere, o ci metteva troppo. Le altre si provano ancora.
        } catch (_: NonMostrabile) {
            null
        }
    }

    /** Un'immagine più grande del chiesto, da un processo compromesso, farebbe cadere chi la disegna. */
    private fun ILettore.vista(indice: Int, larghezza: Int): PaginaVista? {
        val immagine = pagina(indice, larghezza)?.takeIf { it.width.toLong() * it.height <= PIXEL_MASSIMI } ?: return null
        return PaginaVista(immagine.asImageBitmap(), testo(indice))
    }

    private suspend fun collega(): Legame {
        legame?.sciogli()
        if (chiuso) throw RemoteException()
        val nuovo = Legame(contesto, heic)
        legame = nuovo
        var aperto = false
        try {
            val esito = nuovo.chiedi { lettore ->
                try {
                    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { lettore.apri(it, foto) }
                } catch (_: IOException) {
                    LettoreServizio.ROVINATO
                }
            }
            if (esito <= 0) throw NonMostrabile(guasto(esito))
            quante = esito
            aperto = true
            return nuovo
        } finally {
            // Anche se chi chiedeva se n'è andato a metà: un lettore vivo ma vuoto non mostrerebbe più niente.
            if (!aperto) nuovo.sciogli()
        }
    }

    private fun guasto(esito: Int) = when (esito) {
        LettoreServizio.PROTETTO -> Guasto.PROTETTO
        LettoreServizio.TROPPO_GRANDE -> Guasto.TROPPO_GRANDE
        else -> Guasto.ROVINATO
    }

    override fun chiudi() {
        chiuso = true
        legame?.sciogli()
    }
}

/** Un processo di [LettoreServizio] tutto suo, che finisce con [sciogli]. */
private class Legame(private val contesto: Context, heic: Boolean) : ServiceConnection {
    private val pronto = CompletableDeferred<ILettore>()
    private val sveglia = Handler(Looper.getMainLooper())

    private var sciolto = false
    private var servizio: IBinder? = null

    /** Che il processo è caduto lo sa prima il binder, poi [onServiceDisconnected]. */
    val vivo get() = !sciolto && servizio?.isBinderAlive != false

    init {
        val riuscito = if (heic) {
            contesto.bindService(Intent(contesto, LettoreHeic::class.java), this, Context.BIND_AUTO_CREATE)
        } else {
            contesto.bindIsolatedService(
                Intent(contesto, LettoreServizio::class.java),
                Context.BIND_AUTO_CREATE,
                UUID.randomUUID().toString().replace("-", ""),
                contesto.mainExecutor,
                this,
            )
        }
        if (!riuscito) sciogli()
    }

    override fun onServiceConnected(nome: ComponentName?, servizio: IBinder?) {
        this.servizio = servizio
        pronto.complete(ILettore.Stub.asInterface(servizio))
    }

    /** Il processo è caduto. Senza sciogliere, Android lo riaprirebbe vuoto. */
    override fun onServiceDisconnected(nome: ComponentName?) = sciogli()

    /** @throws RemoteException se il processo cade, non risponde in tempo o risponde male. */
    suspend fun <T> chiedi(domanda: (ILettore) -> T): T {
        val scadenza = Runnable(::sciogli)
        sveglia.postDelayed(scadenza, ATTESA)
        try {
            val servizio = pronto.await()
            return withContext(Dispatchers.IO) {
                try {
                    domanda(servizio)
                } catch (_: RuntimeException) {
                    // Un errore passato dal processo, o un'immagine che non si può ricevere. Qui dentro non si sospende: non è un annullamento.
                    throw RemoteException()
                }
            }
        } finally {
            sveglia.removeCallbacks(scadenza)
        }
    }

    fun sciogli() {
        if (sciolto) return
        sciolto = true
        contesto.unbindService(this)
        pronto.completeExceptionally(RemoteException())
    }

    private companion object {
        /** Anche una pagina pesante su un telefono lento ci mette molto meno. */
        const val ATTESA = 20_000L
    }
}
