using System.Globalization;
using System.Text.Json;
using Foresta.Application;
using Foresta.Domain;
using Foresta.Infrastructure.Cosmos;

namespace Foresta.Api;

/// <summary>Il nome di ogni percorso è l'`operationId` del contratto.</summary>
internal static class PercorsiContenuti
{
    public static void MapContenuti(this IEndpointRouteBuilder percorsi)
    {
        percorsi.MapGet("/archivio/conteggi", (HttpContext http, ServizioContenuti servizio, CancellationToken annulla) =>
            servizio.Conta(http.Chiamante(), annulla)).RichiediChiamante().WithName("leggiConteggi");

        percorsi.MapDelete("/cestino", async (HttpContext http, ServizioCestino servizio, CancellationToken annulla) =>
        {
            await servizio.Svuota(http.Chiamante(), annulla);
            return Results.StatusCode(StatusCodes.Status202Accepted);
        }).RichiediChiamante().WithName("svuotaCestino");

        var contenuti = percorsi.MapGroup("/contenuti").RichiediChiamante();

        contenuti.MapGet("", async ([AsParameters] FiltriElenco filtri, HttpContext http, ServizioContenuti servizio, CancellationToken annulla) =>
        {
            var chi = http.Chiamante();
            var pagina = await servizio.Elenca(chi, filtri.Convalida(chi), filtri.Cursore, annulla);
            var riferimenti = await servizio.Riferimenti(chi, pagina.Voci, annulla);
            return new VistaPagina(pagina.Voci.Select(v => VistaSintesi.Di(v, riferimenti)), pagina.CursoreSuccessivo);
        }).WithName("elencaContenuti");

        contenuti.MapPost("", async (NuovoContenuto corpo, HttpContext http, ServizioContenuti servizio, CancellationToken annulla) =>
        {
            var creato = await servizio.Crea(http.Chiamante(), http.ChiaveRichiesta(corpo), corpo, annulla);
            return Results.Json(
                new VistaCreato(await Vista(servizio, http, creato.Contenuto, annulla), creato.Caricamento is { } c ? VistaCaricamento.Di(c) : null), statusCode: StatusCodes.Status201Created);
        }).WithName("creaContenuto");

        contenuti.MapGet("/{contenutoId}", async (string contenutoId, HttpContext http, ServizioContenuti servizio, CancellationToken annulla) =>
            await Vista(servizio, http, await servizio.Leggi(http.Chiamante(), contenutoId, annulla), annulla)).WithName("leggiContenuto");

        contenuti.MapPatch("/{contenutoId}", async (string contenutoId, ModificaContenuto corpo, HttpContext http, ServizioContenuti servizio, CancellationToken annulla) =>
            await Vista(servizio, http, await servizio.Modifica(http.Chiamante(), contenutoId, http.SeCorrisponde(), corpo, annulla), annulla)).WithName("modificaContenuto");

        contenuti.MapDelete("/{contenutoId}", async (string contenutoId, HttpContext http, ServizioCestino servizio, CancellationToken annulla) =>
        {
            await servizio.Elimina(http.Chiamante(), contenutoId, annulla);
            return Results.NoContent();
        }).WithName("eliminaContenuto");

        contenuti.MapPost("/{contenutoId}/caricamento", async (string contenutoId, HttpContext http, ServizioContenuti servizio, CancellationToken annulla) =>
            VistaCaricamento.Di(await servizio.RinnovaCaricamento(http.Chiamante(), contenutoId, annulla))).WithName("rinnovaCaricamento");

        contenuti.MapPost("/{contenutoId}/completa", async (string contenutoId, HttpContext http, ServizioContenuti servizio, CancellationToken annulla) =>
            Accettato(await Vista(servizio, http, await servizio.Completa(http.Chiamante(), contenutoId, annulla), annulla))).WithName("completaCaricamento");

        contenuti.MapGet("/{contenutoId}/file", (string contenutoId, string? variante, HttpContext http, ServizioContenuti servizio, CancellationToken annulla) =>
            servizio.UrlFile(http.Chiamante(), contenutoId, variante switch
            {
                null or "originale" => false,
                "anteprima" => true,
                _ => throw new DatiNonValidi("variante", "originale o anteprima"),
            }, annulla)).WithName("leggiUrlFile");

        contenuti.MapPost("/{contenutoId}/riprova", async (string contenutoId, HttpContext http, ServizioContenuti servizio, CancellationToken annulla) =>
            Accettato(await Vista(servizio, http, await servizio.Riprova(http.Chiamante(), contenutoId, annulla), annulla))).WithName("riprovaElaborazione");

        contenuti.MapPost("/{contenutoId}/ripristina", async (string contenutoId, HttpContext http, ServizioCestino cestino, ServizioContenuti servizio, CancellationToken annulla) =>
            await Vista(servizio, http, await cestino.Ripristina(http.Chiamante(), contenutoId, annulla), annulla)).WithName("ripristinaContenuto");
    }

