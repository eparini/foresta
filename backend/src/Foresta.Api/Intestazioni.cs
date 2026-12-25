using System.Text.RegularExpressions;
using Foresta.Application;
using Foresta.Domain;

namespace Foresta.Api;

internal static partial class Intestazioni
{
    public static ChiaveRichiesta ChiaveRichiesta<T>(this HttpContext contesto, T corpo)
    {
        var chiave = contesto.Request.Headers["Idempotency-Key"].ToString();
        return FormatoChiave().IsMatch(chiave)
            ? Application.ChiaveRichiesta.Di(chiave, corpo)
            : throw new DatiNonValidi("Idempotency-Key", "Obbligatoria, da 16 a 64 lettere, cifre, _ o -");
    }

    public static string SeCorrisponde(this HttpContext contesto) =>
        contesto.SeCorrispondeOppureNulla() ?? throw new RegolaViolata("versione_mancante");

    /// <summary>Per le decisioni: si pretende solo se la proposta è ancora da decidere.</summary>
    public static string? SeCorrispondeOppureNulla(this HttpContext contesto) =>
        contesto.Request.Headers.IfMatch.ToString() is { Length: > 0 } etag ? etag : null;

    [GeneratedRegex(@"^[A-Za-z0-9_-]{16,64}\z")]
    private static partial Regex FormatoChiave();
}
