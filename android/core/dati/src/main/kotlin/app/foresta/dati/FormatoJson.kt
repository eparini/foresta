package app.foresta.dati

import app.foresta.contratto.models.AutoreMessaggio
import app.foresta.contratto.models.CampoAzzerabile
import app.foresta.contratto.models.Categoria
import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.ErroreElaborazione
import app.foresta.contratto.models.FileContenuto
import app.foresta.contratto.models.IconaArea
import app.foresta.contratto.models.Origine
import app.foresta.contratto.models.PassoElaborazione
import app.foresta.contratto.models.Ruolo
import app.foresta.contratto.models.StatoAzione
import app.foresta.contratto.models.StatoContenuto
import app.foresta.contratto.models.StatoEvento
import app.foresta.contratto.models.StatoMessaggio
import app.foresta.contratto.models.StatoPagamento
import app.foresta.contratto.models.TipoAzione
import app.foresta.contratto.models.TipoDocumento
import app.foresta.contratto.models.TipoEvento
import app.foresta.contratto.models.TipoNotifica
import app.foresta.contratto.models.TipoVoce
import java.net.URI
import java.time.DateTimeException
import java.time.LocalDate
import java.time.OffsetDateTime
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule

/** Un testo nel JSON, un tipo nel codice. */
private class DaTesto<T : Any>(nome: String, private val scrivi: (T) -> String, private val leggi: (String) -> T) :
    KSerializer<T> {
    override val descriptor = PrimitiveSerialDescriptor("app.foresta.$nome", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: T) = encoder.encodeString(scrivi(value))
    override fun deserialize(decoder: Decoder): T = try {
        leggi(decoder.decodeString())
    } catch (e: DateTimeException) {
        throw SerializationException(e) // Così ogni risposta illeggibile si tratta nello stesso modo.
    }
}

/**
 * Il contratto chiede di tollerare campi e valori sconosciuti. Il codice generato non ha un valore
 * "sconosciuto": qui ogni enumerazione dichiara quello prudente.
 */
val FormatoJson = Json {
    ignoreUnknownKeys = true
    // Un campo nullo e uno assente si equivalgono in lettura; in scrittura il nullo non si invia,
    // perché in una modifica significa "resta com'è".
    explicitNulls = false
    serializersModule = SerializersModule {
        contextual(OffsetDateTime::class, DaTesto("Istante", OffsetDateTime::toString, OffsetDateTime::parse))
        contextual(Colore::class, DaTesto("Colore", Colore::value) { Colore.decode(it) ?: Colore.bosco })
        contextual(IconaArea::class, DaTesto("IconaArea", IconaArea::value) { IconaArea.decode(it) ?: IconaArea.altro })
        contextual(Ruolo::class, DaTesto("Ruolo", Ruolo::value) { Ruolo.decode(it) ?: Ruolo.membro })
        contextual(
            CodiceErrore::class,
            DaTesto("CodiceErrore", CodiceErrore::value) { CodiceErrore.decode(it) ?: CodiceErrore.errore_interno },
        )
        contextual(LocalDate::class, DaTesto("Giorno", LocalDate::toString, LocalDate::parse))
        contextual(URI::class, DaTesto("Indirizzo", URI::toString, URI::create))
        // Solo in scrittura.
        contextual(CampoAzzerabile::class, DaTesto("CampoAzzerabile", CampoAzzerabile::value, CampoAzzerabile::valueOf))
        contextual(Categoria::class, DaTesto("Categoria", Categoria::value) { Categoria.decode(it) ?: Categoria.documento })
        contextual(Origine::class, DaTesto("Origine", Origine::value) { Origine.decode(it) ?: Origine.file })
        contextual(
            StatoContenuto::class,
            DaTesto("StatoContenuto", StatoContenuto::value) { StatoContenuto.decode(it) ?: StatoContenuto.pronto },
        )
        contextual(
            TipoDocumento::class,
            DaTesto("TipoDocumento", TipoDocumento::value) { TipoDocumento.decode(it) ?: TipoDocumento.altro },
        )
        contextual(
            PassoElaborazione::class,
            DaTesto("PassoElaborazione", PassoElaborazione::value) {
                PassoElaborazione.decode(it) ?: PassoElaborazione.catalogazione
            },
        )
        contextual(
            ErroreElaborazione::class,
            DaTesto("ErroreElaborazione", ErroreElaborazione::value) {
                ErroreElaborazione.decode(it) ?: ErroreElaborazione.sconosciuto
            },
        )
        // Ciò che non si riconosce non deve passare per una domanda della persona.
        contextual(
            AutoreMessaggio::class,
            DaTesto("AutoreMessaggio", AutoreMessaggio::value) { AutoreMessaggio.decode(it) ?: AutoreMessaggio.foresta },
        )
        contextual(
            StatoMessaggio::class,
            DaTesto("StatoMessaggio", StatoMessaggio::value) { StatoMessaggio.decode(it) ?: StatoMessaggio.completo },
        )
        contextual(TipoVoce::class, DaTesto("TipoVoce", TipoVoce::value) { TipoVoce.decode(it) ?: TipoVoce.evento })
        contextual(TipoEvento::class, DaTesto("TipoEvento", TipoEvento::value) { TipoEvento.decode(it) ?: TipoEvento.evento })
        // Su ciò che non si riconosce non si propone di decidere, né di pagare.
        contextual(StatoEvento::class, DaTesto("StatoEvento", StatoEvento::value) { StatoEvento.decode(it) ?: StatoEvento.scartato })
        contextual(
            StatoPagamento::class,
            DaTesto("StatoPagamento", StatoPagamento::value) { StatoPagamento.decode(it) ?: StatoPagamento.scartato },
        )
        // Senza il campo del suo tipo l'azione si mostra e basta: vedi `Azione.conosciuta`.
        contextual(TipoAzione::class, DaTesto("TipoAzione", TipoAzione::value) { TipoAzione.decode(it) ?: TipoAzione.correggi_contenuto })
        // Al più si chiede di annullare, e decide il server.
        contextual(StatoAzione::class, DaTesto("StatoAzione", StatoAzione::value) { StatoAzione.decode(it) ?: StatoAzione.eseguita })
        contextual(
            TipoNotifica::class,
            DaTesto("TipoNotifica", TipoNotifica::value) { TipoNotifica.decode(it) ?: TipoNotifica.nuovi_contenuti },
        )
        // `Contenuto.file` è annullabile e descritto con `allOf`: il generatore lo dichiara `Any?`.
        // È l'unico campo con quel tipo; si legge con `Contenuto.documento`.
        @Suppress("UNCHECKED_CAST")
        contextual(Any::class, FileContenuto.serializer() as KSerializer<Any>)
    }
}
