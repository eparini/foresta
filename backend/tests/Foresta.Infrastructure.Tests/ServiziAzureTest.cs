using Azure.Core;
using Azure.Identity;
using Foresta.Application;
using Foresta.Domain;
using Foresta.Infrastructure.Ai;

namespace Foresta.Infrastructure.Tests;

/// <summary>Document Intelligence e Speech contro un server finto. Testi inventati.</summary>
public sealed class ServiziAzureTest
{
    private const string Analisi = "/documentintelligence/documentModels/prebuilt-read/analyzeResults/prova?api-version=2024-11-30";

    private static readonly byte[] File = [1, 2, 3];

    private static readonly Risposta Accettata = new(202, Intestazioni: [("Operation-Location", new Uri(ServizioFinto.Indirizzo, Analisi).ToString()), ("Retry-After", "0")]);

    private static readonly Risposta InCorso = new(200, """{"status":"running"}""", Intestazioni: ("Retry-After", "0"));

    private static readonly Risposta Letta = new(200, """
        {"status":"succeeded","analyzeResult":{"content":"x","pages":[
          {"pageNumber":2,"words":[{"content":"Bolletta","polygon":[0,1],"confidence":0.9}],"lines":[{"content":"Bolletta inventata"},{"content":"Totale 84,30 €"}]},
          {"pageNumber":5}]}}
        """);

    private static CancellationToken Annulla => TestContext.Current.CancellationToken;

    private static OcrDocumentIntelligence Ocr(ServizioFinto servizio) =>
        new(servizio.Client, new Conversione(), 1_367_300) { AttesaPredefinita = TimeSpan.FromMilliseconds(1), AttesaMinima = TimeSpan.FromMilliseconds(1) };

    private static Task<TestoRiconosciuto> Leggi(ServizioFinto servizio, string mime = FormatoFile.Pdf, int[]? pagine = null) =>
        Ocr(servizio).Riconosci(mime, new MemoryStream(File), mime == FormatoFile.Pdf ? pagine ?? [2, 5, 7] : null, Annulla);

    [Fact] // F-CAT-01, SPEC 8.2, 11
    public async Task L_ocr_legge_le_pagine_chieste_e_costa_quelle_lette()
    {
        using var servizio = new ServizioFinto(Accettata, InCorso, Letta);
        var letto = await Leggi(servizio);
        Assert.Equal([new PaginaTesto(2, "Bolletta inventata\nTotale 84,30 €", OrigineTesto.Ocr), new PaginaTesto(5, "", OrigineTesto.Ocr)], letto.Pagine);
        Assert.Equal((2_735, 4_102), (letto.Costo, Ocr(servizio).Stima(3)));

        var invio = servizio.Ricevute[0];
        Assert.Equal(("POST", "/documentintelligence/documentModels/prebuilt-read:analyze?api-version=2024-11-30&pages=2,5,7", "application/pdf"), (invio.Metodo, invio.Percorso, invio.Tipo));
        Assert.Equal(File, invio.Corpo);
        Assert.Equal([("GET", Analisi), ("GET", Analisi)], servizio.Ricevute.Skip(1).Select(r => (r.Metodo, r.Percorso)));
        Assert.All(servizio.Ricevute, r => Assert.Equal("Bearer token-inventato https://cognitiveservices.azure.com/.default", r.Autorizzazione));
    }

    [Theory] // F-ACQ-02
    [InlineData("image/webp", "image/jpeg", new byte[] { 9, 9 })]
    [InlineData("image/heic", "image/heif", new byte[] { 1, 2, 3 })]
    [InlineData("image/png", "image/png", new byte[] { 1, 2, 3 })]
    public async Task Le_immagini_arrivano_in_un_formato_che_il_servizio_legge(string mime, string inviato, byte[] corpo)
    {
        using var servizio = new ServizioFinto(Accettata, Letta);
        await Leggi(servizio, mime);
        Assert.Equal(inviato, servizio.Ricevute[0].Tipo);
        Assert.Equal(corpo, servizio.Ricevute[0].Corpo);
        Assert.DoesNotContain("pages", servizio.Ricevute[0].Percorso);
    }

