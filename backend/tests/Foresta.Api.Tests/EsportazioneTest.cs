using System.IO.Compression;
using System.Net;
using System.Text;
using System.Text.Json.Nodes;
using Foresta.Application;
using Foresta.Domain;
using Foresta.Prove;
using Microsoft.Extensions.DependencyInjection;
using static Foresta.Api.Tests.NucleoPieno;

namespace Foresta.Api.Tests;

/// <summary>F-ESP-01. L'orologio va avanti e il job vede tutti i nuclei: database e coda a parte.</summary>
public class EsportazioneTest
{
    private const string Esportazioni = "/v1/esportazioni";

    private static CancellationToken Annulla => TestContext.Current.CancellationToken;

    private static Task<Scena> Prepara() => Scena.Prepara("foresta-prove-esporta");

    private static Task<JsonObject> Leggi(Persona chi, string id) => chi.Ok(HttpMethod.Get, $"{Esportazioni}/{id}");

    private static Task<EsitoEsportazione> Esegui(Scena scena, string id) =>
        scena.Ambiente.Services.GetRequiredService<Esportatore>().Prepara(new LavoroEsportazione(scena.FamigliaId, id), Annulla);

    private static Task<EsitoCuraEsportazioni> Cura(Scena scena) => scena.Ambiente.Services.GetRequiredService<ServizioEsportazioni>().Cura(Annulla);

    /// <summary>I file dello ZIP per nome.</summary>
    private static async Task<Dictionary<string, byte[]>> Scarica(Scena scena, JsonObject esportazione)
    {
        var dati = await scena.Ambiente.Scarica(esportazione["download"]!);
        Assert.Equal((long)esportazione["dimensioneByte"]!, dati.Length);
        using var zip = new ZipArchive(new MemoryStream(dati), ZipArchiveMode.Read);
        return zip.Entries.ToDictionary(e => e.FullName, e =>
        {
            using var letta = new MemoryStream();
            using var voce = e.Open();
            voce.CopyTo(letta);
            return letta.ToArray();
        });
    }

    private static string[] Righe(byte[] csv) => Encoding.UTF8.GetString(csv).TrimStart('\ufeff').Split("\r\n", StringSplitOptions.RemoveEmptyEntries);

    private static async Task<(JsonObject Esportazione, Dictionary<string, byte[]> File)> Esporta(Scena scena)
    {
        var id = Id(await scena.Anna.Crea(Esportazioni, new { }));
        Assert.Equal(TipoEsitoEsportazione.Pronta, (await Esegui(scena, id)).Tipo);
        var pronta = await Leggi(scena.Anna, id);
        return (pronta, await Scarica(scena, pronta));
    }

