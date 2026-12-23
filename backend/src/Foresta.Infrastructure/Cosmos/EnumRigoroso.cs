using System.Text.Json;
using System.Text.Json.Serialization;

namespace Foresta.Infrastructure.Cosmos;

/// <summary>
/// Enum come testo in `snake_case`, solo con i valori esatti. Il convertitore di .NET accetta anche
/// elenchi come "sole, petalo" e ne salva un terzo.
/// </summary>
internal sealed class EnumRigoroso : JsonConverterFactory
{
    public override bool CanConvert(Type tipo) => tipo.IsEnum;

    public override JsonConverter CreateConverter(Type tipo, JsonSerializerOptions opzioni) =>
        (JsonConverter)Activator.CreateInstance(typeof(Convertitore<>).MakeGenericType(tipo))!;

    private sealed class Convertitore<T> : JsonConverter<T> where T : struct, Enum
    {
        private static readonly Dictionary<T, string> Nomi =
            Enum.GetValues<T>().ToDictionary(v => v, v => JsonNamingPolicy.SnakeCaseLower.ConvertName(v.ToString()));

        private static readonly Dictionary<string, T> Valori = Nomi.ToDictionary(n => n.Value, n => n.Key);

        public override T Read(ref Utf8JsonReader lettore, Type tipo, JsonSerializerOptions opzioni) =>
            lettore.TokenType == JsonTokenType.String && Valori.TryGetValue(lettore.GetString()!, out var valore)
                ? valore
                : throw new JsonException();

        public override void Write(Utf8JsonWriter scrittore, T valore, JsonSerializerOptions opzioni) =>
            scrittore.WriteStringValue(Nomi[valore]);
    }
}
