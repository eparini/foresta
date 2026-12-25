package app.foresta.famiglia

import app.foresta.contratto.models.Autore
import app.foresta.contratto.models.Calendario
import app.foresta.contratto.models.CollegaRicevuta
import app.foresta.contratto.models.Collegati
import app.foresta.contratto.models.ConfermaPagamento
import app.foresta.contratto.models.Contenuto
import app.foresta.contratto.models.DatiPagato
import app.foresta.contratto.models.Decisione
import app.foresta.contratto.models.Evento
import app.foresta.contratto.models.Fonte
import app.foresta.contratto.models.ModificaEvento
import app.foresta.contratto.models.ModificaPagamento
import app.foresta.contratto.models.NuovoEvento
import app.foresta.contratto.models.NuovoPagamento
import app.foresta.contratto.models.Pagamento
import app.foresta.contratto.models.PaginaPagamenti
import app.foresta.contratto.models.Provenienza
import app.foresta.contratto.models.Riepilogo
import app.foresta.contratto.models.RiepilogoPerAreaInner
import app.foresta.contratto.models.RiepilogoPerFornitoreInner
import app.foresta.contratto.models.RiepilogoPerMeseInner
import app.foresta.contratto.models.RiepilogoProposte
import app.foresta.contratto.models.Ripetizione
import app.foresta.contratto.models.StatoEvento
import app.foresta.contratto.models.StatoPagamento
import app.foresta.contratto.models.TipoDocumento
import app.foresta.contratto.models.TipoEvento
import app.foresta.contratto.models.TipoVoce
import app.foresta.contratto.models.TotalePeriodo
import app.foresta.contratto.models.VoceCalendario
import app.foresta.contratto.models.VoceCitata
import app.foresta.dati.FormatoJson
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlinx.serialization.KSerializer
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import okhttp3.HttpUrl

/** Calendario, eventi e pagamenti del contratto 1.2.0, in memoria. Chi chiama da fuori prende il blocco di [BackendFinto]. */
class VociFinte(private val backend: BackendFinto) {
    private val eventi = linkedMapOf<String, Evento>()
    private val pagamenti = linkedMapOf<String, Pagamento>()

    /** Proposta di ricevuta → pagamento a cui è stata abbinata. */
    private val abbinati = mutableMapOf<String, String>()
    private val saldati = mutableSetOf<String>()

    private enum class Esito { DA_PAGARE, PAGATO, ABBINA, SCARTA }

    /** Com'è stata decisa una proposta: chi ripete la stessa decisione trova il risultato, anche se poi è cambiata. */
    private val esiti = mutableMapOf<String, Esito>()

    /** Pagati con un abbinamento, finché nessuno corregge chi o quando: annullandolo tornano da pagare. */
    private val conAbbinamento = mutableSetOf<String>()

    /** Contenuto → voci eliminate insieme a lui: il ripristino le riporta. */
    private val conContenuto = mutableMapOf<String, Set<String>>()

    /** Oggi a Roma, per il server. */
    @Volatile
    var oggi: LocalDate = LocalDate.now(ROMA)

    val tuttiEventi get() = synchronized(backend) { eventi.values.toList() }
    val tuttiPagamenti get() = synchronized(backend) { pagamenti.values.toList() }
    fun evento(id: String) = synchronized(backend) { completo(eventi.getValue(id)) }
    fun pagamento(id: String) = synchronized(backend) { completo(pagamenti.getValue(id)) }

    fun aggiungiEvento(
        titolo: String,
        giorno: LocalDate,
        ora: String? = null,
        da: Contenuto? = null,
        stato: StatoEvento = if (da == null) StatoEvento.confermato else StatoEvento.proposto,
        citazione: String? = null,
        dataCerta: Boolean = true,
        persone: Set<String> = emptySet(),
        aree: Set<String> = emptySet(),
        cambia: Evento.() -> Evento = { this },
    ): Evento = synchronized(backend) {
        Evento(
            id = backend.nuovoId(),
            stato = stato,
            tipo = TipoEvento.evento,
            titolo = titolo,
            giorno = giorno,
            ora = ora,
            giornoFine = null,
            oraFine = null,
            fusoOrario = "Europe/Rome",
            ripetizione = null,
            personeIds = persone,
            areeIds = aree,
            provenienza = da?.let { Provenienza(fonte(it.id), citazione, dataCerta) },
            creatoDa = if (da == null) io() else null,
            decisione = null,
            eliminatoIl = null,
            etag = backend.etag(),
        ).cambia().also { eventi[it.id] = it }
    }

