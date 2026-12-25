package app.foresta.famiglia

import app.foresta.contratto.models.Autore
import app.foresta.contratto.models.ElencoListe
import app.foresta.contratto.models.Lista
import app.foresta.contratto.models.ModificaVoce
import app.foresta.contratto.models.ModificheVoci
import app.foresta.contratto.models.NomeLista
import app.foresta.contratto.models.VoceLista
import app.foresta.dati.FormatoJson
import app.foresta.dati.Liste
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.serialization.KSerializer
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest

/** Liste condivise del contratto 1.3.0, in memoria. Chi chiama da fuori prende il blocco di [BackendFinto]. */
class ListeFinte(private val backend: BackendFinto) {
    private class Voce(val id: String, var testo: String, val creataDa: Autore, var quantita: String? = null) {
        /** Quando è stata spuntata, in ordine. */
        var spunta: Int? = null
        var spuntataDa: Autore? = null
        var eliminata = false
    }

    private class ListaFinta(val id: String, var nome: String) {
        val voci = linkedMapOf<String, Voce>()
        var eliminata = false
        var etag = ""
    }

    private val liste = linkedMapOf<String, ListaFinta>()
    private var spunte = 0

    /** La risposta a una prossima scrittura, che non viene eseguita, o [lettura]. @property lista nulla se vale per tutte. */
    class Respinta(val stato: Int, val codice: String, val riprovaDopo: Int?, val lista: String?, val lettura: Boolean)
    val respinte = ConcurrentLinkedQueue<Respinta>()

    fun respingi(volte: Int, stato: Int, codice: String, riprovaDopo: Int? = null, lista: String? = null, letture: Boolean = false) =
        repeat(volte) { respinte += Respinta(stato, codice, riprovaDopo, lista, letture) }

    init {
        daCapo()
    }

    /** F-LIS-01: quelle di un nucleo appena nato. */
    fun daCapo(): Unit = synchronized(backend) {
        liste.clear()
        listOf("lista-spesa" to "Spesa", "lista-farmacia" to "Farmacia").forEach { (id, nome) -> liste[id] = ListaFinta(id, nome).cambiata() }
    }

    val tutte get() = synchronized(backend) { liste.values.filter { !it.eliminata }.map { it.completa() } }
    fun lista(id: String = SPESA) = tutte.single { it.id == id }

    /** Le cose nella lista, come le vede chi la apre: "Latte ×2 litri", "[Uova]" se spuntate. */
    fun voci(id: String = SPESA) = lista(id).voci.map { v -> (v.testo + v.quantita?.let { " ×$it" }.orEmpty()).let { if (v.spuntata) "[$it]" else it } }

    /** Un altro telefono della famiglia, nello stesso momento. */
    fun altrove(id: String, chi: Autore, vararg modifiche: ModificaVoce): Unit = synchronized(backend) {
        val _ = modifica(id, modifiche.toList(), chi)
    }

    fun aggiungi(id: String, chi: Autore, vararg testi: String): List<String> = synchronized(backend) {
        testi.map { t -> backend.nuovoId().also { modifica(id, listOf(ModificaVoce(it, testo = t)), chi) } }
    }

    fun eliminaAltrove(id: String): Unit = synchronized(backend) { liste.getValue(id).run { eliminata = true; val _ = cambiata() } }

    fun creaAltrove(nome: String, id: String = backend.nuovoId()): String = synchronized(backend) { id.also { val _ = salva(it, nome) } }

    private fun ListaFinta.cambiata() = also { etag = backend.etag() }

    private fun ListaFinta.completa(): Lista {
        val presenti = voci.values.filter { !it.eliminata }
        val ordinate = presenti.filter { it.spunta == null } + presenti.filter { it.spunta != null }.sortedByDescending { it.spunta }
        return Lista(
            id,
            nome,
            ordinate.map { VoceLista(it.id, it.testo, it.quantita, it.spunta != null, it.creataDa, it.spuntataDa) },
            OffsetDateTime.now(ZoneOffset.UTC),
            etag,
        )
    }

    private fun trova(id: String) = liste[id]?.takeIf { !it.eliminata } ?: throw Rifiuto(404, "non_trovato")

    private fun salva(id: String, nome: String): ListaFinta {
        if (nome.isBlank() || nome.length > 60) throw Rifiuto(400, "dati_non_validi")
        val lista = liste[id]
        if (lista?.eliminata == true) throw Rifiuto(409, "stato_non_compatibile")
        if (lista == null) controllaPosto()
        return (lista ?: ListaFinta(id, nome).also { liste[id] = it }).apply { this.nome = nome }.cambiata()
    }

    private fun controllaPosto() {
        if (liste.values.count { !it.eliminata } >= Liste.MASSIMO_LISTE) throw Rifiuto(409, "limite_raggiunto")
    }

