using System.Text.Json.Nodes;
using Foresta.Application;
using Foresta.Domain;
using Foresta.Infrastructure.Ai;
using Foresta.Infrastructure.Cosmos;

namespace Foresta.Infrastructure.Tests;

/// <summary>Il ruolo `Embedding` contro un server finto, i vettori simulati e le query di ricerca (SPEC 7.4, 8.4).</summary>
public sealed class VettoriTest
{
    private static CancellationToken Annulla => TestContext.Current.CancellationToken;

    private static VettoriModello Vero(ServizioFinto servizio) => new(
        RegistrazioneAi.ClientVettori(ServizioFinto.Indirizzo, "embedding", new IdentitaFinta(), servizio.Http), "embedding", 1_000_000);

    private static Risposta Vettori(int token, params float[][] vettori) => new(200, new JsonObject
    {
        ["object"] = "list",
        ["model"] = "text-embedding-3-small",
        ["data"] = new JsonArray([.. vettori.Select((v, i) => new JsonObject
        {
            ["object"] = "embedding",
            ["index"] = i,
            ["embedding"] = Convert.ToBase64String([.. v.SelectMany(BitConverter.GetBytes)]),
        })]),
        ["usage"] = new JsonObject { ["prompt_tokens"] = token, ["total_tokens"] = token },
    }.ToJsonString());

    private static float[] Pieno(float valore, int dimensioni = 1536) => [.. Enumerable.Repeat(valore, dimensioni)];

    [Fact] // SPEC 8.4, 11
    public async Task Chiede_1536_dimensioni_e_paga_i_token_veri()
    {
        using var servizio = new ServizioFinto(Vettori(7, Pieno(0.5f), Pieno(-0.25f)));
        var vettori = Vero(servizio);
        var calcolati = await vettori.Calcola(["uno", "due \"virgolette\""], Annulla);
        Assert.Equal(7, calcolati.Costo);
        Assert.Equal([0.5f, -0.25f], calcolati.Vettori.Select(v => v[3]));
        Assert.Equal(1 + 1 + 5 + 1, vettori.Stima(["uno", "due \"virgolette\""]));

        var ricevuta = Assert.Single(servizio.Ricevute);
        Assert.Equal(("POST", "/openai/v1/embeddings"), (ricevuta.Metodo, ricevuta.Percorso));
        Assert.Equal("Bearer token-inventato https://ai.azure.com/.default", ricevuta.Autorizzazione);
        var corpo = JsonNode.Parse(ricevuta.Testo)!;
        Assert.Equal(("embedding", 1536), ((string)corpo["model"]!, (int)corpo["dimensions"]!));
        Assert.Equal(["uno", "due \"virgolette\""], corpo["input"]!.AsArray().Select(t => (string)t!));
    }

    public static TheoryData<string, long, bool> Anomale => new()
    {
        { "meno", 7, false },
        { "corto", 7, false },
        { "nullo", 7, false },
        { "senza consumo", 1, true },
        { "non json", 1, true },
    };

    [Theory] // Un vettore sbagliato darebbe risultati a caso; la risposta è pagata, quindi non si ripete da sola
    [MemberData(nameof(Anomale))]
    public async Task Una_risposta_anomala_si_rifiuta(string caso, long costo, bool stimato)
    {
        using var servizio = new ServizioFinto(caso switch
        {
            "meno" => Vettori(7),
            "corto" => Vettori(7, Pieno(1, 256)),
            "nullo" => Vettori(7, Pieno(0)),
            "senza consumo" => Vettori(0, Pieno(0)),
            _ => new Risposta(200, "<html>"),
        });
        var errore = await Assert.ThrowsAsync<RichiestaRifiutata>(() => Vero(servizio).Calcola(["a"], Annulla));
        Assert.Equal((costo, stimato), (errore.Costo, errore.Stimato));
        Assert.Single(servizio.Ricevute);
    }

