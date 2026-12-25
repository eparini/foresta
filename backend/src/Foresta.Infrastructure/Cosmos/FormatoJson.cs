using System.Text.Json;

namespace Foresta.Infrastructure.Cosmos;

/// <summary>Formato dei documenti salvati: gli esempi di SPEC 7 sono il riferimento.</summary>
public static class FormatoJson
{
    public static readonly JsonSerializerOptions Opzioni = Crea();

    private static JsonSerializerOptions Crea()
    {
        var opzioni = new JsonSerializerOptions(JsonSerializerDefaults.Web)
        {
            IgnoreReadOnlyProperties = true,
            Converters =
            {
                new IstanteUtc(),
                new OraLocale(),
                new EnumRigoroso(),
            },
        };
        opzioni.MakeReadOnly(populateMissingResolver: true);
        return opzioni;
    }
}