    [Fact]
    public async Task Lo_zip_ha_una_cartella_per_area_con_gli_originali_e_gli_indici()
    {
        await using var scena = await Prepara();
        var bruno = await Riempi(scena);
        var id = Id(await scena.Anna.Crea(Esportazioni, new { }));
        var inCorso = await Leggi(scena.Anna, id);
        Assert.Equal(["creataIl", "id", "stato"], inCorso.Select(c => c.Key).Order());
        Assert.Equal("in_preparazione", (string)inCorso["stato"]!);

        // Attraverso la coda, dopo il documento che era ancora da elaborare.
        await Consuma(scena.Ambiente);
        var pronta = await Leggi(scena.Anna, id);
        Assert.Equal(("pronta", 0), ((string)pronta["stato"]!, (int)pronta["fileMancanti"]!));
        var file = await Scarica(scena, pronta);
        var bolletta = Assert.Single(file, f => f.Key.StartsWith("Bollette/", StringComparison.Ordinal));
        Assert.Equal("Bollette/2026-12-10 Bolletta energia elettrica novembre 2026.pdf", bolletta.Key);
        Assert.Equal(Documenti.Pdf(Documenti.Bolletta).Length + 16, bolletta.Value.Length);
        var nota = Assert.Single(file, f => Encoding.UTF8.GetString(f.Value) == "Ricordarsi il latte");
        Assert.EndsWith(".txt", nota.Key, StringComparison.Ordinal);
        Assert.Equal(["Contenuti.csv", "Eventi.csv", "Liste.csv", "Pagamenti.csv"], file.Keys.Where(f => !f.Contains('/')).Order(StringComparer.Ordinal));

        // Tre contenuti: quello nel cestino non c'è, in nessun file.
        var contenuti = Righe(file["Contenuti.csv"]);
        Assert.Equal(4, contenuti.Length);
        Assert.DoesNotContain(file, f => Encoding.UTF8.GetString(f.Value).Contains("buttare", StringComparison.Ordinal));
        Assert.Contains(contenuti, r => r.StartsWith($"\"{bolletta.Key}\";sì;\"Bolletta energia elettrica novembre 2026\";\"documento\";\"bolletta\";\"pronto\";\"Bollette\"", StringComparison.Ordinal)
            && r.Contains(";2026-12-10;\"Luce Inventata S.p.A.\";84,30;\"EUR\";2027-01-15;", StringComparison.Ordinal) && r.Contains(";\"bolletta.pdf\";\"Bruno\";", StringComparison.Ordinal));

        // La proposta nata dalla bolletta non è confermata.
        Assert.StartsWith("\"Gas Inventato\";\"Gas\";12,34;\"EUR\";\"da pagare\"", Assert.Single(Righe(file["Pagamenti.csv"])[1..]), StringComparison.Ordinal);
        Assert.StartsWith("\"Dentista\";\"evento\";2027-01-31;", Assert.Single(Righe(file["Eventi.csv"])[1..]), StringComparison.Ordinal);
        Assert.Contains("\"Vacanze\";;;;;;;", Righe(file["Liste.csv"]));
        Assert.DoesNotContain(file, f => Encoding.UTF8.GetString(f.Value).Contains("Quando scade", StringComparison.Ordinal));

        await bruno.Rifiutata(HttpStatusCode.Forbidden, "solo_amministratore", HttpMethod.Get, $"{Esportazioni}/{id}");
        await bruno.Rifiutata(HttpStatusCode.Forbidden, "solo_amministratore", HttpMethod.Post, Esportazioni, new { }, Persona.NuovaChiave());
        Assert.DoesNotContain(scena.Ambiente.Log.Righe, r => new[] { "Bolletta", "Dentista", "Inventat", "latte", "bolletta.pdf", "memoria-zip", "sig=" }.Any(t => r.Contains(t, StringComparison.Ordinal)));
    }

    [Fact]
    public async Task Confermato_il_pagamento_l_indice_dice_quale_documento_lo_prova()
    {
        await using var scena = await Prepara();
        var bolletta = await File(scena.Ambiente, scena.Anna, [.. Documenti.Pdf(Documenti.Bolletta), .. Guid.NewGuid().ToByteArray()], "b.pdf", FormatoFile.Pdf);
        await Consuma(scena.Ambiente);
        await scena.Ambiente.Deposito.Scrivi(scena.FamigliaId, [new Scrittura.Crea(new Pagamento
        {
            Id = Nuovo(),
            FamigliaId = scena.FamigliaId,
            Stato = StatoPagamento.Pagato,
            ImportoCentesimi = 5,
            AreaId = "area-casa",
            ContenutoId = bolletta,
            PagatoDa = scena.Chi.Membro!.Id,
            PagatoIl = new DateOnly(2026, 12, 1),
        })], Annulla);
        var (_, file) = await Esporta(scena);
        var riga = Assert.Single(Righe(file["Pagamenti.csv"])[1..]);
        Assert.StartsWith(";;0,05;\"EUR\";\"pagato\";;2026-12-01;\"Anna\";;;\"Casa\";\"\";\"Bollette/2026-12-10 Bolletta energia elettrica novembre 2026.pdf\";;", riga, StringComparison.Ordinal);
    }

