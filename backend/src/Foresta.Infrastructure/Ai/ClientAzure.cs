using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using Azure.Core;
using Foresta.Application;

namespace Foresta.Infrastructure.Ai;

/// <summary>Richieste a Document Intelligence e Speech con l'identità gestita. Il token va solo all'indirizzo configurato.</summary>
public sealed class ClientAzure(HttpClient http, Uri indirizzo, TokenCredential identita)
{
    private static readonly TokenRequestContext Ambito = new(["https://cognitiveservices.azure.com/.default"]);

    /// <summary>Non segue i rinvii e non scarta la risposta di errore: la giudica chi chiama.</summary>
    /// <exception cref="ServizioNonDisponibile">Rete, tempo o identità.</exception>
    internal async Task<HttpResponseMessage> Invia(HttpMethod metodo, Uri risorsa, HttpContent? corpo, CancellationToken annulla)
    {
        var completo = new Uri(indirizzo, risorsa);
        if (Uri.Compare(completo, indirizzo, UriComponents.SchemeAndServer, UriFormat.SafeUnescaped, StringComparison.OrdinalIgnoreCase) != 0)
        {
            throw new InvalidOperationException("Indirizzo inatteso");
        }

        try
        {
            using var richiesta = new HttpRequestMessage(metodo, completo) { Content = corpo };
            richiesta.Headers.Authorization = new AuthenticationHeaderValue("Bearer", (await identita.GetTokenAsync(Ambito, annulla)).Token);
            return await http.SendAsync(richiesta, annulla);
        }
        catch (Exception e) when (!annulla.IsCancellationRequested && ErroriServizio.DiRete(e) is { } tradotto)
        {
            throw tradotto;
        }
    }

    internal static TimeSpan? Attesa(HttpResponseMessage risposta) =>
        ErroriServizio.Attesa(nome => risposta.Headers.TryGetValues(nome, out var valori) ? valori.First() : null);

    internal static ServizioNonDisponibile Errore(HttpResponseMessage risposta) => ErroriServizio.DaStato((int)risposta.StatusCode, Attesa(risposta));

    internal static async Task<IReadOnlyList<string>> Codici(HttpResponseMessage risposta, CancellationToken annulla)
    {
        try
        {
            return [.. (await risposta.Content.ReadFromJsonAsync<CorpoErrore>(annulla))?.Error?.Codici() ?? []];
        }
        catch (JsonException)
        {
            return [];
        }
    }

    /// <summary>In memoria, per dichiararne la lunghezza: i flussi dell'archivio non la conoscono sempre.</summary>
    internal static async Task<ByteArrayContent> Corpo(string mime, Stream file, CancellationToken annulla)
    {
        using var dati = new MemoryStream();
        await file.CopyToAsync(dati, annulla);
        var corpo = new ByteArrayContent(dati.GetBuffer(), 0, (int)dati.Length);
        corpo.Headers.ContentType = new MediaTypeHeaderValue(mime);
        return corpo;
    }
}
