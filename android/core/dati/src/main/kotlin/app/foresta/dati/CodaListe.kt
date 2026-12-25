package app.foresta.dati

import app.foresta.contratto.models.Lista
import app.foresta.contratto.models.ModificaVoce
import java.time.Duration
import kotlinx.serialization.Serializable

@Serializable
data class VoceVista(val id: String, val testo: String, val quantita: String?, val spuntata: Boolean)

/** @property voci prima quelle da prendere, in ordine di aggiunta, poi le spuntate, dall'ultima. */
@Serializable
data class ListaVista(val id: String, val nome: String, val voci: List<VoceVista>)

/**
 * Modifiche che non arriveranno mai, da dire a chi le ha fatte.
 *
 * @property voci le cose scritte che vanno perse, se ce ne sono.
 */
@Serializable
data class Scarto(val motivo: Motivo, val lista: String, val voci: List<String>) {
    enum class Motivo { LISTA_ELIMINATA, LISTA_PIENA, TROPPE_LISTE, NON_ACCETTATA }
}

/**
 * Una modifica che il server non ha ancora confermato.
 *
 * @property n la riconosce: unendone due ne nasce una terza, con un numero suo.
 * @property nuova crea la voce o la lista, invece di cambiarne una che c'è. Il server non fa differenza, ma
 * senza saperlo si vedrebbe rinascere una voce che qualcun altro ha eliminato.
 * @property voceCopia ciò che si rivede ripristinandola, finché il server non risponde.
 */
@Serializable
internal data class Attesa(
    val n: Long = 0,
    val listaId: String,
    val tipo: Tipo,
    val nome: String? = null,
    val voce: ModificaVoce? = null,
    val nuova: Boolean = false,
    val voceCopia: VoceVista? = null,
    val listaCopia: ListaVista? = null,
) {
    enum class Tipo { NOME, VOCE, ELIMINA, RIPRISTINA }

    val voceId get() = voce?.voceId

    /** Fa crescere la lista. */
    val aggiunge get() = nuova || voce?.eliminata == false
}

/**
 * Le modifiche in attesa, nell'ordine in cui sono state fatte.
 *
 * @property nonPrimaDi in millisecondi: finché il server ha chiesto di aspettare non parte nulla.
 * @property rinvii per lista: le altre intanto partono, perché l'ordine conta solo nella stessa.
 */
@Serializable
internal data class CodaListe(
    val prossima: Long = 1,
    val attese: List<Attesa> = emptyList(),
    val scarti: List<Scarto> = emptyList(),
    val nonPrimaDi: Long? = null,
    val rinvii: Map<String, Rinvio> = emptyMap(),
) {
    /** @property rifiuti quante volte il server ha detto che la lista non c'è, mentre c'è. */
    @Serializable
    data class Rinvio(val nonPrimaDi: Long, val volte: Int, val rifiuti: Int)

    /** Unisce [nuova] a una precedente solo se l'esito resta lo stesso. @param inVolo quelle forse già arrivate. */
    fun con(nuova: Attesa, inVolo: Set<Long>): CodaListe {
        val dove = attese.indexOfLast { it.listaId == nuova.listaId && (it.voceId == nuova.voceId || it.tipo != Attesa.Tipo.VOCE) }
        val unita = attese.getOrNull(dove)?.takeIf { it.n !in inVolo }?.unita(nuova, dopo = attese.drop(dove + 1))
        return copy(
            prossima = prossima + 1,
            attese = if (unita == null) attese + nuova.copy(n = prossima) else attese.toMutableList().also { it[dove] = unita.copy(n = prossima) },
        )
    }

    /** Le prossime che possono partire insieme: una sola, o quelle sulle voci della stessa lista. */
    fun gruppo(massimo: Int, adesso: Long): List<Attesa> {
        val prima = attese.firstOrNull { rinvii[it.listaId]?.nonPrimaDi?.nelFuturo(adesso) != true } ?: return emptyList()
        if (prima.tipo != Attesa.Tipo.VOCE) return listOf(prima)
        return attese.filter { it.listaId == prima.listaId }.takeWhile { it.tipo == Attesa.Tipo.VOCE }.take(massimo)
    }

    fun senza(quali: Set<Long>, perche: Scarto): CodaListe {
        val gia = scarti.find { it.motivo == perche.motivo && it.lista == perche.lista }
        val insieme = perche.copy(voci = (gia?.voci.orEmpty() + perche.voci).distinct())
        return arrivate(quali).copy(scarti = scarti.filter { it != gia } + insieme)
    }

    /** Il server ha risposto su queste: per le loro liste si ricomincia a contare. */
    fun arrivate(quali: Set<Long>): CodaListe {
        val (via, restano) = attese.partition { it.n in quali }
        return copy(attese = restano, nonPrimaDi = null, rinvii = rinvii - via.map { it.listaId }.toSet())
    }

    /** @param rifiuto il server dice che la lista non c'è, e invece c'è. */
    fun rinvia(listaId: String, adesso: Long, rifiuto: Boolean): CodaListe {
        val prima = rinvii[listaId]
        val volte = (prima?.volte ?: 0) + 1
        val pausa = minOf(PAUSA.multipliedBy(volte.toLong()), PAUSA_LISTA).toMillis()
        return copy(rinvii = rinvii + (listaId to Rinvio(adesso + pausa, volte, (prima?.rifiuti ?: 0) + if (rifiuto) 1 else 0)))
    }

    companion object {
        /** Prima di ripetere, se il server non dice quanto aspettare. Per una lista sola cresce ogni volta. */
        val PAUSA: Duration = Duration.ofSeconds(5)
        val PAUSA_LISTA: Duration = Duration.ofSeconds(30)
        val PAUSA_MINIMA: Duration = Duration.ofSeconds(1)
        val PAUSA_MASSIMA: Duration = Duration.ofHours(1)
    }
}

