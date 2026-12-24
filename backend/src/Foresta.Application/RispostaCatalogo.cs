using System.Text.Json;
using System.Text.Json.Serialization;
using Foresta.Domain;

namespace Foresta.Application;

/// <summary>
/// Risposta del modello, con i nomi di SPEC 8.3. Ha la forma giusta ma i valori sono ancora da
/// controllare: lo fa <see cref="Valutazione"/>.
/// </summary>
public sealed record RispostaCatalogo(
    string Titolo,
    string TipoDocumento,
    string Riassunto,
    IReadOnlyList<string> PersoneIds,
    IReadOnlyList<string> AreeIds,
    string? DataDocumento,
    RispostaPagamento? Pagamento,
    IReadOnlyList<RispostaEvento> Eventi,
    IReadOnlyList<RispostaDubbio> Dubbi)
{
    private const int MassimoCaratteri = 100_000;
    private const int MassimoVoci = 50;

    /// <summary>I nomi del contratto.</summary>
    public static IReadOnlyDictionary<string, TipoDocumento> Tipi { get; } =
        Enum.GetValues<TipoDocumento>().ToDictionary(t => JsonNamingPolicy.SnakeCaseLower.ConvertName(t.ToString()));

    private static readonly JsonSerializerOptions Rigorose = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        UnmappedMemberHandling = JsonUnmappedMemberHandling.Disallow,
        RespectNullableAnnotations = true,
        RespectRequiredConstructorParameters = true,
        AllowDuplicateProperties = false,
        NumberHandling = JsonNumberHandling.Strict,
        MaxDepth = 8,
    };

    /// <summary>Un campo in più, in meno o del tipo sbagliato fa rifiutare tutto. I messaggi non riportano il testo.</summary>
    /// <exception cref="RispostaNonValida" />
    public static RispostaCatalogo Leggi(string json)
    {
        if (json.Length > MassimoCaratteri)
        {
            throw new RispostaNonValida("Troppo lunga");
        }

        RispostaCatalogo? risposta;
        try
        {
            risposta = JsonSerializer.Deserialize<RispostaCatalogo>(json, Rigorose);
        }
        catch (JsonException)
        {
            throw new RispostaNonValida("Non rispetta lo schema");
        }

        // Il lettore non controlla i nulli dentro gli elenchi.
        var valida = risposta is not null
            && Tipi.ContainsKey(risposta.TipoDocumento)
            && Piena(risposta.PersoneIds) && Piena(risposta.AreeIds) && Piena(risposta.Eventi) && Piena(risposta.Dubbi)
            && risposta.Dubbi.All(d => Piena(d.Opzioni));
        return valida ? risposta! : throw new RispostaNonValida("Valori fuori dallo schema");

        static bool Piena<T>(IReadOnlyList<T> elenco) => elenco.Count <= MassimoVoci && elenco.All(v => v is not null);
    }
}

/// <param name="Citazione">Il punto del testo con importo e scadenza, copiato alla lettera.</param>
public sealed record RispostaPagamento(
    string Fornitore,
    string Causale,
    long ImportoCentesimi,
    string? Scadenza,
    string? PeriodoDa,
    string? PeriodoA,
    string AreaId,
    bool GiaPagato,
    string Citazione);

/// <summary>Si usa dalla fase 3, con le proposte.</summary>
public sealed record RispostaEvento(string Titolo, string Inizio, bool InteraGiornata, string Citazione);

/// <param name="Domanda">
/// Non si mostra mai: un documento ostile potrebbe averla dettata. La domanda la scrive il codice.
/// </param>
/// <param name="Opzioni">Valori possibili nel formato del campo: identificativi, centesimi o date.</param>
public sealed record RispostaDubbio(string Campo, string Domanda, IReadOnlyList<string> Opzioni);