    private static async Task<VistaContenuto> Vista(ServizioContenuti servizio, HttpContext http, Documento<Contenuto> contenuto, CancellationToken annulla) =>
        VistaContenuto.Di(contenuto, await servizio.Riferimenti(http.Chiamante(), [contenuto], annulla));

    private static IResult Accettato(VistaContenuto contenuto) => Results.Json(contenuto, statusCode: StatusCodes.Status202Accepted);
}

/// <summary>Parametri di `elencaContenuti`, ancora come testo: un valore sconosciuto risponde `400`.</summary>
internal sealed record FiltriElenco(
    string? Testo,
    string? Categoria,
    string? TipoDocumento,
    string? MembroId,
    string? AreaId,
    string[]? Stato,
    string? Dal,
    string? Al,
    string? LottoId,
    bool? Cestino,
    string? Cursore,
    int? Limite)
{
    /// <summary>Ogni parola è una condizione in più nella query.</summary>
    private const int MassimoParole = 10;

    public FiltroContenuti Convalida(Chiamante chi)
    {
        var convalida = new Convalida();
        var testo = Testo is null ? null : convalida.Testo("testo", Testo, 200, minimo: 2);
        var parole = (testo is null ? null : Frammentazione.Cercabile(testo))?.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries).Distinct(StringComparer.OrdinalIgnoreCase).ToArray() ?? [];
        convalida.Richiedi("testo", parole.Length <= MassimoParole, $"Al massimo {MassimoParole} parole");
        convalida.Richiedi("membroId", MembroId is null || Identificativo.Valido(MembroId), "ULID non valido");
        convalida.Richiedi("areaId", AreaId is null || Etichette.AreaValida(AreaId), "Area non valida");
        convalida.Richiedi("lottoId", LottoId is null || Identificativo.Valido(LottoId), "ULID non valido");
        convalida.Richiedi("limite", Limite is null or (>= 1 and <= 100), "Da 1 a 100");
        var filtro = new FiltroContenuti
        {
            Lettore = chi.Membro?.Id ?? throw new RegolaViolata("non_trovato"),
            Parole = parole,
            Categoria = Valore<Categoria>("categoria", Categoria),
            TipoDocumento = Valore<TipoDocumento>("tipoDocumento", TipoDocumento),
            MembroId = MembroId,
            AreaId = AreaId,
            Stati = [.. (Stato ?? []).Select(s => Valore<StatoContenuto>("stato", s)).OfType<StatoContenuto>().Distinct()],
            Dal = Data("dal", Dal),
            Al = Data("al", Al),
            LottoId = LottoId,
            Cestino = Cestino ?? false,
            Massimo = Limite ?? 30,
        };
        convalida.Concludi();
        return filtro;

        T? Valore<T>(string campo, string? inviato) where T : struct, Enum
        {
            if (inviato is null)
            {
                return null;
            }

            try
            {
                return JsonSerializer.SerializeToElement(inviato).Deserialize<T>(FormatoJson.Opzioni);
            }
            catch (JsonException)
            {
                convalida.Richiedi(campo, false, "Valore sconosciuto");
                return null;
            }
        }

        DateOnly? Data(string campo, string? inviata)
        {
            if (inviata is null)
            {
                return null;
            }

            // Fuori da questi anni non ci sono documenti, e il calcolo del giorno di Roma uscirebbe dal calendario.
            var valida = DateOnly.TryParseExact(inviata, "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var data) && DateAmmesse.Contiene(data.Year);
            convalida.Richiedi(campo, valida, "Data non valida, serve AAAA-MM-GG");
            return data;
        }
    }
}
