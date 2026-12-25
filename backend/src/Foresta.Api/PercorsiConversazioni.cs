using System.Text.Json;
using System.Threading.Channels;
using Foresta.Application;
using Foresta.Domain;
using Microsoft.AspNetCore.Http.Features;
using Microsoft.AspNetCore.Http.Json;
using Microsoft.Extensions.Options;

namespace Foresta.Api;

/// <summary>Il nome di ogni percorso è l'`operationId` del contratto.</summary>
internal static class PercorsiConversazioni
{
    private const int LimitePredefinito = 30;

    public static void MapConversazioni(this IEndpointRouteBuilder percorsi)
    {
        var conversazioni = percorsi.MapGroup("/conversazioni").RichiediChiamante();

        conversazioni.MapGet("", async (string? cursore, int? limite, HttpContext http, ServizioConversazioni servizio, CancellationToken annulla) =>
        {
            var pagina = await servizio.Elenca(http.Chiamante(), cursore, Limite(limite), annulla);
            return new VistaPaginaConversazioni(pagina.Voci.Select(VistaConversazione.Di), pagina.Cursore);
        }).WithName("elencaConversazioni");

        conversazioni.MapPost("", async (HttpContext http, ServizioConversazioni servizio, CancellationToken annulla) =>
            Results.Json(
                VistaConversazione.Di(await servizio.Crea(http.Chiamante(), http.ChiaveRichiesta(""), annulla)), statusCode: StatusCodes.Status201Created))
            .WithName("creaConversazione");

        conversazioni.MapGet("/{conversazioneId}", async (
            string conversazioneId, string? cursore, int? limite, HttpContext http, ServizioConversazioni servizio, CancellationToken annulla) =>
        {
            var pagina = await servizio.Leggi(http.Chiamante(), conversazioneId, cursore, Limite(limite), annulla);
            return new VistaMessaggi(VistaConversazione.Di(pagina.Conversazione), pagina.Messaggi.Select(m => VistaMessaggio.Di(m, pagina.Citati)), pagina.Cursore);
        }).WithName("leggiConversazione");

        conversazioni.MapDelete("/{conversazioneId}", async (string conversazioneId, HttpContext http, ServizioConversazioni servizio, CancellationToken annulla) =>
        {
            await servizio.Elimina(http.Chiamante(), conversazioneId, annulla);
            return Results.NoContent();
        }).WithName("eliminaConversazione");

        conversazioni.MapPost("/{conversazioneId}/messaggi", async (
            string conversazioneId, NuovoMessaggio corpo, HttpContext http, RisposteInCorso risposte, ImpostazioniChat impostazioni, IOptions<JsonOptions> json, CancellationToken annulla) =>
        {
            var eventi = await risposte.Avvia(http.Chiamante(), conversazioneId, http.ChiaveRichiesta(corpo), corpo.Testo, annulla);
            await Trasmetti(http, eventi, impostazioni.Silenzio, json.Value.SerializerOptions, annulla);
        }).WithName("inviaMessaggio");
    }

    private static int Limite(int? richiesto) => richiesto is null or (>= 1 and <= 100) ? richiesto ?? LimitePredefinito : throw new DatiNonValidi("limite", "Da 1 a 100");

    private static async Task Trasmetti(HttpContext http, ChannelReader<EventoChat> eventi, TimeSpan silenzio, JsonSerializerOptions formato, CancellationToken annulla)
    {
        http.Response.ContentType = "text/event-stream";
        http.Response.Headers.CacheControl = "no-store";
        http.Response.Headers["X-Accel-Buffering"] = "no";
        http.Features.Get<IHttpResponseBodyFeature>()?.DisableBuffering();
        Task<bool>? attesa = null;
        try
        {
            while (true)
            {
                bool altri;
                try
                {
                    attesa ??= eventi.WaitToReadAsync(annulla).AsTask();
                    altri = await attesa.WaitAsync(silenzio, annulla);
                    attesa = null;
                }
                catch (TimeoutException)
                {
                    await http.Response.WriteAsync(": in corso\n\n", annulla);
                    await http.Response.Body.FlushAsync(annulla);
                    continue;
                }

                if (!altri)
                {
                    return;
                }

                while (eventi.TryRead(out var evento))
                {
                    // Il JSON non contiene a capo: uno per evento basta.
                    var vista = VistaEvento.Di(evento);
                    await http.Response.WriteAsync($"event: {vista.Nome}\ndata: {JsonSerializer.Serialize(vista, formato)}\n\n", annulla);
                }

                await http.Response.Body.FlushAsync(annulla);
            }
        }
        catch (Exception e) when (e is OperationCanceledException or IOException && annulla.IsCancellationRequested)
        {
            // L'app se n'è andata: la risposta continua e si salva da sola.
        }
    }
}
