namespace Foresta.Domain;

public sealed record Utente : IDocumento
{
    /// <summary>Da <see cref="Identificativo.DaChiave"/> su `sub`: due primi accessi simultanei non creano due utenti.</summary>
    public required string Id { get; init; }
    public int SchemaVersione { get; init; } = 1;

    /// <summary>Campo `sub` del token Google: stabile anche se l'email cambia.</summary>
    public required string GoogleId { get; init; }
    public required string Email { get; init; }
    public string? FamigliaId { get; init; }
    public string? MembroId { get; init; }
    public IReadOnlyList<Dispositivo> Dispositivi { get; init; } = [];

    /// <summary>F-ESP-02: quel nucleo non c'è più. Se intanto è entrato in un altro, ci resta. Senza nulla da togliere è lo stesso.</summary>
    /// <param name="daTogliere">I telefoni che non vanno più avvisati.</param>
    public Utente Lascia(string famigliaId, Func<Dispositivo, bool> daTogliere)
    {
        var senza = FamigliaId == famigliaId ? this with { FamigliaId = null, MembroId = null } : this;
        return Dispositivi.Any(daTogliere) ? senza with { Dispositivi = [.. Dispositivi.Where(d => !daTogliere(d))] } : senza;
    }
}

/// <param name="Id">Scelto dall'app, uno per installazione.</param>
/// <param name="Fid">Firebase Installation ID: permette di scrivere a quel telefono, quindi mai nei log.</param>
/// <param name="SessioneId">L'accesso da cui è stato registrato: finito quello, non riceve più nulla.</param>
public sealed record Dispositivo(string Id, string Fid, string SessioneId, DateTimeOffset AggiornatoIl);

/// <summary>
/// Un accesso da un dispositivo. Tutti i refresh token nati da quell'accesso vivono in questo solo
/// documento: cancellarlo li revoca insieme, con i token di accesso già emessi.
/// </summary>
public sealed record Sessione : IDocumento
{
    /// <summary>Quanto si tollera un rinnovo ripetuto, se la risposta si è persa in rete.</summary>
    public static readonly TimeSpan Tolleranza = TimeSpan.FromSeconds(60);
    public static readonly TimeSpan Durata = TimeSpan.FromDays(60);

    public required string Id { get; init; }
    public required string UtenteId { get; init; }
    public int SchemaVersione { get; init; } = 1;
    public required string HashToken { get; init; }
    public string? HashPrecedente { get; init; }
    public DateTimeOffset? RuotatoIl { get; init; }
    public required DateTimeOffset ScadeIl { get; init; }

    /// <summary>TTL di Cosmos DB, in secondi.</summary>
    public required int Ttl { get; init; }

    /// <summary>
    /// F-ESP-02: era valida e l'ha chiusa l'eliminazione del nucleo. Resta fino alla sua scadenza solo per dirlo al
    /// telefono, che così cancella i dati che ha. Non è del nucleo: la sua pulizia non la tocca.
    /// </summary>
    public bool FamigliaEliminata { get; init; }

    public bool Valida(DateTimeOffset adesso) => !FamigliaEliminata && adesso < ScadeIl;

    /// <summary>Il telefono può non aver ricevuto l'ultimo rinnovo: se era ancora ripetibile, vale anche il token di prima.</summary>
    /// <param name="eliminatoIl">Quando è stato eliminato il nucleo.</param>
    public Sessione Chiudi(DateTimeOffset eliminatoIl, DateTimeOffset adesso) => this with
    {
        FamigliaEliminata = true,
        HashPrecedente = HashPrecedente is { } hash && RinnovoRipetuto(hash, eliminatoIl) ? hash : null,
        RuotatoIl = null,
        Ttl = Math.Max(1, (int)Math.Ceiling((ScadeIl - adesso).TotalSeconds)),
    };

    /// <summary>Uno sconosciuto con un token inventato non viene a sapere nulla.</summary>
    public bool ChiusaPer(string hash) => FamigliaEliminata && (hash == HashToken || hash == HashPrecedente);

    public Sessione Ruota(string nuovoHash, DateTimeOffset adesso) => this with
    {
        HashToken = nuovoHash,
        HashPrecedente = HashToken,
        RuotatoIl = adesso,
        ScadeIl = adesso + Durata,
    };

    public bool RinnovoRipetuto(string hash, DateTimeOffset adesso) =>
        hash == HashPrecedente && adesso - RuotatoIl <= Tolleranza;
}

/// <summary>
/// Creazione già eseguita con una `Idempotency-Key`. Salva quale risorsa è nata, non la risposta:
/// gli URL firmati non vanno conservati e si rigenerano.
/// </summary>
public sealed record RichiestaEseguita : IDocumento
{
    /// <summary>La chiave inviata dall'app.</summary>
    public required string Id { get; init; }
    public required string UtenteId { get; init; }
    public int SchemaVersione { get; init; } = 1;
    public required string Operazione { get; init; }
    public required string HashCorpo { get; init; }
    public required string RisorsaId { get; init; }

    /// <summary>La risorsa è stata creata. Si segna solo dove, una volta eliminata, non deve rinascere ripetendo la richiesta.</summary>
    public bool Nata { get; init; }

    public void VerificaStessaRichiesta(string operazione, string hashCorpo)
    {
        if (Operazione != operazione || HashCorpo != hashCorpo)
        {
            throw new RegolaViolata("chiave_riutilizzata");
        }
    }
}

public enum StatoInvito { InAttesa, Accettato, Rifiutato, Revocato }

public sealed record Invito : IDocumento
{
    public static readonly TimeSpan Durata = TimeSpan.FromDays(7);

    public required string Id { get; init; }

    /// <summary>Normalizzata: è la chiave di partizione.</summary>
    public required string Email { get; init; }
    public required string FamigliaId { get; init; }
    public int SchemaVersione { get; init; } = 1;
    public StatoInvito Stato { get; init; } = StatoInvito.InAttesa;
    public required string Nome { get; init; }
    public required Colore Colore { get; init; }

    /// <summary>Membro senza account da collegare (F-NUC-07).</summary>
    public string? MembroId { get; init; }
    public required string InvitatoDa { get; init; }
    public required DateTimeOffset ScadeIl { get; init; }

    /// <summary>TTL di Cosmos DB, più lungo della validità per poter dire "scaduto".</summary>
    public required int Ttl { get; init; }

    /// <summary>Il membro che nasce dall'invito prende il suo identificativo: accettare due volte non ne crea due.</summary>
    public string MembroDestinazione => MembroId ?? Id;

    public bool Valido(DateTimeOffset adesso) => Stato == StatoInvito.InAttesa && adesso < ScadeIl;

    public static string NormalizzaEmail(string email) => email.Trim().ToLowerInvariant();
}
