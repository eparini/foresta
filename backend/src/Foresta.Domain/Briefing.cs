using System.Globalization;

namespace Foresta.Domain;

/// <summary>
/// Che cosa si ricorda del briefing di un membro in un giorno (F-HOM-01). Le voci non si copiano: si rileggono ogni
/// volta, così una decisione appena presa non torna mai. Qui resta solo quando l'insieme è cambiato.
/// </summary>
public sealed record BriefingPreparato : IDocumento
{
    /// <summary>Il giorno, uno per membro.</summary>
    public required string Id { get; init; }
    public required string MembroId { get; init; }
    public required string FamigliaId { get; init; }
    public int SchemaVersione { get; init; } = 1;
    public required DateTimeOffset PreparatoIl { get; init; }

    /// <summary>Hash delle voci mostrate.</summary>
    public required string Impronta { get; init; }

    public static string IdDi(DateOnly giorno) => giorno.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
}
