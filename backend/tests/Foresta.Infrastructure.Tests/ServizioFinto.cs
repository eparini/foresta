using System.Net;
using System.Text;
using Azure.Core;
using Foresta.Infrastructure.Ai;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Http;
using Microsoft.AspNetCore.Http.Features;
using Microsoft.Extensions.Hosting;

namespace Foresta.Infrastructure.Tests;

/// <summary>Ciò che il servizio ha ricevuto.</summary>
/// <param name="Host">A chi era diretta.</param>
internal sealed record Ricevuta(string Metodo, string Percorso, string? Tipo, string? Autorizzazione, byte[] Corpo, string Host)
{
    public string Testo => Encoding.UTF8.GetString(Corpo);
}

/// <param name="Prima">Quanto far aspettare chi chiama.</param>
internal sealed record Risposta(int Stato, string Corpo = "", TimeSpan Prima = default, params (string Nome, string Valore)[] Intestazioni);

/// <summary>
/// Un server HTTP vero, su questo computer, al posto dei servizi di Azure e di Google. Le richieste dirette a
/// <see cref="Ammessi"/> arrivano qui; verso qualsiasi altro indirizzo falliscono, quindi nessuna prova
/// può raggiungere un servizio vero.
/// </summary>
/// <remarks>
/// Non con `HttpListener`: su Linux chiude due volte una risposta senza corpo, il client trova il resto al posto della
/// risposta seguente e lascia la connessione, e chi serviva moriva scrivendoci. Da lì nessuno rispondeva più.
/// </remarks>
internal sealed class ServizioFinto : IDisposable
{
    public static readonly Uri Indirizzo = new("https://inventato.cognitiveservices.azure.com/");

    private static readonly string[] Ammessi = [Indirizzo.Host, "fcm.googleapis.com", "sts.googleapis.com", "iamcredentials.googleapis.com"];

    private readonly WebApplication server;
    private readonly Queue<Risposta> risposte;

    public ServizioFinto(params Risposta[] risposte)
    {
        this.risposte = new(risposte);
        var costruttore = WebApplication.CreateEmptyBuilder(new());
        costruttore.WebHost.UseKestrelCore().ConfigureKestrel(k => k.Listen(IPAddress.Loopback, 0));
        server = costruttore.Build();
        server.Run(Servi);
        server.Start();
        Http = new HttpClient(new Deviazione(new Uri(server.Urls.Single())));
    }

    public HttpClient Http { get; }

    public List<Ricevuta> Ricevute { get; } = [];

    public ClientAzure Client => new(Http, Indirizzo, new IdentitaFinta());

    public void Dispose()
    {
        // Le richieste ancora aperte si interrompono con il client: non c'è altro da aspettare.
        Http.Dispose();
        ((IDisposable)server).Dispose();
    }

    private async Task Servi(HttpContext contesto)
    {
        var richiesta = contesto.Request;
        using var corpo = new MemoryStream();
        await richiesta.Body.CopyToAsync(corpo, contesto.RequestAborted);
        Risposta risposta;
        lock (risposte)
        {
            Ricevute.Add(new(richiesta.Method, contesto.Features.GetRequiredFeature<IHttpRequestFeature>().RawTarget, richiesta.ContentType, richiesta.Headers.Authorization, corpo.ToArray(), richiesta.Headers["X-Host"]!));
            risposta = risposte.Count > 0 ? risposte.Dequeue() : new Risposta(418);
        }

        await Task.Delay(risposta.Prima, contesto.RequestAborted);
        contesto.Response.StatusCode = risposta.Stato;
        foreach (var (nome, valore) in risposta.Intestazioni)
        {
            contesto.Response.Headers[nome] = valore;
        }

        if (risposta.Corpo.Length > 0)
        {
            contesto.Response.ContentType = risposta.Corpo.StartsWith("data: ", StringComparison.Ordinal) ? "text/event-stream" : "application/json";
            await contesto.Response.WriteAsync(risposta.Corpo, contesto.RequestAborted);
        }
    }

    private sealed class Deviazione(Uri locale) : DelegatingHandler(new SocketsHttpHandler { AllowAutoRedirect = false, UseProxy = false })
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            Assert.Contains(request.RequestUri!.Host, Ammessi);
            Assert.Equal(Uri.UriSchemeHttps, request.RequestUri.Scheme);
            request.Headers.Add("X-Host", request.RequestUri.Host);
            request.RequestUri = new Uri(locale, request.RequestUri.PathAndQuery);
            return base.SendAsync(request, cancellationToken);
        }
    }
}

internal sealed class IdentitaFinta : TokenCredential
{
    public override AccessToken GetToken(TokenRequestContext requestContext, CancellationToken cancellationToken) =>
        new("token-inventato " + requestContext.Scopes[0], DateTimeOffset.MaxValue);

    public override ValueTask<AccessToken> GetTokenAsync(TokenRequestContext requestContext, CancellationToken cancellationToken) =>
        new(GetToken(requestContext, cancellationToken));
}
