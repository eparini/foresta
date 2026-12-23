using System.Security.Cryptography;
using Foresta.Domain;
using Microsoft.IdentityModel.JsonWebTokens;
using Microsoft.IdentityModel.Protocols;
using Microsoft.IdentityModel.Protocols.OpenIdConnect;
using Microsoft.IdentityModel.Tokens;

namespace Foresta.Infrastructure.Tests;

/// <summary>F-NUC-01, SPEC 11. Le chiavi sono create qui: nessuna chiamata a Google.</summary>
public class VerificaGoogleTest
{
    private static readonly RsaSecurityKey Chiave = new(RSA.Create(2048)) { KeyId = "k" };
    private static readonly VerificaGoogle Verifica = Con(Chiave);

    private static VerificaGoogle Con(SecurityKey chiave)
    {
        var configurazione = new OpenIdConnectConfiguration();
        configurazione.SigningKeys.Add(chiave);
        return new(new StaticConfigurationManager<OpenIdConnectConfiguration>(configurazione), "foresta-prova");
    }

    private static string Token(
        string emittente = "https://accounts.google.com", string destinatario = "foresta-prova", int minuti = 10, object? verificata = null, SecurityKey? chiave = null) =>
        new JsonWebTokenHandler().CreateToken(new SecurityTokenDescriptor
        {
            Issuer = emittente,
            Audience = destinatario,
            NotBefore = DateTime.UtcNow.AddHours(-1),
            Expires = DateTime.UtcNow.AddMinutes(minuti),
            Claims = new Dictionary<string, object> { ["sub"] = "123", ["email"] = "anna@example.com", ["email_verified"] = verificata ?? true },
            SigningCredentials = new SigningCredentials(chiave ?? Chiave, SecurityAlgorithms.RsaSha256),
        });

    private static async Task<string> Codice(string token) =>
        (await Assert.ThrowsAsync<RegolaViolata>(() => Verifica.Verifica(token, TestContext.Current.CancellationToken))).Codice;

    [Fact]
    public async Task Una_chiave_nuova_di_google_vale_subito()
    {
        var verifica = new VerificaGoogle(new ConfigurazioneLenta(), "foresta-prova");
        Assert.Equal("123", (await verifica.Verifica(Token(), TestContext.Current.CancellationToken)).GoogleId);
    }

    /// <summary>Come il gestore vero: la rilettura avviene in background.</summary>
    private sealed class ConfigurazioneLenta : IConfigurationManager<OpenIdConnectConfiguration>
    {
        private volatile OpenIdConnectConfiguration attuale = new() { SigningKeys = { new RsaSecurityKey(RSA.Create(2048)) { KeyId = "vecchia" } } };

        public Task<OpenIdConnectConfiguration> GetConfigurationAsync(CancellationToken cancel) => Task.FromResult(attuale);

        public void RequestRefresh() => _ = Task.Run(async () =>
        {
            await Task.Delay(150);
            attuale = new() { SigningKeys = { Chiave } };
        });
    }

    [Fact]
    public async Task Accetta_solo_token_di_google_per_foresta()
    {
        foreach (var emittente in new[] { "https://accounts.google.com", "accounts.google.com" })
        {
            var identita = await Verifica.Verifica(Token(emittente), TestContext.Current.CancellationToken);
            Assert.Equal(("123", "anna@example.com"), (identita.GoogleId, identita.Email));
        }

        Assert.Equal("token_google_non_valido", await Codice(Token(emittente: "https://example.com")));
        Assert.Equal("token_google_non_valido", await Codice(Token(destinatario: "altra-app")));
        Assert.Equal("token_google_non_valido", await Codice(Token(minuti: -5)));
        Assert.Equal("token_google_non_valido", await Codice(Token(chiave: new RsaSecurityKey(RSA.Create(2048)) { KeyId = "k" })));
        Assert.Equal("token_google_non_valido", await Codice(Token(chiave: new RsaSecurityKey(RSA.Create(2048)) { KeyId = "altra" })));
        Assert.Equal("token_google_non_valido", await Codice("a.b.c"));
        Assert.Equal("email_non_verificata", await Codice(Token(verificata: false)));
    }
}