    fun aggiungiPagamento(
        causale: String?,
        centesimi: Long,
        scadenza: LocalDate? = null,
        fornitore: String? = null,
        da: Contenuto? = null,
        stato: StatoPagamento = if (da == null) StatoPagamento.da_pagare else StatoPagamento.proposto,
        area: String = "area-altro",
        dataCerta: Boolean = true,
        saldato: Boolean = false,
        cambia: Pagamento.() -> Pagamento = { this },
    ): Pagamento = synchronized(backend) {
        Pagamento(
            id = backend.nuovoId(),
            stato = stato,
            fornitore = fornitore,
            causale = causale,
            importoCentesimi = centesimi,
            valuta = "EUR",
            scadenza = scadenza,
            inRitardo = false,
            periodoDa = null,
            periodoA = null,
            areaId = area,
            personeIds = emptySet(),
            provenienza = da?.let { Provenienza(fonte(it.id), null, dataCerta) },
            ricevuta = null,
            abbinabileA = null,
            abbinatoA = null,
            pagatoDa = null,
            pagatoIl = null,
            creatoDa = if (da == null) io() else null,
            decisione = null,
            eliminatoIl = null,
            etag = backend.etag(),
        ).cambia().also { pagamenti[it.id] = it }.also { if (saldato) saldati += it.id }.let(::completo)
    }

    /** Come la chat cita un evento o un pagamento, com'è adesso. */
    fun citata(tipo: TipoVoce, id: String): VoceCitata = synchronized(backend) {
        val evento = eventi[id]?.takeIf { tipo == TipoVoce.evento && it.eliminatoIl == null && it.stato != StatoEvento.scartato }
        val pagamento = pagamenti[id]?.takeIf { tipo == TipoVoce.pagamento && it.eliminatoIl == null && it.stato != StatoPagamento.scartato }
        VoceCitata(
            tipo,
            id,
            evento?.titolo ?: pagamento?.let { it.causale ?: it.fornitore },
            evento?.giorno ?: pagamento?.let { it.scadenza ?: it.pagatoIl },
            pagamento?.importoCentesimi,
            pagamento?.valuta,
            evento?.stato == StatoEvento.proposto || pagamento?.stato == StatoPagamento.proposto,
            evento != null || pagamento != null,
        )
    }

    /** Un altro membro decide, o cambia qualcosa. */
    fun cambiaEvento(id: String, cambia: Evento.() -> Evento) =
        synchronized(backend) { salva(eventi.getValue(id).cambia()) }

    fun cambiaPagamento(id: String, cambia: Pagamento.() -> Pagamento) =
        synchronized(backend) { salva(pagamenti.getValue(id).cambia()) }

    fun decisione(chi: Autore) = Decisione(chi, adesso())

    internal fun esegui(r: RecordedRequest, percorso: List<String>): MockResponse {
        val id = percorso.getOrNull(1)
        val azione = percorso.getOrNull(2)
        return when (percorso[0]) {
            "calendario" -> json(Calendario.serializer(), calendario(r.url))
            "eventi" -> if (id == null) {
                json(Evento.serializer(), crea(leggi(NuovoEvento.serializer(), r)), 201)
            } else {
                suEvento(r, id, azione)
            }
            else -> when {
                id == null && r.method == "GET" -> json(PaginaPagamenti.serializer(), elenca(r.url))
                id == null -> json(Pagamento.serializer(), crea(leggi(NuovoPagamento.serializer(), r)), 201)
                id == "riepilogo" -> json(Riepilogo.serializer(), riepiloga(r.url))
                else -> suPagamento(r, id, azione)
            }
        }
    }

    // Eventi

    private fun suEvento(r: RecordedRequest, id: String, azione: String?): MockResponse {
        val e = eventi[id] ?: throw Rifiuto(404, "non_trovato")
        val etag = r.headers["If-Match"]
        val dopo = when ("${r.method} ${azione.orEmpty()}") {
            "GET " -> e
            "PATCH " -> {
                versione(etag, e.etag)
                if (e.stato == StatoEvento.scartato || e.eliminatoIl != null) throw Rifiuto(409, "stato_non_compatibile")
                modifica(e, leggi(ModificaEvento.serializer(), r))
            }
            "DELETE " -> {
                if (e.eliminatoIl == null) salva(e.copy(eliminatoIl = adesso()))
                return VUOTA
            }
            "POST ripristina" -> when {
                e.eliminatoIl == null -> e
                e.stato == StatoEvento.proposto && !origineAttiva(e.provenienza) -> throw Rifiuto(404, "non_trovato")
                else -> salva(e.copy(eliminatoIl = null))
            }
            "POST conferma" -> decidi(e, StatoEvento.confermato, etag)
            "POST scarta" -> decidi(e, StatoEvento.scartato, etag)
            "POST riproponi" -> {
                versione(etag, e.etag)
                if (e.creatoDa != null || e.eliminatoIl != null || !origineAttiva(e.provenienza)) throw Rifiuto(409, "stato_non_compatibile")
                if (e.stato == StatoEvento.proposto) e else salva(e.copy(stato = StatoEvento.proposto, decisione = null))
            }
            else -> throw Rifiuto(404, "non_trovato")
        }
        return json(Evento.serializer(), completo(dopo))
    }

