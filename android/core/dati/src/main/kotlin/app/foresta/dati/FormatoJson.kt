package app.foresta.dati

import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.IconaArea
import app.foresta.contratto.models.Ruolo
import java.time.DateTimeException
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
 * "sconosciuto": qui ogni enumerazione dichiara quello prudente. Le enumerazioni dei contenuti si
 * aggiungono insieme alle schermate che le usano.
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
    }
}
