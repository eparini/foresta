package app.foresta.famiglia

import app.foresta.contratto.models.Caricamento
import app.foresta.contratto.models.Categoria
import app.foresta.contratto.models.Contenuto
import app.foresta.contratto.models.ContenutoCreato
import app.foresta.contratto.models.Elaborazione
import app.foresta.contratto.models.FileContenuto
import app.foresta.contratto.models.NuovoContenuto
import app.foresta.contratto.models.NuovoFile
import app.foresta.contratto.models.Origine
import app.foresta.contratto.models.PassoElaborazione
import app.foresta.contratto.models.StatoContenuto
import java.net.URI
import java.security.MessageDigest
import java.time.OffsetDateTime
import java.time.ZoneOffset
import mockwebserver3.RecordedRequest

/** Le regole di `ServizioContenuti` sui file, e l'archivio che riceve i byte (SPEC 8.1). */
class CaricamentiFinti(private val backend: BackendFinto) {
    class Arrivato(val byte: ByteArray, val dimensione: Long)

    private class Atteso(val corpo: NuovoFile, val autore: String, var firma: Int = 0)

    private val attesi = mutableMapOf<String, Atteso>()
    private val chiavi = mutableMapOf<String, Pair<NuovoContenuto, String>>()

    /** Ciò che c'è nell'archivio, per contenuto. */
    val archivio = mutableMapOf<String, Arrivato>()

    /** Quante delle prossime scritture trovano l'URL scaduto. */
    var scaduti = 0

    /** Quante delle prossime scritture arrivano rovinate. */
    var rovinati = 0

    /** I file, per nome, la cui scrittura perde sempre la connessione. */
    var interrotti: Set<String> = emptySet()

    /** I file, per nome, la cui conferma non ha mai risposta. */
    var muti: Set<String> = emptySet()

    /** Quante scritture sono arrivate in fondo. */
    var scritture = 0
        private set

    /** Quante volte ogni contenuto è stato accettato. */
    val accettati = mutableListOf<String>()

    /** Come `ServizioContenuti.Crea`. */
    fun crea(chiave: String, corpo: NuovoContenuto): ContenutoCreato {
        val file = corpo.file!!
        chiavi[chiave]?.let { (prima, id) ->
            if (prima != corpo) throw Rifiuto(409, "chiave_riutilizzata")
            val attuale = backend.contenuti.tutti.find { it.id == id } ?: throw Rifiuto(409, "stato_non_compatibile")
            return ContenutoCreato(attuale, if (attuale.stato == StatoContenuto.in_caricamento) firma(id) else null)
        }
        val origini = setOf(Origine.condivisione, Origine.scanner, Origine.registrazione, Origine.file)
        if (corpo.nota != null || corpo.origine !in origini || file.nomeOriginale.trim().length !in 1..255 || file.byte < 1 ||
            !Regex("[0-9a-f]{64}").matches(file.sha256) || !Regex("[a-z0-9][a-z0-9!#$&^_.+-]*/[a-z0-9][a-z0-9!#$&^_.+-]*").matches(file.mime)
        ) {
            throw Rifiuto(400, "dati_non_validi")
        }
        if (file.byte > massimo(file.mime)) throw Rifiuto(413, "file_troppo_grande")
        if (file.consentiDoppione != true) {
            attesi.entries.find { (id, a) -> a.corpo.sha256 == file.sha256 && backend.contenuti.tutti.any { it.id == id && it.eliminatoIl == null } }
                ?.let { throw Rifiuto(409, "file_gia_presente", it.key) }
        }
        val nuovo = backend.contenuti.aggiungi(
            file.nomeOriginale,
            if (file.mime.startsWith("image/")) Categoria.immagine else Categoria.documento,
            StatoContenuto.in_caricamento,
            autore = backend.famiglia!!.membri.single { it.id == backend.io.membroId },
        ) {
            copy(
                origine = corpo.origine,
                lottoId = corpo.lottoId,
                dataRiferimento = corpo.dataRiferimento ?: creatoIl,
                file = FileContenuto(file.nomeOriginale, file.mime, file.byte, null, null, false, !file.mime.startsWith("audio/")),
            )
        }
        attesi[nuovo.id] = Atteso(file, backend.io.membroId!!)
        chiavi[chiave] = corpo to nuovo.id
        return ContenutoCreato(nuovo, firma(nuovo.id))
    }