    private fun decidi(e: Evento, stato: StatoEvento, etag: String?): Evento {
        if (e.stato != StatoEvento.proposto) {
            if (e.creatoDa != null) throw Rifiuto(409, "stato_non_compatibile")
            return if (e.stato == stato) e else throw Rifiuto(409, "gia_deciso")
        }
        if (e.eliminatoIl != null) throw Rifiuto(409, "stato_non_compatibile")
        versione(etag, e.etag)
        return salva(e.copy(stato = stato, decisione = decisione(io())))
    }

    private fun crea(n: NuovoEvento): Evento {
        val e = aggiungiEvento(n.titolo.trim(), n.giorno, n.ora, persone = n.personeIds.orEmpty(), aree = n.areeIds.orEmpty()) {
            copy(tipo = n.tipo ?: TipoEvento.evento, giornoFine = n.giornoFine, oraFine = n.oraFine, ripetizione = n.ripetizione)
        }
        try {
            convalida(e, null)
        } catch (rifiuto: Rifiuto) {
            eventi -= e.id
            throw rifiuto
        }
        return e
    }

    private fun modifica(e: Evento, m: ModificaEvento): Evento {
        val vuoti = m.campiDaAzzerare.orEmpty()
        if (m == ModificaEvento()) throw Rifiuto(400, "dati_non_validi")
        val dopo = e.copy(
            titolo = m.titolo?.trim() ?: e.titolo,
            tipo = m.tipo ?: e.tipo,
            giorno = m.giorno ?: e.giorno,
            ora = if (ModificaEvento.CampiDaAzzerare.ora in vuoti) null else m.ora ?: e.ora,
            giornoFine = if (ModificaEvento.CampiDaAzzerare.giornoFine in vuoti) null else m.giornoFine ?: e.giornoFine,
            oraFine = if (ModificaEvento.CampiDaAzzerare.oraFine in vuoti) null else m.oraFine ?: e.oraFine,
            ripetizione = if (ModificaEvento.CampiDaAzzerare.ripetizione in vuoti) null else m.ripetizione ?: e.ripetizione,
            personeIds = m.personeIds ?: e.personeIds,
            areeIds = m.areeIds ?: e.areeIds,
        )
        convalida(dopo, e)
        return salva(dopo)
    }

    private fun convalida(e: Evento, prima: Evento?) {
        val male = e.titolo.isBlank() || e.titolo.length > 200 || e.giorno.year !in 1900..2200 ||
            e.giornoFine?.let { it < e.giorno } == true || e.oraFine != null && e.ora == null ||
            e.ripetizione?.finoAl?.let { it < e.giorno } == true || listOfNotNull(e.ora, e.oraFine).any { !ORA.matches(it) } ||
            e.ripetizione?.let { r -> e.giornoFine?.let { ChronoUnit.DAYS.between(e.giorno, it) >= INTERVALLI.getValue(r.ogni) } } == true
        if (male) throw Rifiuto(400, "dati_non_validi")
        etichette(e.personeIds, e.areeIds, prima?.personeIds.orEmpty(), prima?.areeIds.orEmpty())
    }

    // Calendario

    private fun calendario(url: HttpUrl): Calendario {
        val dal = LocalDate.parse(url.queryParameter("dal")!!)
        val al = LocalDate.parse(url.queryParameter("al")!!)
        if (al < dal || ChronoUnit.DAYS.between(dal, al) >= 400) throw Rifiuto(400, "dati_non_validi")
        val tipo = url.queryParameter("tipo")
        val membro = url.queryParameter("membroId")
        val area = url.queryParameter("areaId")
        val daEventi = impegni(dal, al)
        val daPagamenti = pagamenti.values.map(::completo)
            .filter { it.stato in setOf(StatoPagamento.da_pagare, StatoPagamento.pagato) && it.eliminatoIl == null }
            .filter { it.scadenza != null && it.scadenza!! in dal..al }
            .map(::voce)
        return Calendario(
            (daEventi + daPagamenti)
                .filter { tipo == null || it.tipo.value == tipo }
                .filter { (membro == null || membro in it.personeIds) && (area == null || area in it.areeIds) }
                .sortedWith(PER_GIORNO),
        )
    }

    /** Gli eventi confermati che toccano quei giorni, una voce per ogni ricorrenza. */
    internal fun impegni(dal: LocalDate, al: LocalDate): List<VoceCalendario> =
        eventi.values.filter { it.stato == StatoEvento.confermato && it.eliminatoIl == null }.flatMap { e ->
            val durata = e.giornoFine?.let { ChronoUnit.DAYS.between(e.giorno, it) } ?: 0
            ricorrenze(e, al).filter { it.plusDays(durata) >= dal }.map { giorno ->
                VoceCalendario(
                    TipoVoce.evento, e.id, e.titolo, giorno, e.ora, e.giornoFine?.let { giorno.plusDays(durata) }, e.oraFine,
                    e.ripetizione != null, null, null, null, false, e.personeIds, e.areeIds,
                )
            }
        }.sortedWith(PER_GIORNO)

