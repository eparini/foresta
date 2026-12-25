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

    /** Come sul server, chi non è tra i destinatari non sa nemmeno che esiste. */
    private class Avviso(val destinatari: Set<String>, val contenuti: Set<String>, val leggi: () -> Notifica)

    private val avvisi = mutableMapOf<String, Avviso>()
    private fun mio(notificaId: String) = avvisi[notificaId]?.takeIf { backend.io.membroId in it.destinatari }

    internal fun gruppo(notificaId: String) = mio(notificaId)?.contenuti.orEmpty()
    internal fun notifica(id: String) = mio(id)?.leggi() ?: throw Rifiuto(404, "non_trovato")

    private fun nuovo(destinatari: Set<String>?, contenuti: Set<String> = emptySet(), leggi: (String) -> Notifica): String = synchronized(backend) {
        backend.nuovoId().also { id -> avvisi[id] = Avviso(destinatari ?: setOf(backend.io.membroId!!), contenuti) { leggi(id) } }
    }

    /** F-NOT-02: i contenuti di uno stesso autore, in una notifica sola. */
    fun avvisa(autore: Autore, vararg contenuti: Contenuto, destinatari: Set<String>? = null): String {
        val gruppo = contenuti.map { it.id }.toSet()
        return nuovo(destinatari, gruppo) { id ->
            val presenti = backend.contenuti.tutti.filter { it.id in gruppo && it.eliminatoIl == null }
            Notifica(id, TipoNotifica.nuovi_contenuti, autore, presenti.size, presenti.singleOrNull()?.id, null)
        }
    }

    /** Vale finché la voce comincia, o scade, ancora quel giorno. */
    fun ricorda(evento: Evento, giorno: LocalDate = evento.giorno, destinatari: Set<String>? = null) = promemoria(destinatari) {
        backend.voci.impegni(giorno, giorno).find { it.id == evento.id && it.giorno == giorno }
    }

    fun ricorda(pagamento: Pagamento, destinatari: Set<String>? = null): String {
        val giorno = pagamento.scadenza!!
        return promemoria(destinatari) { daPagare().find { it.id == pagamento.id && it.scadenza == giorno }?.let(backend.voci::voce) }
    }

    private fun promemoria(destinatari: Set<String>?, voce: () -> VoceCalendario?) = nuovo(destinatari) { id ->
        voce().let { Notifica(id, TipoNotifica.promemoria, null, if (it == null) 0 else 1, null, it) }
    }

    private fun daPagare() = backend.voci.tuttiPagamenti.filter { it.eliminatoIl == null && it.stato == StatoPagamento.da_pagare }
        .map { backend.voci.pagamento(it.id) }

    internal fun registra(id: String, r: RecordedRequest) {
        val fid = FormatoJson.decodeFromString(Dispositivo.serializer(), r.body!!.utf8()).fid
        if (fid.length !in 1..255) throw Rifiuto(400, "dati_non_validi")
        dispositivi.values.remove(fid)
        dispositivi[id] = fid
    }

    /** Come `ServizioBriefing`: in ogni sezione ciò che riguarda chi legge viene prima (F-HOM-03). */
    internal fun briefing(): Briefing {
        val oggi = backend.voci.oggi
        val io = backend.io.membroId
        val decisioni = decisioni(oggi).sortedWith(
            compareBy({ io !in it.persone }, { it.passata }, { it.data ?: LocalDate.MAX }, { it.id }),
        ).map { it.decisione }
        return Briefing(
            giorno ?: oggi,
            OffsetDateTime.now(ZoneOffset.UTC),
            introduzione,
            decisioni.take(20),
            (decisioni.size - 20).coerceAtLeast(0),
            backend.voci.impegni(oggi, oggi.plusDays(1)).sortedBy { io !in it.personeIds },
            daPagare().filter { it.scadenza?.let { s -> s <= oggi.plusDays(7) } == true }
                .sortedWith(compareBy({ io !in it.personeIds }, { it.scadenza }, { it.id })).map(backend.voci::voce),
            novita,
        )
    }

    private class Candidata(val decisione: DecisioneDaPrendere, val id: String, val persone: Set<String>, val data: LocalDate?, val passata: Boolean = false)

    private fun decisioni(oggi: LocalDate) =
        backend.contenuti.tutti.filter { it.eliminatoIl == null && it.stato == StatoContenuto.da_verificare }.map {
            Candidata(DecisioneDaPrendere(contenuto = it.sintesi()), it.id, it.personeIds, it.datiEstratti.scadenza)
        } + backend.voci.tuttiEventi.filter { it.eliminatoIl == null && it.stato == StatoEvento.proposto }.map {
            val finisce = it.ripetizione.let { r -> if (r == null) it.giornoFine ?: it.giorno else r.finoAl ?: LocalDate.MAX }
            Candidata(DecisioneDaPrendere(evento = it), it.id, it.personeIds, it.giorno, finisce < oggi)
        } + backend.voci.tuttiPagamenti.filter { it.eliminatoIl == null && it.stato == StatoPagamento.proposto }.map {
            Candidata(DecisioneDaPrendere(pagamento = backend.voci.pagamento(it.id)), it.id, it.personeIds, it.scadenza)
        }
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
