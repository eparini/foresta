using System.Globalization;
using System.Threading.RateLimiting;

namespace Foresta.Api;

/// <summary>SPEC 11: limiti di richieste al minuto, per utente o, senza sessione, per indirizzo.</summary>
internal static class Limiti
{
    public static void AggiungiLimiti(this IServiceCollection servizi, IConfiguration configurazione)
    {
        var perUtente = configurazione.GetValue("Foresta:RichiesteAlMinuto", 300);
        var accessi = configurazione.GetValue("Foresta:AccessiAlMinuto", 20);

        servizi.AddRateLimiter(opzioni =>
        {
            opzioni.GlobalLimiter = PartitionedRateLimiter.Create<HttpContext, string>(contesto =>
            {
                if (contesto.Request.Path.StartsWithSegments("/v1/salute"))
                {
                    return RateLimitPartition.GetNoLimiter("salute");
                }

                // Solo l'accesso ha il limite stretto: con lo stesso Wi-Fi un token scaduto di una
                // persona non deve impedire agli altri di rinnovare il proprio.
                var accesso = contesto.Request.Path.StartsWithSegments("/v1/auth/google");
                var indirizzo = contesto.Connection.RemoteIpAddress;
                return RateLimitPartition.GetFixedWindowLimiter(
                    accesso ? $"accesso {indirizzo}" : contesto.User.FindFirst("sub")?.Value ?? $"ip {indirizzo}",
                    _ => new FixedWindowRateLimiterOptions
                    {
                        PermitLimit = accesso ? accessi : perUtente,
                        Window = TimeSpan.FromMinutes(1),
                    });
            });
            opzioni.OnRejected = async (contesto, _) =>
            {
                var attesa = contesto.Lease.TryGetMetadata(MetadataName.RetryAfter, out var tempo) ? tempo : TimeSpan.FromMinutes(1);
                contesto.HttpContext.Response.Headers.RetryAfter =
                    Math.Max(1, (int)Math.Ceiling(attesa.TotalSeconds)).ToString(CultureInfo.InvariantCulture);
                await Errori.Scrivi(contesto.HttpContext, "troppe_richieste");
            };
        });
    }
}