    /** Un pagamento con una scadenza, già [completo]. */
    internal fun voce(p: Pagamento) = VoceCalendario(
        TipoVoce.pagamento, p.id, p.causale ?: p.fornitore!!, p.scadenza!!, null, null, null, false,
        p.importoCentesimi, p.valuta, p.stato, p.inRitardo, p.personeIds, setOf(p.areaId),
    )

    private fun ricorrenze(e: Evento, al: LocalDate): List<LocalDate> {
        val r = e.ripetizione ?: return listOf(e.giorno).filter { it <= al }
        val fine = minOf(al, r.finoAl ?: al)
        return generateSequence(0L) { it + 1 }.map {
            when (r.ogni) {
                Ripetizione.Ogni.settimana -> e.giorno.plusWeeks(it)
                Ripetizione.Ogni.mese -> e.giorno.plusMonths(it)
                Ripetizione.Ogni.anno -> e.giorno.plusYears(it)
            }
        }.takeWhile { it <= fine }.toList()
    }

    // Pagamenti

    private fun suPagamento(r: RecordedRequest, id: String, azione: String?): MockResponse {
        val p = pagamenti[id] ?: throw Rifiuto(404, "non_trovato")
        val etag = r.headers["If-Match"]
        fun vivo(vararg stati: StatoPagamento) {
            versione(etag, p.etag)
            if (p.stato !in stati || p.eliminatoIl != null) throw Rifiuto(409, "stato_non_compatibile")
        }
        val dopo = when ("${r.method} ${azione.orEmpty()}") {
            "GET " -> p
            "PATCH " -> {
                vivo(StatoPagamento.proposto, StatoPagamento.da_pagare, StatoPagamento.pagato)
                modifica(p, leggi(ModificaPagamento.serializer(), r))
            }
            "DELETE " -> {
                if (p.eliminatoIl == null) salva(p.copy(eliminatoIl = adesso()))
                return VUOTA
            }
            "POST ripristina" -> when {
                p.eliminatoIl == null -> p
                p.stato == StatoPagamento.proposto && !origineAttiva(p.provenienza) -> throw Rifiuto(404, "non_trovato")
                else -> salva(p.copy(eliminatoIl = null))
            }
            "POST conferma" -> conferma(p, etag, leggi(ConfermaPagamento.serializer(), r))
            "POST scarta" -> if (giaDeciso(p, Esito.SCARTA)) p else decidi(p, Esito.SCARTA, etag) { copy(stato = StatoPagamento.scartato) }
            "POST riproponi" -> {
                versione(etag, p.etag)
                if (p.creatoDa != null || p.eliminatoIl != null || !origineAttiva(p.provenienza)) throw Rifiuto(409, "stato_non_compatibile")
                if (p.stato == StatoPagamento.proposto) p else riproponi(p)
            }
            "PUT pagato" -> {
                vivo(StatoPagamento.da_pagare, StatoPagamento.pagato)
                val pagato = p.pagato(leggi(DatiPagato.serializer(), r))
                if (pagato == p) p else salva(pagato).also { conAbbinamento -= id }
            }
            "DELETE pagato" -> {
                vivo(StatoPagamento.da_pagare, StatoPagamento.pagato)
                conAbbinamento -= id
                if (p.stato == StatoPagamento.da_pagare) p else salva(p.copy(stato = StatoPagamento.da_pagare, pagatoDa = null, pagatoIl = null))
            }
            "PUT ricevuta" -> {
                vivo(StatoPagamento.da_pagare, StatoPagamento.pagato)
                val contenuto = backend.contenuti.leggi(leggi(CollegaRicevuta.serializer(), r).contenutoId)
                salva(p.copy(ricevuta = fonte(contenuto.id)))
            }
            "DELETE ricevuta" -> {
                vivo(StatoPagamento.da_pagare, StatoPagamento.pagato)
                salva(p.copy(ricevuta = null))
            }
            else -> throw Rifiuto(404, "non_trovato")
        }
        return json(Pagamento.serializer(), completo(dopo))
    }

    /** Falso se è ancora da decidere, vero se questa stessa decisione è già stata presa. */
    private fun giaDeciso(p: Pagamento, esito: Esito): Boolean {
        if (p.stato == StatoPagamento.proposto) return false
        if (p.creatoDa != null) throw Rifiuto(409, "stato_non_compatibile")
        val preso = esiti[p.id] ?: when (p.stato) {
            StatoPagamento.da_pagare -> Esito.DA_PAGARE
            StatoPagamento.pagato -> Esito.PAGATO
            else -> Esito.SCARTA
        }
        return if (preso == esito) true else throw Rifiuto(409, "gia_deciso")
    }

