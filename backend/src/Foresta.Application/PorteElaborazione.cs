using System.Text.Json.Serialization;
using Foresta.Domain;

namespace Foresta.Application;

// Ciò che serve al worker (SPEC 8). I costi sono in milionesimi di euro.

/// <param name="Testo">Com'era in coda, per copiarlo tra gli errori.</param>
/// <param name="Lavoro">Un contenuto da elaborare.</param>
/// <param name="Notifica">Una notifica da inviare. Se mancano questi e i due che seguono, il messaggio non è quello che ci si aspetta.</param>
public sealed record MessaggioLavoro(string Id, string Ricevuta, long Consegne, string Testo, LavoroContenuto? Lavoro, LavoroNotifica? Notifica = null,
    LavoroEsportazione? Esportazione = null, LavoroEliminazione? Eliminazione = null);

/// <summary>Lato worker della coda. Un messaggio non eliminato torna visibile da solo.</summary>
public interface ICodaLavori
{
    Task<MessaggioLavoro?> Ricevi(TimeSpan nascosto, CancellationToken annulla);

    Task Elimina(MessaggioLavoro messaggio, CancellationToken annulla);

    /// <param name="fra">Al massimo <see cref="Rinvii.Massimo"/>.</param>
    Task Rimanda(MessaggioLavoro messaggio, TimeSpan fra, CancellationToken annulla);

    /// <summary>
    /// Come <see cref="Rimanda"/>, per chi non è stato trattato perché non c'era posto: torna in coda da nuovo, con le
    /// consegne contate da capo.
    /// </summary>
    Task Rimetti(MessaggioLavoro messaggio, TimeSpan fra, CancellationToken annulla);

    /// <summary>Lo sposta nella coda separata di SPEC 8.1.</summary>
    Task MettiTraGliErrori(MessaggioLavoro messaggio, CancellationToken annulla);
}

/// <summary>
/// Il worker resta acceso finché in coda c'è un messaggio, anche nascosto. Un rinvio lungo quindi non ci resta: si salva
/// quando riprendere, il messaggio si elimina e a quell'ora lo riaccoda il job, che passa ogni ora.
/// </summary>
public static class Rinvii
{
    /// <summary>[A]</summary>
    public static readonly TimeSpan Massimo = TimeSpan.FromMinutes(15);

    /// <summary>[A] Entro quanto passa di certo il job: un'ora, e il tempo di partire e di arrivare a quella voce.</summary>
    public static readonly TimeSpan GiroDelJob = TimeSpan.FromMinutes(75);

    public static bool InCoda(TimeSpan fra) => fra <= Massimo;
}

/// <summary>Il file non si può leggere e riprovare non serve.</summary>
public sealed class FileNonLeggibile(ErroreElaborazione errore) : Exception(errore.ToString())
{
    public ErroreElaborazione Errore { get; } = errore;

    /// <summary>Lo ha rifiutato un servizio dopo averlo ricevuto: la stima resta contata nel tetto.</summary>
    public bool ForsePagato { get; init; }
}

/// <summary>Un servizio esterno non risponde o rifiuta la richiesta: si riprova più tardi.</summary>
public sealed class ServizioNonDisponibile(Exception? causa = null) : Exception("servizio_non_disponibile", causa)
{
    /// <summary>Codice per i log, per esempio `http_429`. Mai testo del servizio, che può citare il documento.</summary>
    public string? Motivo { get; init; }

    /// <summary>Quanto chiede di aspettare il servizio.</summary>
    public TimeSpan? Attesa { get; init; }

    /// <summary>Il lavoro può essere già stato fatto e fatturato: la stima resta contata nel tetto.</summary>
    public bool ForsePagato { get; init; }
}

/// <summary>
/// Pagata e inutile: il filtro del fornitore o il modello hanno rifiutato, oppure la risposta è tronca o
/// incomprensibile. Non si riprova da soli, per non pagarla di nuovo (SPEC 8.1).
/// </summary>
public sealed class RichiestaRifiutata(long costo) : Exception("richiesta_rifiutata")
{
    public long Costo { get; } = costo;

    /// <summary>Codice per i log. Mai testo del servizio, che può citare il documento.</summary>
    public string? Motivo { get; init; }

    /// <summary>Il servizio non ha detto quanto è costata: `Costo` è una stima.</summary>
    public bool Stimato { get; init; }
}

/// <summary>Il modello non ha rispettato lo schema: la risposta si butta intera.</summary>
public sealed class RispostaNonValida(string motivo) : Exception(motivo);

public enum OrigineTesto { File, Ocr, Descrizione, Trascrizione }

/// <param name="Nome">Nome del foglio, per gli XLSX.</param>
public sealed record PaginaTesto(int Numero, string Testo, OrigineTesto Origine = OrigineTesto.File, string? Nome = null);

/// <summary>`testo.json` (SPEC 7.1).</summary>
public sealed record TestoEstratto
{
    public int SchemaVersione { get; init; } = 1;

    /// <summary>Copia dell'originale da cui viene: se è la stessa, non serve rileggere né ripagare.</summary>
    public required string VersioneFile { get; init; }

    /// <summary>Pagine del documento, che possono essere più di quelle lette. Nullo se il formato non ne ha.</summary>
    public int? PagineTotali { get; init; }

