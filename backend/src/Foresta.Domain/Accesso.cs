namespace Foresta.Domain;

public sealed record Utente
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
}

public sealed record Dispositivo(string Id, string TokenFirebase, DateTimeOffset AggiornatoIl);

public sealed record Sessione
{
    public required string Id { get; init; }
    public required string UtenteId { get; init; }
    public int SchemaVersione { get; init; } = 1;

    /// <summary>Uguale per tutti i token nati dallo stesso accesso: il riuso li revoca insieme.</summary>
    public required string CatenaId { get; init; }
    public required string HashToken { get; init; }
    public DateTimeOffset? RuotatoIl { get; init; }
    public required DateTimeOffset ScadeIl { get; init; }

    /// <summary>TTL di Cosmos DB, in secondi.</summary>
    public required int Ttl { get; init; }
}

/// <summary>
/// Creazione già eseguita con una `Idempotency-Key`. Salva quale risorsa è nata, non la risposta:
/// gli URL firmati non vanno conservati e si rigenerano.
/// </summary>
public sealed record RichiestaEseguita
{
    /// <summary>La chiave inviata dall'app.</summary>
    public required string Id { get; init; }
    public required string UtenteId { get; init; }
    public int SchemaVersione { get; init; } = 1;
    public required string Operazione { get; init; }
    public required string HashCorpo { get; init; }
    public required string RisorsaId { get; init; }

    public void VerificaStessaRichiesta(string operazione, string hashCorpo)
    {
        if (Operazione != operazione || HashCorpo != hashCorpo)
        {
            throw new RegolaViolata("chiave_riutilizzata");
        }
    }
}

public enum StatoInvito { InAttesa, Accettato, Rifiutato, Revocato }

public sealed record Invito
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

    public bool Valido(DateTimeOffset adesso) => Stato == StatoInvito.InAttesa && adesso < ScadeIl;

    public static string NormalizzaEmail(string email) => email.Trim().ToLowerInvariant();
}
