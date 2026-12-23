using System.Globalization;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace Foresta.Infrastructure.Cosmos;

/// <summary>
/// Istanti sempre in UTC e con la stessa lunghezza: in Cosmos DB le date sono testo, quindi
/// ordinamento e filtri funzionano solo così.
/// </summary>
internal sealed class IstanteUtc : JsonConverter<DateTimeOffset>
{
    public override DateTimeOffset Read(ref Utf8JsonReader lettore, Type tipo, JsonSerializerOptions opzioni) =>
        lettore.GetDateTimeOffset().ToUniversalTime();

    public override void Write(Utf8JsonWriter scrittore, DateTimeOffset valore, JsonSerializerOptions opzioni) =>
        scrittore.WriteStringValue(
            valore.UtcDateTime.ToString("yyyy-MM-dd'T'HH:mm:ss.fff'Z'", CultureInfo.InvariantCulture));
}
