using System.Globalization;
using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using System.Text.Json.Serialization;
using Foresta.Application;
using Foresta.Infrastructure.Ai;
using Foresta.Infrastructure.Cosmos;

namespace Foresta.Infrastructure.Notifiche;

/// <summary>
/// Firebase Cloud Messaging, API HTTP v1. Messaggi di soli dati e senza testo: la notifica la scrive l'app (SPEC 10).
/// Si indirizza con `fid`: `token` è deprecato.
/// </summary>
internal sealed class InvioFirebase(HttpClient http, IdentitaGoogleCloud identita, string progetto) : IInvioNotifiche
{
    /// <summary>[A] Un telefono per volta: uno bloccato non deve fermare gli altri a lungo.</summary>
    private static readonly TimeSpan Scadenza = TimeSpan.FromSeconds(20);

    private static readonly JsonSerializerOptions Opzioni = new(JsonSerializerDefaults.Web) { DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull };

    private readonly Uri indirizzo = new($"https://fcm.googleapis.com/v1/projects/{progetto}/messages:send");

    public bool Attivo => true;

    public async Task<EsitoInvio> Invia(string fid, MessaggioNotifica messaggio, CancellationToken annulla)
    {
        using var tempo = CancellationTokenSource.CreateLinkedTokenSource(annulla);
        tempo.CancelAfter(Scadenza);
        try
        {
            var token = await identita.Token(tempo.Token);
            using var richiesta = new HttpRequestMessage(HttpMethod.Post, indirizzo)
            {
                Headers = { Authorization = new AuthenticationHeaderValue("Bearer", token) },
                Content = JsonContent.Create(
                    new
                    {
                        message = new
                        {
                            fid,
                            data = new
                            {
                                tipo = JsonSerializer.SerializeToElement(messaggio.Tipo, FormatoJson.Opzioni).GetString(),
                                notificaId = messaggio.NotificaId,
                                membroId = messaggio.MembroId,
                            },
                            android = new
                            {
                                priority = "high",
                                ttl = messaggio.Durata is { } durata ? string.Create(CultureInfo.InvariantCulture, $"{(long)durata.TotalSeconds}s") : null,
                            },
                        },
                    },
                    options: Opzioni),
            };
            using var risposta = await http.SendAsync(richiesta, tempo.Token);
            if (risposta.IsSuccessStatusCode)
            {
                return EsitoInvio.Inviato;
            }

            if (risposta.StatusCode == HttpStatusCode.Unauthorized)
            {
                identita.Dimentica(token);
            }

            // Un 404 può anche voler dire che il progetto è sbagliato: un telefono si dimentica solo con il suo codice.
            return await Codice(risposta, tempo.Token) switch
            {
                "UNREGISTERED" => EsitoInvio.NonRegistrato,
                "INVALID_ARGUMENT" => EsitoInvio.Rifiutato,
                var codice => throw new ServizioNonDisponibile { Motivo = $"fcm_{(int)risposta.StatusCode}{(codice is null ? "" : $"_{codice}")}", Attesa = Attesa(risposta) },
            };
        }
        catch (Exception e) when (!annulla.IsCancellationRequested && e is not ServizioNonDisponibile && ErroriServizio.DiRete(e) is { } guasto)
        {
            throw guasto;
        }
    }

    /// <summary>`errorCode` di FCM. Nullo se la risposta non è del formato atteso, o se il codice non è uno di quelli documentati.</summary>
    private static async Task<string?> Codice(HttpResponseMessage risposta, CancellationToken annulla)
    {
        try
        {
            var corpo = await risposta.Content.ReadFromJsonAsync<Corpo>(annulla);
            var codice = corpo?.Error?.Details?.FirstOrDefault(d => d.Tipo == "type.googleapis.com/google.firebase.fcm.v1.FcmError")?.ErrorCode;
            return codice is "UNREGISTERED" or "INVALID_ARGUMENT" or "SENDER_ID_MISMATCH" or "QUOTA_EXCEEDED" or "UNAVAILABLE" or "INTERNAL" or "THIRD_PARTY_AUTH_ERROR"
                ? codice : null;
        }
        catch (Exception e) when (e is JsonException or NotSupportedException)
        {
            return null;
        }
    }

    internal static TimeSpan? Attesa(HttpResponseMessage risposta) =>
        ErroriServizio.Attesa(nome => risposta.Headers.TryGetValues(nome, out var valori) ? valori.First() : null);

    private sealed record Corpo(Errore? Error);

    private sealed record Errore(IReadOnlyList<Dettaglio>? Details);

    private sealed record Dettaglio([property: JsonPropertyName("@type")] string? Tipo, string? ErrorCode);
}
