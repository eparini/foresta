using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;
using Foresta.Application;
using Foresta.Domain;
using Foresta.Infrastructure.Cosmos;
using Microsoft.Extensions.DependencyInjection;

namespace Foresta.Api.Tests;

/// <summary>Un nucleo con contenuti già elaborati, per le prove di ricerca e chat.</summary>
internal sealed record Scena(Ambiente Ambiente, Persona Anna, Chiamante Chi) : IAsyncDisposable
{
    private const string Contenuti = "/v1/contenuti";

    private static CancellationToken Annulla => TestContext.Current.CancellationToken;

    public string FamigliaId => Chi.FamigliaId;

    public ValueTask DisposeAsync() => Ambiente.DisposeAsync();

    public Task<EsitoIndice> Allinea(string id) => Ambiente.Services.GetRequiredService<Indicizzatore>().Allinea(new(FamigliaId, id), Annulla);

    public Task<EsitoRicerca> Cerca(Domanda domanda) => Ambiente.Services.GetRequiredService<Ricerca>().Cerca(Chi, domanda, Annulla);

    public async Task<string[]> Trovati(string testo) => [.. (await Cerca(new Domanda(testo))).Trovati.Select(t => t.Contenuto.Id)];

    /// <summary>F-SEZ-03, dall'API.</summary>
    public async Task<string[]> Elenco(string filtri) =>
        [.. (await Anna.Ok(HttpMethod.Get, $"{Contenuti}?{filtri}"))["voci"]!.AsArray().Select(v => (string)v!["id"]!)];

    public Task<IReadOnlyList<Frammento>> Frammenti(string id) => Ambiente.Frammenti.Di(FamigliaId, id, Annulla);

    public async Task<IndiceContenuto?> Indice(string id) =>
        (await Ambiente.Deposito.Leggi<IndiceContenuto>(FamigliaId, IndiceContenuto.IdDi(id), Annulla))?.Valore;

    public async Task<Contenuto> Leggi(string id) => (await Ambiente.Deposito.Leggi<Contenuto>(FamigliaId, id, Annulla))!.Valore;

    /// <summary>Com'è nel database del nucleo.</summary>
    public async Task<T?> Leggi<T>(string id) where T : class, IDocumento => (await Ambiente.Deposito.Leggi<T>(FamigliaId, id, Annulla))?.Valore;

    /// <summary>Anche quelle eliminate.</summary>
    public async Task<IReadOnlyList<VoceLista>> Voci(string listaId) => (await Leggi<Lista>(listaId))!.Voci;

    /// <summary>Un documento già elaborato, com'era prima che ci fosse la ricerca: testo estratto e nessun frammento.</summary>
    public async Task<string> Pronto(string titolo, string[] pagine, Func<Contenuto, Contenuto>? cambia = null)
    {
        var adesso = Ambiente.Orologio.GetUtcNow();
        var contenuto = new Contenuto
        {
            Id = Identificativo.Nuovo(adesso),
            FamigliaId = FamigliaId,
            Categoria = Categoria.Documento,
            Origine = Origine.File,
            Stato = StatoContenuto.Pronto,
            Titolo = titolo,
            File = new FileContenuto { NomeOriginale = "x.pdf", Mime = "application/pdf", Byte = 1, Sha256 = new string('0', 64), Versione = "V1", Estensione = "pdf" },
            DataRiferimento = adesso,
            CreatoDa = Chi.Membro!.Id,
            CreatoIl = adesso,
            AggiornatoIl = adesso,
        };
        contenuto = cambia?.Invoke(contenuto) ?? contenuto;
        await ScriviTesto(contenuto, "V1", pagine);
        await Ambiente.Deposito.Scrivi(FamigliaId, [new Scrittura.Crea(contenuto)], Annulla);
        return contenuto.Id;
    }

    public Task ScriviTesto(Contenuto contenuto, string versione, string[] pagine) =>
        Ambiente.Archivio.Salva(PercorsiFile.Testo(contenuto), JsonSerializer.SerializeToUtf8Bytes(new
        {
            schemaVersione = 1,
            versioneFile = versione,
            pagineTotali = pagine.Length,
            pagine = pagine.Select((t, i) => new { numero = i + 1, testo = t, origine = "file" }),
        }), "application/json", Annulla);

    public async Task Correggi(string id, object modifica)
    {
        var etag = (string)(await Anna.Ok(HttpMethod.Get, $"{Contenuti}/{id}"))["etag"]!;
        await Anna.Ok(HttpMethod.Patch, $"{Contenuti}/{id}", modifica, etag: etag);
    }

    public Task<EsitoPulizia> Job() => ActivatorUtilities.CreateInstance<Pulizia>(Ambiente.Services, new ModelloVettori(Ambiente.Vettori.Modello)).Esegui(Annulla);

    /// <summary>Un file di `eval/`.</summary>
    public static async Task<JsonNode> Eval(string nome)
    {
        var radice = new DirectoryInfo(AppContext.BaseDirectory);
        while (!File.Exists(Path.Combine(radice.FullName, "SPEC.md")))
        {
            radice = radice.Parent!;
        }

        return JsonNode.Parse(await File.ReadAllTextAsync(Path.Combine(radice.FullName, "eval", nome), Annulla))!;
    }