    fun rinnova(id: String): Caricamento {
        if (backend.contenuti.leggi(id).stato != StatoContenuto.in_caricamento) throw Rifiuto(409, "stato_non_compatibile")
        return firma(id)
    }

    fun completa(id: String): Contenuto {
        val contenuto = backend.contenuti.leggi(id)
        if (contenuto.stato != StatoContenuto.in_caricamento) return contenuto
        val arrivato = archivio[id] ?: throw Rifiuto(409, "file_mancante")
        val atteso = attesi.getValue(id).corpo
        if (arrivato.dimensione != atteso.byte || impronta(arrivato.byte) != atteso.sha256 || !compatibile(arrivato.byte, atteso.mime)) {
            throw Rifiuto(409, "file_non_corrispondente")
        }
        accettati += id
        backend.contenuti.cambiaAltrove(id) {
            copy(stato = StatoContenuto.in_elaborazione, elaborazione = Elaborazione(false, PassoElaborazione.in_coda, null, null))
        }
        return backend.contenuti.di(id)
    }

    fun muto(id: String) = attesi[id]?.corpo?.nomeOriginale in muti

    /** Lo stato HTTP dell'archivio. Nullo se la connessione cade. */
    fun scrivi(r: RecordedRequest): Int? {
        val id = r.url.pathSegments.last()
        val atteso = attesi[id]
        if (atteso?.corpo?.nomeOriginale in interrotti) return null
        if (scaduti > 0) {
            scaduti--
            return 403
        }
        if (atteso == null || r.url.queryParameter("firma") != "${atteso.firma}" || r.headers["Authorization"] != null) return 403
        if (r.headers["Content-Type"] != atteso.corpo.mime || r.headers["x-ms-blob-type"] != "BlockBlob") return 400
        val byte = r.body!!.toByteArray()
        if (rovinati > 0) {
            rovinati--
            byte[0]++
        }
        archivio[id] = Arrivato(byte, r.bodySize)
        scritture++
        return 201
    }

    /** Il job che toglie i record incompleti dopo 24 ore. */
    fun togliIncompleti() = synchronized(backend) {
        backend.contenuti.tutti.filter { it.stato == StatoContenuto.in_caricamento }.forEach { backend.contenuti.dimentica(it.id) }
    }

    /** Il server non riconosce più le `Idempotency-Key`. */
    fun dimenticaChiavi() = chiavi.clear()

    private fun firma(id: String): Caricamento {
        val atteso = attesi.getValue(id)
        atteso.firma++
        return Caricamento(
            URI("http://10.0.2.2:8080/carico/$id?firma=${atteso.firma}"),
            Caricamento.Metodo.PUT,
            mapOf("Content-Type" to atteso.corpo.mime, "x-ms-blob-type" to "BlockBlob"),
            OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(15),
        )
    }

    private fun massimo(mime: String) = (if (mime.startsWith("audio/")) 100L else 50L) * 1024 * 1024

    /** Una firma di un'altra categoria smentisce il tipo dichiarato. */
    private fun compatibile(byte: ByteArray, mime: String): Boolean {
        val testa = String(byte.copyOf(minOf(byte.size, 8)), Charsets.ISO_8859_1)
        val reale = when {
            testa.startsWith("%PDF-") || testa.startsWith("PK\u0003\u0004") -> "application/"
            testa.startsWith("\u00FF\u00D8\u00FF") || testa.startsWith("\u0089PNG") -> "image/"
            testa.startsWith("OggS") -> "audio/"
            else -> return true
        }
        return mime.startsWith(reale) || mime == "text/plain" && reale == "application/" || mime == "application/octet-stream"
    }

    companion object {
        fun impronta(byte: ByteArray) = MessageDigest.getInstance("SHA-256").digest(byte).toHexString()
    }
}
