namespace Foresta.Domain;

public enum StatoEsportazione { InPreparazione, Pronta, Errore, Scaduta }

/// <summary>Lo ZIP con tutto il nucleo (F-ESP-01). Sta nel contenitore `contenuti`, tra i documenti di servizio.</summary>
public sealed record Esportazione : IDocumento
{
    /// <summary>F-ESP-01.</summary>
    public static readonly TimeSpan Permanenza = TimeSpan.FromDays(2);

    /// <summary>[A] SPEC 8.1: gli stessi tentativi di un contenuto.</summary>
    public const int MassimoTentativi = 3;

    public required string Id { get; init; }
    public required string FamigliaId { get; init; }
    public string Tipo { get; init; } = "esportazione";
    public int SchemaVersione { get; init; } = 1;
    public required StatoEsportazione Stato { get; init; }
    public required string CreatoDa { get; init; }
    public required DateTimeOffset CreataIl { get; init; }
    public required DateTimeOffset AggiornataIl { get; init; }

    /// <summary>Quale file è quello buono: ogni tentativo ne scrive uno suo.</summary>
    public string? Versione { get; init; }
    public DateTimeOffset? ScadeIl { get; init; }
    public long? DimensioneByte { get; init; }
    public int? FileMancanti { get; init; }

    /// <summary>Solo in `errore`: il job ha cancellato anche i file di tentativi che non erano riusciti a dirsi conclusi.</summary>
    public bool Pulita { get; init; }

    public int Tentativi { get; init; }
    public string? Presa { get; init; }
    public DateTimeOffset? PresaFinoAl { get; init; }

    /// <summary>[A] TTL di Cosmos DB, in secondi dall'ultima modifica: l'app può ancora leggere che è scaduta o non riuscita.</summary>
    public int Ttl { get; init; } = 30 * 24 * 60 * 60;

    /// <summary>`scaduta` appena passano i 2 giorni, anche se il job non ha ancora cancellato il file.</summary>
    public StatoEsportazione StatoAl(DateTimeOffset adesso) =>
        Stato == StatoEsportazione.Pronta && adesso >= ScadeIl ? StatoEsportazione.Scaduta : Stato;

    public bool InCarico(DateTimeOffset adesso) => Presa is not null && PresaFinoAl > adesso;

    public bool PresaDa(string presa) => Stato == StatoEsportazione.InPreparazione && Presa == presa;

    /// <summary>Il tentativo si conta subito: vale anche se il processo muore.</summary>
    public Esportazione Prendi(string presa, DateTimeOffset finoAl, DateTimeOffset adesso) =>
        Stato == StatoEsportazione.InPreparazione && !InCarico(adesso)
            ? this with { Presa = presa, PresaFinoAl = finoAl, Tentativi = Tentativi + 1, AggiornataIl = adesso }
            : throw RegolaViolata.StatoNonCompatibile();

    public Esportazione Rilascia(DateTimeOffset adesso) => this with { Presa = null, PresaFinoAl = null, AggiornataIl = adesso };

    public Esportazione Concludi(long dimensioneByte, int fileMancanti, DateTimeOffset adesso) => Rilascia(adesso) with
    {
        Stato = StatoEsportazione.Pronta,
        Versione = Presa,
        ScadeIl = adesso + Permanenza,
        DimensioneByte = dimensioneByte,
        FileMancanti = fileMancanti,
    };

    public Esportazione SegnaErrore(DateTimeOffset adesso) => Rilascia(adesso) with { Stato = StatoEsportazione.Errore };

    public Esportazione Scadi(DateTimeOffset adesso) => this with { Stato = StatoEsportazione.Scaduta, AggiornataIl = adesso };
}

/// <summary>
/// Qual è l'ultima esportazione del nucleo. Si riscrive insieme a ogni nuova esportazione: due richieste contemporanee
/// entrano in conflitto e la seconda trova la prima.
/// </summary>
public sealed record UltimaEsportazione : IDocumento
{
    public const string IdFisso = "ultima-esportazione";

    public string Id { get; init; } = IdFisso;
    public required string FamigliaId { get; init; }
    public string Tipo { get; init; } = "ultima_esportazione";
    public int SchemaVersione { get; init; } = 1;
    public required string EsportazioneId { get; init; }
}