    private fun modifica(id: String, modifiche: List<ModificaVoce>, chi: Autore): ListaFinta {
        val lista = trova(id)
        if (modifiche.size !in 1..300) throw Rifiuto(400, "dati_non_validi")
        modifiche.forEach { m ->
            val testo = m.testo
            val quantita = m.quantita
            if (testo != null && (testo.isBlank() || testo.length > 200) || quantita != null && quantita.length > 40) throw Rifiuto(400, "dati_non_validi")
        }
        // Tutte o nessuna: si contano prima di toccare qualcosa.
        val presenti = lista.voci.values.filter { !it.eliminata }.map { it.id }.toMutableSet()
        modifiche.forEach {
            when {
                it.eliminata == true -> presenti -= it.voceId
                it.eliminata == false && it.voceId in lista.voci -> presenti += it.voceId
                it.voceId !in lista.voci && it.testo != null -> presenti += it.voceId
            }
        }
        if (presenti.size > Liste.MASSIMO_VOCI) throw Rifiuto(409, "limite_raggiunto")
        modifiche.forEach { lista.applica(it, chi) }
        return lista.cambiata()
    }

    private fun ListaFinta.applica(m: ModificaVoce, chi: Autore) {
        val voce = voci[m.voceId] ?: Voce(m.voceId, m.testo ?: return, chi).also { voci[m.voceId] = it }
        if (voce.eliminata) {
            if (m.eliminata != false) return
            voce.eliminata = false
        }
        m.testo?.let { voce.testo = it }
        m.quantita?.let { q -> voce.quantita = q.ifEmpty { null } }
        m.spuntata?.let {
            if (it && voce.spunta == null) voce.spunta = ++spunte
            if (!it) voce.spunta = null
            voce.spuntataDa = if (it) chi else null
        }
        if (m.eliminata == true) voce.eliminata = true
    }

    internal fun esegui(r: RecordedRequest, percorso: List<String>): MockResponse {
        respinte.find { it.lettura == (r.method == "GET") && (it.lista == null || it.lista == percorso.getOrNull(1)) }?.let {
            respinte.remove(it)
            return MockResponse.Builder().code(it.stato).addHeader("Content-Type", "application/problem+json")
                .apply { if (it.riprovaDopo != null) addHeader("Retry-After", it.riprovaDopo) }
                .body("""{"title":"Errore","status":${it.stato},"codice":"${it.codice}"}""").build()
        }
        val io = Autore(backend.io.membroId!!, backend.famiglia!!.membri.first { it.id == backend.io.membroId }.nome)
        val id = percorso.getOrNull(1)
        return when ("${r.method} ${percorso.drop(2).joinToString("/")}".trim()) {
            "GET" -> if (id == null) {
                val etag = "\"${liste.values.filter { !it.eliminata }.joinToString("-") { it.etag.trim('"') }}\""
                seDiverso(r, etag) { json(ElencoListe.serializer(), ElencoListe(tutte)) }
            } else {
                trova(id).let { l -> seDiverso(r, l.etag) { json(Lista.serializer(), l.completa()) } }
            }
            "PUT" -> json(Lista.serializer(), salva(id!!, corpo(NomeLista.serializer(), r).nome).completa())
            "DELETE" -> {
                val lista = liste[id] ?: throw Rifiuto(404, "non_trovato")
                lista.eliminata = true
                lista.cambiata()
                MockResponse.Builder().code(204).build()
            }
            "POST ripristina" -> {
                val lista = liste[id] ?: throw Rifiuto(404, "non_trovato")
                if (lista.eliminata) controllaPosto()
                lista.eliminata = false
                json(Lista.serializer(), lista.cambiata().completa())
            }
            "POST modifiche" -> json(Lista.serializer(), modifica(id!!, corpo(ModificheVoci.serializer(), r).modifiche, io).completa())
            else -> throw Rifiuto(404, "non_trovato")
        }
    }

    private fun seDiverso(r: RecordedRequest, etag: String, risposta: () -> MockResponse) =
        if (r.headers["If-None-Match"] == etag) {
            MockResponse.Builder().code(304).addHeader("ETag", etag).build()
        } else {
            risposta().newBuilder().addHeader("ETag", etag).build()
        }

    private fun <T> corpo(tipo: KSerializer<T>, r: RecordedRequest) = FormatoJson.decodeFromString(tipo, r.body!!.utf8())
    private fun <T> json(tipo: KSerializer<T>, valore: T) =
        MockResponse.Builder().addHeader("Content-Type", "application/json").body(FormatoJson.encodeToString(tipo, valore)).build()

    companion object {
        const val SPESA = "lista-spesa"
        const val FARMACIA = "lista-farmacia"
    }
}
