using System.Globalization;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace Foresta.Infrastructure.Cosmos;

/// <summary>Ore come `HH:mm`, senza secondi (SPEC 7.5).</summary>
internal sealed class OraLocale : JsonConverter<TimeOnly>
{
    private const string Formato = "HH:mm";

    public override TimeOnly Read(ref Utf8JsonReader lettore, Type tipo, JsonSerializerOptions opzioni) =>
        lettore.TokenType == JsonTokenType.String
        && TimeOnly.TryParseExact(lettore.GetString(), Formato, CultureInfo.InvariantCulture, DateTimeStyles.None, out var ora)
            ? ora
            : throw new JsonException("Serve HH:mm");

    public override void Write(Utf8JsonWriter scrittore, TimeOnly valore, JsonSerializerOptions opzioni) =>
        scrittore.WriteStringValue(valore.ToString(Formato, CultureInfo.InvariantCulture));
}
