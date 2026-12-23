using Foresta.Domain;

namespace Foresta.Application;

public sealed class Impostazioni
{
    /// <summary>F-NUC-03: chi può creare un nucleo.</summary>
    public required IReadOnlySet<string> EmailCreatori { get; init; }

    /// <summary>Segreto da cui derivano i refresh token successivi al primo.</summary>
    public required byte[] ChiaveRefresh { get; init; }

    public bool PuoCreare(string email) => EmailCreatori.Contains(Invito.NormalizzaEmail(email));
}
