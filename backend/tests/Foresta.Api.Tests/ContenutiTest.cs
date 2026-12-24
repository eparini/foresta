using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;
using Foresta.Application;
using Foresta.Domain;

namespace Foresta.Api.Tests;

public class ContenutiTest(Ambiente ambiente)
{
    private const string Contenuti = "/v1/contenuti";
    private const string Sconosciuto = "01JFRX0000000000000000000A";

    private static byte[] Pdf(string testo = "") => Encoding.ASCII.GetBytes($"%PDF-1.7 {testo} {Guid.NewGuid()}");

    private static object File(byte[] dati, string nome = "bolletta.pdf", string mime = "application/pdf", bool doppione = false, string origine = "file") => new
    {
        origine,
        file = new { nomeOriginale = nome, mime, @byte = dati.Length, sha256 = Convert.ToHexStringLower(SHA256.HashData(dati)), consentiDoppione = doppione },
    };

    private static object Nota(string testo, string[]? persone = null, string[]? aree = null) =>
        new { origine = "scritta", nota = new { testo, personeIds = persone, areeIds = aree } };

    private static string Id(JsonNode contenuto) => (string)contenuto["id"]!;

    private static IEnumerable<string> Ids(JsonObject pagina) => pagina["voci"]!.AsArray().Select(v => Id(v!));

    private async Task<JsonObject> Aggiungi(Persona chi, byte[] dati, string nome = "bolletta.pdf", string mime = "application/pdf")
    {
        var creato = await chi.Crea(Contenuti, File(dati, nome, mime));
        Assert.True(await ambiente.Carica(creato["caricamento"]!, dati));
        return await chi.Ok(HttpMethod.Post, $"{Contenuti}/{Id(creato["contenuto"]!)}/completa");
    }

    private static async Task<JsonObject> AggiungiNota(Persona chi, string testo, string[]? persone = null, string[]? aree = null) =>
        (await chi.Crea(Contenuti, Nota(testo, persone, aree)))["contenuto"]!.AsObject();

    /// <summary>Porta il contenuto dove lo lascerebbe il worker.</summary>
    private Task Cataloga(JsonObject famiglia, JsonNode contenuto, params DomandaVerifica[] domande) =>
        ambiente.Cambia((string)famiglia["id"]!, Id(contenuto), c => c.ConcludiElaborazione(domande, ambiente.Orologio.GetUtcNow()));

    [Fact] // SPEC 8.1, F-ACQ-08, F-CAT-06
    public async Task Un_file_si_carica_si_verifica_e_va_in_coda()
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        var dati = Pdf();
        var creato = await anna.Crea(Contenuti, File(dati, origine: "condivisione"));
        var contenuto = creato["contenuto"]!;
        var percorso = $"{Contenuti}/{Id(contenuto)}";
        Assert.Equal(("in_caricamento", "documento", "bolletta.pdf", "Anna"),
            ((string)contenuto["stato"]!, (string)contenuto["categoria"]!, (string)contenuto["titolo"]!, (string)contenuto["creatoDa"]!["nome"]!));
        Assert.Equal("PUT", (string)creato["caricamento"]!["metodo"]!);
        Assert.InRange((DateTimeOffset)creato["caricamento"]!["scadeIl"]! - ambiente.Orologio.GetUtcNow(), TimeSpan.FromMinutes(14), TimeSpan.FromMinutes(15));