    [Fact] // Titoli e nomi li scrive chiunque, o li dice un documento
    public async Task Titoli_e_aree_ostili_restano_dentro_la_loro_cartella()
    {
        await using var scena = await Prepara();
        var ambiente = scena.Ambiente;
        foreach (var nome in new[] { "../Fuori", "Contenuti.csv", "CON", "casa.", "=cmd" })
        {
            await scena.Anna.Crea("/v1/famiglia/aree", new { nome });
        }

        var aree = (await ambiente.Deposito.Elenca<Area>(scena.FamigliaId, Annulla)).ToDictionary(a => a.Valore.Nome, a => a.Valore.Id);
        (string Titolo, string? Area)[] casi =
            [("../../su", aree["../Fuori"]), ("a\\b", aree["Contenuti.csv"]), ("NUL", aree["CON"]), ("Uguale", aree["casa."]), ("uguale", aree["casa."]), ("=HYPERLINK(\"http://x\")", aree["=cmd"]), ("Sola", null)];
        foreach (var (titolo, area) in casi)
        {
            // I nomi si danno in ordine di identificativo: due contenuti nati nello stesso millesimo sono in un ordine qualsiasi, anche se poi sempre quello.
            ambiente.Orologio.Avanza(TimeSpan.FromMilliseconds(1));
            var id = await Nota(scena.Anna, titolo);
            await ambiente.Cambia(scena.FamigliaId, id, c => c with
            {
                Titolo = titolo,
                AreeIds = area is null ? [] : [area, "area-casa"],
                DataDocumento = new DateOnly(2026, 1, 2),
                Stato = StatoContenuto.Pronto,
            });
        }

        var (_, file) = await Esporta(scena);
        Assert.Equal(
            [
                "=cmd/2026-01-02 =HYPERLINK( http x ).txt", "Contenuti.csv", "Contenuti.csv (2)/2026-01-02 a b.txt", "Eventi.csv", "Fuori/2026-01-02 su.txt", "Liste.csv", "Pagamenti.csv",
                "Senza area/2026-01-02 Sola.txt", "_CON/2026-01-02 _NUL.txt", "casa (2)/2026-01-02 Uguale.txt", "casa (2)/2026-01-02 uguale (2).txt",
            ],
            file.Keys.Order(StringComparer.Ordinal));
        Assert.Equal(file["Contenuti.csv"], (await Esporta(scena)).File["Contenuti.csv"]);
        Assert.Contains("\"'=HYPERLINK(\"\"http://x\"\")\"", Encoding.UTF8.GetString(file["Contenuti.csv"]), StringComparison.Ordinal);
        Assert.Contains("\"'=cmd, Casa\"", Encoding.UTF8.GetString(file["Contenuti.csv"]), StringComparison.Ordinal);
    }