    private fun decidi(p: Pagamento, esito: Esito, etag: String?, cambia: Pagamento.() -> Pagamento): Pagamento {
        versione(etag, p.etag)
        if (p.eliminatoIl != null) throw Rifiuto(409, "stato_non_compatibile")
        return salva(p.cambia().copy(decisione = decisione(io()))).also { esiti[p.id] = esito }
    }

    private fun conferma(p: Pagamento, etag: String?, corpo: ConfermaPagamento): Pagamento {
        val scelto = corpo.abbinaA
        val abbina = corpo.esito == ConfermaPagamento.Esito.abbina
        if (abbina != (scelto != null) || corpo.pagato != null && corpo.esito == ConfermaPagamento.Esito.da_pagare) throw Rifiuto(400, "dati_non_validi")
        val esito = when (corpo.esito) {
            ConfermaPagamento.Esito.da_pagare -> Esito.DA_PAGARE
            ConfermaPagamento.Esito.pagato -> Esito.PAGATO
            ConfermaPagamento.Esito.abbina -> Esito.ABBINA
        }
        if (giaDeciso(p, esito)) {
            if (abbinati[p.id] != scelto) throw Rifiuto(409, "gia_deciso")
            return scelto?.let(pagamenti::getValue) ?: p
        }
        if (scelto == null) {
            return decidi(p, esito, etag) {
                if (esito == Esito.PAGATO) pagato(corpo.pagato ?: DatiPagato(), documento(p)) else copy(stato = StatoPagamento.da_pagare)
            }
        }
        versione(etag, p.etag)
        val altro = pagamenti[scelto]?.takeIf { abbinabile(p, it) } ?: throw Rifiuto(409, "stato_non_compatibile")
        val aMano = altro.stato == StatoPagamento.pagato
        val pagato = (if (aMano) altro else altro.pagato(corpo.pagato ?: DatiPagato(), documento(p))).copy(ricevuta = p.provenienza!!.fonte)
        decidi(p, esito, etag) { copy(stato = StatoPagamento.scartato) }
        abbinati[p.id] = scelto
        if (!aMano) conAbbinamento += scelto
        return salva(pagato)
    }

    /** Annulla la decisione e l'abbinamento, da qualunque dei due pagamenti si cominci. */
    private fun riproponi(p: Pagamento): Pagamento {
        abbinati.remove(p.id)?.let { salva(sciolto(pagamenti.getValue(it), p)) }
        val ricevuta = abbinati.entries.find { it.value == p.id }?.key?.let(pagamenti::getValue) ?: return riapri(p)
        abbinati -= ricevuta.id
        if (ricevuta.eliminatoIl == null) riapri(ricevuta)
        return riapri(sciolto(p, ricevuta))
    }

    private fun riapri(p: Pagamento): Pagamento {
        esiti -= p.id
        return salva(p.copy(stato = StatoPagamento.proposto, decisione = null, pagatoDa = null, pagatoIl = null))
    }

    /** Senza ciò che era venuto da [proposta], e solo quello: ciò che una persona ha poi cambiato resta. */
    private fun sciolto(p: Pagamento, proposta: Pagamento): Pagamento {
        val senza = p.copy(ricevuta = p.ricevuta?.takeIf { it.contenutoId != proposta.provenienza?.fonte?.contenutoId })
        return if (conAbbinamento.remove(p.id)) senza.copy(stato = StatoPagamento.da_pagare, pagatoDa = null, pagatoIl = null) else senza
    }

    /** La data di una ricevuta: è quando si è pagato. */
    private fun documento(p: Pagamento) = contenutoDi(p)?.takeIf { it.tipoDocumento == TipoDocumento.ricevuta }?.dataDocumento?.takeIf { it <= oggi }

    private fun contenutoDi(p: Pagamento) = backend.contenuti.tutti.find { it.id == p.provenienza?.fonte?.contenutoId }

    /** È una ricevuta, o il documento dice che è già saldato. */
    private fun giaPagato(p: Pagamento) = p.id in saldati || contenutoDi(p)?.tipoDocumento == TipoDocumento.ricevuta

    /** Solo una ricevuta, con un pagamento aperto, o pagato a mano da non più di 60 giorni, che non ne ha ancora una e che non nasce dallo stesso documento. */
    private fun abbinabile(p: Pagamento, a: Pagamento) = p.stato == StatoPagamento.proposto && p.eliminatoIl == null && giaPagato(p) &&
        p.provenienza != null && p.fornitore != null && a.id != p.id &&
        (a.stato == StatoPagamento.da_pagare || a.stato == StatoPagamento.pagato && a.pagatoIl?.let { it >= oggi.minusDays(60) } == true) && a.eliminatoIl == null && a.ricevuta == null &&
        a.provenienza?.fonte?.contenutoId != p.provenienza?.fonte?.contenutoId &&
        a.importoCentesimi == p.importoCentesimi && a.valuta == p.valuta && normale(a.fornitore) == normale(p.fornitore)

