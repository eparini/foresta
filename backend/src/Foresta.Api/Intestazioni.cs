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

    /// <summary>`If-None-Match`: dice se chi chiede ha già quella versione.</summary>
    public static Func<string, bool> SeDiverso(this HttpContext contesto)
    {
        // Un proxy può averli resi deboli: per una lettura vale lo stesso.
        var noti = contesto.Request.Headers.GetCommaSeparatedValues("If-None-Match").Select(Forte).ToHashSet();
        return etag => noti.Contains(Forte(etag));

        static string Forte(string etag) => (etag.StartsWith("W/", StringComparison.Ordinal) ? etag[2..] : etag).Trim('"');
    }

    /// <summary>L'emulatore di Cosmos DB lo dà senza virgolette, e così un'intestazione `ETag` non è valida.</summary>
    public static string TraVirgolette(string etag) => etag.StartsWith('"') ? etag : $"\"{etag}\"";

    [GeneratedRegex(@"^[A-Za-z0-9_-]{16,64}\z")]
    private static partial Regex FormatoChiave();
}