    [Theory] // SPEC 11: ciò che è stato rifiutato subito non si paga
    [InlineData(429, "7", 7, false)]
    [InlineData(429, null, null, false)]
    [InlineData(503, "3", 3, false)]
    [InlineData(401, null, null, false)]
    [InlineData(403, null, null, false)]
    [InlineData(500, null, null, true)]
    [InlineData(400, null, null, true)]
    [InlineData(302, null, null, true)]
    public async Task Un_rifiuto_dice_quanto_aspettare_e_se_puo_essere_costato(int stato, string? attesa, int? secondi, bool pagato)
    {
        using var servizio = new ServizioFinto(new Risposta(stato, """{"error":{"code":"Altro","message":"testo del documento"}}""", Intestazioni: attesa is null ? [] : [("Retry-After", attesa)]));
        var errore = await Assert.ThrowsAsync<ServizioNonDisponibile>(() => Leggi(servizio));
        Assert.Equal(($"http_{stato}", secondi, pagato), (errore.Motivo, (int?)errore.Attesa?.TotalSeconds, errore.ForsePagato));
        Assert.DoesNotContain("documento", errore.ToString());
        Assert.Single(servizio.Ricevute);
    }

    [Fact] // Il file è già pagato: non si invia di nuovo
    public async Task Un_guasto_mentre_si_aspetta_l_ocr_non_lo_ripaga()
    {
        using var servizio = new ServizioFinto(Accettata, new(429, Intestazioni: ("Retry-After", "0")), new(500), new(503), Letta);
        Assert.Equal(2, (await Leggi(servizio)).Pagine.Count);
        Assert.Equal(1, servizio.Ricevute.Count(r => r.Metodo == "POST"));
    }

    [Theory]
    [InlineData(404, "")]
    [InlineData(200, "non è JSON")]
    [InlineData(200, """{"status":"canceled"}""")]
    [InlineData(200, """{"status":"failed","error":{"code":"InternalServerError"}}""")]
    public async Task Un_analisi_persa_puo_essere_costata(int stato, string corpo)
    {
        using var servizio = new ServizioFinto(Accettata, new Risposta(stato, corpo));
        Assert.True((await Assert.ThrowsAsync<ServizioNonDisponibile>(() => Leggi(servizio))).ForsePagato);
    }

    [Fact] // SPEC 14: file illeggibile
    public async Task Un_file_rifiutato_e_illeggibile_un_immagine_minuscola_solo_senza_testo()
    {
        static string Errore(string codice) => """{"error":{"code":"InvalidRequest","innererror":{"code":"CODICE"}}}""".Replace("CODICE", codice, StringComparison.Ordinal);
        using var servizio = new ServizioFinto(
            new(400, Errore("InvalidContent")),
            Accettata, new(200, """{"status":"failed","error":{"code":"InternalServerError","details":[{"code":"InvalidContent"}]}}"""),
            new(400, Errore("InvalidContentDimensions")),
            new(400, Errore("InvalidContentDimensions")));
        Assert.Equal(ErroreElaborazione.FileIlleggibile, (await Assert.ThrowsAsync<FileNonLeggibile>(() => Leggi(servizio))).Errore);
        await Assert.ThrowsAsync<FileNonLeggibile>(() => Leggi(servizio));
        await Assert.ThrowsAsync<FileNonLeggibile>(() => Leggi(servizio));
        var immagine = await Leggi(servizio, "image/png");
        Assert.Equal((0, ""), (immagine.Costo, Assert.Single(immagine.Pagine).Testo));
    }

    [Fact] // Il token dell'identità non deve uscire da Azure
    public async Task Il_token_va_solo_al_servizio_configurato()
    {
        using var servizio = new ServizioFinto(new Risposta(202, Intestazioni: ("Operation-Location", "https://altrove.example/risultato")));
        await Assert.ThrowsAsync<InvalidOperationException>(() => Leggi(servizio));
        Assert.Single(servizio.Ricevute);
    }

