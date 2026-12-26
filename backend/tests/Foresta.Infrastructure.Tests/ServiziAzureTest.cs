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

    private static readonly Risposta Cancellata = new(204);

    private static CancellationToken Annulla => TestContext.Current.CancellationToken;

    private static OcrDocumentIntelligence Ocr(ServizioFinto servizio, OrologioSvelto? orologio = null) =>
        new(servizio.Client, new Conversione(), 1_367_300) { Orologio = orologio ?? new() };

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
        Assert.Equal([("GET", Analisi), ("GET", Analisi), ("DELETE", Analisi)], servizio.Ricevute.Skip(1).Select(r => (r.Metodo, r.Percorso)));
        Assert.All(servizio.Ricevute, r => Assert.Equal("Bearer token-inventato https://cognitiveservices.azure.com/.default", r.Autorizzazione));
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

    [Fact] // Né troppo in fretta, né così piano da far scadere il tempo con il file già pagato
    public async Task Tra_due_letture_si_aspetta_quanto_dice_il_servizio_entro_un_minimo_e_un_massimo()
    {
        static Risposta Corso(string? attesa, int stato = 200) =>
            new(stato, """{"status":"running"}""", Intestazioni: attesa is null ? [] : [("Retry-After", attesa)]);
        using var servizio = new ServizioFinto(
            Accettata, Corso("7"), Corso(null), Corso("-5"), Corso("31"), Corso("2147483647"), Corso("99999999999"), Corso("1" + new string('0', 60)),
            Corso(DateTimeOffset.MaxValue.ToString("R")), Corso("9", 429), Letta);
        var orologio = new OrologioSvelto();
        await Ocr(servizio, orologio).Riconosci(FormatoFile.Pdf, new MemoryStream(File), [2, 5], Annulla);
        Assert.Equal([1, 7, 2, 2, 30, 30, 30, 2, 30, 9], orologio.Attese.Select(a => a.TotalSeconds));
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

    [Theory] // SPEC 11: il servizio non conserva il documento, comunque sia andata
    [InlineData(200, "non è JSON")]
    [InlineData(200, """{"status":"failed","error":{"code":"InternalServerError"}}""")]
    [InlineData(404, "")]
    public async Task Anche_un_analisi_non_riuscita_si_cancella(int stato, string corpo)
    {
        using var servizio = new ServizioFinto(Accettata, new Risposta(stato, corpo), Cancellata);
        await Assert.ThrowsAsync<ServizioNonDisponibile>(() => Leggi(servizio));
        Assert.Equal(("DELETE", Analisi), (servizio.Ricevute[^1].Metodo, servizio.Ricevute[^1].Percorso));
    }

    [Theory] // Il testo è già letto e pagato
    [InlineData(403)]
    [InlineData(404)]
    [InlineData(500)]
    public async Task Una_cancellazione_non_riuscita_non_ferma_il_documento(int stato)
    {
        using var servizio = new ServizioFinto(Accettata, Letta, new Risposta(stato));
        Assert.Equal(2, (await Leggi(servizio)).Pagine.Count);
        Assert.Single(servizio.Ricevute, r => r.Metodo == "DELETE");
    }

    [Fact] // F-CAT-01: allo scadere del tempo l'identità può fallire con un errore suo, che non è un annullamento
    public async Task Un_identita_che_fallisce_alla_scadenza_non_perde_il_testo_ne_nasconde_l_errore()
    {
        await Task.WhenAll(ConTesto(), ConErrore());

        static async Task ConTesto()
        {
            using var servizio = new ServizioFinto(Accettata, Letta);
            var identita = new IdentitaCheScade(buone: 2);
            Assert.Equal(2, (await Con(servizio, identita)).Pagine.Count);
            Assert.True(identita.Scaduta);
        }

        static async Task ConErrore()
        {
            using var servizio = new ServizioFinto(Accettata, new Risposta(200, "non è JSON"));
            var identita = new IdentitaCheScade(buone: 2);
            var errore = await Assert.ThrowsAsync<ServizioNonDisponibile>(() => Con(servizio, identita));
            Assert.Equal(("risposta_illeggibile", true, true), (errore.Motivo, errore.ForsePagato, identita.Scaduta));
        }

        static Task<TestoRiconosciuto> Con(ServizioFinto servizio, TokenCredential identita) =>
            new OcrDocumentIntelligence(new ClientAzure(servizio.Http, ServizioFinto.Indirizzo, identita), new Conversione(), 1) { Orologio = new OrologioSvelto() }
                .Riconosci(FormatoFile.Pdf, new MemoryStream(File), [2, 5], Annulla);
    }

    [Fact] // L'annullamento dell'elaborazione non deve annullare anche la cancellazione
    public async Task A_elaborazione_annullata_si_cancella_lo_stesso()
    {
        using var servizio = new ServizioFinto(Accettata, Cancellata);
        using var annullata = CancellationTokenSource.CreateLinkedTokenSource(Annulla);
        var ocr = new OcrDocumentIntelligence(servizio.Client, new Conversione(), 1) { Orologio = new AnnullaInAttesa(annullata) };
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => ocr.Riconosci(FormatoFile.Pdf, new MemoryStream(File), [2], annullata.Token));
        Assert.Equal(["POST", "DELETE"], servizio.Ricevute.Select(r => r.Metodo));
    }

    [Fact] // SPEC 14: file illeggibile
    public async Task Un_file_rifiutato_e_illeggibile_un_immagine_minuscola_solo_senza_testo()
    {
        static string Errore(string codice) => """{"error":{"code":"InvalidRequest","innererror":{"code":"CODICE"}}}""".Replace("CODICE", codice, StringComparison.Ordinal);
        using var servizio = new ServizioFinto(
            new(400, Errore("InvalidContent")),
            Accettata, new(200, """{"status":"failed","error":{"code":"InternalServerError","details":[{"code":"InvalidContent"}]}}"""), Cancellata,
            new(400, Errore("InvalidContentDimensions")),
            new(400, Errore("InvalidContentDimensions")));
        var rifiutato = await Assert.ThrowsAsync<FileNonLeggibile>(() => Leggi(servizio));
        Assert.Equal((ErroreElaborazione.FileIlleggibile, true), (rifiutato.Errore, rifiutato.ForsePagato));
        await Assert.ThrowsAsync<FileNonLeggibile>(() => Leggi(servizio));
        await Assert.ThrowsAsync<FileNonLeggibile>(() => Leggi(servizio));
        var immagine = await Leggi(servizio, "image/png");
        Assert.Equal((0, ""), (immagine.Costo, Assert.Single(immagine.Pagine).Testo));
    }

    [Fact] // Se il server finto si fermasse, chi aspetta l'OCR riproverebbe senza fine e con lui tutte le prove
    public async Task Il_server_finto_risponde_ancora_dopo_una_richiesta_abbandonata()
    {
        using var servizio = new ServizioFinto(new Risposta(200, new string('x', 100_000), TimeSpan.FromMilliseconds(300)), Letta);
        using var fretta = new CancellationTokenSource(100);
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => servizio.Http.GetAsync(ServizioFinto.Indirizzo, fretta.Token));

        // Il tempo di accorgersi che non c'è più nessuno.
        await Task.Delay(500, Annulla);
        using var limite = CancellationTokenSource.CreateLinkedTokenSource(Annulla);
        limite.CancelAfter(TimeSpan.FromSeconds(20));
        using var risposta = await servizio.Http.GetAsync(ServizioFinto.Indirizzo, limite.Token);
        Assert.Equal(200, (int)risposta.StatusCode);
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
        var letta = await speech.Trascrivi("audio/ogg", File, Annulla);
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
        using var servizio = new ServizioFinto(new(429, Intestazioni: ("Retry-After", "4")), new(400), new(415), new(422), new(200, "[]"));
        var speech = new TrascrizioneSpeech(servizio.Client, 1);
        Assert.Equal(TimeSpan.FromSeconds(4), (await Assert.ThrowsAsync<ServizioNonDisponibile>(Trascrivi)).Attesa);

        // Rifiutato dal servizio: è colpa del file, ma non si sa se si paga.
        for (var i = 0; i < 3; i++)
        {
            Assert.True((await Assert.ThrowsAsync<FileNonLeggibile>(Trascrivi)).ForsePagato);
        }

        Assert.True((await Assert.ThrowsAsync<ServizioNonDisponibile>(Trascrivi)).ForsePagato);

        Task<Trascrizione> Trascrivi() => speech.Trascrivi("audio/mp4", File, Annulla);
    }

    [Fact]
    public void L_attesa_si_legge_in_ogni_forma()
    {
        Assert.Equal(TimeSpan.FromMilliseconds(1500), ErroriServizio.Attesa(n => n == "retry-after-ms" ? "1500" : "9"));
        Assert.InRange(ErroriServizio.Attesa(n => n == "Retry-After" ? DateTimeOffset.UtcNow.AddMinutes(5).ToString("R") : null)!.Value, TimeSpan.FromMinutes(4), TimeSpan.FromMinutes(5));
        Assert.All(["-3", "Wed, 01 Jan 2020 00:00:00 GMT", "presto", null], v => Assert.Null(ErroriServizio.Attesa(_ => v)));
    }

    [Fact] // SPEC 11: nessuna richiesta è partita
    public async Task Un_webp_che_non_si_converte_non_costa()
    {
        using var servizio = new ServizioFinto();
        var ocr = new OcrDocumentIntelligence(servizio.Client, new Conversione { Rotta = true }, 1);
        Assert.False((await Assert.ThrowsAsync<FileNonLeggibile>(() => ocr.Riconosci("image/webp", new MemoryStream(File), null, Annulla))).ForsePagato);
        Assert.Empty(servizio.Ricevute);
    }

    private sealed class Conversione : IConversioneImmagini
    {
        public bool Rotta { get; init; }

        public Task<byte[]> InJpeg(string mime, Stream file, CancellationToken annulla) =>
            Rotta ? throw new FileNonLeggibile(ErroreElaborazione.FileIlleggibile) : Task.FromResult<byte[]>([9, 9]);
    }

    /// <summary>Non aspetta mai davvero: annota quanto avrebbe aspettato.</summary>
    private sealed class OrologioSvelto : TimeProvider
    {
        public List<TimeSpan> Attese { get; } = [];

        public override ITimer CreateTimer(TimerCallback callback, object? state, TimeSpan dueTime, TimeSpan period)
        {
            Attese.Add(dueTime);
            return System.CreateTimer(callback, state, TimeSpan.Zero, period);
        }
    }

    /// <summary>L'elaborazione si annulla mentre si aspetta il risultato.</summary>
    private sealed class AnnullaInAttesa(CancellationTokenSource annullata) : TimeProvider
    {
        public override ITimer CreateTimer(TimerCallback callback, object? state, TimeSpan dueTime, TimeSpan period)
        {
            annullata.Cancel();
            return System.CreateTimer(callback, state, Timeout.InfiniteTimeSpan, period);
        }
    }

    /// <summary>Dopo le prime `buone` richieste aspetta fino alla scadenza, e fallisce con il proprio errore.</summary>
    private sealed class IdentitaCheScade(int buone) : TokenCredential
    {
        private int richieste;

        public bool Scaduta { get; private set; }

        public override AccessToken GetToken(TokenRequestContext requestContext, CancellationToken cancellationToken) => throw new NotSupportedException();

        public override async ValueTask<AccessToken> GetTokenAsync(TokenRequestContext requestContext, CancellationToken cancellationToken)
        {
            if (++richieste > buone)
            {
                await Task.Delay(Timeout.Infinite, cancellationToken).ContinueWith(_ => { }, TaskScheduler.Default);
                Scaduta = true;
                throw new AuthenticationFailedException("scaduta");
            }

            return new AccessToken("token-inventato", DateTimeOffset.MaxValue);
        }
    }

    private sealed class SenzaIdentita : TokenCredential
    {
        public override AccessToken GetToken(TokenRequestContext requestContext, CancellationToken cancellationToken) => throw new CredentialUnavailableException("assente");

        public override ValueTask<AccessToken> GetTokenAsync(TokenRequestContext requestContext, CancellationToken cancellationToken) => throw new CredentialUnavailableException("assente");
    }
}
