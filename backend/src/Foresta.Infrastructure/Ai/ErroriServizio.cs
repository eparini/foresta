using System.Globalization;
using Azure.Identity;
using Foresta.Application;

namespace Foresta.Infrastructure.Ai;

/// <summary>Corpo degli errori di tutti i servizi AI di Azure. Il messaggio non si legge: può citare il documento.</summary>
internal sealed record CorpoErrore(DettaglioErrore? Error);

internal sealed record DettaglioErrore(string? Code, DettaglioErrore? Innererror, IReadOnlyList<DettaglioErrore>? Details)
{
    public IEnumerable<string> Codici() =>
        [.. Code is null ? [] : new[] { Code }, .. Innererror?.Codici() ?? [], .. Details?.SelectMany(d => d.Codici()) ?? []];
}

internal static class ErroriServizio
{
    /// <summary>
    /// Rifiutate prima di lavorare, quindi gratuite: identità senza ruolo, risorsa o modello assente,
    /// troppe richieste. Per le altre la documentazione avverte che il lavoro può essere già stato pagato.
    /// </summary>
    private static readonly int[] Gratuiti = [401, 403, 404, 410, 429, 503];

    public static ServizioNonDisponibile DaStato(int stato, TimeSpan? attesa) =>
        new() { Motivo = $"http_{stato.ToString(CultureInfo.InvariantCulture)}", Attesa = attesa, ForsePagato = !Gratuiti.Contains(stato) };

    /// <summary>Nullo se non è un errore di rete, di tempo o di identità.</summary>
    public static ServizioNonDisponibile? DiRete(Exception errore) => errore switch
    {
        AuthenticationFailedException => new(errore) { Motivo = "identita" },
        HttpRequestException { HttpRequestError: HttpRequestError.NameResolutionError or HttpRequestError.ConnectionError or HttpRequestError.SecureConnectionError } =>
            new(errore) { Motivo = "connessione" },
        HttpRequestException or IOException => new(errore) { Motivo = "connessione", ForsePagato = true },
        OperationCanceledException => new(errore) { Motivo = "tempo_scaduto", ForsePagato = true },
        _ when errore.InnerException is { } interno => DiRete(interno),
        _ => null,
    };

    /// <summary>`Retry-After` in secondi o come data; Azure OpenAI manda anche i millisecondi, più precisi.</summary>
    public static TimeSpan? Attesa(Func<string, string?> intestazione)
    {
        if (Numero("retry-after-ms") is { } millisecondi)
        {
            return TimeSpan.FromMilliseconds(millisecondi);
        }

        if (Numero("Retry-After") is { } secondi)
        {
            return TimeSpan.FromSeconds(secondi);
        }

        return DateTimeOffset.TryParse(intestazione("Retry-After"), CultureInfo.InvariantCulture, DateTimeStyles.AssumeUniversal, out var quando)
            && quando - DateTimeOffset.UtcNow is { Ticks: > 0 } fra ? fra : null;

        // Un numero enorme resta un'attesa lunga: la accorcia chi aspetta.
        int? Numero(string nome) => decimal.TryParse(intestazione(nome), NumberStyles.None, CultureInfo.InvariantCulture, out var numero) ? (int)Math.Min(numero, int.MaxValue) : null;
    }
}