    /** Se sono più di uno, il più vicino alla data della ricevuta; a parità prima quello pagato a mano. */
    private fun abbinabileA(p: Pagamento): String? {
        val data = (documento(p) ?: oggi).toEpochDay()
        fun distanza(a: Pagamento) = (if (a.stato == StatoPagamento.pagato) a.pagatoIl else a.scadenza)?.let { abs(it.toEpochDay() - data) } ?: Long.MAX_VALUE
        return pagamenti.values.filter { abbinabile(p, it) }.minWithOrNull(compareBy({ distanza(it) }, { it.stato != StatoPagamento.pagato }, { it.id }))?.id
    }

    private fun Pagamento.pagato(dati: DatiPagato, data: LocalDate? = null): Pagamento {
        if (dati.pagatoIl?.let { it > oggi } == true) throw Rifiuto(400, "dati_non_validi")
        val chi = dati.pagatoDa?.let { id -> backend.famiglia!!.membri.find { it.id == id } ?: throw Rifiuto(400, "dati_non_validi") }
        return copy(stato = StatoPagamento.pagato, pagatoDa = chi?.let { Autore(it.id, it.nome) } ?: io(), pagatoIl = dati.pagatoIl ?: data ?: oggi)
    }

    private fun crea(n: NuovoPagamento): Pagamento {
        val nuovo = aggiungiPagamento(n.causale?.trim(), n.importoCentesimi, n.scadenza, n.fornitore?.trim(), area = n.areaId) {
            copy(periodoDa = n.periodoDa, periodoA = n.periodoA, personeIds = n.personeIds.orEmpty())
        }
        try {
            convalida(nuovo, null)
            return n.pagato?.let { salva(nuovo.pagato(it)) } ?: nuovo
        } catch (rifiuto: Rifiuto) {
            pagamenti -= nuovo.id
            throw rifiuto
        }
    }

    private fun modifica(p: Pagamento, m: ModificaPagamento): Pagamento {
        val vuoti = m.campiDaAzzerare.orEmpty()
        if (m == ModificaPagamento()) throw Rifiuto(400, "dati_non_validi")
        if ((m.pagatoDa != null || m.pagatoIl != null) && p.stato != StatoPagamento.pagato) throw Rifiuto(409, "stato_non_compatibile")
        fun <T> nuovo(campo: ModificaPagamento.CampiDaAzzerare, inviato: T?, attuale: T?) = if (campo in vuoti) null else inviato ?: attuale
        var dopo = p.copy(
            fornitore = nuovo(ModificaPagamento.CampiDaAzzerare.fornitore, m.fornitore?.trim(), p.fornitore),
            causale = nuovo(ModificaPagamento.CampiDaAzzerare.causale, m.causale?.trim(), p.causale),
            importoCentesimi = m.importoCentesimi ?: p.importoCentesimi,
            scadenza = nuovo(ModificaPagamento.CampiDaAzzerare.scadenza, m.scadenza, p.scadenza),
            periodoDa = nuovo(ModificaPagamento.CampiDaAzzerare.periodoDa, m.periodoDa, p.periodoDa),
            periodoA = nuovo(ModificaPagamento.CampiDaAzzerare.periodoA, m.periodoA, p.periodoA),
            areaId = m.areaId ?: p.areaId,
            personeIds = m.personeIds ?: p.personeIds,
        )
        if (m.pagatoDa != null || m.pagatoIl != null) {
            conAbbinamento -= p.id
            dopo = dopo.pagato(DatiPagato(m.pagatoDa ?: p.pagatoDa?.membroId, m.pagatoIl ?: p.pagatoIl))
        }
        convalida(dopo, p)
        return salva(dopo)
    }

    private fun convalida(p: Pagamento, prima: Pagamento?) {
        val male = p.fornitore.isNullOrBlank() && p.causale.isNullOrBlank() || p.importoCentesimi !in 1..100_000_000_000 ||
            p.periodoDa != null && p.periodoA != null && p.periodoA!! < p.periodoDa
        if (male) throw Rifiuto(400, "dati_non_validi")
        etichette(p.personeIds, setOf(p.areaId), prima?.personeIds.orEmpty(), setOfNotNull(prima?.areaId))
    }

    private fun scelti(url: HttpUrl) = pagamenti.values.map(::completo).filter { p ->
        p.eliminatoIl == null &&
            url.queryParameter("membroId").let { it == null || it in p.personeIds } &&
            url.queryParameter("areaId").let { it == null || it == p.areaId } &&
            url.queryParameter("fornitore").let { it == null || normale(it) == normale(p.fornitore) }
    }

