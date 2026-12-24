package app.foresta.dati

/**
 * Formati di F-ACQ-02 e limiti di F-ACQ-03. Le firme sono quelle del server, che rifiuta un file se il
 * tipo dichiarato è di un'altra categoria: le app di origine sbagliano spesso, o mentono, e il tipo da
 * dichiarare si decide qui.
 */
object FormatoFile {
    private const val PDF = "application/pdf"
    private const val DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    private const val XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    private const val HEIC = "image/heic"
    private const val TESTO = "text/plain"
    private const val GENERICO = "application/octet-stream"
    private const val MEGA = 1024 * 1024L

    /** Quanti byte iniziali servono a [riconosci]. */
    const val BYTE_INIZIALI = 1024

    /** [A] F-ACQ-03. La durata di un audio la controlla il server quando lo legge. */
    const val FILE_MASSIMI = 30
    const val MASSIMO_DOCUMENTO = 50 * MEGA
    const val MASSIMO_AUDIO = 100 * MEGA

    private val nomi = mapOf(
        PDF to "PDF", DOCX to "Word", XLSX to "Excel", TESTO to "TXT", "image/jpeg" to "JPEG", "image/png" to "PNG",
        "image/webp" to "WebP", HEIC to "HEIC", "audio/ogg" to "OGG", "audio/mp4" to "M4A", "audio/mpeg" to "MP3",
        "audio/aac" to "AAC", "audio/wav" to "WAV", "audio/amr" to "AMR",
    )
    private val sinonimi = mapOf(
        "image/jpg" to "image/jpeg", "image/heif" to "image/heic",
        "audio/opus" to "audio/ogg", "application/ogg" to "audio/ogg",
        "audio/m4a" to "audio/mp4", "audio/x-m4a" to "audio/mp4", "audio/mp3" to "audio/mpeg",
        "audio/x-aac" to "audio/aac", "audio/aacp" to "audio/aac", "audio/aac-adts" to "audio/aac",
        "audio/x-wav" to "audio/wav", "audio/wave" to "audio/wav", "audio/vnd.wave" to "audio/wav",
        "audio/amr-wb" to "audio/amr", "audio/3gpp" to "audio/amr",
    )
    private val estensioni = mapOf(
        "pdf" to PDF, "docx" to DOCX, "xlsx" to XLSX, "txt" to TESTO, "jpg" to "image/jpeg", "jpeg" to "image/jpeg",
        "png" to "image/png", "webp" to "image/webp", "heic" to "image/heic", "heif" to "image/heic", "ogg" to "audio/ogg",
        "opus" to "audio/ogg", "m4a" to "audio/mp4", "mp3" to "audio/mpeg", "aac" to "audio/aac", "wav" to "audio/wav",
        "amr" to "audio/amr",
    )
    private val forma = Regex("[a-z0-9][a-z0-9!#$&^_.+-]*/[a-z0-9][a-z0-9!#$&^_.+-]*")

    fun immagine(mime: String) = mime.startsWith("image/")

    fun heic(mime: String) = mime == HEIC

    /** F-SEZ-04. Ciò che si vede dentro Foresta: il resto si apre con un'altra app. */
    fun mostrabile(mime: String) = mime == PDF || immagine(mime) && mime in nomi

    fun audio(mime: String) = mime.startsWith("audio/")

    fun massimo(mime: String) = if (audio(mime)) MASSIMO_AUDIO else MASSIMO_DOCUMENTO

    /** F-ACQ-02. Gli altri formati si conservano e basta. Anche gli audio, finché non c'è la trascrizione (fase 4). */
    fun testoRicercabile(mime: String) = mime in nomi && !audio(mime)

    /** Come lo si chiama parlandone. Nullo per un formato che non si legge. */
    fun nome(mime: String): String? = nomi[mime]

    /** Il tipo da dichiarare, da ciò che dicono i primi byte, l'app di origine e il nome. */
    fun riconosci(inizio: ByteArray, dichiarato: String?, nome: String): String {
        val detto = pulito(dichiarato)
        val dalNome = estensioni[nome.substringAfterLast('.', "").lowercase()]
        val atteso = detto?.takeIf { it != GENERICO } ?: dalNome ?: GENERICO
        // ZIP e OLE sono contenitori: di che cosa, lo dice il nome.
        if (inizio.inizia("PK\u0003\u0004") || inizio.inizia("\u00D0\u00CF\u0011\u00E0\u00A1\u00B1\u001A\u00E1")) {
            val office = setOf(DOCX, XLSX)
            return when {
                atteso in office -> atteso
                dalNome in office -> dalNome!!
                atteso in nomi -> GENERICO
                else -> atteso
            }
        }
        daFirma(inizio, audio(atteso), atteso == PDF)?.let { return it }
        return if (atteso !in nomi && dalNome == TESTO) TESTO else atteso
    }

    private fun pulito(mime: String?): String? {
        val solo = mime?.substringBefore(';')?.trim()?.lowercase()?.takeIf { it.length <= 127 && forma.matches(it) }
        return sinonimi[solo] ?: solo
    }

    private fun daFirma(inizio: ByteArray, audio: Boolean, pdf: Boolean): String? = when {
        inizio.inizia("%PDF-") || pdf && "%PDF-" in String(inizio, Charsets.ISO_8859_1) -> PDF
        inizio.inizia("\u00FF\u00D8\u00FF") -> "image/jpeg"
        inizio.inizia("\u0089PNG\r\n\u001A\n") -> "image/png"
        inizio.inizia("OggS") -> "audio/ogg"
        inizio.inizia("#!AMR") -> "audio/amr"
        inizio.inizia("RIFF") -> if (inizio.inizia("WEBP", 8)) "image/webp" else "audio/wav".takeIf { inizio.inizia("WAVE", 8) }
        inizio.inizia("ftyp", 4) -> when {
            MARCHE_HEIC.any { inizio.inizia(it, 8) } -> "image/heic"
            audio || inizio.inizia("M4A ", 8) || inizio.inizia("M4B ", 8) -> "audio/mp4"
            else -> null
        }
        // Firme di due o tre byte: troppo deboli se nessuno ha detto che è un audio.
        !audio || inizio.size < 3 -> null
        inizio.inizia("ID3") -> "audio/mpeg"
        inizio[0].toInt() and 0xFF != 0xFF -> null
        inizio[1].toInt() and 0xF6 == 0xF0 -> "audio/aac"
        inizio[1].toInt() and 0xE6 == 0xE2 -> "audio/mpeg"
        else -> null
    }

    private val MARCHE_HEIC = listOf("heic", "heix", "heim", "heis", "hevc", "hevx", "mif1", "msf1")

    private fun ByteArray.inizia(firma: String, da: Int = 0) =
        size >= da + firma.length && firma.indices.all { this[da + it] == firma[it].code.toByte() }
}
