using Foresta.Application;
using Foresta.Domain;
using Microsoft.IdentityModel.JsonWebTokens;
using Microsoft.IdentityModel.Protocols;
using Microsoft.IdentityModel.Protocols.OpenIdConnect;
using Microsoft.IdentityModel.Tokens;

namespace Foresta.Infrastructure;

/// <summary>SPEC 11: firma, emittente, destinatario, scadenza ed email verificata.</summary>
public sealed class VerificaGoogle(IConfigurationManager<OpenIdConnectConfiguration> google, string clientId) : IVerificaGoogle
{
    public const string Metadati = "https://accounts.google.com/.well-known/openid-configuration";

    private static readonly JsonWebTokenHandler Lettore = new();

    public async Task<IdentitaGoogle> Verifica(string idToken, CancellationToken annulla)
    {
        var esito = await Convalida(idToken, annulla);
        if (esito.Exception is SecurityTokenSignatureKeyNotFoundException)
        {
            // Google cambia le chiavi di firma. Il gestore le rilegge in background, e limita quanto
            // spesso: si aspetta poco, perché un token falso arriva anche lui fin qui.
            var vecchia = await google.GetConfigurationAsync(annulla);
            google.RequestRefresh();
            for (var i = 0; i < 10 && ReferenceEquals(vecchia, await google.GetConfigurationAsync(annulla)); i++)
            {
                await Task.Delay(100, annulla);
            }

            esito = await Convalida(idToken, annulla);
        }

        if (!esito.IsValid || esito.SecurityToken is not JsonWebToken token
            || !token.TryGetPayloadValue<string>("sub", out var id) || string.IsNullOrEmpty(id)
            || !token.TryGetPayloadValue<string>("email", out var email) || string.IsNullOrEmpty(email))
        {
            throw new RegolaViolata("token_google_non_valido");
        }

        return token.TryGetPayloadValue<bool>("email_verified", out var verificata) && verificata
            ? new IdentitaGoogle(id, email)
            : throw new RegolaViolata("email_non_verificata");
    }

    private async Task<TokenValidationResult> Convalida(string idToken, CancellationToken annulla)
    {
        // Se Google non risponde l'errore esce da qui: non è un token sbagliato.
        var configurazione = await google.GetConfigurationAsync(annulla);
        return await Lettore.ValidateTokenAsync(idToken, new TokenValidationParameters
        {
            ValidIssuers = ["https://accounts.google.com", "accounts.google.com"],
            ValidAudience = clientId,
            IssuerSigningKeys = configurazione.SigningKeys,
            ValidAlgorithms = [SecurityAlgorithms.RsaSha256],
            ClockSkew = TimeSpan.FromMinutes(1),
        });
    }
}
