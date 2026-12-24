using System.Globalization;
using System.Text.Json;
using Foresta.Application;
using Foresta.Domain;
using Foresta.Infrastructure.Cosmos;

namespace Foresta.Api;

/// <summary>Parametri degli elenchi, che arrivano come testo.</summary>
internal static class ConvalidaFiltri
{
    public static T? Valore<T>(this Convalida convalida, string campo, string? inviato) where T : struct, Enum
    {
        if (inviato is null)
        {
            return null;
        }

        try
        {
            return JsonSerializer.SerializeToElement(inviato).Deserialize<T>(FormatoJson.Opzioni);
        }
        catch (JsonException)
        {
            convalida.Richiedi(campo, false, "Valore sconosciuto");
            return null;
        }
    }

    public static DateOnly? Data(this Convalida convalida, string campo, string? inviata)
    {
        if (inviata is null)
        {
            return null;
        }

        // Fuori da questi anni non ci sono documenti, e il calcolo del giorno di Roma uscirebbe dal calendario.
        var valida = DateOnly.TryParseExact(inviata, "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var data) && DateAmmesse.Contiene(data.Year);
        convalida.Richiedi(campo, valida, "Data non valida, serve AAAA-MM-GG");
        return valida ? data : null;
    }

    public static void Etichette(this Convalida convalida, string? membroId, string? areaId)
    {
        convalida.Richiedi("membroId", membroId is null || Identificativo.Valido(membroId), "ULID non valido");
        convalida.Richiedi("areaId", areaId is null || Application.Etichette.AreaValida(areaId), "Area non valida");
    }

    public static string? Fornitore(this Convalida convalida, string? fornitore) =>
        fornitore is null ? null : Riscontri.Normalizza(convalida.Testo("fornitore", fornitore, 200));
}
