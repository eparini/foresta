using System.Text.Json.Serialization;

namespace Foresta.Domain;

public enum AutoreMessaggio { Persona, Foresta }

public enum StatoMessaggio { InCorso, Completo, Errore }

/// <summary>
/// Una conversazione di un membro (F-CHA-03). Sta nella partizione del membro, come i suoi messaggi: nessun altro
/// può arrivarci, nemmeno indovinando l'identificativo.
/// </summary>
public sealed record Conversazione : IDocumento
{
    public const int CaratteriTitolo = 80;

    public required string Id { get; init; }
    public required string MembroId { get; init; }
    public required string FamigliaId { get; init; }
    public string Tipo { get; init; } = "conversazione";
    public int SchemaVersione { get; init; } = 1;

    /// <summary>Inizio della prima domanda. Nullo finché non c'è.</summary>
    public string? Titolo { get; init; }

    /// <summary>Quanti messaggi ha: il prossimo prende questo numero.</summary>
    public int Messaggi { get; init; }

    /// <summary>
    /// Ultima risposta iniziata e non conclusa. Si scrive insieme ai messaggi, con l'ETag: due domande insieme, anche
    /// su due istanze dell'API, non possono iniziare tutte e due.
    /// </summary>
    public string? InCorso { get; init; }
    public required DateTimeOffset CreataIl { get; init; }
    public required DateTimeOffset AggiornataIl { get; init; }

    /// <summary>`aggiornataIl` e identificativo in un solo campo: ordinare per due richiederebbe un indice composto.</summary>
    public required string Ordine { get; init; }

    /// <summary>La cancellazione è iniziata: per tutti non esiste già più. Se si interrompe la finisce il job.</summary>
    public bool Eliminata { get; init; }

    public static Conversazione Nuova(string id, Membro membro, DateTimeOffset adesso) => new()
    {
        Id = id,
        MembroId = membro.Id,
        FamigliaId = membro.FamigliaId,
        CreataIl = adesso,
        AggiornataIl = adesso,
        Ordine = OrdineDi(adesso, id),
    };

    public Conversazione ConDomanda(string titolo, string rispostaId, DateTimeOffset adesso) =>
        Aggiornata(adesso) with { Titolo = Titolo ?? titolo, Messaggi = Messaggi + 2, InCorso = rispostaId };

    public Conversazione ConRisposta(DateTimeOffset adesso) => Aggiornata(adesso) with { InCorso = null };

    private Conversazione Aggiornata(DateTimeOffset adesso) => this with { AggiornataIl = adesso, Ordine = OrdineDi(adesso, Id) };

    private static string OrdineDi(DateTimeOffset istante, string id) => $"{istante.ToUnixTimeMilliseconds():D15}-{id}";
}

/// <param name="Pagina">Nulla se il formato non ha pagine o se non si sa quale.</param>
/// <param name="Secondo">Solo per un audio: da dove ascoltarlo.</param>
public sealed record FonteMessaggio(string ContenutoId, int? Pagina, int? Secondo = null);

/// <summary>Un contenuto che gli strumenti hanno restituito, con le pagine lette o, per un audio, i secondi.</summary>
public sealed record ContenutoVisto(string ContenutoId, IReadOnlyList<int> Pagine, [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] IReadOnlyList<int>? Secondi = null);

/// <summary>Un evento o un pagamento usato per una risposta.</summary>
public sealed record VoceCitata(TipoVoce Tipo, string Id);

public sealed record MessaggioChat : IDocumento
{
    /// <summary>Oltre, una risposta rimasta in corso è persa: per esempio il server si è riavviato.</summary>
    public static readonly TimeSpan AttesaMassima = TimeSpan.FromMinutes(3);

    public required string Id { get; init; }
    public required string MembroId { get; init; }
    public required string FamigliaId { get; init; }
    public required string ConversazioneId { get; init; }
    public string Tipo { get; init; } = "messaggio";
    public int SchemaVersione { get; init; } = 1;

    /// <summary>Posto nella conversazione, da zero. Una domanda è sempre pari e la sua risposta la segue.</summary>
    public required int Numero { get; init; }
    public required AutoreMessaggio Autore { get; init; }
    public required StatoMessaggio Stato { get; init; }
    public string Testo { get; init; } = "";
    public string? Evidenza { get; init; }
    public IReadOnlyList<FonteMessaggio> Fonti { get; init; } = [];

    /// <summary>Eventi e pagamenti citati, come `Fonti`.</summary>
    public IReadOnlyList<VoceCitata> Voci { get; init; } = [];

    /// <summary>
    /// Che cosa hanno restituito gli strumenti per questa risposta: solo questo si può citare. Se poi uno di questi
    /// contenuti finisce nel cestino, questa risposta e ciò che può derivarne non tornano al modello. Si scrive già
    /// mentre la risposta è in corso, prima di mostrarne il testo.
    /// </summary>
    public IReadOnlyList<ContenutoVisto> Visti { get; init; } = [];

    /// <summary>Come `Visti`, per eventi e pagamenti: anche quelli entrati solo in una somma.</summary>
    public IReadOnlyList<VoceCitata> VociViste { get; init; } = [];

    /// <summary>
    /// `Numero` delle risposte precedenti già tolte dal contesto quando è arrivata la domanda, perché un loro contenuto
    /// non si poteva più aprire: questa non ne deriva. Si presume che derivi da tutte le altre che la precedono, anche
    /// se erano fuori dal contesto: la persona le aveva lette.
    /// </summary>
    public IReadOnlyList<int> Escluse { get; init; } = [];

    /// <summary>
    /// Il testo di un contenuto era nel contesto del modello, letto per questa risposta o per una precedente: finché
    /// è così le azioni di scrittura vanno confermate (SPEC 8.6, F-CHA-06).
    /// </summary>
    public bool TestoDiContenuti { get; init; }
    public string? CodiceErrore { get; init; }
    public string? Modello { get; init; }
    public string? VersionePrompt { get; init; }
    public required DateTimeOffset CreatoIl { get; init; }

    /// <summary>Com'è adesso: nessuno aggiorna il messaggio di un server che si è fermato.</summary>
    public MessaggioChat Attuale(DateTimeOffset adesso) =>
        Stato == StatoMessaggio.InCorso && adesso - CreatoIl > AttesaMassima ? Fallito("errore_interno") : this;

    public MessaggioChat Fallito(string codice) =>
        this with { Stato = StatoMessaggio.Errore, CodiceErrore = codice, Testo = "", Evidenza = null, Fonti = [], Voci = [] };
}