    [Fact]
    public async Task Una_sola_in_preparazione_anche_con_richieste_insieme()
    {
        await using var scena = await Prepara();
        var chiave = Persona.NuovaChiave();
        var create = await Task.WhenAll(Enumerable.Range(0, 6).Select(i => scena.Anna.Ok(HttpMethod.Post, Esportazioni, chiave: i < 2 ? chiave : Persona.NuovaChiave())));
        var id = Assert.Single(create.Select(Id).Distinct());
        await Consuma(scena.Ambiente);
        Assert.Equal("pronta", (string)(await Leggi(scena.Anna, id))["stato"]!);

        // Finita quella, se ne può chiedere un'altra. La stessa chiave restituisce la sua.
        var altra = Persona.NuovaChiave();
        var seconda = Id(await scena.Anna.Ok(HttpMethod.Post, Esportazioni, chiave: altra));
        Assert.NotEqual(id, seconda);
        await Consuma(scena.Ambiente);
        Assert.Equal((seconda, "pronta"), (Id(await scena.Anna.Ok(HttpMethod.Post, Esportazioni, chiave: altra)), (string)(await Leggi(scena.Anna, seconda))["stato"]!));
        await scena.Anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Post, Esportazioni);
    }

    [Fact]
    public async Task Un_altro_nucleo_non_la_vede()
    {
        await using var scena = await Prepara();
        var (esportazione, _) = await Esporta(scena);
        var altra = await Scena.NuovoNucleo(scena.Ambiente);
        await altra.Anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Get, $"{Esportazioni}/{Id(esportazione)}");
        Assert.NotEqual(Id(esportazione), Id(await altra.Anna.Crea(Esportazioni, new { })));
        await scena.Anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Get, $"{Esportazioni}/{Nuovo()}");
    }

    [Fact]
    public async Task Un_originale_che_manca_si_conta_e_non_ferma_gli_altri()
    {
        await using var scena = await Prepara();
        var manca = await File(scena.Ambiente, scena.Anna, Encoding.UTF8.GetBytes($"uno {Guid.NewGuid()}"), "uno.txt", FormatoFile.Testo);
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromMilliseconds(1)); // Le righe sono in ordine di identificativo.
        await File(scena.Ambiente, scena.Anna, Encoding.UTF8.GetBytes($"due {Guid.NewGuid()}"), "due.txt", FormatoFile.Testo);
        await scena.Ambiente.Archivio.Elimina(PercorsiFile.Originale(await scena.Leggi(manca)), Annulla);
        var (esportazione, file) = await Esporta(scena);
        Assert.Equal(1, (int)esportazione["fileMancanti"]!);
        Assert.Single(file, f => f.Key.EndsWith("due.txt.txt", StringComparison.Ordinal) || f.Key.EndsWith("due.txt", StringComparison.Ordinal));
        Assert.Equal(["no", "sì"], Righe(file["Contenuti.csv"])[1..].Select(r => r.Split(';')[1]));
    }

    [Fact]
    public async Task Un_guasto_si_riprova_e_all_ultimo_tentativo_si_fa_a_meno_di_quel_file()
    {
        await using var scena = await Prepara();
        await File(scena.Ambiente, scena.Anna, Encoding.UTF8.GetBytes($"uno {Guid.NewGuid()}"), "uno.txt", FormatoFile.Testo);
        var id = Id(await scena.Anna.Crea(Esportazioni, new { }));
        for (var tentativo = 1; tentativo <= Esportazione.MassimoTentativi; tentativo++)
        {
            scena.Ambiente.Archivio.ProssimoEsame = () => throw new IOException("segreto");
            var esito = await Esegui(scena, id);
            Assert.Equal(tentativo < Esportazione.MassimoTentativi ? TipoEsitoEsportazione.DaRiprovare : TipoEsitoEsportazione.Pronta, esito.Tipo);
        }

        var pronta = await Leggi(scena.Anna, id);
        Assert.Equal(1, (int)pronta["fileMancanti"]!);
        Assert.Equal(["Contenuti.csv", "Eventi.csv", "Liste.csv", "Pagamenti.csv"], (await Scarica(scena, pronta)).Keys.Order(StringComparer.Ordinal));
    }

    [Fact]
    public async Task Se_non_riesce_mai_diventa_errore_e_se_ne_puo_chiedere_un_altra()
    {
        await using var scena = await Prepara();
        var id = Id(await scena.Anna.Crea(Esportazioni, new { }));
        scena.Ambiente.Esportazioni.PrimaDiScrivere = () => throw new IOException("segreto");
        Assert.Equal(
            [TipoEsitoEsportazione.DaRiprovare, TipoEsitoEsportazione.DaRiprovare, TipoEsitoEsportazione.Fallita, TipoEsitoEsportazione.Superata],
            [(await Esegui(scena, id)).Tipo, (await Esegui(scena, id)).Tipo, (await Esegui(scena, id)).Tipo, (await Esegui(scena, id)).Tipo]);
        Assert.Equal(["creataIl", "id", "stato"], (await Leggi(scena.Anna, id)).Select(c => c.Key).Order());
        Assert.Equal("errore", (string)(await Leggi(scena.Anna, id))["stato"]!);
        scena.Ambiente.Esportazioni.PrimaDiScrivere = null;
        await Esporta(scena);
    }

    [Fact] // Il processo muore: nessuno segna l'esito
    public async Task Interrotta_a_ogni_scrittura_riprende_quando_scade_la_presa()
    {
        await using var scena = await Prepara();
        await Nota(scena.Anna, "resta");
        var id = Id(await scena.Anna.Crea(Esportazioni, new { }));

        // Muore prima di prenderla, poi due volte prima di dire che è pronta.
        scena.Ambiente.Deposito.ScrittureRimaste = 0;
        await Assert.ThrowsAsync<IOException>(() => Esegui(scena, id));
        for (var volta = 0; volta < 2; volta++)
        {
            scena.Ambiente.Deposito.ScrittureRimaste = 1;
            await Assert.ThrowsAsync<IOException>(() => Esegui(scena, id));
            scena.Ambiente.Deposito.ScrittureRimaste = int.MaxValue;
            var fermo = await Esegui(scena, id);
            Assert.Equal(TipoEsitoEsportazione.InCarico, fermo.Tipo);
            scena.Ambiente.Orologio.Avanza(fermo.Fra!.Value + TimeSpan.FromSeconds(1));
        }

        Assert.Equal(TipoEsitoEsportazione.Pronta, (await Esegui(scena, id)).Tipo);
        await scena.Anna.Accedi();
        await Scarica(scena, await Leggi(scena.Anna, id));

        // Scaduta, se ne vanno anche i file dei tentativi interrotti.
        scena.Ambiente.Orologio.Avanza(Esportazione.Permanenza);
        await Cura(scena);
        Assert.DoesNotContain(await Residui(scena.Ambiente, scena.FamigliaId), r => r.EndsWith(".zip", StringComparison.Ordinal));
    }

    [Fact]
    public async Task Se_muore_anche_l_ultima_volta_diventa_errore_senza_lasciare_file()
    {
        await using var scena = await Prepara();
        var id = Id(await scena.Anna.Crea(Esportazioni, new { }));
        for (var volta = 0; volta < Esportazione.MassimoTentativi; volta++)
        {
            scena.Ambiente.Deposito.ScrittureRimaste = 1;
            await Assert.ThrowsAsync<IOException>(() => Esegui(scena, id));
            scena.Ambiente.Deposito.ScrittureRimaste = int.MaxValue;
            scena.Ambiente.Orologio.Avanza(TimeSpan.FromMinutes(36));
        }

        Assert.Equal(TipoEsitoEsportazione.Fallita, (await Esegui(scena, id)).Tipo);
        Assert.DoesNotContain(await Residui(scena.Ambiente, scena.FamigliaId), r => r.EndsWith(".zip", StringComparison.Ordinal));
    }

    [Theory] // Il primo tentativo scrive il file senza riuscire a dirlo, gli altri falliscono prima
    [InlineData(false)]
    [InlineData(true)]
    public async Task In_errore_non_resta_il_file_di_un_tentativo_di_prima(bool archivioGuasto)
    {
        await using var scena = await Prepara();
        var id = Id(await scena.Anna.Crea(Esportazioni, new { }));
        scena.Ambiente.Deposito.ScrittureRimaste = 1;
        await Assert.ThrowsAsync<IOException>(() => Esegui(scena, id));
        scena.Ambiente.Deposito.ScrittureRimaste = int.MaxValue;
        Assert.True(await RestaLoZip());
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromMinutes(36));
        scena.Ambiente.Esportazioni.PrimaDiScrivere = () => throw new IOException("segreto");
        await Esegui(scena, id);
        scena.Ambiente.Esportazioni.EliminazioneGuasta = archivioGuasto;
        Assert.Equal(TipoEsitoEsportazione.Fallita, (await Esegui(scena, id)).Tipo);
        scena.Ambiente.Esportazioni.EliminazioneGuasta = false;
        Assert.Equal(archivioGuasto, await RestaLoZip());

        // Il job ci passa comunque, una volta sola.
        var nuclei = scena.Ambiente.Nuclei;
        Assert.Contains(await nuclei.EsportazioniInSospeso(default, scena.Ambiente.Orologio.GetUtcNow(), Annulla), e => e.Id == id);
        Assert.Empty((await Cura(scena)).Falliti);
        Assert.False(await RestaLoZip());
        Assert.DoesNotContain(await nuclei.EsportazioniInSospeso(default, scena.Ambiente.Orologio.GetUtcNow(), Annulla), e => e.Id == id);

        async Task<bool> RestaLoZip() => (await Residui(scena.Ambiente, scena.FamigliaId)).Any(r => r.EndsWith(".zip", StringComparison.Ordinal));
    }

    [Fact] // SPEC 7.2: la stessa chiave, la stessa risorsa
    public async Task Chi_ha_trovato_quella_in_corso_ripetendo_ritrova_quella()
    {
        await using var scena = await Prepara();
        var inCorso = Id(await scena.Anna.Crea(Esportazioni, new { }));
        var chiave = Persona.NuovaChiave();
        Assert.Equal(inCorso, Id(await scena.Anna.Ok(HttpMethod.Post, Esportazioni, chiave: chiave)));
        await Consuma(scena.Ambiente);
        var ripetuta = await scena.Anna.Ok(HttpMethod.Post, Esportazioni, chiave: chiave);
        Assert.Equal((inCorso, "pronta"), (Id(ripetuta), (string)ripetuta["stato"]!));
        Assert.NotEqual(inCorso, Id(await scena.Anna.Crea(Esportazioni, new { })));
    }

    [Fact]
    public async Task Dopo_due_giorni_scade_e_l_indirizzo_non_dura_piu_del_file()
    {
        await using var scena = await Prepara();
        var (pronta, _) = await Esporta(scena);
        var id = Id(pronta);
        var scade = (DateTimeOffset)pronta["scadeIl"]!;
        Assert.InRange((DateTimeOffset)pronta["download"]!["scadeIl"]! - scena.Ambiente.Orologio.GetUtcNow(), TimeSpan.FromMinutes(13), TimeSpan.FromMinutes(15));

        scena.Ambiente.Orologio.Avanza(scade - scena.Ambiente.Orologio.GetUtcNow() - TimeSpan.FromMinutes(5));
        await scena.Anna.Accedi();
        Assert.True((DateTimeOffset)(await Leggi(scena.Anna, id))["download"]!["scadeIl"]! <= scade);
        await Cura(scena);
        await Scarica(scena, await Leggi(scena.Anna, id));

        // Scaduta anche prima che passi il job.
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromMinutes(6));
        var prima = await Leggi(scena.Anna, id);
        Assert.Equal(("scaduta", null), ((string)prima["stato"]!, prima["download"]));
        Assert.Empty((await Cura(scena)).Falliti);
        Assert.Equal("scaduta", (string)(await Leggi(scena.Anna, id))["stato"]!);
        Assert.DoesNotContain(await Residui(scena.Ambiente, scena.FamigliaId), r => r.EndsWith(".zip", StringComparison.Ordinal));
    }

    [Fact]
    public async Task Se_il_messaggio_si_perde_la_riaccoda_il_job()
    {
        await using var scena = await Prepara();
        scena.Ambiente.Coda.Guasta = true;
        await scena.Anna.Rifiutata(HttpStatusCode.InternalServerError, "errore_interno", HttpMethod.Post, Esportazioni, chiave: Persona.NuovaChiave());
        scena.Ambiente.Coda.Guasta = false;
        var id = Id(await scena.Anna.Crea(Esportazioni, new { }));
        Assert.DoesNotContain(id, scena.Ambiente.Coda.Nuclei);
        await Cura(scena);
        Assert.DoesNotContain(id, scena.Ambiente.Coda.Nuclei);
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromHours(1));
        await Cura(scena);
        Assert.Contains(id, scena.Ambiente.Coda.Nuclei);
    }

    [Fact]
    public async Task La_memoria_non_cresce_con_i_file()
    {
        await using var scena = await Prepara();
        if (scena.Ambiente.Memoria is null)
        {
            Assert.Skip("Si misura con i file in memoria: sugli emulatori conterebbe anche la rete");
        }

        // Lo stesso file di 20 MB per 10 contenuti: se lo ZIP o gli originali restassero in memoria si vedrebbe.
        var grande = new byte[20 * 1024 * 1024];
        for (var i = 0; i < 10; i++)
        {
            var id = await Nota(scena.Anna, $"n{i}");
            await scena.Ambiente.Cambia(scena.FamigliaId, id, c => c with
            {
                Categoria = Categoria.Immagine,
                Testo = null,
                File = new FileContenuto { NomeOriginale = "g.jpg", Mime = "image/jpeg", Byte = grande.Length, Sha256 = "", Versione = Nuovo(), Estensione = "jpg" },
            });
            scena.Ambiente.Memoria.File[PercorsiFile.Originale(await scena.Leggi(id))] = grande;
        }

        var esportazione = Id(await scena.Anna.Crea(Esportazioni, new { }));
        var servizi = scena.Ambiente.Services;
        var nulla = new NelNulla();
        var esportatore = new Esportatore(
            scena.Ambiente.Deposito, scena.Ambiente.Nuclei, scena.Ambiente.Archivio, nulla, scena.Ambiente.Orologio);
        var esito = await esportatore.Prepara(new LavoroEsportazione(scena.FamigliaId, esportazione), Annulla);
        Assert.Equal((TipoEsitoEsportazione.Pronta, 10), (esito.Tipo, esito.File));
        Assert.True(nulla.Byte > 200L * 1024 * 1024);
        Assert.InRange(nulla.Massimo - nulla.Prima, long.MinValue, 60L * 1024 * 1024);
    }

    /// <summary>Conta ciò che arriva, lo butta e misura quanta memoria è in uso.</summary>
    private sealed class NelNulla : Stream, IArchivioEsportazioni
    {
        private long prossima;

        public long Byte { get; private set; }

        public long Prima { get; private set; }

        public long Massimo { get; private set; }

        public async Task<long> Scrivi(string percorso, Func<Stream, Task> scrivi, CancellationToken annulla)
        {
            Prima = Massimo = GC.GetTotalMemory(forceFullCollection: true);
            await scrivi(this);
            return Byte;
        }

        public Task<UrlLettura> FirmaLettura(string percorso, string nome, DateTimeOffset scadeIl, CancellationToken annulla) => throw new NotSupportedException();

        public Task EliminaCartella(string cartella, CancellationToken annulla) => Task.CompletedTask;

        public override void Write(byte[] buffer, int offset, int count)
        {
            Byte += count;
            if (Byte >= prossima)
            {
                prossima = Byte + (16 * 1024 * 1024);
                Massimo = Math.Max(Massimo, GC.GetTotalMemory(forceFullCollection: true));
            }
        }

        public override bool CanRead => false;

        public override bool CanSeek => false;

        public override bool CanWrite => true;

        public override long Length => throw new NotSupportedException();

        public override long Position { get => throw new NotSupportedException(); set => throw new NotSupportedException(); }

        public override void Flush()
        {
            // Niente da scrivere.
        }

        public override int Read(byte[] buffer, int offset, int count) => throw new NotSupportedException();

        public override long Seek(long offset, SeekOrigin origin) => throw new NotSupportedException();

        public override void SetLength(long value) => throw new NotSupportedException();
    }
}
