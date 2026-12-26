package app.foresta.famiglia

import android.content.Context
import app.foresta.contratto.models.Autore
import app.foresta.contratto.models.Battuta
import app.foresta.contratto.models.CampoAzzerabile
import app.foresta.contratto.models.Categoria
import app.foresta.contratto.models.Collegati
import app.foresta.contratto.models.Conteggi
import app.foresta.contratto.models.Contenuto
import app.foresta.contratto.models.DatiEstratti
import app.foresta.contratto.models.DomandaVerifica
import app.foresta.contratto.models.DomandaVerificaOpzioniInner
import app.foresta.contratto.models.Elaborazione
import app.foresta.contratto.models.FileContenuto
import app.foresta.contratto.models.Membro
import app.foresta.contratto.models.ModificaContenuto
import app.foresta.contratto.models.NuovoContenuto
import app.foresta.contratto.models.Origine
import app.foresta.contratto.models.PaginaContenuti
import app.foresta.contratto.models.PassoElaborazione
import app.foresta.contratto.models.StatoContenuto
import app.foresta.contratto.models.Trascrizione
import app.foresta.dati.DepositoBozze
import app.foresta.dati.Scritto
import app.foresta.dati.documento
import app.foresta.famiglia.contenuti.nome
import app.foresta.famiglia.contenuti.sintesi
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.flow.first
import okhttp3.HttpUrl

/** Come `RegolaViolata` e `DatiNonValidi` del backend. */
class Rifiuto(val stato: Int, val codice: String, val esistenteId: String? = null) : Exception(codice)

class OpzioneFinta(val etichetta: String, val valori: List<String>)

class DomandaFinta(val campo: String, val domanda: String, vararg val opzioni: OpzioneFinta) {
    val id = "domanda-$campo"
    fun contratto() =
        DomandaVerifica(id, campo, domanda, opzioni.mapIndexed { i, o -> DomandaVerificaOpzioniInner("$i", o.etichetta) })
}

/** I contenuti di [BackendFinto], con le regole di `ServizioContenuti`, `ServizioCestino` e `Contenuto` del backend. */
class ContenutiFinti(private val backend: BackendFinto) {
    private class Voce(val contenuto: Contenuto, val domande: List<DomandaFinta> = emptyList())

    private val voci = LinkedHashMap<String, Voce>()

    /** Cancellati per sempre: eliminarli ancora non è un errore. */
    private val cancellati = mutableSetOf<String>()
    val tutti get() = voci.values.map { it.contenuto }
    fun di(id: String) = voci.getValue(id).contenuto

    /** Aggiunto da un altro membro o già presente. Senza [quando] è il più recente. */
    fun aggiungi(
        titolo: String,
        categoria: Categoria = Categoria.documento,
        stato: StatoContenuto = StatoContenuto.pronto,
        persone: Set<String> = emptySet(),
        aree: Set<String> = emptySet(),
        autore: Membro? = null,
        quando: OffsetDateTime = OffsetDateTime.now(ZoneOffset.UTC),
        domande: List<DomandaFinta> = emptyList(),
        cambia: Contenuto.() -> Contenuto = { this },
    ): Contenuto {
        val chi = autore ?: backend.famiglia!!.membri[0]
        val nota = categoria == Categoria.nota
        val nuovo = Contenuto(
            id = backend.nuovoId(),
            categoria = categoria,
            stato = if (domande.isEmpty()) stato else StatoContenuto.da_verificare,
            titolo = titolo,
            tipoDocumento = null,
            personeIds = persone,
            areeIds = aree,
            dataDocumento = null,
            haAnteprima = false,
            domandaVerifica = domande.firstOrNull()?.contratto(),
            elaborazione = Elaborazione(false, PassoElaborazione.lettura_testo.takeIf { stato == StatoContenuto.in_elaborazione }, null, null),
            lottoId = null,
            creatoDa = Autore(chi.id, chi.nome),
            creatoIl = quando,
            eliminatoDa = null,
            eliminatoIl = null,
            cancellazioneIl = null,
            etag = backend.etag(),
            origine = if (nota) Origine.scritta else Origine.file,
            riassunto = null,
            dataRiferimento = quando,
            datiEstratti = DatiEstratti(null, null, null, null, null, null),
            campiCorretti = emptyList(),
            testo = titolo.takeIf { nota },
            file = FileContenuto("$titolo.pdf", "application/pdf", 1_200, 1, null, false, true).takeIf { !nota },
            collegati = Collegati(emptyList(), emptyList()),
            aggiornatoIl = quando,
        ).cambia()
        voci[nuovo.id] = Voce(nuovo, domande)
        return nuovo
    }