    private fun elenca(url: HttpUrl): PaginaPagamenti {
        val stato = StatoPagamento.valueOf(url.queryParameter("stato") ?: throw Rifiuto(400, "dati_non_validi"))
        val dal = url.queryParameter("dal")?.let(LocalDate::parse)
        val al = url.queryParameter("al")?.let(LocalDate::parse)
        val limite = url.queryParameter("limite")?.toInt() ?: 30
        if (limite !in 1..100) throw Rifiuto(400, "dati_non_validi")
        fun Pagamento.data() = if (stato == StatoPagamento.pagato) pagatoIl else scadenza
        val tutti = scelti(url).filter { it.stato == stato }.filter {
            val data = it.data()
            (dal == null || data != null && data >= dal) && (al == null || data != null && data <= al)
        }.sortedWith(
            if (stato == StatoPagamento.da_pagare) {
                compareBy({ it.scadenza ?: LocalDate.MAX }, { it.id })
            } else {
                compareByDescending<Pagamento> { it.pagatoIl ?: LocalDate.MIN }.thenByDescending { it.id }
            },
        )
        val da = url.queryParameter("cursore")?.toInt() ?: 0
        val (euro, altri) = tutti.partition { it.valuta == "EUR" }
        return PaginaPagamenti(
            tutti.drop(da).take(limite),
            (da + limite).toString().takeIf { da + limite < tutti.size },
            euro.sumOf { it.importoCentesimi },
            tutti.size,
            altri.size,
        )
    }

    private fun riepiloga(url: HttpUrl): Riepilogo {
        val anno = url.queryParameter("anno")!!.toInt()
        val mese = url.queryParameter("mese")?.toInt()
        val dal = LocalDate.of(anno, mese ?: 1, 1)
        val fine = if (mese == null) LocalDate.of(anno, 12, 31) else YearMonth.of(anno, mese).atEndOfMonth()
        fun indietro(giorno: LocalDate) = if (mese == null) giorno.minusYears(1) else giorno.minusMonths(1)
        val primaDal = indietro(dal)
        val primaAl = if (oggi !in dal..fine) dal.minusDays(1).let { if (mese == null) LocalDate.of(anno - 1, 12, 31) else it } else indietro(oggi)
        val (euro, altri) = scelti(url).filter { it.stato == StatoPagamento.pagato }.partition { it.valuta == "EUR" }
        val ora = euro.filter { it.pagatoIl!! in dal..fine }
        val prima = euro.filter { it.pagatoIl!! in primaDal..primaAl }
        fun List<Pagamento>.totale() = sumOf { it.importoCentesimi }
        val proposte = scelti(url).filter { p ->
            // Senza la data della ricevuta varrebbero oggi.
            p.stato == StatoPagamento.proposto && p.valuta == "EUR" && giaPagato(p) && (documento(p) ?: oggi) in dal..fine
        }
        return Riepilogo(
            TotalePeriodo(dal, fine, ora.totale(), ora.size),
            TotalePeriodo(primaDal, primaAl, prima.totale(), prima.size),
            (ora + prima).map { it.areaId }.distinct().map { a ->
                RiepilogoPerAreaInner(a, ora.filter { it.areaId == a }.totale(), prima.filter { it.areaId == a }.totale())
            }.sortedByDescending { it.totaleCentesimi },
            (ora + prima).distinctBy { normale(it.fornitore) }.map { p ->
                fun suoi(da: List<Pagamento>) = da.filter { normale(it.fornitore) == normale(p.fornitore) }.totale()
                RiepilogoPerFornitoreInner(p.fornitore, suoi(ora), suoi(prima))
            }.sortedByDescending { it.totaleCentesimi }.take(50),
            ora.groupBy { it.pagatoIl!!.monthValue }.toSortedMap().map { (m, suoi) -> RiepilogoPerMeseInner(m, suoi.totale()) },
            RiepilogoProposte(proposte.size, proposte.totale()),
            altri.count { it.pagatoIl!! in dal..fine },
        )
    }

    // Contenuti

    fun collegati(contenutoId: String) = Collegati(
        eventi.values.filter { it.provenienza?.fonte?.contenutoId == contenutoId && it.stato != StatoEvento.scartato && it.eliminatoIl == null }
            .map(::completo),
        pagamenti.values.filter {
            (it.provenienza?.fonte?.contenutoId == contenutoId || it.ricevuta?.contenutoId == contenutoId) &&
                it.stato != StatoPagamento.scartato && it.eliminatoIl == null
        }.map(::completo),
    )

