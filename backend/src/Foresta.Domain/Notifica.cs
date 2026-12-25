namespace Foresta.Domain;

/// <summary>Le voci del calendario: un evento o la scadenza di un pagamento.</summary>
public enum TipoVoce { Evento, Pagamento }

public enum TipoNotifica { NuoviContenuti, Promemoria }

/// <param name="Giorno">Di inizio della ricorrenza, o della scadenza: se cambia, il promemoria non vale più.</param>
/// <param name="Anticipo">Quanti giorni prima si avvisa.</param>
public sealed record VoceNotificata(TipoVoce Tipo, string Id, DateOnly Giorno, int Anticipo);

/// <summary>
/// Un avviso per i telefoni del nucleo (SPEC 4.10, 10). Contiene solo identificativi: titoli e nomi si leggono quando
/// qualcuno lo apre. Dura 60 giorni.
/// </summary>
public sealed record Notifica : IDocumento
{
    public static readonly TimeSpan Permanenza = TimeSpan.FromDays(60);

    /// <summary>F-NOT-02.</summary>
    public static readonly TimeSpan Raccolta = TimeSpan.FromMinutes(2);

    /// <summary>[A] Quanto si aspetta ancora se l'autore ha aggiunto altro insieme e il worker non ha finito.</summary>
    public static readonly TimeSpan Proroga = TimeSpan.FromSeconds(30);

    /// <summary>[A] Oltre, si avvisa di ciò che c'è: il resto avrà un'altra notifica.</summary>
    public static readonly TimeSpan RaccoltaMassima = TimeSpan.FromMinutes(10);

    /// <summary>Per un promemoria nasce dalla sua chiave (<see cref="IdPromemoria"/>): due esecuzioni del job ne creano uno solo.</summary>
    public required string Id { get; init; }
    public required string FamigliaId { get; init; }
    public string Tipo { get; init; } = "notifica";
    public int SchemaVersione { get; init; } = 1;
    public required TipoNotifica Genere { get; init; }
    public required DateTimeOffset CreataIl { get; init; }

    /// <summary>Solo per i nuovi contenuti, come i tre campi che seguono.</summary>
    public string? AutoreId { get; init; }
    public IReadOnlyList<string> ContenutiIds { get; init; } = [];

    /// <summary>Quando l'autore ha aggiunto quello che l'ha fatta nascere.</summary>
    public DateTimeOffset? PrimoIl { get; init; }

    /// <summary>Fino ad allora si raccolgono altri contenuti.</summary>
    public DateTimeOffset? ApertaFinoAl { get; init; }

    /// <summary>Solo per i promemoria.</summary>
    public VoceNotificata? Voce { get; init; }

    /// <summary>Membri. Nullo finché si raccoglie: da quando c'è, i contenuti non cambiano più.</summary>
    public IReadOnlyList<string>? Destinatari { get; init; }

    /// <summary>I telefoni a cui è già partita, come `membroId:dispositivoId`.</summary>
    public IReadOnlyList<string> Avvisati { get; init; } = [];

    /// <summary>Chi la sta inviando adesso.</summary>
    public string? Presa { get; init; }
    public DateTimeOffset? PresaFinoAl { get; init; }
    public int Tentativi { get; init; }

    /// <summary>Dopo un guasto, quando si può riprovare.</summary>
    public DateTimeOffset? NonPrimaDi { get; init; }

    /// <summary>Se per allora non è conclusa, il messaggio in coda si è perso: la riaccoda il job.</summary>
    public required DateTimeOffset RiaccodaDal { get; init; }

    /// <summary>Inviata, oppure non più da inviare.</summary>
    public DateTimeOffset? ConclusaIl { get; init; }

    public bool InRaccolta => Genere == TipoNotifica.NuoviContenuti && Destinatari is null;

    /// <summary>F-CAL-05…08. La chiave di SPEC 10 senza il membro: chi l'ha già ricevuta è in <see cref="Avvisati"/>.</summary>
    public static string IdPromemoria(string famigliaId, VoceNotificata voce) => Identificativo.DaChiave(
        FormattableString.Invariant($"promemoria:{famigliaId}:{voce.Tipo}:{voce.Id}:{voce.Giorno:yyyy-MM-dd}:{voce.Anticipo}"));
}

/// <summary>La notifica in cui si raccolgono adesso i contenuti di un autore.</summary>
public sealed record GruppoAperto : IDocumento
{
    public required string Id { get; init; }
    public required string FamigliaId { get; init; }
    public string Tipo { get; init; } = "gruppo";
    public int SchemaVersione { get; init; } = 1;
    public required string NotificaId { get; init; }

    public static string IdDi(string autoreId) => $"gruppo-{autoreId}";
}

/// <summary>Quel contenuto è già in una notifica: si salva insieme, così non finisce in due.</summary>
public sealed record ContenutoNotificato : IDocumento
{
    public required string Id { get; init; }
    public required string FamigliaId { get; init; }
    public string Tipo { get; init; } = "contenuto";
    public int SchemaVersione { get; init; } = 1;
    public required string NotificaId { get; init; }

    public static string IdDi(string contenutoId) => $"contenuto-{contenutoId}";
}

/// <summary>I promemoria di quel giorno sono già stati creati tutti: ciò che cambia dopo non ne fa partire altri.</summary>
public sealed record PromemoriaDelGiorno : IDocumento
{
    public required string Id { get; init; }
    public required string FamigliaId { get; init; }
    public string Tipo { get; init; } = "giorno";
    public int SchemaVersione { get; init; } = 1;

    public static string IdDi(DateOnly giorno) => FormattableString.Invariant($"giorno-{giorno:yyyy-MM-dd}");
}

/// <summary>
/// Nasce insieme a un contenuto e dice che gli altri vanno avvisati (F-NOT-01). Si elimina quando è entrato in una
/// notifica: ciò che si rielabora dopo, o che c'era prima delle notifiche, non avvisa nessuno.
/// </summary>
public sealed record AvvisoContenuto : IDocumento
{
    public required string Id { get; init; }
    public required string FamigliaId { get; init; }
    public required string ContenutoId { get; init; }
    public string Tipo { get; init; } = "avviso";
    public int SchemaVersione { get; init; } = 1;
    public required DateTimeOffset CreatoIl { get; init; }

    /// <summary>TTL di Cosmos DB, in secondi: un contenuto mai riuscito non si aspetta per sempre.</summary>
    public int Ttl { get; init; } = (int)Notifica.Permanenza.TotalSeconds;

    public static string IdDi(string contenutoId) => $"avviso-{contenutoId}";
}