    /** Una nota vocale, con la sua trascrizione se [battute] c'è. */
    fun aggiungiAudio(titolo: String, suono: ByteArray, battute: List<Battuta>?, durata: Int = 60, cambia: Contenuto.() -> Contenuto = { this }): Contenuto =
        aggiungi(titolo, Categoria.audio) {
            copy(origine = Origine.registrazione, file = FileContenuto("$titolo.ogg", "audio/ogg", suono.size.toLong(), null, durata, battute == null, battute != null))
                .cambia()
        }.also {
            backend.suoni[it.id] = suono
            if (battute != null) backend.trascrizioni[it.id] = Trascrizione(durata, battute)
        }

    /** Lo cambia qualcun altro, o il worker. */
    fun cambiaAltrove(id: String, domande: List<DomandaFinta> = voci.getValue(id).domande, cambia: Contenuto.() -> Contenuto) =
        synchronized(backend) { salva(id, domande) { cambia().copy(domandaVerifica = domande.firstOrNull()?.contratto()) } }

    fun conta(): Conteggi {
        val attivi = tutti.filter { it.eliminatoIl == null && visibile(it) }
        fun per(chiavi: (Contenuto) -> Set<String>) = attivi.flatMap(chiavi).groupingBy { it }.eachCount()
        return Conteggi(
            per { it.areeIds },
            per { it.personeIds },
            attivi.count { it.categoria == Categoria.nota },
            attivi.count { it.stato == StatoContenuto.da_verificare },
            tutti.count { it.eliminatoIl != null },
        )
    }

    fun crea(corpo: NuovoContenuto): Contenuto {
        val nota = corpo.nota ?: throw Rifiuto(400, "dati_non_validi")
        if (nota.testo.isBlank() || nota.testo.length > 50_000) throw Rifiuto(400, "dati_non_validi")
        if (corpo.origine !in setOf(Origine.incolla, Origine.scritta, Origine.condivisione)) throw Rifiuto(400, "dati_non_validi")
        val persone = nota.personeIds.orEmpty()
        val aree = nota.areeIds.orEmpty()
        convalida(persone, aree, null)
        val riga = nota.testo.trim().lines().first().trim()
        return aggiungi(
            if (riga.length <= 80) riga else riga.take(80).trimEnd() + "…",
            Categoria.nota,
            StatoContenuto.in_elaborazione,
            persone,
            aree,
            backend.famiglia!!.membri.single { it.id == backend.io.membroId },
        ) {
            copy(
                testo = nota.testo,
                lottoId = corpo.lottoId,
                origine = corpo.origine,
                dataRiferimento = corpo.dataRiferimento ?: creatoIl,
                elaborazione = IN_CODA,
                campiCorretti = listOfNotNull("personeIds".takeIf { persone.isNotEmpty() }, "areeIds".takeIf { aree.isNotEmpty() }),
            )
        }
    }

    fun leggi(id: String): Contenuto = trova(id).contenuto

