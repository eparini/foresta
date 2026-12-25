using System.Security.Cryptography;
using System.Text;
using Foresta.Application;
using Foresta.Domain;
using Microsoft.AspNetCore.Authentication.JwtBearer;
using Microsoft.IdentityModel.JsonWebTokens;
using Microsoft.IdentityModel.Tokens;

namespace Foresta.Api;

/// <summary>Token di accesso di 30 minuti. Dice chi è l'utente, mai di quale nucleo fa parte.</summary>
internal sealed class TokenAccesso(ChiaviSessione chiavi, TimeProvider orologio)
{
    private const string Emittente = "foresta";
    private static readonly TimeSpan Durata = TimeSpan.FromMinutes(30);

    public (string Token, DateTimeOffset ScadeIl) Crea(string utenteId, string sessioneId)
    {
        var adesso = orologio.GetUtcNow();
        var scadeIl = DateTimeOffset.FromUnixTimeSeconds((adesso + Durata).ToUnixTimeSeconds());
        var token = new JsonWebTokenHandler { SetDefaultTimesOnTokenCreation = false }.CreateToken(new SecurityTokenDescriptor
        {
            Issuer = Emittente,
            Audience = Emittente,
            IssuedAt = adesso.UtcDateTime,
            Expires = scadeIl.UtcDateTime,
            Claims = new Dictionary<string, object> { ["sub"] = utenteId, ["sid"] = sessioneId },
            SigningCredentials = new SigningCredentials(new SymmetricSecurityKey(chiavi.Accesso), SecurityAlgorithms.HmacSha256),
        });
        return (token, scadeIl);
    }

    public TokenValidationParameters Verifica() => new()
    {
        ValidIssuer = Emittente,
        ValidAudience = Emittente,
        IssuerSigningKey = new SymmetricSecurityKey(chiavi.Accesso),
        ValidAlgorithms = [SecurityAlgorithms.HmacSha256],
        LifetimeValidator = (_, scade, _, _) => scade is { } fine && orologio.GetUtcNow().UtcDateTime < fine,
    };
}

/// <summary>Due chiavi da un solo segreto, `Foresta:ChiaveSessioni`: 32 byte o più, in Base64.</summary>
internal sealed record ChiaviSessione(byte[] Accesso, byte[] Refresh)
{
    public static ChiaviSessione Leggi(string? configurata)
    {
        var segreto = new byte[64];
        if (string.IsNullOrEmpty(configurata) || !Convert.TryFromBase64String(configurata, segreto, out var letti) || letti < 32)
        {
            throw new InvalidOperationException("Foresta:ChiaveSessioni deve contenere da 32 a 64 byte in Base64");
        }

        return new(Deriva("accesso"), Deriva("refresh"));

        byte[] Deriva(string uso) => HMACSHA256.HashData(segreto.AsSpan(0, letti), Encoding.UTF8.GetBytes(uso));
    }
}

internal static class Sessioni
{
    private const string Chiave = "chiamante";

    public static void AggiungiSessioni(this IServiceCollection servizi)
    {
        servizi.AddSingleton<TokenAccesso>();
        servizi.AddAuthentication(JwtBearerDefaults.AuthenticationScheme).AddJwtBearer(opzioni =>
        {
            opzioni.MapInboundClaims = false;
            opzioni.Events = new JwtBearerEvents
            {
                OnChallenge = contesto =>
                {
                    contesto.HandleResponse();
                    return Errori.Scrivi(contesto.HttpContext, "sessione_non_valida");
                },
            };
        });
        servizi.AddOptions<JwtBearerOptions>(JwtBearerDefaults.AuthenticationScheme)
            .Configure<TokenAccesso>((opzioni, token) => opzioni.TokenValidationParameters = token.Verifica());
        servizi.AddAuthorization();
    }

    public static (string UtenteId, string SessioneId) Sessione(this HttpContext contesto) =>
        (contesto.User.FindFirst("sub")!.Value, contesto.User.FindFirst("sid")!.Value);

    /// <summary>Rilegge sessione, utente e membro a ogni richiesta: la revoca vale subito (F-NUC-08).</summary>
    public static TBuilder RichiediChiamante<TBuilder>(this TBuilder percorsi) where TBuilder : IEndpointConventionBuilder =>
        percorsi.RequireAuthorization().AddEndpointFilter(async (contesto, prossimo) =>
        {
            var http = contesto.HttpContext;
            var (utenteId, sessioneId) = http.Sessione();
            http.Items[Chiave] = await http.RequestServices.GetRequiredService<ServizioAccesso>()
                .Riconosci(utenteId, sessioneId, http.RequestAborted);

            // Tutti, anche quelli che verranno: Cosmos DB risponde con un errore a certi caratteri.
            foreach (var (nome, valore) in http.Request.RouteValues)
            {
                if (valore is string id && !(nome switch { "areaId" => Etichette.AreaValida(id), "listaId" => Lista.IdValido(id), _ => Identificativo.Valido(id) }))
                {
                    throw new RegolaViolata("non_trovato");
                }
            }

            return await prossimo(contesto);
        });

    public static Chiamante Chiamante(this HttpContext contesto) => (Chiamante)contesto.Items[Chiave]!;
}
