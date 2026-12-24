using System.Net;
using System.Net.Http.Json;
using System.Text.Json.Nodes;
using Microsoft.AspNetCore.Hosting;

namespace Foresta.Api.Tests;

public class SaluteTest(Ambiente fabbrica)
{
    [Fact]
    public async Task Risponde_attivo()
    {
        var corpo = await fabbrica.CreateClient()
            .GetFromJsonAsync<JsonObject>("/v1/salute", TestContext.Current.CancellationToken);

        Assert.Equal("attivo", (string?)corpo!["stato"]);
        Assert.NotNull(corpo["versione"]);
    }

    [Fact]
    public void Una_configurazione_incompleta_ferma_l_avvio()
    {
        foreach (var nome in new[] { "Cosmos:Endpoint", "File:Endpoint", "Code:Endpoint", "Google:ClientId", "Foresta:ChiaveSessioni" })
        {
            using var incompleta = fabbrica.WithWebHostBuilder(b => b.UseSetting(nome, ""));
            Assert.Contains(nome, Assert.Throws<InvalidOperationException>(() => incompleta.CreateClient()).Message);
        }
    }

    [Fact]
    public async Task Un_percorso_sconosciuto_risponde_problem_details()
    {
        var risposta = await fabbrica.CreateClient().GetAsync("/v1/inesistente", TestContext.Current.CancellationToken);

        Assert.Equal(HttpStatusCode.NotFound, risposta.StatusCode);
        Assert.Equal("application/problem+json", risposta.Content.Headers.ContentType?.MediaType);
    }
}