        await anna.Rifiutata(HttpStatusCode.Conflict, "file_mancante", HttpMethod.Post, $"{percorso}/completa");
        await anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Get, $"{percorso}/file");
        await anna.Rifiutata(HttpStatusCode.Conflict, "stato_non_compatibile", HttpMethod.Post, $"{percorso}/riprova");
        await anna.Rifiutata(HttpStatusCode.Conflict, "stato_non_compatibile", HttpMethod.Patch, percorso, new { titolo = "X" }, etag: (string)contenuto["etag"]!);

        // Un file diverso, della stessa lunghezza o no, non passa. Si può inviare di nuovo.
        await ambiente.Carica(creato["caricamento"]!, [.. dati, 1]);
        await anna.Rifiutata(HttpStatusCode.Conflict, "file_non_corrispondente", HttpMethod.Post, $"{percorso}/completa");
        await ambiente.Carica(creato["caricamento"]!, [.. dati[..^1], (byte)(dati[^1] ^ 1)]);
        await anna.Rifiutata(HttpStatusCode.Conflict, "file_non_corrispondente", HttpMethod.Post, $"{percorso}/completa");
        Assert.Equal(0, ambiente.Coda.Volte(Id(contenuto)));

        var rinnovato = await anna.Ok(HttpMethod.Post, $"{percorso}/caricamento");
        Assert.True(await ambiente.Carica(rinnovato, dati));
        var completo = await anna.Ok(HttpMethod.Post, $"{percorso}/completa");
        Assert.Equal(("in_elaborazione", "in_coda"), ((string)completo["stato"]!, (string)completo["elaborazione"]!["passo"]!));
        Assert.Equal(1, ambiente.Coda.Volte(Id(contenuto)));
        Assert.True((bool)completo["file"]!["testoRicercabile"]!);
        await anna.Rifiutata(HttpStatusCode.Conflict, "stato_non_compatibile", HttpMethod.Post, $"{percorso}/caricamento");

        // L'URL vale ancora, ma non tocca più il file verificato.
        await ambiente.Carica(rinnovato, Pdf("sostituito"));
        Assert.Equal(completo.ToJsonString(), (await anna.Ok(HttpMethod.Post, $"{percorso}/completa")).ToJsonString());
        var lettura = await anna.Ok(HttpMethod.Get, $"{percorso}/file");
        Assert.InRange((DateTimeOffset)lettura["scadeIl"]! - ambiente.Orologio.GetUtcNow(), TimeSpan.FromMinutes(4), TimeSpan.FromMinutes(5));
        Assert.Equal(dati, await ambiente.Scarica(lettura));
        await anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Get, $"{percorso}/file?variante=anteprima");
        await anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Get, $"{percorso}/file?variante=x");
    }

    [Fact] // SPEC 11: un URL firmato apre solo quel file e solo per quello scopo
    public async Task Un_url_firmato_vale_per_un_solo_file_e_un_solo_uso()
    {
        Assert.SkipWhen(ambiente.Memoria is not null, "In memoria non ci sono firme: serve FORESTA_EMULATORI=1");
        var (anna, _) = await ambiente.EntraConFamiglia();
        var dati = Pdf();
        var primo = await anna.Crea(Contenuti, File(dati));
        var secondo = await anna.Crea(Contenuti, File(Pdf()));
        var url = (string)primo["caricamento"]!["url"]!;
        using var client = new HttpClient();
        var annulla = TestContext.Current.CancellationToken;

        var altrove = primo["caricamento"]!.DeepClone();
        altrove["url"] = url.Replace(Id(primo["contenuto"]!), Id(secondo["contenuto"]!));
        Assert.False(await ambiente.Carica(altrove, dati));
        Assert.True(await ambiente.Carica(primo["caricamento"]!, dati));
        Assert.Equal(HttpStatusCode.Forbidden, (await client.GetAsync(url, annulla)).StatusCode);
        Assert.False((await client.DeleteAsync(url, annulla)).IsSuccessStatusCode);

        await anna.Ok(HttpMethod.Post, $"{Contenuti}/{Id(primo["contenuto"]!)}/completa");
        var lettura = await anna.Ok(HttpMethod.Get, $"{Contenuti}/{Id(primo["contenuto"]!)}/file");
        var risposta = await client.GetAsync((string)lettura["url"]!, annulla);
        Assert.Equal(("application/pdf", "attachment"), (risposta.Content.Headers.ContentType?.MediaType, risposta.Content.Headers.ContentDisposition?.DispositionType));
        lettura["intestazioni"] = primo["caricamento"]!["intestazioni"]!.DeepClone();
        Assert.False(await ambiente.Carica(lettura, dati));
    }

    private async Task<string[]> FileDi(JsonObject famiglia, string id) =>
        [.. await ambiente.Archivio.Elenca($"{famiglia["id"]}/{id}/", TestContext.Current.CancellationToken)];

    [Fact] // SPEC 8.1
    public async Task Piu_completa_sovrapposte_riescono_tutte()
    {
        var (anna, famiglia) = await ambiente.EntraConFamiglia();
        var annulla = TestContext.Current.CancellationToken;
        foreach (var attesa in new[] { 0, 30, 60, 120 })
        {
            byte[] dati = [.. Pdf(), .. RandomNumberGenerator.GetBytes(20 * 1024 * 1024)];
            var creato = await anna.Crea(Contenuti, File(dati));
            var id = Id(creato["contenuto"]!);
            Assert.True(await ambiente.Carica(creato["caricamento"]!, dati));
            var esiti = await Task.WhenAll(Enumerable.Range(0, 6).Select(async i =>
            {
                await Task.Delay(i * attesa, annulla);
                return await anna.Ok(HttpMethod.Post, $"{Contenuti}/{id}/completa");
            }));
            Assert.Single(esiti.Select(e => e.ToJsonString()).Distinct());
            Assert.Equal(dati, await ambiente.Scarica(await anna.Ok(HttpMethod.Get, $"{Contenuti}/{id}/file")));
            Assert.Single(await FileDi(famiglia, id));
        }
    }

    [Theory] // SPEC 8.1
    [InlineData(false)]
    [InlineData(true)]
    public async Task Una_lettura_superata_da_un_altra_completa_restituisce_il_contenuto_accettato(bool riscritto)
    {
        await using var separato = new Ambiente();
        var (anna, famiglia) = await separato.EntraConFamiglia();
        byte[] dati = [.. Pdf(), .. RandomNumberGenerator.GetBytes(20 * 1024 * 1024)];
        var creato = await anna.Crea(Contenuti, File(dati));
        var percorso = $"{Contenuti}/{Id(creato["contenuto"]!)}";
        await separato.Carica(creato["caricamento"]!, dati);

        // La prima ha aperto il file; la seconda finisce e lo elimina, e magari l'app lo invia di nuovo.
        var (aperto, libera) = (new TaskCompletionSource(), new TaskCompletionSource());
        separato.Archivio.ProssimoEsame = () =>
        {
            aperto.SetResult();
            return libera.Task;
        };
        var lenta = anna.Ok(HttpMethod.Post, $"{percorso}/completa");
        await aperto.Task;
        var svelta = await anna.Ok(HttpMethod.Post, $"{percorso}/completa");
        if (riscritto)
        {
            await separato.Carica(creato["caricamento"]!, Pdf("altro"));
        }

        libera.SetResult();
        Assert.Equal(svelta.ToJsonString(), (await lenta).ToJsonString());
        Assert.Equal(dati, await separato.Scarica(await anna.Ok(HttpMethod.Get, $"{percorso}/file")));
        Assert.Single(await separato.Archivio.Elenca($"{famiglia["id"]}/", TestContext.Current.CancellationToken));
    }

    [Fact] // SPEC 7.1
    public async Task Una_copia_lenta_non_tocca_l_originale_gia_accettato()
    {
        await using var separato = new Ambiente();
        var (anna, famiglia) = await separato.EntraConFamiglia();
        var dati = Pdf();
        var creato = await anna.Crea(Contenuti, File(dati));
        var percorso = $"{Contenuti}/{Id(creato["contenuto"]!)}";
        await separato.Carica(creato["caricamento"]!, dati);

        // La prima ha già copiato, ma se ne accorge solo dopo che la seconda ha finito.
        var (arrivata, libera) = (new TaskCompletionSource(), new TaskCompletionSource());
        separato.Archivio.ProssimaCopia = async copia =>
        {
            var byteCopiati = await copia();
            arrivata.SetResult();
            await libera.Task;
            return byteCopiati;
        };
        var lenta = anna.Ok(HttpMethod.Post, $"{percorso}/completa");
        await arrivata.Task;
        var svelta = await anna.Ok(HttpMethod.Post, $"{percorso}/completa");
        libera.SetResult();
        Assert.Equal(svelta.ToJsonString(), (await lenta).ToJsonString());
        Assert.Equal(dati, await separato.Scarica(await anna.Ok(HttpMethod.Get, $"{percorso}/file")));
        Assert.Single(await separato.Archivio.Elenca($"{famiglia["id"]}/", TestContext.Current.CancellationToken));
    }

    [Theory] // SPEC 7.1
    [InlineData(false)]
    [InlineData(true)]
    public async Task Una_copia_fallita_non_viene_accettata(bool vuota)
    {
        await using var separato = new Ambiente();
        var (anna, famiglia) = await separato.EntraConFamiglia();
        var dati = Pdf();
        var creato = await anna.Crea(Contenuti, File(dati));
        var percorso = $"{Contenuti}/{Id(creato["contenuto"]!)}";
        await separato.Carica(creato["caricamento"]!, dati);

        separato.Archivio.ProssimaCopia = async copia =>
        {
            await copia();
            return vuota ? 0 : throw new IOException("Interrotta");
        };
        await anna.Rifiutata(HttpStatusCode.InternalServerError, "errore_interno", HttpMethod.Post, $"{percorso}/completa");
        Assert.Equal("in_caricamento", (string)(await anna.Ok(HttpMethod.Get, percorso))["stato"]!);
        Assert.EndsWith("/caricamento", Assert.Single(await separato.Archivio.Elenca($"{famiglia["id"]}/", TestContext.Current.CancellationToken)));
        await anna.Ok(HttpMethod.Post, $"{percorso}/completa");
        Assert.Equal(dati, await separato.Scarica(await anna.Ok(HttpMethod.Get, $"{percorso}/file")));
    }

    [Fact] // SPEC 7.1: il database ha salvato, ma chi ha scritto vede un conflitto
    public async Task Una_risposta_persa_dal_database_non_fa_eliminare_l_originale()
    {
        await using var separato = new Ambiente();
        var (anna, _) = await separato.EntraConFamiglia();
        var dati = Pdf();
        var creato = await anna.Crea(Contenuti, File(dati));
        var percorso = $"{Contenuti}/{Id(creato["contenuto"]!)}";
        await separato.Carica(creato["caricamento"]!, dati);
        separato.Deposito.DopoScrittura = (typeof(Contenuto), () => throw new ConflittoScrittura());
        await anna.Ok(HttpMethod.Post, $"{percorso}/completa");
        Assert.Equal(dati, await separato.Scarica(await anna.Ok(HttpMethod.Get, $"{percorso}/file")));
    }

    [Fact] // F-CAT-06
    public async Task Riprova_vale_dopo_un_errore_o_se_e_ancora_in_coda()
    {
        var (anna, famiglia) = await ambiente.EntraConFamiglia();
        var nota = await AggiungiNota(anna, "ciao");
        var percorso = $"{Contenuti}/{Id(nota)}";
        Assert.Equal((string)nota["etag"]!, (string)(await anna.Ok(HttpMethod.Post, $"{percorso}/riprova"))["etag"]!);
        Assert.Equal(2, ambiente.Coda.Volte(Id(nota)));

        await ambiente.Cambia((string)famiglia["id"]!, Id(nota), c => c with { Elaborazione = c.Elaborazione with { Passo = PassoElaborazione.LetturaTesto } });
        await anna.Rifiutata(HttpStatusCode.Conflict, "stato_non_compatibile", HttpMethod.Post, $"{percorso}/riprova");
        await Cataloga(famiglia, nota);
        await anna.Rifiutata(HttpStatusCode.Conflict, "stato_non_compatibile", HttpMethod.Post, $"{percorso}/riprova");
        Assert.Equal(2, ambiente.Coda.Volte(Id(nota)));
    }

    [Fact] // F-CAT-03
    public async Task Una_domanda_non_propone_membri_rimossi_o_aree_archiviate()
    {
        var (anna, famiglia) = await ambiente.EntraConFamiglia();
        var annaId = (string)famiglia["membri"]![0]!["id"]!;
        var lia = Id(await anna.Crea("/v1/famiglia/membri", new { nome = "Lia", colore = "sole" }));
        var persone = await Aggiungi(anna, Pdf());
        await Cataloga(famiglia, persone, new DomandaVerifica("d", "personeIds", "Per chi è?", [new("o1", "Anna", [annaId]), new("o2", "Lia", [lia]), new("o3", "Tutti", [])]));
        var aree = await Aggiungi(anna, Pdf());
        await Cataloga(famiglia, aree, new DomandaVerifica("d", "areeIds", "Dove va?", [new("o1", "Auto", ["area-auto"]), new("o2", "Casa e auto", ["area-casa", "area-auto"]), new("o3", "Casa", ["area-casa"])]));

        static IEnumerable<string> Opzioni(JsonNode contenuto) => contenuto["domandaVerifica"]!["opzioni"]!.AsArray().Select(o => Id(o!));
        Assert.Equal(["o1", "o2", "o3"], Opzioni(await anna.Ok(HttpMethod.Get, $"{Contenuti}/{Id(persone)}")));
        Assert.Equal(["o1", "o2", "o3"], Opzioni(await anna.Ok(HttpMethod.Get, $"{Contenuti}/{Id(aree)}")));

        await anna.Ok(HttpMethod.Delete, $"/v1/famiglia/membri/{lia}");
        var auto = famiglia["aree"]!.AsArray().Single(a => Id(a!) == "area-auto")!;
        await anna.Ok(HttpMethod.Patch, "/v1/famiglia/aree/area-auto", new { archiviata = true }, etag: (string)auto["etag"]!);
        var letto = await anna.Ok(HttpMethod.Get, $"{Contenuti}/{Id(persone)}");
        Assert.Equal(["o1", "o3"], Opzioni(letto));
        Assert.Equal(["o3"], Opzioni(await anna.Ok(HttpMethod.Get, $"{Contenuti}/{Id(aree)}")));
        var elenco = (await anna.Ok(HttpMethod.Get, Contenuti))["voci"]!.AsArray().ToDictionary(v => Id(v!), v => Opzioni(v!));
        Assert.Equal(["o1", "o3"], elenco[Id(persone)]);
        Assert.Equal(["o3"], elenco[Id(aree)]);
        await anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Patch, $"{Contenuti}/{Id(persone)}",
            new { rispostaVerifica = new { domandaId = "d", opzioneId = "o2" } }, etag: (string)letto["etag"]!);
    }

    [Fact] // F-ACQ-02
    public async Task Conta_il_tipo_reale_del_file()
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        byte[] png = [0x89, (byte)'P', (byte)'N', (byte)'G', 0x0D, 0x0A, 0x1A, 0x0A, .. Guid.NewGuid().ToByteArray()];
        var foto = await Aggiungi(anna, png, "foto.jpg", "image/jpeg");
        Assert.Equal(("immagine", "image/png"), ((string)foto["categoria"]!, (string)foto["file"]!["mime"]!));

        var ignoto = await Aggiungi(anna, Guid.NewGuid().ToByteArray(), "disegno.dwg", "application/octet-stream");
        Assert.False((bool)ignoto["file"]!["testoRicercabile"]!);

        // Protetto da password: per Office è un contenitore diverso, lo giudica il worker.
        byte[] protetto = [0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1, .. Guid.NewGuid().ToByteArray()];
        Assert.Equal(FormatoFile.Docx, (string)(await Aggiungi(anna, protetto, "contratto.docx", FormatoFile.Docx))["file"]!["mime"]!);

        byte[] altra = [.. png, 1];
        var finto = await anna.Crea(Contenuti, File(altra, "nota.mp3", "audio/mpeg"));
        await ambiente.Carica(finto["caricamento"]!, altra);
        await anna.Rifiutata(HttpStatusCode.Conflict, "file_non_corrispondente", HttpMethod.Post, $"{Contenuti}/{Id(finto["contenuto"]!)}/completa");
    }

    [Fact] // F-ACQ-03
    public async Task Le_richieste_non_valide_sono_rifiutate()
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        var sha256 = new string('a', 64);
        object Grande(string mime, long mega, long extra = 0) =>
            new { origine = "file", file = new { nomeOriginale = "x", mime, @byte = (mega * 1024 * 1024) + extra, sha256 } };
        foreach (var (mime, mega) in new[] { ("application/pdf", 50), ("audio/ogg", 100) })
        {
            await anna.Rifiutata(HttpStatusCode.RequestEntityTooLarge, "file_troppo_grande", HttpMethod.Post, Contenuti, Grande(mime, mega, 1), Persona.NuovaChiave());
            var limite = await anna.Crea(Contenuti, Grande(mime, mega));
            await anna.Ok(HttpMethod.Delete, $"{Contenuti}/{Id(limite["contenuto"]!)}");
        }

        var file = new { nomeOriginale = "x.pdf", mime = "application/pdf", @byte = 1, sha256 };
        foreach (var corpo in new object[]
        {
            new { origine = "file" },
            new { origine = "file", file, nota = new { testo = "x" } },
            new { origine = "chat", nota = new { testo = "x" } },
            new { origine = "scanner", nota = new { testo = "x" } },
            new { origine = "incolla", file },
            new { origine = "file", file, lottoId = "x" },
            new { origine = "file", file = new { file.nomeOriginale, file.mime, @byte = 0, file.sha256 } },
            new { origine = "file", file = new { file.nomeOriginale, file.mime, @byte = 1, sha256 = sha256.ToUpperInvariant() } },
            new { origine = "file", file = new { nomeOriginale = " ", file.mime, @byte = 1, file.sha256 } },
            new { origine = "file", file = new { file.nomeOriginale, mime = "pdf\r\nx: y", @byte = 1, file.sha256 } },
            Nota("  \n "),
            Nota(new string('a', 50_001)),
            Nota("x", persone: [Sconosciuto]),
            Nota("x", aree: ["area-inventata"]),
            Nota("x", aree: ["area-casa", "area-casa"]),
        })
        {
            await anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Post, Contenuti, corpo, Persona.NuovaChiave());
        }

        await anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Post, Contenuti, Nota("senza chiave"));
        Assert.Empty(Ids(await anna.Ok(HttpMethod.Get, Contenuti)));
    }

    [Fact] // F-ACQ-10
    public async Task Un_file_gia_presente_viene_segnalato()
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        var (bruno, _) = await ambiente.Aggiungi(anna);
        var dati = Pdf();
        var primo = await Aggiungi(anna, dati);

        var risposta = await bruno.Invia(HttpMethod.Post, Contenuti, File(dati), Persona.NuovaChiave());
        var problema = JsonNode.Parse(await risposta.Content.ReadAsStringAsync(TestContext.Current.CancellationToken))!;
        Assert.Equal((HttpStatusCode.Conflict, "file_gia_presente", Id(primo)), (risposta.StatusCode, (string)problema["codice"]!, (string)problema["contenutoEsistenteId"]!));
        var comunque = await bruno.Crea(Contenuti, File(dati, doppione: true));
        Assert.Equal("in_caricamento", (string)comunque["contenuto"]!["stato"]!);

        // Nel cestino, o ancora in caricamento da un altro, non conta.
        await anna.Ok(HttpMethod.Delete, $"{Contenuti}/{Id(primo)}");
        await anna.Crea(Contenuti, File(dati));
        await anna.Rifiutata(HttpStatusCode.Conflict, "file_gia_presente", HttpMethod.Post, Contenuti, File(dati), Persona.NuovaChiave());

        // Un altro nucleo non sa nulla di quel file.
        var (carlo, _) = await ambiente.EntraConFamiglia();
        await carlo.Crea(Contenuti, File(dati));
    }

    [Fact] // F-ACQ-10
    public async Task Due_aggiunte_contemporanee_dello_stesso_file_ne_creano_una()
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        for (var giro = 0; giro < 5; giro++)
        {
            var dati = Pdf();
            var esiti = await Task.WhenAll(Enumerable.Range(0, 3).Select(_ => anna.Invia(HttpMethod.Post, Contenuti, File(dati), Persona.NuovaChiave())));
            Assert.Single(esiti, e => e.StatusCode == HttpStatusCode.Created);
            Assert.Equal(2, esiti.Count(e => e.StatusCode == HttpStatusCode.Conflict));
        }

        Assert.Equal(5, Ids(await anna.Ok(HttpMethod.Get, Contenuti)).Count());
    }

    [Fact]
    public async Task La_stessa_chiave_crea_un_solo_contenuto()
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        var dati = Pdf();
        var chiave = Persona.NuovaChiave();
        var insieme = await Task.WhenAll(Enumerable.Range(0, 3).Select(_ => anna.Ok(HttpMethod.Post, Contenuti, File(dati), chiave)));
        var id = Assert.Single(insieme.Select(c => Id(c["contenuto"]!)).Distinct());
        Assert.All(insieme, c => Assert.NotNull(c["caricamento"]));
        await anna.Rifiutata(HttpStatusCode.Conflict, "chiave_riutilizzata", HttpMethod.Post, Contenuti, File(Pdf()), chiave);

        await ambiente.Carica(insieme[0]["caricamento"]!, dati);
        await Task.WhenAll(Enumerable.Range(0, 3).Select(_ => anna.Ok(HttpMethod.Post, $"{Contenuti}/{id}/completa")));
        var dopo = await anna.Ok(HttpMethod.Post, Contenuti, File(dati), chiave);
        Assert.Equal((id, "in_elaborazione"), (Id(dopo["contenuto"]!), (string)dopo["contenuto"]!["stato"]!));
        Assert.Null(dopo["caricamento"]);

        var nota = Persona.NuovaChiave();
        var prima = await anna.Ok(HttpMethod.Post, Contenuti, Nota("Una volta sola"), nota);
        Assert.Equal(Id(prima["contenuto"]!), Id((await anna.Ok(HttpMethod.Post, Contenuti, Nota("Una volta sola"), nota))["contenuto"]!));

        // Un invio annullato non rinasce ripetendo la richiesta.
        chiave = Persona.NuovaChiave();
        var annullato = Id((await anna.Ok(HttpMethod.Post, Contenuti, File(dati = Pdf()), chiave))["contenuto"]!);
        await anna.Ok(HttpMethod.Delete, $"{Contenuti}/{annullato}");
        await anna.Ok(HttpMethod.Delete, $"{Contenuti}/{annullato}");
        await anna.Rifiutata(HttpStatusCode.Conflict, "stato_non_compatibile", HttpMethod.Post, Contenuti, File(dati), chiave);
        await anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Post, $"{Contenuti}/{annullato}/caricamento");
    }

    [Fact] // SPEC 8.1
    public async Task Se_la_coda_non_risponde_ripetere_rimedia()
    {
        await using var separato = new Ambiente();
        var (anna, famiglia) = await separato.EntraConFamiglia();
        var dati = Pdf();
        var creato = await anna.Crea(Contenuti, File(dati));
        var id = Id(creato["contenuto"]!);
        await separato.Carica(creato["caricamento"]!, dati);

        async Task Rimedia(string id, HttpMethod metodo, string percorso, object? corpo = null, string? chiave = null)
        {
            var prima = separato.Coda.Volte(id);
            separato.Coda.Guasta = true;
            await anna.Rifiutata(HttpStatusCode.InternalServerError, "errore_interno", metodo, percorso, corpo, chiave);
            separato.Coda.Guasta = false;
            await anna.Ok(metodo, percorso, corpo, chiave);
            Assert.Equal(prima + 1, separato.Coda.Volte(id));
        }

        // Interrotta prima di salvare lo stato, poi dopo.
        separato.Deposito.ScrittureRimaste = 0;
        await anna.Rifiutata(HttpStatusCode.InternalServerError, "errore_interno", HttpMethod.Post, $"{Contenuti}/{id}/completa");
        separato.Deposito.ScrittureRimaste = int.MaxValue;
        await Rimedia(id, HttpMethod.Post, $"{Contenuti}/{id}/completa");

        await separato.Cambia((string)famiglia["id"]!, id, c => c.SegnaErrore(ErroreElaborazione.ServizioNonDisponibile, DateTimeOffset.UtcNow));
        await Rimedia(id, HttpMethod.Post, $"{Contenuti}/{id}/riprova");
        Assert.Null((await anna.Ok(HttpMethod.Get, $"{Contenuti}/{id}"))["elaborazione"]!["errore"]);

        await anna.Ok(HttpMethod.Delete, $"{Contenuti}/{id}");
        await anna.Rifiutata(HttpStatusCode.Conflict, "stato_non_compatibile", HttpMethod.Post, $"{Contenuti}/{id}/riprova");
        var volte = separato.Coda.Volte(id);
        await anna.Ok(HttpMethod.Post, $"{Contenuti}/{id}/ripristina");
        Assert.Equal(volte + 1, separato.Coda.Volte(id));

        var chiave = Persona.NuovaChiave();
        separato.Coda.Guasta = true;
        await anna.Rifiutata(HttpStatusCode.InternalServerError, "errore_interno", HttpMethod.Post, Contenuti, Nota("ciao"), chiave);
        separato.Coda.Guasta = false;
        var nota = await anna.Ok(HttpMethod.Post, Contenuti, Nota("ciao"), chiave);
        Assert.Equal(1, separato.Coda.Volte(Id(nota["contenuto"]!)));
    }

    [Fact] // F-ACQ-04, F-ACQ-05, F-CAT-05
    public async Task Una_nota_va_subito_in_elaborazione()
    {
        var (anna, famiglia) = await ambiente.EntraConFamiglia();
        var annaId = (string)famiglia["membri"]![0]!["id"]!;
        var nota = await AggiungiNota(anna, "\n Recita di Natale\nvenerdì alle 16.30", [annaId], ["area-scuola"]);
        Assert.Equal(("nota", "in_elaborazione", "Recita di Natale"), ((string)nota["categoria"]!, (string)nota["stato"]!, (string)nota["titolo"]!));
        Assert.Equal(["personeIds", "areeIds"], nota["campiCorretti"]!.AsArray().Select(c => (string)c!));
        Assert.Null(nota["file"]);
        Assert.Equal(1, ambiente.Coda.Volte(Id(nota)));
        await anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Get, $"{Contenuti}/{Id(nota)}/file");

        var lunga = await AggiungiNota(anna, string.Concat(Enumerable.Repeat("👨‍👩‍👧", 40)));
        Assert.EndsWith("👧…", (string)lunga["titolo"]!);

        // Un testo nuovo rielabora e conserva le correzioni.
        await Cataloga(famiglia, nota);
        var letta = await anna.Ok(HttpMethod.Get, $"{Contenuti}/{Id(nota)}");
        var riscritta = await anna.Ok(HttpMethod.Patch, $"{Contenuti}/{Id(nota)}", new { testo = "Rinviata a gennaio", titolo = "Recita" }, etag: (string)letta["etag"]!);
        Assert.Equal(("in_elaborazione", "Rinviata a gennaio", "Recita"), ((string)riscritta["stato"]!, (string)riscritta["testo"]!, (string)riscritta["titolo"]!));
        Assert.Equal(2, ambiente.Coda.Volte(Id(nota)));

        var file = await Aggiungi(anna, Pdf());
        await anna.Rifiutata(HttpStatusCode.Conflict, "stato_non_compatibile", HttpMethod.Patch, $"{Contenuti}/{Id(file)}", new { testo = "x" }, etag: (string)file["etag"]!);
    }

    [Fact] // F-CAT-05
    public async Task Ogni_dato_si_corregge_e_si_svuota()
    {
        var (anna, famiglia) = await ambiente.EntraConFamiglia();
        var contenuto = await Aggiungi(anna, Pdf());
        var percorso = $"{Contenuti}/{Id(contenuto)}";
        var etag = (string)contenuto["etag"]!;
        await anna.Rifiutata((HttpStatusCode)428, "versione_mancante", HttpMethod.Patch, percorso, new { titolo = "X" });

        var corretto = await anna.Ok(HttpMethod.Patch, percorso, new
        {
            titolo = " Luce ",
            tipoDocumento = "bolletta",
            riassunto = "Bolletta della luce",
            areeIds = new[] { "area-bollette" },
            dataDocumento = "2026-12-10",
            fornitore = "Fornitore Energia",
            importoCentesimi = 8430,
            scadenza = "2027-01-15",
            periodoDa = "2026-11-01",
            periodoA = "2026-11-30",
        }, etag: etag);
        var dati = corretto["datiEstratti"]!;
        Assert.Equal(("Luce", "bolletta", 8430, "EUR", "2027-01-15"),
            ((string)corretto["titolo"]!, (string)corretto["tipoDocumento"]!, (int)dati["importoCentesimi"]!, (string)dati["valuta"]!, (string)dati["scadenza"]!));
        Assert.Equal(10, corretto["campiCorretti"]!.AsArray().Count);
        Assert.Equal(corretto.ToJsonString(), (await anna.Ok(HttpMethod.Get, percorso)).ToJsonString());
        await anna.Rifiutata(HttpStatusCode.PreconditionFailed, "versione_superata", HttpMethod.Patch, percorso, new { titolo = "X" }, etag: etag);

        etag = (string)corretto["etag"]!;
        var svuotato = await anna.Ok(HttpMethod.Patch, percorso, new { campiDaAzzerare = new[] { "importoCentesimi", "dataDocumento" } }, etag: etag);
        Assert.Null(svuotato["dataDocumento"]);
        Assert.Null(svuotato["datiEstratti"]!["importoCentesimi"]);
        Assert.Equal("Fornitore Energia", (string)svuotato["datiEstratti"]!["fornitore"]!);
        Assert.Contains("dataDocumento", svuotato["campiCorretti"]!.AsArray().Select(c => (string)c!));

        etag = (string)svuotato["etag"]!;
        foreach (var corpo in new object[]
        {
            new { },
            new { campiDaAzzerare = Array.Empty<string>() },
            new { campiDaAzzerare = new[] { "titolo" } },
            new { campiDaAzzerare = new[] { "scadenza", "scadenza" } },
            new { campiDaAzzerare = new[] { "scadenza" }, scadenza = "2027-01-01" },
            new { titolo = " " },
            new { importoCentesimi = -1 },
            new { importoCentesimi = 1.5 },
            new { tipoDocumento = "bollette" },
            new { dataDocumento = "10/12/2026" },
            new { personeIds = new[] { Sconosciuto } },
            new { areeIds = new[] { "area-inventata" } },
        })
        {
            await anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Patch, percorso, corpo, etag: etag);
        }

        // Due correzioni insieme: ne passa una, l'altra deve rileggere.
        var esiti = await Task.WhenAll(Enumerable.Range(0, 3).Select(i => anna.Invia(HttpMethod.Patch, percorso, new { titolo = $"T{i}" }, etag: etag)));
        Assert.Single(esiti, e => e.IsSuccessStatusCode);

        // Un'area archiviata resta dov'è ma non si può scegliere.
        var bollette = famiglia["aree"]!.AsArray().Single(a => Id(a!) == "area-bollette")!;
        await anna.Ok(HttpMethod.Patch, "/v1/famiglia/aree/area-bollette", new { archiviata = true }, etag: (string)bollette["etag"]!);
        etag = (string)(await anna.Ok(HttpMethod.Get, percorso))["etag"]!;
        await anna.Ok(HttpMethod.Patch, percorso, new { areeIds = new[] { "area-bollette", "area-casa" } }, etag: etag);
        await anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Post, Contenuti, Nota("x", aree: ["area-bollette"]), Persona.NuovaChiave());
    }

    [Fact] // F-CAT-03
    public async Task La_verifica_procede_una_domanda_alla_volta()
    {
        var (anna, famiglia) = await ambiente.EntraConFamiglia();
        var annaId = (string)famiglia["membri"]![0]!["id"]!;
        var contenuto = await Aggiungi(anna, Pdf());
        var percorso = $"{Contenuti}/{Id(contenuto)}";
        await Cataloga(famiglia, contenuto,
            new DomandaVerifica("d1", "personeIds", "Per chi è?", [new("o1", "Anna", [annaId]), new("o2", "Tutti", [])]),
            new DomandaVerifica("d2", "scadenza", "Quando scade?", [new("o1", "15 gennaio", ["2027-01-15"]), new("o2", "Non scade", [])]),
            new DomandaVerifica("d3", "importoCentesimi", "Quanto?", [new("o1", "10,00", ["1000"])]));

        var letto = await anna.Ok(HttpMethod.Get, percorso);
        Assert.Equal(("da_verificare", "d1", "Anna"), ((string)letto["stato"]!, (string)letto["domandaVerifica"]!["id"]!, (string)letto["domandaVerifica"]!["opzioni"]![0]!["etichetta"]!));
        Assert.DoesNotContain("valori", letto.ToJsonString());
        var etag = (string)letto["etag"]!;
        object Risposta(string domandaId, string opzioneId) => new { rispostaVerifica = new { domandaId, opzioneId } };
        await anna.Rifiutata(HttpStatusCode.Conflict, "stato_non_compatibile", HttpMethod.Patch, percorso, Risposta("d2", "o1"), etag: etag);
        await anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Patch, percorso, Risposta("d1", "o9"), etag: etag);
        await anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Patch, percorso, new { personeIds = Array.Empty<string>(), rispostaVerifica = new { domandaId = "d1", opzioneId = "o1" } }, etag: etag);

        letto = await anna.Ok(HttpMethod.Patch, percorso, Risposta("d1", "o1"), etag: etag);
        Assert.Equal(("da_verificare", "d2", annaId), ((string)letto["stato"]!, (string)letto["domandaVerifica"]!["id"]!, (string)letto["personeIds"]![0]!));
        letto = await anna.Ok(HttpMethod.Patch, percorso, Risposta("d2", "o2"), etag: (string)letto["etag"]!);
        Assert.Equal((null, "d3"), ((string?)letto["datiEstratti"]!["scadenza"], (string)letto["domandaVerifica"]!["id"]!));

        // Correggere a mano il campo chiude la domanda.
        letto = await anna.Ok(HttpMethod.Patch, percorso, new { importoCentesimi = 1200 }, etag: (string)letto["etag"]!);
        Assert.Equal(("pronto", null), ((string)letto["stato"]!, letto["domandaVerifica"]));
        Assert.Equal(["personeIds", "scadenza", "importoCentesimi"], letto["campiCorretti"]!.AsArray().Select(c => (string)c!));
    }

    [Fact] // Contratto: i contenuti in caricamento li vede solo chi li aggiunge
    public async Task Un_caricamento_in_corso_e_visibile_solo_all_autore()
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        var (bruno, _) = await ambiente.Aggiungi(anna);
        var creato = await anna.Crea(Contenuti, File(Pdf()));
        var percorso = $"{Contenuti}/{Id(creato["contenuto"]!)}";
        Assert.Single(Ids(await anna.Ok(HttpMethod.Get, Contenuti)));
        Assert.Empty(Ids(await bruno.Ok(HttpMethod.Get, Contenuti)));
        Assert.Empty(Ids(await bruno.Ok(HttpMethod.Get, $"{Contenuti}?stato=in_caricamento")));
        foreach (var (metodo, resto) in new[]
        {
            (HttpMethod.Get, ""), (HttpMethod.Patch, ""), (HttpMethod.Delete, ""), (HttpMethod.Post, "/caricamento"),
            (HttpMethod.Post, "/completa"), (HttpMethod.Post, "/riprova"), (HttpMethod.Post, "/ripristina"), (HttpMethod.Get, "/file"),
        })
        {
            await bruno.Rifiutata(HttpStatusCode.NotFound, "non_trovato", metodo, percorso + resto, metodo == HttpMethod.Patch ? new { titolo = "X" } : null, etag: "x");
        }
    }

    [Fact] // F-SEZ-01, F-SEZ-03, F-SEZ-05
    public async Task L_elenco_si_filtra_e_si_cerca()
    {
        var (anna, famiglia) = await ambiente.EntraConFamiglia();
        var famigliaId = (string)famiglia["id"]!;
        var lia = Id(await anna.Crea("/v1/famiglia/membri", new { nome = "Lia", colore = "sole" }));
        var bolletta = Id(await Aggiungi(anna, Pdf()));
        var nota = Id(await AggiungiNota(anna, "Comprare 100% cotone_bio per Lia's \"festa\"", [lia], ["area-scuola"]));
        var foto = Id(await Aggiungi(anna, [0xFF, 0xD8, 0xFF, .. Guid.NewGuid().ToByteArray()], "mare.jpg", "image/jpeg"));

        // Mezzanotte a Roma del 1° luglio è ancora il 30 giugno in UTC.
        await ambiente.Cambia(famigliaId, bolletta, c => c with
        {
            TipoDocumento = TipoDocumento.Bolletta,
            Riassunto = "Energia elettrica",
            AreeIds = ["area-bollette", "area-casa"],
            DataDocumento = new DateOnly(2026, 6, 30),
            DatiEstratti = new DatiEstratti { Fornitore = "Lumen Più" },
        });
        await ambiente.Cambia(famigliaId, nota, c => c with { CreatoIl = new DateTimeOffset(2026, 6, 30, 22, 0, 0, TimeSpan.Zero) });
        await ambiente.Cambia(famigliaId, foto, c => c with { CreatoIl = new DateTimeOffset(2026, 6, 30, 21, 59, 59, TimeSpan.Zero) });

        async Task Trova(string filtri, params string[] attesi) =>
            Assert.Equal(attesi.Order(), Ids(await anna.Ok(HttpMethod.Get, $"{Contenuti}?{filtri}")).Order());

        await Trova("", bolletta, nota, foto);
        await Trova("categoria=nota", nota);
        await Trova("tipoDocumento=bolletta", bolletta);
        await Trova($"membroId={lia}", nota);
        await Trova("areaId=area-casa", bolletta);
        await Trova("areaId=area-casa&categoria=nota");
        await Trova("stato=pronto&stato=errore");
        await Trova("stato=pronto&stato=in_elaborazione", bolletta, nota, foto);
        await Trova("dal=2026-07-01", nota);
        await Trova("al=2026-06-30", bolletta, foto);
        await Trova("dal=2026-06-30&al=2026-07-01", bolletta, nota, foto);
        await Trova("testo=ENERGIA", bolletta);
        await Trova("testo=lumen%20elettrica", bolletta);
        await Trova("testo=lumen%20cotone");
        await Trova("testo=MARE", foto);
        await Trova("testo=100%25%20cotone_", nota);
        await Trova("testo=" + Uri.EscapeDataString("Lia's \"festa\""), nota);
        foreach (var ostile in new[] { "' OR 1=1 --", "\\\") OR true OR (\"", "%%", "__", "@lettore", "c.titolo" })
        {
            await Trova("testo=" + Uri.EscapeDataString(ostile));
        }

        foreach (var errato in new[]
        {
            "testo=x", "testo=" + new string('a', 201), "categoria=Nota", "categoria=0", "tipoDocumento=x", "membroId=x", "areaId=x", "stato=x", "stato=pronto,errore",
            "dal=2026-13-01", "al=9999-12-31", "dal=0001-01-01", "lottoId=x", "limite=0", "limite=101", "limite=x", "cestino=x", "cursore=x", "cursore=%00", "testo=a+b+c+d+e+f+g+h+i+l+m",
        })
        {
            await anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Get, $"{Contenuti}?{errato}");
        }
    }

    [Fact]
    public async Task L_elenco_si_scorre_a_pagine_anche_a_parita_di_istante()
    {
        var (anna, famiglia) = await ambiente.EntraConFamiglia();
        var istante = new DateTimeOffset(2026, 5, 1, 10, 0, 0, TimeSpan.Zero);
        var lotto = Identificativo.Nuovo(istante);
        var ids = new List<string>();
        for (var i = 0; i < 7; i++)
        {
            var id = Id((await anna.Crea(Contenuti, new { origine = "condivisione", lottoId = lotto, nota = new { testo = $"n{i}" } }))["contenuto"]!);
            ids.Add(id);
            await ambiente.Cambia((string)famiglia["id"]!, id, c => c with { CreatoIl = istante.AddMinutes(i / 5) });
        }

        await AggiungiNota(anna, "di un altro invio");
        var attesi = ids.Select((id, i) => (id, minuto: i / 5)).OrderByDescending(v => v.minuto).ThenByDescending(v => v.id, StringComparer.Ordinal).Select(v => v.id);
        async Task<List<string>> Scorri(string filtri)
        {
            var (letti, cursore) = (new List<string>(), "");
            do
            {
                var pagina = await anna.Ok(HttpMethod.Get, $"{Contenuti}?limite=2&{filtri}{cursore}");
                Assert.InRange(Ids(pagina).Count(), 1, 2);
                letti.AddRange(Ids(pagina));
                cursore = pagina["cursoreSuccessivo"] is { } prossimo ? $"&cursore={prossimo}" : "";
            }
            while (cursore != "");
            return letti;
        }

        Assert.Equal(attesi, await Scorri($"lottoId={lotto}"));

        // Un cursore preso altrove non porta fuori dal proprio nucleo, né dal cestino.
        var cursoreAnna = (await anna.Ok(HttpMethod.Get, $"{Contenuti}?limite=1"))["cursoreSuccessivo"];
        var (carlo, _) = await ambiente.EntraConFamiglia();
        var sua = Id(await AggiungiNota(carlo, "di Carlo"));
        Assert.DoesNotContain(Ids(await carlo.Ok(HttpMethod.Get, $"{Contenuti}?cursore={cursoreAnna}")), id => id != sua);
        await anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Get, $"{Contenuti}?cestino=true&cursore={cursoreAnna}");

        foreach (var id in ids)
        {
            // Nello stesso millisecondo varrebbe l'ordine degli identificativi.
            ambiente.Orologio.Avanza(TimeSpan.FromMilliseconds(1));
            await anna.Ok(HttpMethod.Delete, $"{Contenuti}/{id}");
        }

        Assert.Equal(ids.AsEnumerable().Reverse(), await Scorri("cestino=true"));
    }

    [Fact] // F-ELI-01, F-ELI-02, F-ELI-03, F-ELI-05
    public async Task Il_cestino_si_ripristina_e_si_svuota()
    {
        var (anna, famiglia) = await ambiente.EntraConFamiglia();
        var (bruno, brunoId) = await ambiente.Aggiungi(anna);
        var annaId = (string)famiglia["membri"]![0]!["id"]!;
        var dati = Pdf();
        var file = await Aggiungi(anna, dati);
        await Cataloga(famiglia, file, new DomandaVerifica("d", "personeIds", "?", []));
        await ambiente.Cambia((string)famiglia["id"]!, Id(file), c => c with { AreeIds = ["area-casa", "area-auto"], PersoneIds = [annaId] });
        var nota = await AggiungiNota(anna, "nota", [annaId, brunoId], ["area-casa"]);

        var conteggi = await anna.Ok(HttpMethod.Get, "/v1/archivio/conteggi");
        Assert.Equal((2, 1, 2, 1), ((int)conteggi["perArea"]!["area-casa"]!, (int)conteggi["perArea"]!["area-auto"]!, (int)conteggi["perMembro"]![annaId]!, (int)conteggi["perMembro"]![brunoId]!));
        Assert.Equal((1, 1, 0), ((int)conteggi["note"]!, (int)conteggi["daVerificare"]!, (int)conteggi["cestino"]!));

        var percorso = $"{Contenuti}/{Id(file)}";
        await bruno.Ok(HttpMethod.Delete, percorso);
        await bruno.Ok(HttpMethod.Delete, percorso);
        var eliminato = await anna.Ok(HttpMethod.Get, percorso);
        Assert.Equal(("Bruno", "da_verificare"), ((string)eliminato["eliminatoDa"]!["nome"]!, (string)eliminato["stato"]!));
        Assert.Equal(TimeSpan.FromDays(30), (DateTimeOffset)eliminato["cancellazioneIl"]! - (DateTimeOffset)eliminato["eliminatoIl"]!);
        Assert.Equal([Id(nota)], Ids(await anna.Ok(HttpMethod.Get, Contenuti)));
        Assert.Equal([Id(file)], Ids(await anna.Ok(HttpMethod.Get, $"{Contenuti}?cestino=true")));
        Assert.Equal(dati, await ambiente.Scarica(await anna.Ok(HttpMethod.Get, $"{percorso}/file")));
        await anna.Rifiutata(HttpStatusCode.Conflict, "stato_non_compatibile", HttpMethod.Patch, percorso, new { titolo = "X" }, etag: (string)eliminato["etag"]!);
        conteggi = await anna.Ok(HttpMethod.Get, "/v1/archivio/conteggi");
        Assert.Equal((1, 0, 1), ((int)conteggi["perArea"]!["area-casa"]!, (int)conteggi["daVerificare"]!, (int)conteggi["cestino"]!));

        var ripristinato = await anna.Ok(HttpMethod.Post, $"{percorso}/ripristina");
        Assert.Equal(("da_verificare", null), ((string)ripristinato["stato"]!, ripristinato["eliminatoIl"]));
        Assert.Equal(ripristinato.ToJsonString(), (await anna.Ok(HttpMethod.Post, $"{percorso}/ripristina")).ToJsonString());

        await anna.Ok(HttpMethod.Delete, percorso);
        await Task.WhenAll(anna.Ok(HttpMethod.Delete, "/v1/cestino"), bruno.Ok(HttpMethod.Delete, "/v1/cestino"));
        await anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Get, percorso);
        await anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Post, $"{percorso}/ripristina");
        Assert.Empty(Ids(await anna.Ok(HttpMethod.Get, $"{Contenuti}?cestino=true")));
        Assert.Equal([Id(nota)], Ids(await anna.Ok(HttpMethod.Get, Contenuti)));
        await anna.Crea(Contenuti, File(dati));
    }

    [Fact] // F-IMP-05
    public async Task Rimuovere_un_membro_senza_account_toglie_la_sua_etichetta()
    {
        await using var separato = new Ambiente();
        var (anna, famiglia) = await separato.EntraConFamiglia();
        var annaId = (string)famiglia["membri"]![0]!["id"]!;
        var (_, brunoId) = await separato.Aggiungi(anna);
        var lia = Id(await anna.Crea("/v1/famiglia/membri", new { nome = "Lia", colore = "sole" }));
        var note = new List<string>();
        for (var i = 0; i < 3; i++)
        {
            note.Add(Id(await AggiungiNota(anna, $"nota {i}", [annaId, lia, brunoId])));
        }

        await anna.Ok(HttpMethod.Delete, $"{Contenuti}/{note[0]}");

        // Passano la rimozione e il primo contenuto, poi il processo muore. Ripetere finisce il lavoro.
        separato.Deposito.ScrittureRimaste = 2;
        await anna.Rifiutata(HttpStatusCode.InternalServerError, "errore_interno", HttpMethod.Delete, $"/v1/famiglia/membri/{lia}");
        separato.Deposito.ScrittureRimaste = int.MaxValue;
        await anna.Ok(HttpMethod.Delete, $"/v1/famiglia/membri/{lia}");
        await anna.Ok(HttpMethod.Delete, $"/v1/famiglia/membri/{lia}");
        foreach (var id in note)
        {
            Assert.Equal([annaId, brunoId], (await anna.Ok(HttpMethod.Get, $"{Contenuti}/{id}"))["personeIds"]!.AsArray().Select(p => (string)p!));
        }

        // Con un account l'etichetta resta (F-NUC-08), anche ripetendo la rimozione.
        await anna.Ok(HttpMethod.Delete, $"/v1/famiglia/membri/{brunoId}");
        await anna.Ok(HttpMethod.Delete, $"/v1/famiglia/membri/{brunoId}");
        Assert.Equal(2, (await anna.Ok(HttpMethod.Get, $"{Contenuti}/{note[1]}"))["personeIds"]!.AsArray().Count);
        await anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Post, Contenuti, Nota("x", [brunoId]), Persona.NuovaChiave());

        // Leo viene rimosso mentre una nota con la sua etichetta si sta salvando.
        var leo = Id(await anna.Crea("/v1/famiglia/membri", new { nome = "Leo", colore = "sole" }));
        separato.Deposito.DopoScrittura = (typeof(Contenuto), async () =>
            await separato.Deposito.Scrivi((string)famiglia["id"]!,
            [
                new Scrittura.Sostituisci(
                    (await separato.Deposito.Leggi<Membro>((string)famiglia["id"]!, leo, CancellationToken.None))!.Valore with { RimossoIl = DateTimeOffset.UtcNow },
                    (await separato.Deposito.Leggi<Membro>((string)famiglia["id"]!, leo, CancellationToken.None))!.Etag),
            ], CancellationToken.None));
        var tardiva = await AggiungiNota(anna, "in ritardo", [annaId, leo]);
        Assert.Equal([annaId], tardiva["personeIds"]!.AsArray().Select(p => (string)p!));
        Assert.Equal(tardiva.ToJsonString(), (await anna.Ok(HttpMethod.Get, $"{Contenuti}/{Id(tardiva)}")).ToJsonString());
    }

    [Fact] // Vincolo di CLAUDE.md: ogni percorso con un identificativo di un altro nucleo
    public async Task I_contenuti_di_un_altro_nucleo_non_esistono()
    {
        var (anna, famiglia) = await ambiente.EntraConFamiglia();
        var (carlo, _) = await ambiente.EntraConFamiglia();
        var lia = Id(await anna.Crea("/v1/famiglia/membri", new { nome = "Lia", colore = "sole" }));
        var orto = Id(await anna.Crea("/v1/famiglia/aree", new { nome = "Orto" }));
        var pronto = await Aggiungi(anna, Pdf());
        await ambiente.Cambia((string)famiglia["id"]!, Id(pronto), c => c.SegnaErrore(ErroreElaborazione.Sconosciuto, DateTimeOffset.UtcNow));
        var inArrivo = (await anna.Crea(Contenuti, File(Pdf())))["contenuto"]!;
        var cestinato = await AggiungiNota(anna, "segreta", [lia], [orto]);
        await anna.Ok(HttpMethod.Delete, $"{Contenuti}/{Id(cestinato)}");
        var prima = (await anna.Ok(HttpMethod.Get, Contenuti)).ToJsonString();

        foreach (var contenuto in new[] { pronto, inArrivo, cestinato })
        {
            foreach (var (metodo, resto, corpo) in new (HttpMethod, string, object?)[]
            {
                (HttpMethod.Get, "", null),
                (HttpMethod.Patch, "", new { titolo = "X" }),
                (HttpMethod.Delete, "", null),
                (HttpMethod.Post, "/caricamento", null),
                (HttpMethod.Post, "/completa", null),
                (HttpMethod.Get, "/file", null),
                (HttpMethod.Get, "/file?variante=anteprima", null),
                (HttpMethod.Post, "/riprova", null),
                (HttpMethod.Post, "/ripristina", null),
            })
            {
                await carlo.Rifiutata(HttpStatusCode.NotFound, "non_trovato", metodo, $"{Contenuti}/{Id(contenuto)}{resto}", corpo, etag: (string)contenuto["etag"]!);
            }
        }

        foreach (var filtri in new[] { "", "?cestino=true", $"?membroId={lia}", $"?areaId={orto}", "?testo=segreta" })
        {
            Assert.Empty(Ids(await carlo.Ok(HttpMethod.Get, Contenuti + filtri)));
        }

        var conteggi = await carlo.Ok(HttpMethod.Get, "/v1/archivio/conteggi");
        Assert.Equal("""{"perArea":{},"perMembro":{},"note":0,"daVerificare":0,"cestino":0}""", conteggi.ToJsonString());
        foreach (var corpo in new[] { Nota("x", [lia]), Nota("x", null, [orto]) })
        {
            await carlo.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Post, Contenuti, corpo, Persona.NuovaChiave());
        }

        await carlo.Ok(HttpMethod.Delete, "/v1/cestino");
        Assert.Equal([Id(cestinato)], Ids(await anna.Ok(HttpMethod.Get, $"{Contenuti}?cestino=true")));
        Assert.Equal(prima, (await anna.Ok(HttpMethod.Get, Contenuti)).ToJsonString());

        // Senza un nucleo, o senza sessione, non c'è archivio.
        var ospite = await ambiente.Entra("ospite");
        var anonimo = new Persona(ambiente.CreateClient(), "");
        foreach (var (metodo, percorso, corpo) in new (HttpMethod, string, object?)[]
        {
            (HttpMethod.Get, Contenuti, null),
            (HttpMethod.Post, Contenuti, Nota("x")),
            (HttpMethod.Get, "/v1/archivio/conteggi", null),
            (HttpMethod.Delete, "/v1/cestino", null),
        })
        {
            await ospite.Rifiutata(HttpStatusCode.NotFound, "non_trovato", metodo, percorso, corpo, Persona.NuovaChiave());
            await anonimo.Rifiutata(HttpStatusCode.Unauthorized, "sessione_non_valida", metodo, percorso, corpo, Persona.NuovaChiave());
        }

        await anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Get, $"{Contenuti}/a%5Cb");
    }
}
