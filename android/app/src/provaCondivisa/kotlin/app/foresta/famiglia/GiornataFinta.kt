package app.foresta.famiglia

import app.foresta.contratto.models.Autore
import app.foresta.contratto.models.Briefing
import app.foresta.contratto.models.Contenuto
import app.foresta.contratto.models.DecisioneDaPrendere
import app.foresta.contratto.models.Dispositivo
import app.foresta.contratto.models.Evento
import app.foresta.contratto.models.Notifica
import app.foresta.contratto.models.Novita
import app.foresta.contratto.models.Pagamento
import app.foresta.contratto.models.StatoContenuto
import app.foresta.contratto.models.StatoEvento
import app.foresta.contratto.models.StatoPagamento
import app.foresta.contratto.models.TipoNotifica
import app.foresta.contratto.models.TipoVoce
import app.foresta.contratto.models.VoceCalendario
import app.foresta.dati.FormatoJson
import app.foresta.famiglia.contenuti.sintesi
import app.foresta.famiglia.notifiche.Postino
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import mockwebserver3.RecordedRequest

/** Briefing, telefoni e notifiche del contratto 1.2.0, in memoria. */
class GiornataFinta(private val backend: BackendFinto) {
    /** Preparato in un altro giorno. Senza, è quello di oggi per il server. */
    var giorno: LocalDate? = null
    var introduzione: String? = null
    var novita = emptyList<Novita>()

    /** I telefoni registrati, con il loro FID. */
    val dispositivi: MutableMap<String, String> = linkedMapOf()

    private val notifiche = mutableMapOf<String, () -> Notifica>()
    private val gruppi = mutableMapOf<String, Set<String>>()

    internal fun gruppo(notificaId: String) = gruppi[notificaId].orEmpty()

    /** F-NOT-02: i contenuti di uno stesso autore, in una notifica sola. */
    fun avvisa(autore: Autore, vararg contenuti: Contenuto): String = synchronized(backend) {
        val id = backend.nuovoId()
        gruppi[id] = contenuti.map { it.id }.toSet()
        notifiche[id] = {
            val presenti = backend.contenuti.tutti.filter { it.id in gruppo(id) && it.eliminatoIl == null }
            Notifica(id, TipoNotifica.nuovi_contenuti, autore, presenti.size, presenti.singleOrNull()?.id, null)
        }
        id
    }

    fun ricorda(evento: Evento) = promemoria { backend.voci.evento(evento.id).takeIf { it.eliminatoIl == null }?.let(::voce) }

    fun ricorda(pagamento: Pagamento) = promemoria {
        backend.voci.pagamento(pagamento.id).takeIf { it.eliminatoIl == null && it.stato == StatoPagamento.da_pagare }?.let(::voce)
    }

    private fun promemoria(voce: () -> VoceCalendario?): String = synchronized(backend) {
        backend.nuovoId().also { id -> notifiche[id] = { Notifica(id, TipoNotifica.promemoria, null, 0, null, voce()) } }
    }

    internal fun notifica(id: String) = notifiche[id]?.invoke() ?: throw Rifiuto(404, "non_trovato")

    internal fun registra(id: String, r: RecordedRequest) {
        val fid = FormatoJson.decodeFromString(Dispositivo.serializer(), r.body!!.utf8()).fid
        if (fid.length !in 1..255) throw Rifiuto(400, "dati_non_validi")
        dispositivi.values.remove(fid)
        dispositivi[id] = fid
    }

    internal fun briefing(): Briefing {
        val oggi = backend.voci.oggi
        val eventi = backend.voci.tuttiEventi.filter { it.eliminatoIl == null }
        val pagamenti = backend.voci.tuttiPagamenti.filter { it.eliminatoIl == null }
        val decisioni = backend.contenuti.tutti.filter { it.eliminatoIl == null && it.stato == StatoContenuto.da_verificare }
            .sortedByDescending { it.creatoIl.toInstant() }
            .map { DecisioneDaPrendere(contenuto = it.sintesi()) } +
            eventi.filter { it.stato == StatoEvento.proposto }.map { DecisioneDaPrendere(evento = it) } +
            pagamenti.filter { it.stato == StatoPagamento.proposto }.map { DecisioneDaPrendere(pagamento = backend.voci.pagamento(it.id)) }
        return Briefing(
            giorno ?: oggi,
            OffsetDateTime.now(ZoneOffset.UTC),
            introduzione,
            decisioni.take(20),
            (decisioni.size - 20).coerceAtLeast(0),
            eventi.filter { it.stato == StatoEvento.confermato && it.giorno in oggi..oggi.plusDays(1) }.map(::voce).sortedBy { it.giorno },
            pagamenti.filter { it.stato == StatoPagamento.da_pagare && it.scadenza?.let { s -> s <= oggi.plusDays(7) } == true }
                .map(::voce).sortedBy { it.giorno },
            novita,
        )
    }

    private fun voce(e: Evento) = VoceCalendario(
        TipoVoce.evento, e.id, e.titolo, e.giorno, e.ora, e.giornoFine, e.oraFine, e.ripetizione != null, null, null, null, false,
        e.personeIds, e.areeIds,
    )

    private fun voce(p: Pagamento) = VoceCalendario(
        TipoVoce.pagamento, p.id, p.causale ?: p.fornitore!!, p.scadenza!!, null, null, null, false, p.importoCentesimi, p.valuta, p.stato,
        p.scadenza!! < backend.voci.oggi, p.personeIds, setOf(p.areaId),
    )
}

/** Al posto di Firebase: nessun messaggio vero. */
class PostinoFinto : Postino {
    val chiamate = CopyOnWriteArrayList<String>()

    /** Come `onRegistered`: deve tornare subito. */
    @Volatile
    var allaIscrizione: () -> Unit = {}
    override fun iscrivi() {
        chiamate += "iscrivi"
        allaIscrizione()
    }

    @Volatile
    var rete = true
    var primaDiDisiscrivere: suspend () -> Unit = {}
    override suspend fun disiscrivi(): Boolean {
        chiamate += "disiscrivi"
        primaDiDisiscrivere()
        return rete
    }
}

/** Oggi a Roma. */
fun oggiInventato(): LocalDate = LocalDate.now(ZoneId.of("Europe/Rome"))