    fun elenca(url: HttpUrl): PaginaContenuti {
        val cestino = url.queryParameter("cestino") == "true"
        val limite = url.queryParameter("limite")?.toInt() ?: 30
        val testo = url.queryParameter("testo")
        val parole = testo?.trim()?.split(Regex("\\s+")).orEmpty()
        val dal = url.queryParameter("dal")?.let(LocalDate::parse)
        val al = url.queryParameter("al")?.let(LocalDate::parse)
        if (limite !in 1..100 || testo != null && testo.length !in 2..200 || parole.size > 10) throw Rifiuto(400, "dati_non_validi")
        val stati = url.queryParameterValues("stato")
        fun istante(c: Contenuto) = (if (cestino) c.eliminatoIl!! else c.creatoIl).toInstant()
        val trovati = tutti.filter { c ->
            (c.eliminatoIl != null) == cestino && visibile(c) &&
                url.queryParameter("categoria").let { it == null || it == c.categoria.value } &&
                url.queryParameter("tipoDocumento").let { it == null || it == c.tipoDocumento?.value } &&
                url.queryParameter("autoreId").let { it == null || it == c.creatoDa.membroId } &&
                url.queryParameter("aggiuntiDal").let { it == null || c.creatoIl.atZoneSameInstant(ROMA).toLocalDate() >= LocalDate.parse(it) } &&
                url.queryParameter("notificaId").let { it == null || c.id in backend.giornata.gruppo(it) } &&
                url.queryParameter("lottoId").let { it == null || it == c.lottoId } &&
                url.queryParameter("membroId").let { it == null || it in c.personeIds } &&
                url.queryParameter("areaId").let { it == null || it in c.areeIds } &&
                (stati.isEmpty() || c.stato.value in stati) &&
                (c.dataDocumento ?: c.creatoIl.atZoneSameInstant(ROMA).toLocalDate()).let { (dal == null || it >= dal) && (al == null || it <= al) } &&
                parole.all { p -> listOf(c.titolo, c.riassunto, c.datiEstratti.fornitore, c.testo).any { it?.contains(p, ignoreCase = true) == true } }
        }.sortedWith(compareByDescending<Contenuto> { istante(it) }.thenByDescending { it.id })
        val dopo = url.queryParameter("cursore")?.split('.')
        if (dopo != null && dopo[0] != "$cestino") throw Rifiuto(400, "dati_non_validi")
        val resto = if (dopo == null) {
            trovati
        } else {
            val quando = Instant.ofEpochMilli(dopo[1].toLong())
            trovati.filter { c -> Instant.ofEpochMilli(istante(c).toEpochMilli()).let { it < quando || it == quando && c.id < dopo[2] } }
        }
        val pagina = resto.take(limite)
        return PaginaContenuti(
            pagina.map { it.sintesi() },
            pagina.lastOrNull()?.takeIf { resto.size > limite }?.let { "$cestino.${istante(it).toEpochMilli()}.${it.id}" },
        )
    }

