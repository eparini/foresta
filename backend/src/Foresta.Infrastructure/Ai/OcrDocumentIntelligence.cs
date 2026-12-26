using System.Globalization;
using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using Foresta.Application;
using Foresta.Domain;

namespace Foresta.Infrastructure.Ai;

/// <summary>
/// Document Intelligence, modello `prebuilt-read`, API 2024-11-30. Si invia il file, poi si chiede il
/// risultato finché non è pronto. Da quando il file è accettato la spesa si considera fatta.
/// </summary>
/// <param name="prezzoMillePagine">Milionesimi di euro per mille pagine.</param>
public sealed class OcrDocumentIntelligence(ClientAzure client, IConversioneImmagini conversione, long prezzoMillePagine) : IRiconoscimentoTesto
{
    private const string Webp = "image/webp";

    private static readonly string[] FileRifiutato = ["InvalidContent", "InvalidContentLength", "UnsupportedContent"];

    /// <summary>La documentazione chiede almeno 2 secondi tra due letture, se il servizio non dice altro.</summary>
    private static readonly TimeSpan AttesaPredefinita = TimeSpan.FromSeconds(2);

    private static readonly TimeSpan AttesaMinima = TimeSpan.FromSeconds(1);

    /// <summary>[A] Un valore assurdo non deve far scadere il tempo dell'elaborazione con il file già pagato.</summary>
    private static readonly TimeSpan AttesaMassima = TimeSpan.FromSeconds(30);

    /// <summary>[A] La cancellazione non deve far aspettare il documento.</summary>
    private static readonly TimeSpan TempoCancellazione = TimeSpan.FromSeconds(5);

    internal TimeProvider Orologio { get; init; } = TimeProvider.System;

    public long Stima(int pagine) => ((pagine * prezzoMillePagine) + 999) / 1000;

    public async Task<TestoRiconosciuto> Riconosci(string mime, Stream file, IReadOnlyList<int>? pagine, CancellationToken annulla)
    {
        // WebP non è tra i formati letti; HEIC sì, con il nome generico di HEIF.
        using var corpo = mime == Webp
            ? await ClientAzure.Corpo("image/jpeg", new MemoryStream(await conversione.InJpeg(mime, file, annulla)), annulla)
            : await ClientAzure.Corpo(mime == "image/heic" ? "image/heif" : mime, file, annulla);
        var scelta = pagine is null ? "" : "&pages=" + string.Join(',', pagine.Select(p => p.ToString(CultureInfo.InvariantCulture)));
        var risorsa = new Uri("documentintelligence/documentModels/prebuilt-read:analyze?api-version=2024-11-30" + scelta, UriKind.Relative);
        using var accettata = await client.Invia(HttpMethod.Post, risorsa, corpo, annulla);
        if (accettata.StatusCode == HttpStatusCode.BadRequest)
        {
            return Rifiutato(await ClientAzure.Codici(accettata, annulla), pagine) ?? throw ClientAzure.Errore(accettata);
        }

        if (accettata.StatusCode != HttpStatusCode.Accepted || !accettata.Headers.TryGetValues("Operation-Location", out var operazione))
        {
            throw ClientAzure.Errore(accettata);
        }

        var analisi = new Uri(operazione.First());
        Operazione esito;
        try
        {
            esito = await Attendi(analisi, ClientAzure.Attesa(accettata), annulla);
        }
        finally
        {
            await Cancella(analisi);
        }

        if (esito is { Status: "succeeded", AnalyzeResult.Pages: { } lette })
        {
            return new TestoRiconosciuto(
                [.. lette.Select(p => new PaginaTesto(p.PageNumber, string.Join('\n', (p.Lines ?? []).Select(r => r.Content)), OrigineTesto.Ocr))],
                Stima(lette.Count));
        }

        return Rifiutato([.. esito.Error?.Codici() ?? []], pagine) ?? throw new ServizioNonDisponibile { Motivo = "analisi_non_riuscita", ForsePagato = true };
    }

    /// <summary>Un'immagine troppo piccola o troppo grande per l'OCR non ha testo, ma si può ancora descrivere.</summary>
    private static TestoRiconosciuto? Rifiutato(IReadOnlyList<string> codici, IReadOnlyList<int>? pagine) =>
        codici.Intersect(FileRifiutato).Any() || (codici.Contains("InvalidContentDimensions") && pagine is not null)
            ? throw new FileNonLeggibile(ErroreElaborazione.FileIlleggibile) { ForsePagato = true }
            : codici.Contains("InvalidContentDimensions") ? new TestoRiconosciuto([new PaginaTesto(1, "", OrigineTesto.Ocr)], 0) : null;

    /// <summary>
    /// Il file è già pagato: un rifiuto temporaneo non fa ricominciare, si richiede il risultato fino al
    /// limite di tempo dell'elaborazione.
    /// </summary>
    private async Task<Operazione> Attendi(Uri operazione, TimeSpan? attesa, CancellationToken annulla)
    {
        while (true)
        {
            var fra = attesa ?? AttesaPredefinita;
            await Task.Delay(fra < AttesaMinima ? AttesaMinima : fra > AttesaMassima ? AttesaMassima : fra, Orologio, annulla);
            attesa = null;
            try
            {
                using var risposta = await client.Invia(HttpMethod.Get, operazione, null, annulla);
                attesa = ClientAzure.Attesa(risposta);
                if (risposta.IsSuccessStatusCode)
                {
                    if (await risposta.Content.ReadFromJsonAsync<Operazione>(annulla) is { Status: not ("notStarted" or "running") } finita)
                    {
                        return finita;
                    }
                }
                else if (risposta.StatusCode != HttpStatusCode.TooManyRequests && (int)risposta.StatusCode < 500)
                {
                    throw new ServizioNonDisponibile { Motivo = ClientAzure.Errore(risposta).Motivo, ForsePagato = true };
                }
            }
            catch (ServizioNonDisponibile e) when (e.Motivo is "connessione" or "tempo_scaduto" or "identita")
            {
                // Si riprova al prossimo giro.
            }
            catch (JsonException)
            {
                throw new ServizioNonDisponibile { Motivo = "risposta_illeggibile", ForsePagato = true };
            }
        }
    }

    /// <summary>
    /// Toglie subito dal servizio il file e il testo letto, che altrimenti ci restano 24 ore (SPEC 11). Se non riesce
    /// il documento prosegue: li elimina il servizio alla scadenza. Vale anche a elaborazione annullata.
    /// </summary>
    private async Task Cancella(Uri analisi)
    {
        using var limite = new CancellationTokenSource(TempoCancellazione);
        try
        {
            using var risposta = await client.Invia(HttpMethod.Delete, analisi, null, limite.Token);
        }
        catch (Exception e) when (e is ServizioNonDisponibile or OperationCanceledException or InvalidOperationException)
        {
            // Vedi sopra.
        }
    }

    // Solo ciò che serve: la risposta contiene anche posizione e certezza di ogni parola.
    private sealed record Operazione(string Status, Risultato? AnalyzeResult, DettaglioErrore? Error);

    private sealed record Risultato(IReadOnlyList<Pagina>? Pages);

    private sealed record Pagina(int PageNumber, IReadOnlyList<Riga>? Lines);

    private sealed record Riga(string Content);
}
