namespace Foresta.Api;

internal static class Salute
{
    private static readonly string Versione =
        typeof(Salute).Assembly.GetName().Version?.ToString(3) ?? "0.0.0";

    public static void MapSalute(this IEndpointRouteBuilder percorsi) =>
        percorsi.MapGet("/salute", () => new Risposta("attivo", Versione)).WithName("verificaSalute");

    internal sealed record Risposta(string Stato, string Versione);
}
