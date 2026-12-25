using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using Foresta.Application;
using Foresta.Domain;
using Foresta.Infrastructure.Cosmos;
using Microsoft.Azure.Cosmos;

namespace Foresta.Infrastructure.Tests;

/// <summary>Il codice resta allineato agli esempi di SPEC.md e agli enum del contratto.</summary>
public partial class ModelloDatiTest
{
    private static readonly string Radice = TrovaRadice();

    [Theory]
    [InlineData("### 7.3 Contenuto", typeof(Contenuto))]
    [InlineData("### 7.4 Frammento", typeof(Frammento))]
    [InlineData("### 7.5 Evento", typeof(Evento))]
    [InlineData("### 7.6 Pagamento", typeof(Pagamento))]
    public void Gli_esempi_della_specifica_si_leggono_e_riscrivono_uguali(string titolo, Type tipo)
    {
        var spec = File.ReadAllText(Path.Combine(Radice, "SPEC.md"));
        var esempio = JsonNode.Parse(BloccoJson().Match(spec, spec.IndexOf(titolo, StringComparison.Ordinal)).Groups[1].Value)!.AsObject();

        var oggetto = JsonSerializer.Deserialize(esempio, tipo, FormatoJson.Opzioni);
        var riscritto = JsonSerializer.SerializeToNode(oggetto, tipo, FormatoJson.Opzioni)!.AsObject();

        foreach (var (nome, valore) in esempio)
        {
            Assert.True(riscritto.ContainsKey(nome), $"Manca {nome}");
            Assert.True(Uguali(valore, riscritto[nome]), $"{nome}: {valore} diverso da {riscritto[nome]}");
        }
    }

    [Theory]
    [InlineData(typeof(Categoria))]
    [InlineData(typeof(Origine))]
    [InlineData(typeof(StatoContenuto))]
    [InlineData(typeof(TipoDocumento))]
    [InlineData(typeof(Ruolo))]
    [InlineData(typeof(Colore))]
    [InlineData(typeof(IconaArea))]
    [InlineData(typeof(PassoElaborazione))]
    [InlineData(typeof(ErroreElaborazione))]
    [InlineData(typeof(TipoEvento))]
    [InlineData(typeof(StatoEvento))]
    [InlineData(typeof(StatoPagamento))]
    [InlineData(typeof(TipoVoce))]
    [InlineData(typeof(StatoEsportazione))]
    public void Gli_enum_coincidono_con_il_contratto(Type tipo)
    {
        var contratto = File.ReadAllText(Path.Combine(Radice, "contracts", "openapi.yaml"));
        var definizione = Regex.Match(contratto, $@"^    {tipo.Name}:\n(?:      .*\n)*?      enum: \[(.*)\]", RegexOptions.Multiline);
        Assert.True(definizione.Success, $"{tipo.Name} non trovato nel contratto");

        var attesi = definizione.Groups[1].Value.Split(", ").Order();
        var presenti = Enum.GetValues(tipo).Cast<object>()
            .Select(v => JsonSerializer.Serialize(v, tipo, FormatoJson.Opzioni).Trim('"')).Order();
        Assert.Equal(attesi, presenti);
    }

    [Fact] // SPEC 7.2
    public void Gli_istanti_si_salvano_in_utc_e_a_lunghezza_fissa()
    {
        var aRoma = new DateTimeOffset(2026, 12, 24, 0, 30, 0, TimeSpan.FromHours(1));
        Assert.Equal("\"2026-12-23T23:30:00.000Z\"", JsonSerializer.Serialize(aRoma, FormatoJson.Opzioni));
        Assert.Equal("\"2026-12-23T23:30:00.120Z\"", JsonSerializer.Serialize<DateTimeOffset?>(aRoma.AddMilliseconds(120), FormatoJson.Opzioni));
    }

    [Fact]
    public void I_contenitori_sono_quelli_della_specifica()
    {
        var spec = File.ReadAllText(Path.Combine(Radice, "SPEC.md"));
        var sezione = spec[spec.IndexOf("### 7.2", StringComparison.Ordinal)..spec.IndexOf("### 7.3", StringComparison.Ordinal)];
        var attesi = RigaContenitore().Matches(sezione).Select(m => (m.Groups[1].Value, m.Groups[2].Value));

        Assert.Equal(attesi, SchemaDatabase.Contenitori(testoItaliano: true).Select(c => (c.Id, c.PartitionKeyPath)));
    }

