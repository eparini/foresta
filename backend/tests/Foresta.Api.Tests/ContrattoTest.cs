using System.Text.RegularExpressions;
using Microsoft.AspNetCore.Routing;
using Microsoft.Extensions.DependencyInjection;

namespace Foresta.Api.Tests;

public partial class ContrattoTest(Ambiente ambiente)
{
    [Fact]
    public void Ogni_percorso_esiste_nel_contratto_con_lo_stesso_nome()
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
        Assert.Equal(20, presenti.Count);
        Assert.Empty(presenti.Except(contratto));
    }

    [GeneratedRegex("^  (/.*):$")]
    private static partial Regex RigaPercorso();

    [GeneratedRegex("^    (get|post|put|patch|delete):$")]
    private static partial Regex RigaMetodo();

    [GeneratedRegex("^      operationId: (.+)$")]
    private static partial Regex RigaOperazione();
}