    fun modifica(id: String, etag: String?, corpo: ModificaContenuto): Contenuto {
        val voce = trova(id)
        val prima = voce.contenuto
        if (etag != prima.etag) throw Rifiuto(412, "versione_superata")
        val vuoti = corpo.campiDaAzzerare.orEmpty().toMutableSet()
        var m = corpo
        fun toccati() = buildList {
            if (m.titolo != null) add("titolo")
            if (m.tipoDocumento != null) add("tipoDocumento")
            if (m.riassunto != null) add("riassunto")
            if (m.personeIds != null) add("personeIds")
            if (m.areeIds != null) add("areeIds")
            if (m.dataDocumento != null) add("dataDocumento")
            if (m.fornitore != null) add("fornitore")
            if (m.importoCentesimi != null) add("importoCentesimi")
            if (m.scadenza != null) add("scadenza")
            if (m.periodoDa != null) add("periodoDa")
            if (m.periodoA != null) add("periodoA")
            if (m.testo != null) add("testo")
            addAll(vuoti.map { it.value })
        }
        val inviati = toccati()
        if (inviati.isEmpty() && corpo.rispostaVerifica == null || inviati.distinct().size != inviati.size) throw Rifiuto(400, "dati_non_validi")
        if (corpo.titolo?.isBlank() == true || (corpo.titolo?.length ?: 0) > 200) throw Rifiuto(400, "dati_non_validi")
        corpo.rispostaVerifica?.let { r ->
            val domanda = voce.domande.firstOrNull()
            if (prima.stato != StatoContenuto.da_verificare || prima.eliminatoIl != null || domanda?.id != r.domandaId) {
                throw Rifiuto(409, "stato_non_compatibile")
            }
            val valori = domanda.opzioni.getOrNull(r.opzioneId.toInt())?.valori ?: throw Rifiuto(400, "dati_non_validi")
            if (domanda.campo in inviati) throw Rifiuto(400, "dati_non_validi")
            when (domanda.campo) {
                "personeIds" -> m = m.copy(personeIds = valori.toSet())
                "areeIds" -> m = m.copy(areeIds = valori.toSet())
                else -> if (valori.isEmpty()) {
                    vuoti += CampoAzzerabile.valueOf(domanda.campo)
                } else {
                    m = when (domanda.campo) {
                        "dataDocumento" -> m.copy(dataDocumento = LocalDate.parse(valori[0]))
                        "scadenza" -> m.copy(scadenza = LocalDate.parse(valori[0]))
                        else -> m.copy(importoCentesimi = valori[0].toLong())
                    }
                }
            }
        }
        convalida(m.personeIds.orEmpty(), m.areeIds.orEmpty(), prima)
        if (prima.eliminatoIl != null || prima.stato == StatoContenuto.in_caricamento || m.testo != null && prima.testo == null) {
            throw Rifiuto(409, "stato_non_compatibile")
        }
        fun <T> nuovo(campo: CampoAzzerabile, inviato: T?, attuale: T?) = if (campo in vuoti || inviato == "") null else inviato ?: attuale
        val campi = toccati()
        val domande = voce.domande.filter { it.campo !in campi }
        val dati = prima.datiEstratti
        val importo = nuovo(CampoAzzerabile.importoCentesimi, m.importoCentesimi, dati.importoCentesimi)
        return salva(id, domande) {
            copy(
                titolo = m.titolo?.trim() ?: titolo,
                tipoDocumento = m.tipoDocumento ?: tipoDocumento,
                riassunto = nuovo(CampoAzzerabile.riassunto, m.riassunto, riassunto),
                personeIds = m.personeIds ?: personeIds,
                areeIds = m.areeIds ?: areeIds,
                dataDocumento = nuovo(CampoAzzerabile.dataDocumento, m.dataDocumento, dataDocumento),
                datiEstratti = DatiEstratti(
                    nuovo(CampoAzzerabile.fornitore, m.fornitore, dati.fornitore),
                    importo,
                    if (importo == null) null else dati.valuta ?: "EUR",
                    nuovo(CampoAzzerabile.scadenza, m.scadenza, dati.scadenza),
                    nuovo(CampoAzzerabile.periodoDa, m.periodoDa, dati.periodoDa),
                    nuovo(CampoAzzerabile.periodoA, m.periodoA, dati.periodoA),
                ),
                campiCorretti = (campiCorretti + campi).distinct(),
                testo = m.testo ?: testo,
                stato = when {
                    m.testo != null -> StatoContenuto.in_elaborazione
                    stato == StatoContenuto.da_verificare && domande.isEmpty() -> StatoContenuto.pronto
                    else -> stato
                },
                elaborazione = if (m.testo != null) IN_CODA else elaborazione,
                domandaVerifica = domande.firstOrNull()?.contratto(),
            )
        }
    }

    fun elimina(id: String) {
        if (id in cancellati) return
        val contenuto = trova(id).contenuto
        if (contenuto.stato == StatoContenuto.in_caricamento) {
            voci -= id
            cancellati += id
        } else if (contenuto.eliminatoIl == null) {
            val io = backend.famiglia!!.membri.single { it.id == backend.io.membroId }
            val adesso = OffsetDateTime.now(ZoneOffset.UTC)
            salva(id, voci.getValue(id).domande) {
                copy(eliminatoDa = Autore(io.id, io.nome), eliminatoIl = adesso, cancellazioneIl = adesso.plusDays(30))
            }
        }
    }

    fun ripristina(id: String): Contenuto {
        val voce = trova(id)
        if (voce.contenuto.eliminatoIl == null) return voce.contenuto
        return salva(id, voce.domande) { copy(eliminatoDa = null, eliminatoIl = null, cancellazioneIl = null) }
    }

    /** Il server l'ha tolto da solo. */
    fun dimentica(id: String) {
        voci -= id
    }