    /// <summary>L'emulatore ordina anche senza: solo Cosmos DB vero rifiuterebbe la query.</summary>
    [Fact]
    public void L_ordinamento_dei_contenuti_ha_i_suoi_indici_composti()
    {
        var indici = SchemaDatabase.Contenitori(testoItaliano: false).Single(c => c.Id == "contenuti").IndexingPolicy;
        Assert.Contains(indici.IncludedPaths, p => p.Path == "/*");
        Assert.Equal(["/creatoIl,/id", "/eliminatoIl,/id"], indici.CompositeIndexes.Select(i => string.Join(',', i.Select(c => c.Path))));
        Assert.All(indici.CompositeIndexes.SelectMany(i => i), c => Assert.Equal(CompositePathSortOrder.Descending, c.Order));
    }

    [Fact] // F-PAG-10
    public void L_ordinamento_dei_pagamenti_ha_i_suoi_indici_composti()
    {
        var indici = SchemaDatabase.Contenitori(testoItaliano: false).Single(c => c.Id == "pagamenti").IndexingPolicy;
        Assert.Single(indici.IncludedPaths, p => p.Path == "/*");
        Assert.Equal(
            ["/scadenza,/id Ascending", "/pagatoIl,/id Descending", "/creatoIl,/id Descending"],
            indici.CompositeIndexes.Select(i => $"{string.Join(',', i.Select(c => c.Path))} {i.Select(c => c.Order).Distinct().Single()}"));
    }

    [Theory] // SPEC 7.5
    [InlineData("\"16:30\"", true)]
    [InlineData("\"16:30:00\"", false)]
    [InlineData("\"9:30\"", false)]
    [InlineData("\"24:00\"", false)]
    [InlineData("930", false)]
    public void Le_ore_sono_sempre_ore_e_minuti(string json, bool valida)
    {
        if (valida)
        {
            Assert.Equal(json, JsonSerializer.Serialize(JsonSerializer.Deserialize<TimeOnly>(json, FormatoJson.Opzioni), FormatoJson.Opzioni));
        }
        else
        {
            Assert.Throws<JsonException>(() => JsonSerializer.Deserialize<TimeOnly>(json, FormatoJson.Opzioni));
        }
    }

    [Fact] // SPEC 7.4
    public void Il_vettore_ha_il_suo_indice_ed_e_escluso_da_quello_normale()
    {
        var frammenti = SchemaDatabase.Contenitori(testoItaliano: true).Single(c => c.Id == SchemaDatabase.Frammenti);

        var vettore = Assert.Single(frammenti.VectorEmbeddingPolicy.Embeddings);
        Assert.Equal((1536, DistanceFunction.Cosine), ((int)vettore.Dimensions, vettore.DistanceFunction));
        Assert.Equal(VectorIndexType.QuantizedFlat, Assert.Single(frammenti.IndexingPolicy.VectorIndexes).Type);
        Assert.Contains(frammenti.IndexingPolicy.ExcludedPaths, p => p.Path == "/vettore/*");
        Assert.Equal("it-IT", frammenti.FullTextPolicy.DefaultLanguage);
        Assert.Equal(["/testo", "/titolo"], frammenti.FullTextPolicy.FullTextPaths.Select(p => p.Path));
        Assert.Equal(["/testo", "/titolo"], frammenti.IndexingPolicy.FullTextIndexes.Select(p => p.Path));

        var senzaTesto = SchemaDatabase.Contenitori(testoItaliano: false).Single(c => c.Id == SchemaDatabase.Frammenti);
        Assert.Empty(senzaTesto.IndexingPolicy.FullTextIndexes);
    }

    /// <summary>Confronta gli istanti per valore: "…00Z" e "…00+00:00" sono lo stesso momento.</summary>
    private static bool Uguali(JsonNode? a, JsonNode? b)
    {
        if (a is JsonObject oggetto)
        {
            return b is JsonObject altro && oggetto.All(p => altro.ContainsKey(p.Key) && Uguali(p.Value, altro[p.Key]));
        }

        return JsonNode.DeepEquals(a, b)
            || (a?.GetValueKind() == JsonValueKind.String && b?.GetValueKind() == JsonValueKind.String
                && a.GetValue<string>().EndsWith('Z')
                && DateTimeOffset.TryParse(a.GetValue<string>(), out var x)
                && DateTimeOffset.TryParse(b.GetValue<string>(), out var y) && x == y);
    }

    private static string TrovaRadice()
    {
        var cartella = new DirectoryInfo(AppContext.BaseDirectory);
        while (cartella is not null && !File.Exists(Path.Combine(cartella.FullName, "SPEC.md")))
        {
            cartella = cartella.Parent;
        }

        return cartella?.FullName ?? throw new InvalidOperationException("SPEC.md non trovato");
    }

    [GeneratedRegex(@"```json\r?\n(.*?)```", RegexOptions.Singleline)]
    private static partial Regex BloccoJson();

    [GeneratedRegex(@"^\| `([a-z0-9-]+)` \| `(/\w+)` \|", RegexOptions.Multiline)]
    private static partial Regex RigaContenitore();
}
