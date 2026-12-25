using System.Net;
using System.Text.RegularExpressions;
using Microsoft.AspNetCore.Http.Metadata;
using Microsoft.AspNetCore.Routing;
using Microsoft.Extensions.DependencyInjection;

namespace Foresta.Api.Tests;

public partial class ContrattoTest(Ambiente ambiente)
{
    [Fact]
    public void I_percorsi_sono_tutti_e_soli_quelli_del_contratto()
    {
        var cartella = new DirectoryInfo(AppContext.BaseDirectory);
        while (!File.Exists(Path.Combine(cartella!.FullName, "contracts", "openapi.yaml")))
        {
            cartella = cartella.Parent;
        }

        var contratto = new HashSet<string>();
        var (percorso, metodo) = ("", "");
        foreach (var riga in File.ReadLines(Path.Combine(cartella.FullName, "contracts", "openapi.yaml")))
        {
            if (RigaPercorso().Match(riga) is { Success: true } p)
            {
                percorso = p.Groups[1].Value;
            }
            else if (RigaMetodo().Match(riga) is { Success: true } m)
            {
                metodo = m.Groups[1].Value.ToUpperInvariant();
            }
            else if (RigaOperazione().Match(riga) is { Success: true } o)
            {
                contratto.Add($"{metodo} /v1{percorso} {o.Groups[1].Value}");
            }
        }

        var presenti = ambiente.Services.GetRequiredService<EndpointDataSource>().Endpoints.OfType<RouteEndpoint>()
            .Select(e => $"{e.Metadata.GetMetadata<HttpMethodMetadata>()!.HttpMethods.Single()} /{e.RoutePattern.RawText!.Trim('/')} {e.Metadata.GetMetadata<IEndpointNameMetadata>()?.EndpointName}")
            .ToList();
        Assert.Equal(contratto.Order(), presenti.Order());
    }

    /// <summary>Tutti i percorsi con un identificativo, anche quelli che si aggiungeranno.</summary>
    [Theory]
    [InlineData("a%5Cb")]
    [InlineData("a%23b")]
    [InlineData("a%3Fb")]
    [InlineData("a%2Fb")]
    [InlineData("%20")]
    [InlineData("%C3%A8")]
    [InlineData("estrazione-01JFRG00000000000000000000")]
    [InlineData("01jfrg00000000000000000000")]
    public async Task Un_identificativo_impossibile_non_esiste(string id)
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        var provati = 0;
        foreach (var percorso in ambiente.Services.GetRequiredService<EndpointDataSource>().Endpoints.OfType<RouteEndpoint>().Where(e => e.RoutePattern.Parameters.Count > 0))
        {
            var metodo = percorso.Metadata.GetMetadata<HttpMethodMetadata>()!.HttpMethods.Single();
            var corpo = percorso.Metadata.GetMetadata<IAcceptsMetadata>() is not null;
            var indirizzo = Parametro().Replace($"/{percorso.RoutePattern.RawText!.Trim('/')}", id);
            var risposta = await anna.Invia(new HttpMethod(metodo), indirizzo, corpo ? new { } : null, Persona.NuovaChiave(), "x");

            // Un corpo senza i campi richiesti si rifiuta prima di guardare l'indirizzo.
            Assert.True(
                risposta.StatusCode == HttpStatusCode.NotFound || (corpo && risposta.StatusCode == HttpStatusCode.BadRequest),
                $"{metodo} {indirizzo}: {(int)risposta.StatusCode}");
            provati++;
        }

        Assert.InRange(provati, 30, int.MaxValue);
    }

    [GeneratedRegex(@"\{\w+\}")]
    private static partial Regex Parametro();

    [GeneratedRegex("^  (/.*):$")]
    private static partial Regex RigaPercorso();

    [GeneratedRegex("^    (get|post|put|patch|delete):$")]
    private static partial Regex RigaMetodo();

    [GeneratedRegex("^      operationId: (.+)$")]
    private static partial Regex RigaOperazione();
}
