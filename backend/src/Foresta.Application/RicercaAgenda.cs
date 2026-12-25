using System.Globalization;
using Foresta.Domain;

namespace Foresta.Application;

/// <summary>Filtri già convalidati. Il nucleo non è un filtro: è la partizione.</summary>
public sealed record FiltroPagamenti
{
    public required StatoPagamento Stato { get; init; }

    /// <summary>Su `pagatoIl` per i pagati, altrimenti su `scadenza`.</summary>
    public DateOnly? Dal { get; init; }

    /// <summary>Compreso.</summary>
    public DateOnly? Al { get; init; }
    public string? MembroId { get; init; }
    public string? AreaId { get; init; }

    /// <summary>Come <see cref="Pagamento.FornitoreNormalizzato"/>.</summary>
    public string? Fornitore { get; init; }

    /// <summary>
    /// Solo per `proposto`: quelle che dicono di essere già pagate, con il periodo confrontato alla data del
    /// documento. Vero se contano anche quelle senza data, che confermate varrebbero oggi.
    /// </summary>
    public bool? GiaPagateAncheSenzaData { get; init; }
}

/// <param name="Chiave">
/// Ciò su cui l'elenco è ordinato, com'è salvato: scadenza, giorno del pagamento o istante di creazione. Nulla
/// quando si è già tra i pagamenti senza scadenza.
/// </param>
public sealed record PosizionePagamento(string? Chiave, string Id)
{
    /// <summary>Con lo stesso testo dei documenti salvati, altrimenti il confronto non funziona.</summary>
    public static string? ChiaveDi(Pagamento pagamento) => pagamento.Stato switch
    {
        StatoPagamento.DaPagare => pagamento.Scadenza?.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture),
        StatoPagamento.Pagato => pagamento.PagatoIl?.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture),
        _ => pagamento.CreatoIl.UtcDateTime.ToString("yyyy-MM-dd'T'HH:mm:ss.fff'Z'", CultureInfo.InvariantCulture),
    };
}

/// <param name="Centesimi">Solo euro.</param>
/// <param name="Numero">Solo euro.</param>
public sealed record Totale(long Centesimi, int Numero, int AltreValute);

public enum Raggruppamento { Area, Fornitore, Mese }

/// <param name="Chiave">Area, fornitore normalizzato (nullo se manca) o numero del mese.</param>
/// <param name="Nome">Solo per i fornitori: uno dei modi in cui è scritto.</param>
public sealed record GruppoSpesa(string? Chiave, string? Nome, long Centesimi);

public sealed record RiferimentoVoce(string FamigliaId, string Id);

/// <summary>
/// Query sui contenitori `eventi` e `pagamenti`. Somme e conteggi li fa il database. Dove non è detto altro, le voci
/// eliminate non ci sono.
/// </summary>
public interface IRicercaAgenda
{
    /// <summary>
    /// Eventi confermati che possono avere una ricorrenza nel periodo: quali e quando lo dice <see cref="Evento.Occorrenze"/>.
    /// </summary>
    Task<IReadOnlyList<Evento>> EventiTra(string famigliaId, DateOnly dal, DateOnly al, string? membroId, string? areaId, CancellationToken annulla);

    /// <summary>Pagamenti `da_pagare` e `pagato` con la scadenza nel periodo.</summary>
    Task<IReadOnlyList<Pagamento>> ScadenzeTra(string famigliaId, DateOnly dal, DateOnly al, string? membroId, string? areaId, CancellationToken annulla);

    /// <summary>
    /// Da pagare per scadenza, dalla più vicina, e in fondo senza; pagati dal più recente; proposte dalla più
    /// recente. A parità decide l'identificativo.
    /// </summary>
    Task<IReadOnlyList<Documento<Pagamento>>> Pagamenti(string famigliaId, FiltroPagamenti filtro, PosizionePagamento? dopo, int massimo, CancellationToken annulla);

    Task<Totale> Totale(string famigliaId, FiltroPagamenti filtro, CancellationToken annulla);

    /// <summary>Di questi pagamenti, qualunque stato abbiano. Per la chat (F-CHA-01).</summary>
    Task<Totale> Somma(string famigliaId, IReadOnlyCollection<string> ids, CancellationToken annulla);

    /// <summary>Totali in euro, senza ordine.</summary>
    Task<IReadOnlyList<GruppoSpesa>> Raggruppa(string famigliaId, FiltroPagamenti filtro, Raggruppamento per, CancellationToken annulla);

    /// <summary>Pagamenti senza ricevuta di questi fornitori: `da_pagare`, oppure pagati da quel giorno in poi (F-PAG-05).</summary>
    Task<IReadOnlyList<Documento<Pagamento>>> SenzaRicevuta(string famigliaId, IReadOnlyCollection<string> fornitori, DateOnly pagatiDal, CancellationToken annulla);

    /// <summary>Quali di queste voci ci sono ancora: non eliminate, anche se scartate.</summary>
    Task<IReadOnlyList<string>> NonEliminate<T>(string famigliaId, IReadOnlyCollection<string> ids, CancellationToken annulla) where T : VoceAgenda;

    /// <summary>Come <see cref="NonEliminate{T}"/>, per intero.</summary>
    Task<IReadOnlyList<T>> Alcune<T>(string famigliaId, IReadOnlyCollection<string> ids, CancellationToken annulla) where T : VoceAgenda;

    /// <summary>Tutto ciò che nasce da un contenuto o di cui è la ricevuta, anche scartato, eliminato o svuotato.</summary>
    Task<IReadOnlyList<Documento<T>>> Di<T>(string famigliaId, string contenutoId, CancellationToken annulla) where T : VoceAgenda;

    /// <summary>Le proposte ancora da decidere (F-HOM-05), senza ordine.</summary>
    Task<IReadOnlyList<Documento<T>>> DaDecidere<T>(string famigliaId, CancellationToken annulla) where T : VoceAgenda;

    /// <summary>Con l'etichetta di quel membro, anche scartati o eliminati.</summary>
    Task<IReadOnlyList<string>> ConEtichetta<T>(string famigliaId, string membroId, CancellationToken annulla) where T : VoceAgenda;

    /// <summary>In tutti i nuclei, solo per il job: vedi <see cref="VoceAgenda.DaCancellare"/>.</summary>
    Task<IReadOnlyList<RiferimentoVoce>> EliminatiEntro<T>(DateTimeOffset istante, CancellationToken annulla) where T : VoceAgenda;
}
