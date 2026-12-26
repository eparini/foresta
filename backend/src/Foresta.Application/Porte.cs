using Foresta.Domain;

namespace Foresta.Application;

public sealed record Documento<T>(T Valore, string Etag) where T : class, IDocumento;

/// <summary>Una scrittura dentro una transazione.</summary>
public abstract record Scrittura
{
    public sealed record Crea(IDocumento Documento) : Scrittura;

    public sealed record Sostituisci(IDocumento Documento, string Etag) : Scrittura;
}

/// <summary>Il documento esiste già, non c'è più, o qualcun altro l'ha cambiato: rileggere e riprovare.</summary>
public class ConflittoScrittura : Exception;

/// <summary>Ciò che è stato chiesto è salvato. In conflitto è solo un passo che viene dopo, e che il job completa: non va rifatto tutto.</summary>
public sealed class ConflittoDopoEffetto : ConflittoScrittura;

/// <summary>
/// Accesso al database. La partizione è sempre esplicita: per i dati di un nucleo è `famigliaId`
/// e arriva dalla sessione.
/// </summary>
public interface IDeposito
{
    Task<Documento<T>?> Leggi<T>(string partizione, string id, CancellationToken annulla) where T : class, IDocumento;

    /// <summary>Tutti i documenti di quel tipo nella partizione, senza ordine.</summary>
    Task<IReadOnlyList<Documento<T>>> Elenca<T>(string partizione, CancellationToken annulla) where T : class, IDocumento;

    /// <summary>Inviti nello stato `in_attesa` del nucleo, anche scaduti.</summary>
    Task<IReadOnlyList<Documento<Invito>>> InvitiInAttesa(string famigliaId, CancellationToken annulla);

    /// <summary>In tutti i nuclei, solo per il job: i membri attivi con un account (F-CAL-07).</summary>
    Task<IReadOnlyList<Membro>> MembriConAccount(CancellationToken annulla);

    /// <summary>Chi ha registrato un telefono con quel Firebase Installation ID.</summary>
    Task<IReadOnlyList<Documento<Utente>>> UtentiConFid(string fid, CancellationToken annulla);

    /// <summary>
    /// Tutto o niente, su documenti dello stesso contenitore e della stessa partizione.
    /// Restituisce i nuovi ETag nello stesso ordine.
    /// </summary>
    /// <exception cref="ConflittoScrittura" />
    Task<IReadOnlyList<string>> Scrivi(string partizione, IReadOnlyList<Scrittura> scritture, CancellationToken annulla);

    /// <summary>Non fallisce se il documento non c'è.</summary>
    Task Elimina<T>(string partizione, string id, CancellationToken annulla) where T : class, IDocumento;
}

/// <param name="Versione">Cambia se il file viene riscritto.</param>
public sealed record FileAperto(Stream Contenuto, long Byte, string Versione);

/// <summary>Il file non c'è, non c'è più o è stato riscritto mentre lo si usava.</summary>
public sealed class FileCambiato(bool mancante) : Exception
{
    public bool Mancante { get; } = mancante;
}

/// <summary>Dove e come inviare un file. L'URL non va mai nei log.</summary>
public sealed record Caricamento(string Url, IReadOnlyDictionary<string, string> Intestazioni, DateTimeOffset ScadeIl);

public sealed record UrlLettura(string Url, DateTimeOffset ScadeIl);

public interface IArchivioFile
{
    Task Salva(string percorso, byte[] dati, string mime, CancellationToken annulla);

    Task<Stream?> Leggi(string percorso, CancellationToken annulla);

    /// <summary>Legge una sola versione del file, dall'inizio alla fine di `esame`.</summary>
    /// <exception cref="FileCambiato" />
    Task<T> Esamina<T>(string percorso, Func<FileAperto, Task<T>> esame, CancellationToken annulla);

    /// <summary>
    /// Copia quella versione dell'origine su un nome nuovo. Torna a copia conclusa, con la dimensione
    /// della destinazione; se non si conclude lancia un'eccezione.
    /// </summary>
    /// <exception cref="FileCambiato">Anche se la destinazione esiste già.</exception>
    Task<long> Copia(string origine, string versione, string destinazione, CancellationToken annulla);

    /// <summary>URL che permette di scrivere quel solo file.</summary>
    Task<Caricamento> FirmaScrittura(string percorso, string mime, DateTimeOffset scadeIl, CancellationToken annulla);

    /// <summary>URL che permette di leggere quel solo file.</summary>
    Task<UrlLettura> FirmaLettura(string percorso, string mime, DateTimeOffset scadeIl, CancellationToken annulla);

    /// <summary>Non fallisce se il file non c'è.</summary>
    Task Elimina(string percorso, CancellationToken annulla);

    /// <summary>Elimina tutti i file il cui percorso inizia con `cartella`.</summary>
    Task EliminaCartella(string cartella, CancellationToken annulla);

    /// <summary>Percorsi dei file che iniziano così.</summary>
    Task<IReadOnlyList<string>> Elenca(string inizio, CancellationToken annulla);
}

/// <summary>
/// Messaggio per il worker: un contenuto in `in_elaborazione` da leggere e catalogare. In coda è
/// JSON in chiaro, `{"famigliaId":"…","contenutoId":"…"}`. Può arrivare più volte, in ritardo o per
/// un contenuto che nel frattempo è pronto, nel cestino o cancellato: vale lo stato nel database. Per
/// un contenuto già elaborato significa che i suoi frammenti vanno riallineati.
/// </summary>
public sealed record LavoroContenuto(string FamigliaId, string ContenutoId);

public interface ICodaElaborazione
{
    Task Accoda(LavoroContenuto lavoro, CancellationToken annulla);
}

/// <summary>Messaggio per il worker: una notifica da inviare, `{"famigliaId":"…","notificaId":"…"}`. Può arrivare più volte.</summary>
public sealed record LavoroNotifica(string FamigliaId, string NotificaId);

/// <summary>La stessa coda dell'elaborazione.</summary>
public interface ICodaNotifiche
{
    /// <param name="fra">Al massimo <see cref="Rinvii.Massimo"/>.</param>
    Task Accoda(LavoroNotifica lavoro, TimeSpan fra, CancellationToken annulla);
}

public sealed record IdentitaGoogle(string GoogleId, string Email);

public interface IVerificaGoogle
{
    /// <exception cref="RegolaViolata">`token_google_non_valido` o `email_non_verificata`.</exception>
    Task<IdentitaGoogle> Verifica(string idToken, CancellationToken annulla);
}
