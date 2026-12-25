namespace Foresta.Domain;

public enum Ruolo { Amministratore, Membro }

public enum Colore { Bosco, Sole, Petalo, Germoglio, Cielo, Lilla }

/// <summary>Documenti del contenitore `famiglie`, distinti da `tipo`.</summary>
public sealed record Famiglia : IDocumento
{
    public required string Id { get; init; }
    public required string FamigliaId { get; init; }
    public string Tipo { get; init; } = "famiglia";
    public int SchemaVersione { get; init; } = 1;
    public required string Nome { get; init; }
    public required DateTimeOffset CreatoIl { get; init; }
}

public sealed record Membro : IDocumento
{
    public required string Id { get; init; }
    public required string FamigliaId { get; init; }
    public string Tipo { get; init; } = "membro";
    public int SchemaVersione { get; init; } = 1;
    public required string Nome { get; init; }
    public IReadOnlyList<string> Soprannomi { get; init; } = [];
    public required Colore Colore { get; init; }

    /// <summary>Nullo per un membro senza account.</summary>
    public string? UtenteId { get; init; }
    public Ruolo? Ruolo { get; init; }
    public string? FotoVersione { get; init; }

    /// <summary>Un membro rimosso resta salvato: serve il nome di chi ha aggiunto i contenuti.</summary>
    public DateTimeOffset? RimossoIl { get; init; }

    /// <summary>Per un membro rimosso: se non aveva un account, i contenuti perdono la sua etichetta (F-IMP-05).</summary>
    public bool AvevaAccount { get; init; }

    /// <summary>F-NUC-07: identificativo ed etichette restano gli stessi.</summary>
    public Membro CollegaAccount(string utenteId) =>
        UtenteId is null && RimossoIl is null
            ? this with { UtenteId = utenteId, Ruolo = Domain.Ruolo.Membro }
            : throw RegolaViolata.StatoNonCompatibile();

    /// <summary>Rimosso: chi aveva l'account non accede più.</summary>
    public Membro Scollega(DateTimeOffset adesso) =>
        this with { RimossoIl = adesso, AvevaAccount = UtenteId is not null, UtenteId = null, Ruolo = null, FotoVersione = null };
}

/// <summary>Regole che riguardano l'insieme dei membri.</summary>
public static class RegoleMembri
{
    /// <summary>F-NUC-12, F-NUC-09.</summary>
    public static Membro CambiaRuolo(IReadOnlyCollection<Membro> membri, string membroId, Ruolo ruolo)
    {
        var membro = membri.Single(m => m.Id == membroId);
        if (membro.UtenteId is null || membro.RimossoIl is not null)
        {
            throw RegolaViolata.StatoNonCompatibile();
        }

        if (ruolo != Ruolo.Amministratore)
        {
            RichiediAltroAmministratore(membri, membro);
        }

        return membro with { Ruolo = ruolo };
    }

    /// <summary>F-NUC-09.</summary>
    public static Membro Rimuovi(IReadOnlyCollection<Membro> membri, string membroId, DateTimeOffset adesso)
    {
        var membro = membri.Single(m => m.Id == membroId);
        if (membro.RimossoIl is not null)
        {
            return membro;
        }

        RichiediAltroAmministratore(membri, membro);
        return membro.Scollega(adesso);
    }

    private static void RichiediAltroAmministratore(IEnumerable<Membro> membri, Membro membro)
    {
        if (membro.Ruolo == Ruolo.Amministratore
            && !membri.Any(m => m.Id != membro.Id && m.RimossoIl is null && m.Ruolo == Ruolo.Amministratore))
        {
            throw new RegolaViolata("ultimo_amministratore");
        }
    }
}

public enum IconaArea { Casa, Auto, Salute, Scuola, Redditi, Bollette, Altro }

public sealed record Area : IDocumento
{
    public const string IdAltro = "area-altro";

    public required string Id { get; init; }
    public required string FamigliaId { get; init; }
    public string Tipo { get; init; } = "area";
    public int SchemaVersione { get; init; } = 1;
    public required string Nome { get; init; }
    public required IconaArea Icona { get; init; }
    public required int Ordine { get; init; }
    public bool Archiviata { get; init; }

    public bool Protetta => Id == IdAltro;

    public Area Archivia() =>
        Protetta ? throw new RegolaViolata("area_protetta") : this with { Archiviata = true };

    /// <summary>F-NUC-10: le aree scelte alla creazione, con Altro sempre in fondo.</summary>
    public static IReadOnlyList<Area> Iniziali(string famigliaId, IReadOnlyCollection<string>? scelte = null) =>
        [.. Enum.GetValues<IconaArea>()
            .Select(icona => (icona, id: $"area-{icona.ToString().ToLowerInvariant()}"))
            .Where(a => a.id == IdAltro || scelte is null || scelte.Contains(a.id))
            .Select((a, indice) => new Area
            {
                Id = a.id,
                FamigliaId = famigliaId,
                Nome = a.icona.ToString(),
                Icona = a.icona,
                Ordine = indice,
            })];
}
