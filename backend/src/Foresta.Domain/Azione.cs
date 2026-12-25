namespace Foresta.Domain;

public enum TipoAzione { CreaEvento, CreaPagamento, CreaNota, ModificaLista, CorreggiContenuto }

public enum StatoAzione { DaConfermare, Eseguita, Annullata }

/// <summary>
/// Un'azione nata da una risposta della chat (F-CHA-04…06, SPEC 7.8). Sta nella partizione del membro, come la
/// conversazione. I dati, già convalidati, e l'identificativo di ciò che nasce si scrivono prima di eseguirla:
/// ripeterla, anche dopo un'interruzione, non crea doppioni. È presente un solo campo tra gli ultimi cinque.
/// </summary>
public sealed record AzioneChat : IDocumento
{
    /// <summary>Per risposta.</summary>
    public const int Massimo = 10;

    public required string Id { get; init; }
    public required string MembroId { get; init; }
    public required string FamigliaId { get; init; }
    public required string ConversazioneId { get; init; }

    /// <summary>La risposta da cui è nata.</summary>
    public required string MessaggioId { get; init; }

    /// <summary>Posto tra le azioni della risposta, da zero.</summary>
    public required int Numero { get; init; }
    public string Tipo { get; init; } = "azione";
    public int SchemaVersione { get; init; } = 1;
    public StatoAzione Stato { get; init; } = StatoAzione.DaConfermare;

    /// <summary>
    /// Verso dove la si sta portando: si scrive prima di toccare il risultato e si toglie insieme al nuovo stato. Se
    /// c'è, del risultato non si sa nulla, e `Stato` è quello di prima.
    /// </summary>
    public StatoAzione? InCorso { get; init; }

    /// <summary>Il testo di un contenuto era nel contesto del modello: anche ciò che nasce qui ne può derivare (SPEC 8.6).</summary>
    public required bool DaContenuto { get; init; }
    public required DateTimeOffset CreataIl { get; init; }
    public required DateTimeOffset AggiornataIl { get; init; }

    public Evento? Evento { get; init; }
    public Pagamento? Pagamento { get; init; }
    public NotaDaCreare? Nota { get; init; }
    public CambioLista? Lista { get; init; }
    public Correzione? Correzione { get; init; }

    public TipoAzione Genere => this switch
    {
        { Evento: not null } => TipoAzione.CreaEvento,
        { Pagamento: not null } => TipoAzione.CreaPagamento,
        { Nota: not null } => TipoAzione.CreaNota,
        { Lista: not null } => TipoAzione.ModificaLista,
        _ => TipoAzione.CorreggiContenuto,
    };

    /// <summary>Ciò che nasce o cambia. Può non esserci ancora, o non esserci più.</summary>
    public string RisultatoId => Evento?.Id ?? Pagamento?.Id ?? Nota?.ContenutoId ?? Lista?.ListaId ?? Correzione!.ContenutoId;
}

public sealed record NotaDaCreare(string ContenutoId, string Testo, IReadOnlyList<string> PersoneIds, IReadOnlyList<string> AreeIds);

/// <param name="Nuova">La lista nasce con l'azione.</param>
public sealed record CambioLista(string ListaId, string Nome, bool Nuova, IReadOnlyList<VoceDaCambiare> Aggiunte, IReadOnlyList<VoceDaCambiare> Spuntate);

public sealed record VoceDaCambiare(string VoceId, string Testo, string? Quantita);

/// <summary>I campi di un contenuto che una persona, o la chat per suo conto, può correggere (F-CAT-05).</summary>
public sealed record ValoriContenuto(
    string Titolo, TipoDocumento? TipoDocumento, string? Riassunto, IReadOnlyList<string> PersoneIds, IReadOnlyList<string> AreeIds, DateOnly? DataDocumento, DatiEstratti DatiEstratti)
{
    /// <summary>Uno per volta e confrontabile, nullo se è vuoto. Gli elenchi sono separati da virgole.</summary>
    /// <param name="campo">Con il nome del JSON.</param>
    public string? Valore(string campo) => campo switch
    {
        "titolo" => Titolo,
        "tipoDocumento" => TipoDocumento?.ToString(),
        "riassunto" => Riassunto,
        "personeIds" => Elenco(PersoneIds),
        "areeIds" => Elenco(AreeIds),
        "dataDocumento" => Data(DataDocumento),
        "fornitore" => DatiEstratti.Fornitore,
        "importoCentesimi" => DatiEstratti.ImportoCentesimi?.ToString(System.Globalization.CultureInfo.InvariantCulture),
        "scadenza" => Data(DatiEstratti.Scadenza),
        "periodoDa" => Data(DatiEstratti.PeriodoDa),
        "periodoA" => Data(DatiEstratti.PeriodoA),
        _ => throw new ArgumentOutOfRangeException(nameof(campo)),
    };

    public bool Uguali(ValoriContenuto altri, IEnumerable<string> campi) => campi.All(c => Valore(c) == altri.Valore(c));

    private static string? Elenco(IReadOnlyList<string> ids) => ids.Count == 0 ? null : string.Join(',', ids);

    private static string? Data(DateOnly? data) => data?.ToString("yyyy-MM-dd", System.Globalization.CultureInfo.InvariantCulture);
}

/// <param name="Campi">Solo quelli che cambiano, con i nomi del JSON.</param>
/// <param name="GiaCorretti">Tra i `Campi`, quelli che erano già in `campiCorretti`.</param>
/// <param name="Domande">Le domande su quei campi, che la correzione chiude.</param>
public sealed record Correzione(
    string ContenutoId, IReadOnlyList<string> Campi, ValoriContenuto Prima, ValoriContenuto Dopo, IReadOnlyList<string> GiaCorretti, IReadOnlyList<DomandaVerifica> Domande)
{
    public static Correzione Di(Contenuto contenuto, IReadOnlyList<string> campi, ValoriContenuto dopo) => new(
        contenuto.Id, campi, contenuto.Valori(), dopo, [.. campi.Where(contenuto.CampiCorretti.Contains)], [.. contenuto.Domande.Where(d => campi.Contains(d.Campo))]);
}
