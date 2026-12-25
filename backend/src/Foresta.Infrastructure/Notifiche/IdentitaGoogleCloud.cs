using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using System.Text.Json.Serialization;
using Azure.Core;
using Foresta.Application;

namespace Foresta.Infrastructure.Notifiche;

/// <param name="Risorsa">App ID URI dell'applicazione Entra ID che Google accetta come destinataria.</param>
/// <param name="Provider">`//iam.googleapis.com/projects/…/locations/global/workloadIdentityPools/…/providers/…`</param>
/// <param name="Account">Email dell'account di servizio che può inviare. Non è un segreto.</param>
internal sealed record FederazioneGoogle(string Risorsa, string Provider, string Account);

/// <summary>
/// Un token di Google a breve scadenza a partire dall'identità gestita di Azure (Workload Identity Federation): nessuna
/// chiave da conservare. Tre passi: token di Entra ID, scambio con Google, token dell'account di servizio.
/// </summary>
internal sealed class IdentitaGoogleCloud(HttpClient http, TokenCredential azure, FederazioneGoogle federazione, TimeProvider orologio)
{
    private const string Ambito = "https://www.googleapis.com/auth/firebase.messaging";
    private static readonly Uri Scambio = new("https://sts.googleapis.com/v1/token");

    /// <summary>Un token che sta per scadere si rinnova prima.</summary>
    private static readonly TimeSpan Margine = TimeSpan.FromMinutes(5);

    private readonly Uri rilascio = new($"https://iamcredentials.googleapis.com/v1/projects/-/serviceAccounts/{Uri.EscapeDataString(federazione.Account)}:generateAccessToken");
    private readonly SemaphoreSlim unoPerVolta = new(1);
    private TokenRilasciato? ultimo;

    public async Task<string> Token(CancellationToken annulla)
    {
        await unoPerVolta.WaitAsync(annulla);
        try
        {
            if (ultimo is null || ultimo.ExpireTime - Margine <= orologio.GetUtcNow())
            {
                ultimo = await Rilascia(annulla);
            }

            return ultimo.AccessToken;
        }
        finally
        {
            unoPerVolta.Release();
        }
    }

    /// <summary>Google non lo accetta più: il prossimo si richiede da capo.</summary>
    public void Dimentica(string token)
    {
        if (ultimo?.AccessToken == token)
        {
            ultimo = null;
        }
    }

    private async Task<TokenRilasciato> Rilascia(CancellationToken annulla)
    {
        var entra = await azure.GetTokenAsync(new TokenRequestContext([$"{federazione.Risorsa}/.default"]), annulla);
        var scambiato = await Chiedi<TokenScambiato>("sts", new HttpRequestMessage(HttpMethod.Post, Scambio)
        {
            Content = new FormUrlEncodedContent(new Dictionary<string, string>
            {
                ["audience"] = federazione.Provider,
                ["grant_type"] = "urn:ietf:params:oauth:grant-type:token-exchange",
                ["requested_token_type"] = "urn:ietf:params:oauth:token-type:access_token",
                ["scope"] = "https://www.googleapis.com/auth/cloud-platform",
                ["subject_token_type"] = "urn:ietf:params:oauth:token-type:jwt",
                ["subject_token"] = entra.Token,
            }),
        }, annulla);
        return await Chiedi<TokenRilasciato>("iam", new HttpRequestMessage(HttpMethod.Post, rilascio)
        {
            Headers = { Authorization = new AuthenticationHeaderValue("Bearer", scambiato.AccessToken) },
            Content = JsonContent.Create(new { scope = new[] { Ambito } }),
        }, annulla);
    }

    /// <summary>Un errore qui è sempre di configurazione o temporaneo, mai di un telefono: si riprova più tardi.</summary>
    private async Task<T> Chiedi<T>(string passo, HttpRequestMessage richiesta, CancellationToken annulla) where T : class
    {
        using (richiesta)
        {
            using var risposta = await http.SendAsync(richiesta, annulla);
            if (!risposta.IsSuccessStatusCode)
            {
                throw new ServizioNonDisponibile { Motivo = $"{passo}_{(int)risposta.StatusCode}", Attesa = InvioFirebase.Attesa(risposta) };
            }

            try
            {
                return await risposta.Content.ReadFromJsonAsync<T>(Opzioni, annulla) ?? throw new JsonException();
            }
            catch (JsonException e)
            {
                throw new ServizioNonDisponibile(e) { Motivo = $"{passo}_risposta" };
            }
        }
    }

    private static readonly JsonSerializerOptions Opzioni = new(JsonSerializerDefaults.Web) { RespectNullableAnnotations = true, RespectRequiredConstructorParameters = true };

    private sealed record TokenScambiato([property: JsonPropertyName("access_token")] string AccessToken);

    private sealed record TokenRilasciato(string AccessToken, DateTimeOffset ExpireTime);
}
