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
public sealed class ConflittoScrittura : Exception;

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

    /// <summary>
    /// Tutto o niente, su documenti dello stesso contenitore e della stessa partizione.
    /// Restituisce i nuovi ETag nello stesso ordine.
    /// </summary>
    /// <exception cref="ConflittoScrittura" />
    Task<IReadOnlyList<string>> Scrivi(string partizione, IReadOnlyList<Scrittura> scritture, CancellationToken annulla);

    /// <summary>Non fallisce se il documento non c'è.</summary>
    Task Elimina<T>(string partizione, string id, CancellationToken annulla) where T : class, IDocumento;
}

public interface IArchivioFile
{
    Task Salva(string percorso, byte[] dati, string mime, CancellationToken annulla);

    Task<Stream?> Leggi(string percorso, CancellationToken annulla);

    /// <summary>Non fallisce se il file non c'è.</summary>
    Task Elimina(string percorso, CancellationToken annulla);

    /// <summary>Elimina tutti i file il cui percorso inizia con `cartella`.</summary>
    Task EliminaCartella(string cartella, CancellationToken annulla);
}

public sealed record IdentitaGoogle(string GoogleId, string Email);

public interface IVerificaGoogle
{
    /// <exception cref="RegolaViolata">`token_google_non_valido` o `email_non_verificata`.</exception>
    Task<IdentitaGoogle> Verifica(string idToken, CancellationToken annulla);
}
