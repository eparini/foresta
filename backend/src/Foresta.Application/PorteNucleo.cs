using Foresta.Domain;

namespace Foresta.Application;

/// <summary>Dove sta un documento, qualunque sia il suo tipo.</summary>
public sealed record ChiaveDocumento(string Contenitore, string Partizione, string Id);

/// <summary>Un nucleo per intero: per esportarlo e per cancellarlo (F-ESP-01, F-ESP-02).</summary>
public interface IArchivioNuclei
{
    /// <summary>
    /// Tutto ciò che il database ha di quel nucleo, in ogni contenitore, tranne la sua <see cref="EliminazioneNucleo"/>.
    /// Utenti, sessioni e richieste sono delle persone e non del nucleo: non ci sono.
    /// </summary>
    Task<IReadOnlyList<ChiaveDocumento>> Documenti(string famigliaId, CancellationToken annulla);

    /// <summary>Gli account che indicano quel nucleo, anche chi ne era già stato rimosso o non ha finito di entrare.</summary>
    Task<IReadOnlyList<string>> Utenti(string famigliaId, CancellationToken annulla);

    /// <summary>Non fallisce se il documento non c'è.</summary>
    Task Cancella(ChiaveDocumento documento, CancellationToken annulla);

    /// <summary>In tutti i nuclei, solo per il job.</summary>
    Task<IReadOnlyList<EliminazioneNucleo>> Eliminati(CancellationToken annulla);

    /// <summary>In tutti i nuclei, solo per il job: ferme da prima di `istante`, oppure pronte e scadute ad `adesso`.</summary>
    Task<IReadOnlyList<Esportazione>> EsportazioniInSospeso(DateTimeOffset istante, DateTimeOffset adesso, CancellationToken annulla);

    /// <summary>Consultabili, dal più vecchio. Come i due che seguono legge una pagina per volta.</summary>
    IAsyncEnumerable<Contenuto> Contenuti(string famigliaId, CancellationToken annulla);

    /// <summary>Confermati e non eliminati, dal più vecchio.</summary>
    IAsyncEnumerable<T> Voci<T>(string famigliaId, CancellationToken annulla) where T : VoceAgenda;

    /// <summary>Non eliminate, dalla più vecchia.</summary>
    IAsyncEnumerable<Lista> Liste(string famigliaId, CancellationToken annulla);
}

/// <summary>Il contenitore `esportazioni` (SPEC 7.1), separato da quello dei contenuti.</summary>
public interface IArchivioEsportazioni
{
    /// <summary>Quello che `scrivi` mette nel flusso va nel file un blocco per volta. Se fallisce il file non resta.</summary>
    /// <returns>I byte scritti.</returns>
    Task<long> Scrivi(string percorso, Func<Stream, Task> scrivi, CancellationToken annulla);

    /// <param name="nome">Con cui lo salva chi lo scarica.</param>
    Task<UrlLettura> FirmaLettura(string percorso, string nome, DateTimeOffset scadeIl, CancellationToken annulla);

    Task EliminaCartella(string cartella, CancellationToken annulla);
}

/// <summary>Messaggio per il worker: `{"famigliaId":"…","esportazioneId":"…"}`. Può arrivare più volte.</summary>
public sealed record LavoroEsportazione(string FamigliaId, string EsportazioneId);

/// <summary>Messaggio per il worker: `{"nucleoEliminatoId":"…"}`. Può arrivare più volte.</summary>
public sealed record LavoroEliminazione(string NucleoEliminatoId);

/// <summary>La stessa coda dell'elaborazione.</summary>
public interface ICodaNuclei
{
    Task Accoda(LavoroEsportazione lavoro, CancellationToken annulla);

    Task Accoda(LavoroEliminazione lavoro, CancellationToken annulla);
}