/** Un'attesa impossibile viene da un orologio spostato: non conta. */
internal fun Long.nelFuturo(adesso: Long) = this - adesso in 1..CodaListe.PAUSA_MASSIMA.toMillis()

/**
 * La coda di una persona in una famiglia. Se la sessione scade resta sul telefono finché non rientra, come i
 * file da caricare (F-ACQ-15).
 *
 * @property nomi delle liste che riguarda, per dirli anche se intanto sono state eliminate.
 * @property senzaPadroneDal in millisecondi: da quando quella persona, in quella famiglia, non è dentro.
 */
@Serializable
internal data class CodaDi(val utente: Utente, val coda: CodaListe, val nomi: Map<String, String> = emptyMap(), val senzaPadroneDal: Long? = null)


private fun Attesa.unita(nuova: Attesa, dopo: List<Attesa>): Attesa? {
    if (tipo == Attesa.Tipo.NOME && nuova.tipo == Attesa.Tipo.NOME) return copy(nome = nuova.nome)
    val mia = voce ?: return null
    val sua = nuova.voce ?: return null
    // Eliminare e ripristinare contano anche per ciò che nel frattempo fanno gli altri: restano passi a sé.
    if (mia.eliminata != null || sua.eliminata != null) return null
    // Tra le spuntate l'ultima sta in cima: la spunta non può passare davanti a una fatta prima.
    if (sua.spuntata == true && dopo.any { it.listaId == listaId && it.voce?.spuntata == true }) return null
    return copy(
        voce = mia.copy(testo = sua.testo ?: mia.testo, quantita = sua.quantita ?: mia.quantita, spuntata = sua.spuntata ?: mia.spuntata),
    )
}

/** Le cose scritte che non arriveranno. */
internal fun List<Attesa>.testi(): List<String> =
    mapNotNull { a -> a.voce?.testo?.let { a.voceId to it } ?: a.voceCopia?.let { it.id to it.testo } }.toMap().values.toList()

/** Le liste del server come saranno quando le modifiche in attesa saranno arrivate. */
internal fun vista(server: List<Lista>, attese: List<Attesa>): List<ListaVista> {
    val liste = server.associateTo(LinkedHashMap()) { l ->
        l.id to ListaVista(l.id, l.nome, l.voci.map { VoceVista(it.id, it.testo, it.quantita, it.spuntata) })
    }
    attese.forEach { a ->
        val lista = liste[a.listaId]
        when (a.tipo) {
            Attesa.Tipo.NOME -> if (lista != null) {
                liste[a.listaId] = lista.copy(nome = a.nome.orEmpty())
            } else if (a.nuova) {
                liste[a.listaId] = ListaVista(a.listaId, a.nome.orEmpty(), emptyList())
            }
            Attesa.Tipo.ELIMINA -> liste.remove(a.listaId)
            Attesa.Tipo.RIPRISTINA -> if (lista == null) a.listaCopia?.let { liste[a.listaId] = it }
            Attesa.Tipo.VOCE -> if (lista != null) liste[a.listaId] = lista.copy(voci = lista.voci.dopo(a))
        }
    }
    return liste.values.toList()
}

private fun List<VoceVista>.dopo(attesa: Attesa): List<VoceVista> {
    val m = attesa.voce ?: return this
    val prima = find { it.id == m.voceId }
    if (m.eliminata == true) return if (prima == null) this else this - prima
    val di = prima ?: attesa.voceCopia ?: if (attesa.nuova) VoceVista(m.voceId, "", null, false) else return this
    val dopo = di.copy(
        testo = m.testo ?: di.testo,
        quantita = if (m.quantita == null) di.quantita else m.quantita?.ifEmpty { null },
        spuntata = m.spuntata ?: di.spuntata,
    )
    if (prima != null && prima.spuntata == dopo.spuntata) return map { if (it.id == dopo.id) dopo else it }
    val altre = filter { it.id != dopo.id }
    val daPrendere = altre.count { !it.spuntata }
    val posto = when {
        dopo.spuntata || attesa.nuova -> daPrendere
        // L'ordine di aggiunta è quello degli identificativi, salvo ciò che è nato senza rete: poi decide il server.
        else -> altre.take(daPrendere).indexOfFirst { it.id > dopo.id }.takeIf { it >= 0 } ?: daPrendere
    }
    return altre.toMutableList().also { it.add(posto, dopo) }
}
