using Foresta.Domain;

namespace Foresta.Application;

/// <summary>Filtri già convalidati. Il nucleo non è un filtro: è la partizione.</summary>
public sealed record FiltroContenuti
{
    /// <summary>Membro che chiama: è l'unico a vedere i propri contenuti `in_caricamento`.</summary>
    public required string Lettore { get; init; }

    /// <summary>Tutte presenti, ognuna in un campo qualsiasi tra quelli cercati.</summary>
    public IReadOnlyList<string> Parole { get; init; } = [];

    /// <summary>Per ogni parola, i contenuti che ce l'hanno nel testo dei file (F-SEZ-03). Vuoto se non si è cercato lì.</summary>
    public IReadOnlyList<IReadOnlyCollection<string>> NeiFile { get; init; } = [];
    public Categoria? Categoria { get; init; }
    public TipoDocumento? TipoDocumento { get; init; }
    public string? MembroId { get; init; }
    public string? AreaId { get; init; }
    public IReadOnlyList<StatoContenuto> Stati { get; init; } = [];
    public DateOnly? Dal { get; init; }

    /// <summary>Compreso.</summary>
    public DateOnly? Al { get; init; }
    public string? LottoId { get; init; }

    /// <summary>Solo tra questi. Nullo per non filtrare, vuoto per non trovare nulla.</summary>
    public IReadOnlyCollection<string>? Ids { get; init; }

    /// <summary>Chi l'ha aggiunto.</summary>
    public string? AutoreId { get; init; }

    /// <summary>Giorno di `creatoIl` a Roma, compreso. <see cref="Dal"/> guarda invece la data del documento.</summary>
    public DateOnly? AggiuntiDal { get; init; }
    public bool Cestino { get; init; }

    /// <summary>Ultima voce della pagina precedente.</summary>
    public Posizione? Dopo { get; init; }
    public required int Massimo { get; init; }
}

/// <param name="Istante">`creatoIl`, o `eliminatoIl` nel cestino.</param>
public sealed record Posizione(DateTimeOffset Istante, string Id);

public sealed record Conteggi(
    IReadOnlyDictionary<string, int> PerArea, IReadOnlyDictionary<string, int> PerMembro, int Note, int DaVerificare, int Cestino);

public sealed record ContenutoAggiunto(string Id, string AutoreId, DateTimeOffset CreatoIl, IReadOnlyList<string> PersoneIds, IReadOnlyList<string> AreeIds);

public sealed record RiferimentoContenuto(string FamigliaId, string Id);

public sealed record ContenutoIndicizzabile(string FamigliaId, string Id, string Etag, bool NelCestino, DateTimeOffset AggiornatoIl);

/// <summary>Query sul contenitore `contenuti`. Quelle senza `famigliaId` riguardano tutti i nuclei: solo per il job.</summary>
public interface IRicercaContenuti
{
    /// <summary>Dal più recente, a parità di istante per identificativo decrescente.</summary>
    Task<IReadOnlyList<Documento<Contenuto>>> Cerca(string famigliaId, FiltroContenuti filtro, CancellationToken annulla);

    Task<Conteggi> Conta(string famigliaId, CancellationToken annulla);

    /// <summary>
    /// F-HOM-02. Quelli che `lettore` vede ma non ha aggiunto lui, dal giorno `dal` a Roma, senza ordine: gli stessi che
    /// <see cref="Cerca"/> trova chiedendoli per autore.
    /// </summary>
    Task<IReadOnlyList<ContenutoAggiunto>> AggiuntiDagliAltri(string famigliaId, string lettore, DateOnly dal, CancellationToken annulla);

    /// <summary>
    /// Un file attivo con quello SHA-256, diverso da `escluso`. Tra quelli `in_caricamento` contano solo i file di
    /// `lettore`: segnalarne altri offrirebbe di aprire un contenuto che non può vedere. E solo se il
    /// loro URL vale ancora in `adesso`: un invio abbandonato non ne blocca uno nuovo.
    /// </summary>
    Task<string?> Doppione(string famigliaId, string lettore, string sha256, string escluso, DateTimeOffset adesso, CancellationToken annulla);

    /// <summary>Quelli che esistono, senza ordine, in qualunque stato e cestino compreso.</summary>
    Task<IReadOnlyList<Contenuto>> Alcuni(string famigliaId, IReadOnlyCollection<string> ids, CancellationToken annulla);

    /// <summary>Quali di questi si possono aprire adesso, come <see cref="Contenuto.Consultabile"/>. Senza leggerne il testo.</summary>
    Task<IReadOnlyList<string>> Consultabili(string famigliaId, IReadOnlyCollection<string> ids, CancellationToken annulla);

    /// <summary>Contenuti con l'etichetta di quel membro, cestino compreso.</summary>
    Task<IReadOnlyList<string>> ConEtichetta(string famigliaId, string membroId, CancellationToken annulla);

    Task<IReadOnlyList<string>> NelCestino(string famigliaId, DateTimeOffset entro, CancellationToken annulla);

    Task<IReadOnlyList<RiferimentoContenuto>> EliminatiEntro(DateTimeOffset istante, CancellationToken annulla);

    Task<IReadOnlyList<RiferimentoContenuto>> InCaricamentoDaPrima(DateTimeOffset istante, CancellationToken annulla);

    /// <summary>In elaborazione, a qualsiasi passo, e non modificati dopo `istante`, tranne quelli rinviati oltre `adesso`.</summary>
    Task<IReadOnlyList<RiferimentoContenuto>> FermiInCoda(DateTimeOffset istante, DateTimeOffset adesso, CancellationToken annulla);

    /// <summary>Cancellati in modo definitivo, con i file ancora da cancellare.</summary>
    Task<IReadOnlyList<RiferimentoContenuto>> CancellatiEntro(DateTimeOffset istante, CancellationToken annulla);

    /// <summary>Contenuti con un <see cref="RiordinoFile"/> nato entro `istante`.</summary>
    Task<IReadOnlyList<RiferimentoContenuto>> DaRiordinare(DateTimeOffset istante, CancellationToken annulla);

    /// <summary>Contenuti con un <see cref="CollegatiDaAllineare"/> non concluso, nato entro `istante`.</summary>
    Task<IReadOnlyList<RiferimentoContenuto>> CollegatiInSospeso(DateTimeOffset istante, CancellationToken annulla);

    /// <summary>Contenuti con un'<see cref="EstrazioneContenuto"/> da allineare da prima di `istante`.</summary>
    Task<IReadOnlyList<RiferimentoContenuto>> ProposteInSospeso(DateTimeOffset istante, CancellationToken annulla);

    /// <summary>Contenuti con un'<see cref="EstrazioneContenuto"/>.</summary>
    Task<IReadOnlyList<RiferimentoContenuto>> ConEstrazione(CancellationToken annulla);

    /// <summary>Tutti i contenuti già elaborati, anche con un errore, cestino compreso.</summary>
    Task<IReadOnlyList<ContenutoIndicizzabile>> Indicizzabili(CancellationToken annulla);

    Task<IReadOnlyList<IndiceContenuto>> Indici(CancellationToken annulla);
}
