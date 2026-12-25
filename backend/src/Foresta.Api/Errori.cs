using System.Diagnostics;
using System.Globalization;
using System.Text.Json;
using Foresta.Application;
using Foresta.Domain;
using Microsoft.AspNetCore.Diagnostics;
using Microsoft.AspNetCore.Mvc;
using Microsoft.AspNetCore.WebUtilities;

namespace Foresta.Api;

/// <summary>Traduce le eccezioni nei Problem Details del contratto.</summary>
internal sealed class Errori(ILogger<Errori> log, TimeProvider orologio) : IExceptionHandler
{
    public async ValueTask<bool> TryHandleAsync(HttpContext contesto, Exception eccezione, CancellationToken annulla)
    {
        if (eccezione is OperationCanceledException && contesto.RequestAborted.IsCancellationRequested)
        {
            return true;
        }

        var codice = eccezione switch
        {
            RegolaViolata regola => regola.Codice,
            DatiNonValidi => "dati_non_validi",
            FileGiaPresente => "file_gia_presente",
            TettoSuperato => "tetto_ai_raggiunto",
            ConflittoScrittura => "scritture_in_corso",
            BadHttpRequestException { StatusCode: StatusCodes.Status413PayloadTooLarge } => "file_troppo_grande",
            BadHttpRequestException => "dati_non_validi",
            _ => "errore_interno",
        };
        if (eccezione is TettoSuperato tetto)
        {
            contesto.Response.Headers.RetryAfter =
                Math.Max(1, (int)Math.Ceiling((tetto.Riprende - orologio.GetUtcNow()).TotalSeconds)).ToString(CultureInfo.InvariantCulture);
        }

        if (codice == "scritture_in_corso")
        {
            // Nulla è cambiato: la stessa richiesta, ripetuta, va a buon fine appena passa la ressa.
            contesto.Response.Headers.RetryAfter = "1";
        }

        if (codice == "errore_interno")
        {
            // Il messaggio può contenere dati della famiglia: nei log vanno solo tipo e posizione.
            log.LogError("Errore interno {Tipo} {Traccia}\n{Posizione}", eccezione.GetType().Name, Traccia(contesto), eccezione.StackTrace);
        }

        await Scrivi(contesto, codice, (eccezione as DatiNonValidi)?.Errori, contenutoEsistenteId: (eccezione as FileGiaPresente)?.ContenutoId);
        return true;
    }

    /// <summary>
    /// Scrive sempre JSON, qualunque sia `Accept`: chi chiede un'immagine deve comunque sapere
    /// perché non la riceve.
    /// </summary>
    public static Task Scrivi(
        HttpContext contesto, string codice, IReadOnlyDictionary<string, string[]>? errori = null, int? stato = null, string? contenutoEsistenteId = null)
    {
        contesto.Response.StatusCode = stato ?? StatoDi(codice);
        var problema = new ProblemDetails
        {
            Status = contesto.Response.StatusCode,
            Title = ReasonPhrases.GetReasonPhrase(contesto.Response.StatusCode),
            Extensions = { ["codice"] = codice, ["traccia"] = Traccia(contesto) },
        };
        if (errori is not null)
        {
            problema.Extensions["errori"] = errori;
        }

        if (contenutoEsistenteId is not null)
        {
            problema.Extensions["contenutoEsistenteId"] = contenutoEsistenteId;
        }

        return contesto.Response.WriteAsJsonAsync(problema, (JsonSerializerOptions?)null, "application/problem+json");
    }

    /// <summary>Errori prodotti dal framework, senza corpo.</summary>
    public static Task Completa(StatusCodeContext contesto)
    {
        var stato = contesto.HttpContext.Response.StatusCode;
        return Scrivi(contesto.HttpContext, stato switch
        {
            401 => "sessione_non_valida",
            404 => "non_trovato",
            >= 500 => "errore_interno",
            _ => "dati_non_validi",
        }, stato: stato);
    }

    private static string Traccia(HttpContext contesto) => Activity.Current?.TraceId.ToString() ?? contesto.TraceIdentifier;

    private static int StatoDi(string codice) => codice switch
    {
        "dati_non_validi" => 400,
        "token_google_non_valido" or "email_non_verificata" or "sessione_non_valida" or "famiglia_eliminata" => 401,
        "solo_amministratore" or "creazione_non_abilitata" => 403,
        "non_trovato" => 404,
        "invito_non_valido" => 410,
        "versione_superata" => 412,
        "file_troppo_grande" => 413,
        "versione_mancante" => 428,
        "troppe_richieste" or "tetto_ai_raggiunto" => 429,
        "errore_interno" => 500,
        "chat_non_disponibile" or "scritture_in_corso" => 503,
        _ => 409,
    };
}
