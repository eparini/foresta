namespace Foresta.Domain;

/// <summary>
/// Prende il posto della famiglia, con lo stesso identificativo, quando il nucleo viene eliminato (F-ESP-02): da allora
/// il nucleo non esiste più per nessuno. Contiene solo identificativi. Resta finché tutto è cancellato e nessuno può più
/// aggiungere nulla, poi si cancella anche lui.
/// </summary>
public sealed record EliminazioneNucleo : IDocumento
{
    /// <summary>
    /// [A] Per quanto si ripassa a cancellare. Supera di molto la durata di un URL di scrittura, di un'elaborazione, di
    /// un'esportazione e di una risposta della chat già cominciate quando il nucleo è stato eliminato.
    /// </summary>
    public static readonly TimeSpan Attesa = TimeSpan.FromHours(24);

    public required string Id { get; init; }
    public required string FamigliaId { get; init; }
    public string Tipo { get; init; } = "eliminazione";
    public int SchemaVersione { get; init; } = 1;
    public required DateTimeOffset EliminatoIl { get; init; }

    /// <summary>Gli account che ne facevano parte: vanno chiuse le loro sessioni e tolti i loro telefoni.</summary>
    public required IReadOnlyList<string> UtentiIds { get; init; }

    /// <summary>Un accesso fatto dopo è di chi è rientrato, magari in un altro nucleo.</summary>
    public bool Chiude(string utenteId, string sessioneId) => UtentiIds.Contains(utenteId) && Identificativo.NatoEntro(sessioneId, EliminatoIl);

    public bool DaDimenticare(DateTimeOffset adesso) => adesso >= EliminatoIl + Attesa;
}
