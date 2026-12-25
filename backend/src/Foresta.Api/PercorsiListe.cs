using Foresta.Application;
using Foresta.Domain;

namespace Foresta.Api;

/// <summary>Il nome di ogni percorso è l'`operationId` del contratto.</summary>
internal static class PercorsiListe
{
    public static void MapListe(this IEndpointRouteBuilder percorsi)
    {
        var liste = percorsi.MapGroup("/liste").RichiediChiamante();

        liste.MapGet("", async (HttpContext http, ServizioListe servizio, CancellationToken annulla) =>
        {
            var (chi, noto) = (http.Chiamante(), http.SeDiverso());
            var elenco = await servizio.Elenca(chi, noto, annulla);
            http.Response.Headers.ETag = Intestazioni.TraVirgolette(elenco.Etag);
            if (elenco.Liste is null)
            {
                return Results.StatusCode(StatusCodes.Status304NotModified);
            }

            var nomi = await servizio.Nomi(chi, annulla);
            return Results.Ok(new VistaElencoListe(elenco.Liste.Select(l => VistaLista.Di(l, nomi))));
        }).WithName("elencaListe");

        liste.MapGet("/{listaId}", async (string listaId, HttpContext http, ServizioListe servizio, CancellationToken annulla) =>
        {
            var letta = await servizio.Leggi(http.Chiamante(), listaId, http.SeDiverso(), annulla);
            http.Response.Headers.ETag = Intestazioni.TraVirgolette(letta.Etag);
            return letta.Lista is null ? Results.StatusCode(StatusCodes.Status304NotModified) : Results.Ok(await Vista(servizio, http, letta.Lista, annulla));
        }).WithName("leggiLista");

        liste.MapPut("/{listaId}", async (string listaId, NomeLista corpo, HttpContext http, ServizioListe servizio, CancellationToken annulla) =>
            await Vista(servizio, http, await servizio.Salva(http.Chiamante(), listaId, corpo.Nome, annulla), annulla)).WithName("salvaLista");

        liste.MapDelete("/{listaId}", async (string listaId, HttpContext http, ServizioListe servizio, CancellationToken annulla) =>
        {
            await servizio.Elimina(http.Chiamante(), listaId, annulla);
            return Results.NoContent();
        }).WithName("eliminaLista");

        liste.MapPost("/{listaId}/ripristina", async (string listaId, HttpContext http, ServizioListe servizio, CancellationToken annulla) =>
            await Vista(servizio, http, await servizio.Ripristina(http.Chiamante(), listaId, annulla), annulla)).WithName("ripristinaLista");

        liste.MapPost("/{listaId}/modifiche", async (string listaId, ModificheVoci corpo, HttpContext http, ServizioListe servizio, CancellationToken annulla) =>
            await Vista(servizio, http, await servizio.Modifica(http.Chiamante(), listaId, corpo, annulla), annulla)).WithName("modificaVoci");
    }

    private static async Task<VistaLista> Vista(ServizioListe servizio, HttpContext http, Documento<Lista> lista, CancellationToken annulla) =>
        VistaLista.Di(lista, await servizio.Nomi(http.Chiamante(), annulla));
}

internal sealed record NomeLista(string Nome);

internal sealed record VistaElencoListe(IEnumerable<VistaLista> Liste);

/// <summary>`Lista` nel contratto.</summary>
internal sealed record VistaLista(string Id, string Nome, IEnumerable<VistaVoceLista> Voci, DateTimeOffset AggiornataIl, string Etag)
{
    public static VistaLista Di(Documento<Lista> lista, IReadOnlyDictionary<string, string> nomi) => new(
        lista.Valore.Id, lista.Valore.Nome, lista.Valore.Presenti().Select(v => VistaVoceLista.Di(v, nomi)), lista.Valore.AggiornatoIl, Intestazioni.TraVirgolette(lista.Etag));
}

internal sealed record VistaVoceLista(string Id, string Testo, string? Quantita, bool Spuntata, VistaAutore CreataDa, VistaAutore? SpuntataDa)
{
    public static VistaVoceLista Di(VoceLista v, IReadOnlyDictionary<string, string> nomi) => new(
        v.Id, v.Testo, v.Quantita, v.Spuntata, VistaAutore.Di(v.CreataDa, nomi), v.SpuntataDa is { } membro ? VistaAutore.Di(membro, nomi) : null);
}
