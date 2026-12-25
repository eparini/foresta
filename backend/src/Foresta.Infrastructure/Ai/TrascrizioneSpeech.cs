using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text;
using System.Text.Json;
using Foresta.Application;
using Foresta.Domain;

namespace Foresta.Infrastructure.Ai;

/// <summary>Trascrizione rapida di Azure Speech, API 2025-10-15: una sola richiesta, la risposta arriva a lavoro finito.</summary>
/// <param name="prezzoOra">Milionesimi di euro per ora di audio.</param>
public sealed class TrascrizioneSpeech(ClientAzure client, long prezzoOra) : ITrascrizione
{
    // Le parolacce restano: è un archivio, non un sottotitolo.
    private const string Definizione = """{"locales":["it-IT"],"profanityFilterMode":"None"}""";

    public long Stima(TimeSpan durata) => (long)Math.Ceiling(durata.TotalHours * prezzoOra);

    public async Task<Trascrizione> Trascrivi(string mime, ReadOnlyMemory<byte> audio, CancellationToken annulla)
    {
        var dati = new ReadOnlyMemoryContent(audio);
        dati.Headers.ContentType = new MediaTypeHeaderValue(mime);
        using var corpo = new MultipartFormDataContent
        {
            { dati, "audio", "audio" },
            { new StringContent(Definizione, Encoding.UTF8, "application/json"), "definition" },
        };
        using var risposta = await client.Invia(
            HttpMethod.Post, new Uri("speechtotext/transcriptions:transcribe?api-version=2025-10-15", UriKind.Relative), corpo, annulla);

        // M4A non è tra i formati elencati: si prova, e se viene rifiutato la colpa è del file.
        if (risposta.StatusCode is HttpStatusCode.BadRequest or HttpStatusCode.UnsupportedMediaType or HttpStatusCode.UnprocessableEntity)
        {
            throw new FileNonLeggibile(ErroreElaborazione.FileIlleggibile) { ForsePagato = true };
        }

        if (!risposta.IsSuccessStatusCode)
        {
            throw ClientAzure.Errore(risposta);
        }

        try
        {
            var letta = await risposta.Content.ReadFromJsonAsync<Risultato>(annulla) ?? throw new JsonException();
            var durata = TimeSpan.FromMilliseconds(letta.DurationMilliseconds);
            return new Trascrizione(
                [.. (letta.Phrases ?? []).Select(f => new BranoAudio(TimeSpan.FromMilliseconds(f.OffsetMilliseconds), f.Text))], durata, Stima(durata));
        }
        catch (JsonException)
        {
            throw new ServizioNonDisponibile { Motivo = "risposta_illeggibile", ForsePagato = true };
        }
    }

    private sealed record Risultato(long DurationMilliseconds, IReadOnlyList<Frase>? Phrases);

    private sealed record Frase(long OffsetMilliseconds, string Text);
}
