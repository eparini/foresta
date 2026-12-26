package app.foresta.dati

import app.foresta.contratto.apis.AccessoApi
import app.foresta.contratto.apis.AreeApi
import app.foresta.contratto.apis.CalendarioApi
import app.foresta.contratto.apis.CestinoApi
import app.foresta.contratto.apis.ChatApi
import app.foresta.contratto.apis.ContenutiApi
import app.foresta.contratto.apis.EsportazioneApi
import app.foresta.contratto.apis.FamigliaApi
import app.foresta.contratto.apis.HomeApi
import app.foresta.contratto.apis.InvitiApi
import app.foresta.contratto.apis.ListeApi
import app.foresta.contratto.apis.NotificheApi
import app.foresta.contratto.apis.PagamentiApi
import app.foresta.contratto.models.Area
import app.foresta.contratto.models.Famiglia
import app.foresta.contratto.models.Membro
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.Serializable
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.create

/** Di chi è un file da caricare: anche la stessa persona, in un altro nucleo, non è la stessa cosa. */
@Serializable
data class Utente(val utenteId: String, val famigliaId: String)

internal class Versione(val id: String, val etag: String)

/** Le chiamate autenticate. Si raggiungono solo da [Turno.chiama], quindi sempre con i token di quel turno. */
internal class Api(retrofit: Retrofit) {
    val accesso: AccessoApi = retrofit.create()
    val famiglie: FamigliaApi = retrofit.create()
    val inviti: InvitiApi = retrofit.create()
    val aree: AreeApi = retrofit.create()
    val contenuti: ContenutiApi = retrofit.create()
    val cestino: CestinoApi = retrofit.create()
    val chat: ChatApi = retrofit.create()
    val calendario: CalendarioApi = retrofit.create()
    val pagamenti: PagamentiApi = retrofit.create()
    val flusso: FlussoApi = retrofit.create()
    val home: HomeApi = retrofit.create()
    val notifiche: NotificheApi = retrofit.create()
    val liste: ListeApi = retrofit.create()
    val esportazioni: EsportazioneApi = retrofit.create()
}

/**
 * Una sessione e il suo lavoro. Fuori da questo modulo è un segno opaco: chi chiede qualcosa lo prende
 * al momento del tocco e lo passa, così un'attesa non può spostare la richiesta sulla sessione di chi
 * è entrato dopo. I token cambiano con il rinnovo, il turno no.
 *
 * Tranne [versione] in lettura, il registro degli etag si usa solo con [modifiche].
 */
class Turno internal constructor(
    apiDi: (Turno) -> Api,
    @Volatile internal var refresh: String? = null,
    @Volatile internal var accesso: String? = null,
) {
    /** Nullo finché non si sa, e per chi non ha un nucleo. */
    @Volatile
    internal var utente: Utente? = null

    /** È finita perché il nucleo non c'è più (F-ESP-02). */
    @Volatile
    internal var eliminato = false

    private val api by lazy { apiDi(this) }

    internal suspend fun <T> chiama(chiamata: suspend Api.() -> Response<T>): T = esito { api.chiamata() }

    /** Una modifica alla volta. */
    internal val modifiche = Mutex()

    /** Una rilettura alla volta: l'ultima partita è anche l'ultima pubblicata. */
    internal val letture = Mutex()

    /** Quante modifiche sono finite. */
    @Volatile
    internal var versione = 0

    /**
     * Per ogni risorsa, gli etag vecchi che valgono come quello attuale: da allora sono cambiate solo
     * cose decise qui, o soltanto l'etag. Se ci ha messo mano qualcun altro l'elenco si svuota, e chi
     * era partito da un etag vecchio riceve il suo 412.
     */
    private val superati = HashMap<String, MutableSet<String>>()
    private val attuali = HashMap<String, String>()

    internal fun etagAttuale(id: String, etag: String): String = attuali[id]?.takeIf { etag in superati[id].orEmpty() } ?: etag

    /** @param mia la versione che il server ha appena accettato di sostituire con la nostra. */
    internal fun confronta(prima: Famiglia?, dopo: Famiglia?, mia: Versione? = null) {
        confronta(prima?.membri, dopo?.membri, mia, Membro::id, Membro::etag) { copy(etag = it) }
        confronta(prima?.aree, dopo?.aree, mia, Area::id, Area::etag) { copy(etag = it) }
    }

    private fun <T> confronta(
        prima: List<T>?,
        dopo: List<T>?,
        mia: Versione?,
        id: (T) -> String,
        etag: (T) -> String,
        conEtag: T.(String) -> T,
    ) {
        val vecchie = prima.orEmpty().associateBy(id)
        dopo.orEmpty().forEach { nuova ->
            val vecchia = vecchie[id(nuova)] ?: return@forEach
            if (etag(vecchia) == etag(nuova)) return@forEach
            val nostra = mia != null && mia.id == id(nuova) && mia.etag == etag(vecchia)
            if (nostra || vecchia.conEtag(etag(nuova)) == nuova) {
                superati.getOrPut(id(nuova), ::HashSet) += etag(vecchia)
            } else {
                superati.remove(id(nuova))
            }
            attuali[id(nuova)] = etag(nuova)
        }
    }
}