    [Fact]
    public async Task Rete_tempo_e_identita_sono_guasti_temporanei()
    {
        using var lento = new ServizioFinto(new Risposta(202, Prima: TimeSpan.FromSeconds(30)));
        lento.Http.Timeout = TimeSpan.FromMilliseconds(200);
        var scaduto = await Assert.ThrowsAsync<ServizioNonDisponibile>(() => Leggi(lento));
        Assert.Equal(("tempo_scaduto", true), (scaduto.Motivo, scaduto.ForsePagato));

        using var http = new HttpClient(new SocketsHttpHandler { ConnectCallback = (_, _) => throw new HttpRequestException(HttpRequestError.ConnectionError) });
        var ocr = new OcrDocumentIntelligence(new ClientAzure(http, ServizioFinto.Indirizzo, new IdentitaFinta()), new Conversione(), 1);
        var irraggiungibile = await Assert.ThrowsAsync<ServizioNonDisponibile>(() => ocr.Riconosci("image/png", new MemoryStream(File), null, Annulla));
        Assert.Equal(("connessione", false), (irraggiungibile.Motivo, irraggiungibile.ForsePagato));

        using var servizio = new ServizioFinto();
        ocr = new OcrDocumentIntelligence(new ClientAzure(servizio.Http, ServizioFinto.Indirizzo, new SenzaIdentita()), new Conversione(), 1);
        var anonimo = await Assert.ThrowsAsync<ServizioNonDisponibile>(() => ocr.Riconosci("image/png", new MemoryStream(File), null, Annulla));
        Assert.Equal(("identita", false, 0), (anonimo.Motivo, anonimo.ForsePagato, servizio.Ricevute.Count));

        // Chi si sta spegnendo non è un servizio guasto.
        using var fermo = new CancellationTokenSource();
        await fermo.CancelAsync();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => Ocr(servizio).Riconosci("image/png", new MemoryStream(File), null, fermo.Token));
    }

    [Fact] // SPEC 8.2
    public async Task La_trascrizione_ha_i_tempi_e_costa_la_durata_vera()
    {
        using var servizio = new ServizioFinto(new Risposta(200, """
            {"durationMilliseconds":1800000,"combinedPhrases":[{"text":"Compra il latte. Poi il pane."}],
             "phrases":[{"offsetMilliseconds":0,"durationMilliseconds":900,"text":"Compra il latte.","words":[]},{"offsetMilliseconds":61500,"text":"Poi il pane."}]}
            """));
        var speech = new TrascrizioneSpeech(servizio.Client, 328_200);
        var letta = await speech.Trascrivi("audio/ogg", new MemoryStream(File), Annulla);
        Assert.Equal([new BranoAudio(TimeSpan.Zero, "Compra il latte."), new BranoAudio(TimeSpan.FromMilliseconds(61_500), "Poi il pane.")], letta.Brani);
        Assert.Equal((TimeSpan.FromMinutes(30), 164_100, 328_200), (letta.Durata, letta.Costo, speech.Stima(TimeSpan.FromHours(1))));

        var invio = Assert.Single(servizio.Ricevute);
        Assert.Equal("/speechtotext/transcriptions:transcribe?api-version=2025-10-15", invio.Percorso);
        Assert.StartsWith("multipart/form-data", invio.Tipo);
        Assert.Contains("\"it-IT\"", invio.Testo);
        Assert.Matches("name=\"?audio", invio.Testo);
        Assert.Matches("name=\"?definition", invio.Testo);
    }

    [Fact]
    public async Task Gli_errori_della_trascrizione_si_distinguono()
    {
        using var servizio = new ServizioFinto(new(429, Intestazioni: ("Retry-After", "4")), new(415), new(200, "[]"));
        var speech = new TrascrizioneSpeech(servizio.Client, 1);
        Assert.Equal(TimeSpan.FromSeconds(4), (await Assert.ThrowsAsync<ServizioNonDisponibile>(Trascrivi)).Attesa);
        await Assert.ThrowsAsync<FileNonLeggibile>(Trascrivi);
        Assert.True((await Assert.ThrowsAsync<ServizioNonDisponibile>(Trascrivi)).ForsePagato);

        Task<Trascrizione> Trascrivi() => speech.Trascrivi("audio/mp4", new MemoryStream(File), Annulla);
    }

    [Fact]
    public void L_attesa_si_legge_in_ogni_forma()
    {
        Assert.Equal(TimeSpan.FromMilliseconds(1500), ErroriServizio.Attesa(n => n == "retry-after-ms" ? "1500" : "9"));
        Assert.InRange(ErroriServizio.Attesa(n => n == "Retry-After" ? DateTimeOffset.UtcNow.AddMinutes(5).ToString("R") : null)!.Value, TimeSpan.FromMinutes(4), TimeSpan.FromMinutes(5));
        Assert.All(["-3", "Wed, 01 Jan 2020 00:00:00 GMT", "presto", null], v => Assert.Null(ErroriServizio.Attesa(_ => v)));
    }

    private sealed class Conversione : IConversioneImmagini
    {
        public Task<byte[]> InJpeg(string mime, Stream file, CancellationToken annulla) => Task.FromResult<byte[]>([9, 9]);
    }

    private sealed class SenzaIdentita : TokenCredential
    {
        public override AccessToken GetToken(TokenRequestContext requestContext, CancellationToken cancellationToken) => throw new CredentialUnavailableException("assente");

        public override ValueTask<AccessToken> GetTokenAsync(TokenRequestContext requestContext, CancellationToken cancellationToken) => throw new CredentialUnavailableException("assente");
    }
}
