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

    /// <summary>Qualche elenco superava `MassimoVoci`. Non è pubblica: così il modello non può dirlo da sé.</summary>
    internal bool Incompleta { get; init; }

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
        return valida ? risposta!.Tagliata() : throw new RispostaNonValida("Valori fuori dallo schema");

        static bool Piena<T>(IReadOnlyList<T> elenco) => elenco.All(v => v is not null);
    }

    /// <summary>
    /// Troppe voci non sono un errore: si tengono le prime. Ciò che si perde non deve però rendere certo
    /// un campo: ogni dubbio tagliato resta come dubbio senza opzioni, e un elenco di persone o aree tagliato si chiede.
    /// </summary>
    private RispostaCatalogo Tagliata()
    {
        var (persone, aree) = (PersoneIds.Distinct().ToList(), AreeIds.Distinct().ToList());
        var dubbi = Dubbi.Take(MassimoVoci).Select(d => d.Opzioni.Count > MassimoVoci ? d with { Opzioni = [.. d.Opzioni.Take(MassimoVoci)] } : d)
            .Concat(Dubbi.Skip(MassimoVoci).DistinctBy(d => d.Campo).Select(d => d with { Opzioni = [] })).ToList();
        if (persone.Count > MassimoVoci)
        {
            dubbi.Add(new RispostaDubbio("personeIds", "", []));
        }

        if (aree.Count > MassimoVoci)
        {
            dubbi.Add(new RispostaDubbio("areeIds", "", []));
        }

        return this with
        {
            PersoneIds = [.. persone.Take(MassimoVoci)],
            AreeIds = [.. aree.Take(MassimoVoci)],
            Eventi = [.. Eventi.Take(MassimoVoci)],
            Dubbi = dubbi,
            Incompleta = persone.Count > MassimoVoci || aree.Count > MassimoVoci || Eventi.Count > MassimoVoci
                || Dubbi.Count > MassimoVoci || Dubbi.Any(d => d.Opzioni.Count > MassimoVoci),
        };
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

/// <param name="Inizio">`AAAA-MM-GG` oppure `AAAA-MM-GGTHH:MM`, in ora locale.</param>
public sealed record RispostaEvento(string Titolo, string Inizio, bool InteraGiornata, string Citazione);

/// <param name="Domanda">
/// Non si mostra mai: un documento ostile potrebbe averla dettata. La domanda la scrive il codice.
/// </param>
/// <param name="Opzioni">Valori possibili nel formato del campo: identificativi, centesimi o date.</param>
public sealed record RispostaDubbio(string Campo, string Domanda, IReadOnlyList<string> Opzioni);