    fun svuota() {
        cancellati += voci.filterValues { it.contenuto.eliminatoIl != null }.keys
        voci -= cancellati
    }

    fun riprova(id: String): Contenuto {
        val voce = trova(id)
        val c = voce.contenuto
        return when {
            c.eliminatoIl == null && c.stato == StatoContenuto.in_elaborazione && c.elaborazione.passo == PassoElaborazione.in_coda -> c
            c.eliminatoIl == null && (c.stato == StatoContenuto.errore || c.stato == StatoContenuto.pronto && c.documento?.trascrivibile == true) ->
                salva(id, voce.domande) { copy(stato = StatoContenuto.in_elaborazione, elaborazione = IN_CODA) }
            else -> throw Rifiuto(409, "stato_non_compatibile")
        }
    }

    fun file(id: String, variante: String?, firma: Int): String {
        val c = trova(id).contenuto
        if (c.stato == StatoContenuto.in_caricamento || if (variante == "anteprima") !c.haAnteprima else c.file == null) {
            throw Rifiuto(404, "non_trovato")
        }
        return "http://10.0.2.2:8080/file/$id?variante=$variante&firma=$firma"
    }

    private fun visibile(c: Contenuto) = c.stato != StatoContenuto.in_caricamento || c.creatoDa.membroId == backend.io.membroId

    private fun trova(id: String) = voci[id]?.takeIf { visibile(it.contenuto) } ?: throw Rifiuto(404, "non_trovato")

    /** Un'etichetta nuova dev'essere attiva; quelle che il contenuto ha già restano ammesse. */
    private fun convalida(persone: Set<String>, aree: Set<String>, prima: Contenuto?) {
        val famiglia = backend.famiglia!!
        val ammesse = famiglia.membri.map { it.id } + prima?.personeIds.orEmpty()
        val areeAmmesse = famiglia.aree.filter { !it.archiviata }.map { it.id } + prima?.areeIds.orEmpty()
        if (!ammesse.containsAll(persone) || !areeAmmesse.containsAll(aree)) throw Rifiuto(400, "dati_non_validi")
    }

    private fun salva(id: String, domande: List<DomandaFinta>, cambia: Contenuto.() -> Contenuto): Contenuto {
        val nuovo = voci.getValue(id).contenuto.cambia().copy(etag = backend.etag())
        voci[id] = Voce(nuovo, domande)
        return nuovo
    }

    private companion object {
        val IN_CODA = Elaborazione(false, PassoElaborazione.in_coda, null, null)
        val ROMA: ZoneId = ZoneId.of("Europe/Rome")
    }
}

class BozzeFinte : DepositoBozze {
    val scritte = ConcurrentHashMap<String, String>()

    /** Finché è chiusa le scritture aspettano, come con un Keystore lento. */
    @Volatile
    var lente = CountDownLatch(0)

    /** Non c'è spazio: le scritture non riescono, e nessuno lo dice. */
    @Volatile
    var piena = false

    /** Le scritture cominciate. */
    val iniziate = AtomicInteger()

    /** Per fermare o osservare una lettura. */
    @Volatile
    var primaDiLeggere: (String) -> Unit = {}
    override fun leggi(nome: String): String? {
        primaDiLeggere(nome)
        return scritte[nome]
    }
    override fun scrivi(nome: String, testo: String) {
        iniziate.incrementAndGet()
        lente.await()
        if (piena) return
        scritte[nome] = testo
        quando[nome] = System.currentTimeMillis()
    }
    override fun cancella(nome: String) {
        scritte.remove(nome)
        quando.remove(nome)
    }

    val quando = ConcurrentHashMap<String, Long>()
    override fun elenco() = scritte.map { (nome, testo) -> Scritto(nome, testo.length.toLong(), quando[nome] ?: System.currentTimeMillis()) }
}

/** Sull'emulatore i file dell'app. Con Robolectric quella cartella sparisce: se ne sceglie una con `FORESTA_SCHERMATE`. */
fun cartellaSchermate(contesto: Context): File =
    (System.getenv("FORESTA_SCHERMATE")?.let(::File) ?: File(contesto.getExternalFilesDir(null), "schermate")).apply { mkdirs() }
