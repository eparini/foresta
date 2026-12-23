using System.Net;
using System.Net.Http.Json;
using System.Text.Json.Nodes;
using Microsoft.AspNetCore.Mvc.Testing;

namespace Foresta.Api.Tests;

public class SaluteTest(WebApplicationFactory<Program> fabbrica) : IClassFixture<WebApplicationFactory<Program>>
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
    public async Task Un_percorso_sconosciuto_risponde_problem_details()
    {
        var risposta = await fabbrica.CreateClient().GetAsync("/v1/inesistente", TestContext.Current.CancellationToken);

        Assert.Equal(HttpStatusCode.NotFound, risposta.StatusCode);
        Assert.Equal("application/problem+json", risposta.Content.Headers.ContentType?.MediaType);
    }
}