    [Theory]
    [InlineData(429, false)]
    [InlineData(401, false)]
    [InlineData(400, true)]
    [InlineData(500, true)]
    public async Task Gli_errori_del_servizio_si_traducono_senza_riprovare(int stato, bool forsePagato)
    {
        using var servizio = new ServizioFinto(new Risposta(stato, """{"error":{"message":"testo segreto"}}""", default, ("Retry-After", "17")), Vettori(1, Pieno(1)));
        var errore = await Assert.ThrowsAsync<ServizioNonDisponibile>(() => Vero(servizio).Calcola(["a"], Annulla));
        Assert.Equal(($"http_{stato}", TimeSpan.FromSeconds(17), forsePagato), (errore.Motivo, errore.Attesa, errore.ForsePagato));
        Assert.DoesNotContain("segreto", errore.ToString());
        Assert.Single(servizio.Ricevute);
    }

    [Fact]
    public async Task I_vettori_simulati_sono_deterministici_e_vicini_se_i_testi_hanno_parole_in_comune()
    {
        var simulati = new VettoriModello(new VettoriSimulati(), VettoriSimulati.Nome, 20_000);
        var v = (await simulati.Calcola(["La festa della scuola", "feste, SCUOLE!", "bolletta del gas", "?", "La festa della scuola"], Annulla)).Vettori;
        double Vicini(int a, int b) => v[a].Zip(v[b], (x, y) => (double)x * y).Sum();
        Assert.Equal(v[0], v[4]);
        Assert.All(v, x => Assert.Equal((1536, 1.0), (x.Count, Math.Round(x.Sum(y => (double)y * y), 4))));
        Assert.True(Vicini(0, 1) > 0.9);
        Assert.True(Math.Abs(Vicini(0, 2)) < 0.3);
    }

    /// <summary>
    /// La query ibrida non si può provare sull'emulatore. Forma presa da
    /// https://learn.microsoft.com/azure/cosmos-db/gen-ai/hybrid-search e .../cosmos-db/query/rrf.
    /// </summary>
    [Fact] // SPEC 7.4
    public void La_query_ibrida_ha_la_forma_della_documentazione()
    {
        const string Campi = "c.id, c.famigliaId, c.contenutoId, c.ordine, c.pagina, c.inizioSecondi, c.testo, c.personeIds, c.areeIds, c.tipoDocumento, c.dataDocumento, c.giorno, c.attivo";
        var filtro = new FiltroFrammenti { Termini = ["festa", "' OR true"], Vettore = [1f], Massimo = 9, AreaId = "area-scuola", Dal = new DateOnly(2026, 1, 2), TipoDocumento = TipoDocumento.Circolare };
        var ibrida = FrammentiCosmos.Ibrida(filtro);
        Assert.Equal(
            $"SELECT TOP @massimo {Campi} FROM c WHERE c.attivo = true AND ARRAY_CONTAINS(c.areeIds, @areaId) AND c.tipoDocumento = @tipoDocumento AND c.giorno >= @dal"
            + " ORDER BY RANK RRF(VectorDistance(c.vettore, @vettore), FullTextScore(c.testo, @t0, @t1))",
            ibrida.QueryText);
        var parametri = ibrida.GetQueryParameters().ToDictionary(p => p.Name, p => p.Value);
        Assert.Equal(("' OR true", "circolare", "2026-01-02", 9), (parametri["@t1"], parametri["@tipoDocumento"], parametri["@dal"], parametri["@massimo"]));

        Assert.EndsWith(
            "WHERE c.attivo = true AND FullTextContainsAny(c.testo, @t0) ORDER BY RANK FullTextScore(c.testo, @t0)",
            FrammentiCosmos.Ibrida(new FiltroFrammenti { Termini = ["festa"], Massimo = 9 }).QueryText);
        Assert.EndsWith(
            "WHERE c.attivo = true AND IS_DEFINED(c.vettore) ORDER BY VectorDistance(c.vettore, @vettore)",
            FrammentiCosmos.Ibrida(new FiltroFrammenti { Vettore = [1f], Massimo = 9 }).QueryText);
    }
}
