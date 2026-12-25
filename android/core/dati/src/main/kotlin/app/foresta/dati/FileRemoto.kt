package app.foresta.dati

import app.foresta.contratto.apis.ContenutiApi.VarianteLeggiUrlFile
import app.foresta.contratto.models.CodiceErrore
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.URI
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Un file letto a pezzi, da qualunque punto, senza scaricarlo tutto: per ascoltare un audio (F-SEZ-04).
 * L'indirizzo firmato vale cinque minuti e non esce da qui: quando scade se ne chiede un altro.
 *
 * Le letture sono bloccanti. Si chiama da un thread che può aspettare.
 *
 * @property byte quanto è lungo, secondo il server.
 */
class FileRemoto internal constructor(
    private val foresta: Foresta,
    private val client: OkHttpClient,
    private val mio: Turno,
    private val id: String,
    val byte: Long,
) : Closeable {
    private var indirizzo: URI? = null

    /** Gli ultimi usati: chi legge un audio guarda spesso l'inizio e la fine, oltre al punto in cui è. */
    private val blocchi = object : LinkedHashMap<Long, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>) = size > BLOCCHI
    }

    @Volatile
    private var chiamata: Call? = null

    @Volatile
    private var chiuso = false

    /** Perché l'ultima lettura non è riuscita. Chi riproduce un audio non lo dice: per lui è finito, o rovinato. */
    @Volatile
    var guasto: ErroreForesta? = null
        private set

    /**
     * Mette in [dati], da [da], al massimo [quanti] byte.
     *
     * @return quanti ne ha messi, o -1 se il file finisce prima di [posizione].
     */
    fun leggi(posizione: Long, dati: ByteArray, da: Int, quanti: Int): Int = synchronized(blocchi) {
        if (posizione >= byte) return -1
        val numero = posizione / BLOCCO
        try {
            val blocco = blocchi.getOrPut(numero) { scarica(numero * BLOCCO, minOf(BLOCCO.toLong(), byte - numero * BLOCCO).toInt()) }
            guasto = null
            val inizio = (posizione % BLOCCO).toInt()
            val letti = minOf(quanti, blocco.size - inizio)
            blocco.copyInto(dati, da, inizio, inizio + letti)
            letti
        } catch (e: ErroreForesta) {
            guasto = e
            throw e
        }
    }

    private fun scarica(da: Long, quanti: Int): ByteArray {
        var rinnovato = false
        while (true) {
            val dove = indirizzo ?: runBlocking { foresta.leggiInSessione(mio) { contenuti.leggiUrlFile(id, VarianteLeggiUrlFile.originale) } }.url
                .also { indirizzo = it; rinnovato = true }
            try {
                val richiesta = client.newCall(Request.Builder().url(dove.toString()).header("Range", "bytes=$da-${da + quanti - 1}").build())
                chiamata = richiesta
                if (chiuso) throw IOException("Chiuso")
                richiesta.execute().use {
                    if (it.isSuccessful) {
                        val corpo = it.body.byteStream()
                        if (it.code != PARZIALE) corpo.salta(da) // Chi non conosce gli intervalli manda tutto.
                        return corpo.esatti(quanti)
                    }
                    indirizzo = null
                    // Scaduto: con uno appena chiesto non servirebbe riprovare.
                    if (rinnovato || it.code !in SCADUTO) throw ErroreForesta.Rifiutato(it.code, CodiceErrore.errore_interno)
                }
            } catch (e: IOException) {
                throw ErroreForesta.ReteAssente(e)
            } catch (e: IllegalArgumentException) {
                throw ErroreForesta.Imprevisto(e)
            }
        }
    }

    private fun InputStream.salta(quanti: Long) {
        var restano = quanti
        val cestino = ByteArray(DEFAULT_BUFFER_SIZE)
        while (restano > 0) {
            val letti = read(cestino, 0, minOf(restano, cestino.size.toLong()).toInt())
            if (letti < 0) throw EOFException()
            restano -= letti
        }
    }

    private fun InputStream.esatti(quanti: Int): ByteArray {
        val dati = ByteArray(quanti)
        var letti = 0
        while (letti < quanti) {
            val nuovi = read(dati, letti, quanti - letti)
            if (nuovi < 0) throw EOFException()
            letti += nuovi
        }
        return dati
    }

    /** Chi sta leggendo si interrompe. */
    override fun close() {
        chiuso = true
        chiamata?.cancel()
    }

    private companion object {
        const val BLOCCO = 256 * 1024
        const val BLOCCHI = 8
        const val PARZIALE = 206
        val SCADUTO = setOf(401, 403)
    }
}