    /// <summary>Un limite di lettura o di OCR ha lasciato fuori una parte del documento.</summary>
    public bool Incompleto { get; init; }
    public required IReadOnlyList<PaginaTesto> Pagine { get; init; }

    /// <summary>Solo per un audio: il secondo in cui comincia ogni riga della sua unica pagina. Vedi <see cref="Battute"/>.</summary>
    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public IReadOnlyList<int>? Secondi { get; init; }
}

/// <param name="DaRiconoscere">Pagine che sono solo immagini: servono all'OCR.</param>
/// <param name="Incompleto">Il documento supera i limiti di lettura.</param>
public sealed record TestoLocale(int? PagineTotali, IReadOnlyList<PaginaTesto> Pagine, IReadOnlyList<int> DaRiconoscere, bool Incompleto = false);

/// <summary>Legge PDF, DOCX, XLSX e TXT senza servizi esterni.</summary>
public interface ILetturaLocale
{
    /// <exception cref="FileNonLeggibile" />
    Task<TestoLocale> Leggi(string mime, Stream file, CancellationToken annulla);
}

/// <summary>Anteprime di immagini e PDF, senza servizi esterni.</summary>
public interface IAnteprime
{
    /// <returns>Un JPEG senza i metadati dell'originale.</returns>
    /// <exception cref="FileNonLeggibile" />
    Task<byte[]> Crea(string mime, Stream file, CancellationToken annulla);
}

/// <summary>Per i servizi che non leggono il formato originale.</summary>
public interface IConversioneImmagini
{
    /// <returns>Un JPEG abbastanza grande da leggerne il testo, senza i metadati dell'originale.</returns>
    /// <exception cref="FileNonLeggibile" />
    Task<byte[]> InJpeg(string mime, Stream file, CancellationToken annulla);
}

public sealed record TestoRiconosciuto(IReadOnlyList<PaginaTesto> Pagine, long Costo);

/// <summary>OCR di immagini e PDF scansionati. Le conversioni di formato spettano a chi lo realizza.</summary>
public interface IRiconoscimentoTesto
{
    long Stima(int pagine);

    /// <param name="pagine">Quali pagine di un PDF. Nullo per un'immagine.</param>
    /// <exception cref="FileNonLeggibile" />
    /// <exception cref="ServizioNonDisponibile" />
    Task<TestoRiconosciuto> Riconosci(string mime, Stream file, IReadOnlyList<int>? pagine, CancellationToken annulla);
}

public sealed record Descrizione(string Testo, long Costo);

/// <summary>Descrive un'immagine quasi senza testo (SPEC 8.2).</summary>
public interface IDescrizioneImmagini
{
    long Stima();

    /// <exception cref="FileNonLeggibile" />
    /// <exception cref="ServizioNonDisponibile" />
    Task<Descrizione> Descrivi(string mime, Stream file, CancellationToken annulla);
}

/// <param name="Mime">Può essere un altro formato, che il servizio di trascrizione legge.</param>
/// <param name="Durata">Misurata sul file, prima di spendere.</param>
/// <param name="Massima">Quanto può durare al più: su questa si decide se inviarlo e quanto prenotare.</param>
public sealed record AudioLetto(string Mime, ReadOnlyMemory<byte> Dati, TimeSpan Durata, TimeSpan Massima);

/// <summary>Misura un audio, senza servizi esterni.</summary>
public interface ILetturaAudio
{
    /// <exception cref="FileNonLeggibile">Anche se non si riesce a sapere quanto dura.</exception>
    Task<AudioLetto> Leggi(string mime, Stream file, CancellationToken annulla);
}

/// <param name="Inizio">Dall'inizio della registrazione.</param>
public sealed record BranoAudio(TimeSpan Inizio, string Testo);

public sealed record Trascrizione(IReadOnlyList<BranoAudio> Brani, TimeSpan Durata, long Costo);

/// <summary>Audio in italiano (SPEC 8.2).</summary>
public interface ITrascrizione
{
    long Stima(TimeSpan durata);

    /// <exception cref="FileNonLeggibile" />
    /// <exception cref="ServizioNonDisponibile" />
    Task<Trascrizione> Trascrivi(string mime, ReadOnlyMemory<byte> audio, CancellationToken annulla);
}

public sealed record MembroNoto(string Id, string Nome, IReadOnlyList<string> Soprannomi);

public sealed record AreaNota(string Id, string Nome);

/// <param name="Troncato">Il documento è più lungo di ciò che si invia.</param>
public sealed record RichiestaCatalogo(
    Categoria Categoria,
    string? NomeFile,
    DateTimeOffset DataRiferimento,
    IReadOnlyList<MembroNoto> Membri,
    IReadOnlyList<AreaNota> Aree,
    IReadOnlyList<PaginaTesto> Pagine,
    bool Troncato);

/// <param name="Json">Da leggere con <see cref="RispostaCatalogo.Leggi"/>: qui non è ancora stato controllato.</param>
public sealed record RispostaModello(string Json, string Modello, string VersionePrompt, long Costo);

/// <summary>Il modello con il ruolo `Estrazione` (SPEC 8.3, 8.4). Non ha strumenti.</summary>
public interface ICatalogatore
{
    long Stima(RichiestaCatalogo richiesta);

    /// <exception cref="ServizioNonDisponibile" />
    /// <exception cref="RichiestaRifiutata" />
    Task<RispostaModello> Cataloga(RichiestaCatalogo richiesta, CancellationToken annulla);
}
