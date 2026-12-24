using Foresta.Domain;

namespace Foresta.Application;

public sealed record VettoriCalcolati(IReadOnlyList<IReadOnlyList<float>> Vettori, long Costo);

/// <summary>Il modello con il ruolo `Embedding` (SPEC 8.4).</summary>
public interface IVettori
{
    /// <summary>Da salvare con il vettore: due modelli diversi non si confrontano.</summary>
    string Modello { get; }

    long Stima(IReadOnlyList<string> testi);

    /// <returns>Un vettore per testo, nello stesso ordine.</returns>
    /// <exception cref="ServizioNonDisponibile" />
    /// <exception cref="RichiestaRifiutata" />
    Task<VettoriCalcolati> Calcola(IReadOnlyList<string> testi, CancellationToken annulla);
}

/// <summary>Per chi deve solo sapere quale modello si usa adesso, senza chiamarlo.</summary>
public sealed record ModelloVettori(string Nome);

/// <summary>Che cosa cercare tra i frammenti attivi. Il nucleo non è un filtro: è la partizione.</summary>
public sealed record FiltroFrammenti
{
    /// <summary>Da <see cref="TerminiRicerca.Di"/>. Basta che ne compaia uno.</summary>
    public IReadOnlyList<string> Termini { get; init; } = [];

    /// <summary>Nullo per cercare solo per testo.</summary>
    public IReadOnlyList<float>? Vettore { get; init; }

    /// <summary>Di `Vettore`: si confronta solo con i frammenti dello stesso modello.</summary>
    public string? ModelloVettore { get; init; }

    /// <summary>Anche i contenuti senza persone: riguardano tutta la famiglia (F-CAT-02).</summary>
    public string? MembroId { get; init; }
    public string? AreaId { get; init; }
    public TipoDocumento? TipoDocumento { get; init; }

    /// <summary>Come in `elencaContenuti`: `dataDocumento` o, se manca, il giorno in cui è stato aggiunto.</summary>
    public DateOnly? Dal { get; init; }

    /// <summary>Compreso.</summary>
    public DateOnly? Al { get; init; }
    public required int Massimo { get; init; }
}

/// <summary>Il contenitore dei frammenti (SPEC 7.4).</summary>
public interface IArchivioFrammenti
{
    /// <summary>Tutti quelli di un contenuto, con i vettori.</summary>
    Task<IReadOnlyList<Frammento>> Di(string famigliaId, string contenutoId, CancellationToken annulla);

    /// <summary>Crea o sostituisce. Può fermarsi a metà: ripetere completa.</summary>
    Task Salva(string famigliaId, IReadOnlyList<Frammento> frammenti, CancellationToken annulla);

    /// <summary>Non fallisce se non ci sono.</summary>
    Task Elimina(string famigliaId, IReadOnlyList<string> ids, CancellationToken annulla);

    /// <summary>Dal più pertinente, senza vettori. Riflette i contenuti com'erano all'ultimo allineamento.</summary>
    Task<IReadOnlyList<Frammento>> Cerca(string famigliaId, FiltroFrammenti filtro, CancellationToken annulla);

    /// <summary>
    /// Contenuti che hanno quella parola nel testo, maiuscole escluse, anche se nel cestino. Le schede non
    /// contano: non sono testo del file. È una ricerca letterale come quella sui titoli: nessun carattere ha un significato speciale.
    /// </summary>
    Task<IReadOnlyList<string>> ConParola(string famigliaId, string parola, CancellationToken annulla);
}