    /** Le proposte spariscono sempre con il loro contenuto, ciò che è confermato solo se si chiede (F-ELI-04). */
    internal fun eliminaCon(contenutoId: String, ancheConfermati: Boolean) {
        fun segue(voceDa: Provenienza?, eliminatoIl: OffsetDateTime?, proposto: Boolean, scartato: Boolean) =
            eliminatoIl == null && voceDa?.fonte?.contenutoId == contenutoId && (proposto || ancheConfermati && !scartato)
        val suoi = eventi.values.filter { segue(it.provenienza, it.eliminatoIl, it.stato == StatoEvento.proposto, it.stato == StatoEvento.scartato) }
        val suoiPagamenti = pagamenti.values.filter {
            segue(it.provenienza, it.eliminatoIl, it.stato == StatoPagamento.proposto, it.stato == StatoPagamento.scartato)
        }
        suoi.forEach { salva(it.copy(eliminatoIl = adesso())) }
        suoiPagamenti.forEach { salva(it.copy(eliminatoIl = adesso())) }
        conContenuto[contenutoId] = conContenuto[contenutoId].orEmpty() + suoi.map { it.id } + suoiPagamenti.map { it.id }
    }

    internal fun ripristinaCon(contenutoId: String) = conContenuto.remove(contenutoId).orEmpty().forEach { id ->
        eventi[id]?.let { salva(it.copy(eliminatoIl = null)) }
        pagamenti[id]?.let { salva(it.copy(eliminatoIl = null)) }
    }

    // Comuni

    /** Falso se il contenuto da cui nasce è nel cestino: una proposta da sola non può tornare. */
    private fun origineAttiva(da: Provenienza?) = da == null || fonte(da.fonte.contenutoId).disponibile

    private fun fonte(id: String): Fonte {
        val c = backend.contenuti.tutti.find { it.id == id && it.eliminatoIl == null } ?: return Fonte(id, null, null, null, null, false)
        return Fonte(id, c.titolo, "pdf".takeIf { c.testo == null }, if (c.testo == null) 1 else null, null, true, c.categoria)
    }

    private fun completo(e: Evento) = e.copy(provenienza = e.provenienza?.let { it.copy(fonte = fonte(it.fonte.contenutoId)) })

    private fun completo(p: Pagamento) = p.copy(
        inRitardo = p.stato == StatoPagamento.da_pagare && p.scadenza?.let { it < oggi } == true,
        provenienza = p.provenienza?.let { it.copy(fonte = fonte(it.fonte.contenutoId)) },
        ricevuta = p.ricevuta?.let { fonte(it.contenutoId) },
        abbinatoA = abbinati[p.id],
        abbinabileA = abbinabileA(p),
        propostoPagato = giaPagato(p).takeIf { p.stato == StatoPagamento.proposto },
    )

    private fun normale(fornitore: String?) = fornitore?.trim()?.lowercase()?.replace(Regex("\\s+"), " ")

    private fun versione(inviata: String?, attuale: String) {
        if (inviata == null) throw Rifiuto(428, "versione_mancante")
        if (inviata != attuale) throw Rifiuto(412, "versione_superata")
    }

    private fun etichette(persone: Set<String>, aree: Set<String>, primaPersone: Set<String>, primaAree: Set<String>) {
        val famiglia = backend.famiglia!!
        val ammesse = famiglia.membri.map { it.id } + primaPersone
        val areeAmmesse = famiglia.aree.filter { !it.archiviata }.map { it.id } + primaAree
        if (!ammesse.containsAll(persone) || !areeAmmesse.containsAll(aree)) throw Rifiuto(400, "dati_non_validi")
    }

    private fun salva(e: Evento) = e.copy(etag = backend.etag()).also { eventi[it.id] = it }
    private fun salva(p: Pagamento) = p.copy(etag = backend.etag()).also { pagamenti[it.id] = it }
    private fun io() = backend.famiglia!!.membri.single { it.id == backend.io.membroId }.let { Autore(it.id, it.nome) }
    private fun adesso(): OffsetDateTime = OffsetDateTime.now(ZoneOffset.UTC)

    private fun <T> leggi(tipo: KSerializer<T>, r: RecordedRequest): T = FormatoJson.decodeFromString(tipo, r.body!!.utf8())
    private fun <T> json(tipo: KSerializer<T>, valore: T, stato: Int = 200) = MockResponse.Builder().code(stato)
        .addHeader("Content-Type", "application/json").body(FormatoJson.encodeToString(tipo, valore)).build()

    private companion object {
        val PER_GIORNO = compareBy<VoceCalendario>({ it.giorno }, { it.ora.orEmpty() }, { it.id })
        val ROMA: ZoneId = ZoneId.of("Europe/Rome")
        val INTERVALLI = mapOf(Ripetizione.Ogni.settimana to 7, Ripetizione.Ogni.mese to 28, Ripetizione.Ogni.anno to 365)
        val ORA = Regex("^([01][0-9]|2[0-3]):[0-5][0-9]$")
        val VUOTA = MockResponse.Builder().code(204).build()
    }
}