    /// <summary>Crea membri e documenti di `eval/`, già indicizzati.</summary>
    /// <returns>Gli identificativi dei membri per nome, e i nomi dei documenti per identificativo.</returns>
    public async Task<(Dictionary<string, string> Persone, Dictionary<string, string> Nomi)> Archivia(JsonNode eval, params JsonNode[] altri)
    {
        // Anna c'è già: con due persone dello stesso nome chi sia quella della domanda dipenderebbe dal caso.
        var persone = new Dictionary<string, string> { [Chi.Membro!.Nome] = Chi.Membro.Id };
        foreach (var nome in eval["membri"]!.AsArray().Select(m => (string)m!).Where(n => !persone.ContainsKey(n)))
        {
            persone[nome] = (string)(await Anna.Crea("/v1/famiglia/membri", new { nome, colore = "sole" }))["id"]!;
        }

        var nomi = new Dictionary<string, string>();
        foreach (var d in altri.Prepend(eval).SelectMany(e => e["documenti"]!.AsArray()))
        {
            var data = Valore<DateOnly>(d!["data"]);
            string[] pagine = [.. d["pagine"]!.AsArray().Select(p => (string)p!)];
            var id = await Pronto((string)d["titolo"]!, pagine, c => c with
            {
                TipoDocumento = Valore<TipoDocumento>(d["tipo"]),
                Riassunto = (string?)d["riassunto"],
                DataDocumento = data,
                PersoneIds = [.. (d["persone"]?.AsArray() ?? []).Select(p => persone[(string)p!])],
                AreeIds = [.. d["aree"]!.AsArray().Select(a => (string)a!)],
                DatiEstratti = new() { ImportoCentesimi = new TestoCercabile(pagine.FirstOrDefault() ?? "", data).Importi.FirstOrDefault(i => i.Certo)?.Centesimi },
            });
            await Allinea(id);
            nomi[id] = (string)d["id"]!;
        }

        return (persone, nomi);

        static T Valore<T>(JsonNode? nodo) => nodo.Deserialize<T>(FormatoJson.Opzioni)!;
    }

    /// <summary>
    /// Crea eventi e pagamenti di `eval/`. Gli anni sono spostati di quanti ne sono passati da `oggi`: le domande
    /// dicono "l'anno scorso".
    /// </summary>
    /// <returns>I nomi per identificativo.</returns>
    public async Task<Dictionary<string, string>> ArchiviaVoci(JsonNode eval)
    {
        var anni = Roma.Giorno(Ambiente.Orologio.GetUtcNow()).Year - DateOnly.Parse((string)eval["oggi"]!, CultureInfo.InvariantCulture).Year;
        var nomi = new Dictionary<string, string>();
        foreach (var p in eval["pagamenti"]!.AsArray())
        {
            var creato = await Anna.Crea("/v1/pagamenti", new
            {
                fornitore = (string)p!["fornitore"]!,
                causale = (string)p["causale"]!,
                importoCentesimi = (int)p["importoCentesimi"]!,
                areaId = (string)p["area"]!,
                scadenza = Data(p["scadenza"]),
                pagato = Data(p["pagatoIl"]) is { } pagatoIl ? new { pagatoIl } : null,
            });
            nomi[(string)creato["id"]!] = (string)p["id"]!;
        }

        foreach (var e in eval["eventi"]!.AsArray())
        {
            var creato = await Anna.Crea("/v1/eventi", new { titolo = (string)e!["titolo"]!, giorno = Data(e["giorno"]), ora = (string?)e["ora"] });
            nomi[(string)creato["id"]!] = (string)e["id"]!;
        }

        return nomi;

        string? Data(JsonNode? nodo) => nodo is null ? null
            : DateOnly.Parse((string)nodo!, CultureInfo.InvariantCulture).AddYears(anni).ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
    }

    /// <summary>
    /// Per chi tiene ferma una chiamata ai vettori mentre fa altro: su un emulatore lento può volerci più della
    /// scadenza normale.
    /// </summary>
    public static readonly (string Nome, string Valore)[] VettoriSenzaFretta = [("Elaborazione:TempoMassimo", "00:05:00"), ("Elaborazione:TempoVettori", "00:03:00")];

    /// <summary>Un ambiente a parte: l'orologio va avanti e il job vede tutti i nuclei.</summary>
    public static async Task<Scena> Prepara(string database, IReadOnlyDictionary<string, string>? valori = null)
    {
        var ambiente = new Ambiente { Database = database, CodaPropria = $"foresta-prove-{Guid.NewGuid():N}", Valori = valori ?? new Dictionary<string, string>() };
        await ambiente.InitializeAsync();
        return await NuovoNucleo(ambiente);
    }

    public static async Task<Scena> NuovoNucleo(Ambiente ambiente)
    {
        var (persona, famiglia) = await ambiente.EntraConFamiglia();
        var famigliaId = (string)famiglia["id"]!;
        var membro = Assert.Single(await ambiente.Deposito.Elenca<Membro>(famigliaId, Annulla)).Valore;
        var utente = (await ambiente.Deposito.Leggi<Utente>(membro.UtenteId!, membro.UtenteId!, Annulla))!.Valore;
        return new Scena(ambiente, persona, new Chiamante(utente, membro));
    }
}
