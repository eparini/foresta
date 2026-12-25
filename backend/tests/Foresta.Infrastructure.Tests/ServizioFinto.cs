using System.Net;
using System.Net.Sockets;
using System.Text;
using Azure.Core;
using Foresta.Infrastructure.Ai;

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
internal sealed class ServizioFinto : IDisposable
{
    public static readonly Uri Indirizzo = new("https://inventato.cognitiveservices.azure.com/");

    private static readonly string[] Ammessi = [Indirizzo.Host, "fcm.googleapis.com", "sts.googleapis.com", "iamcredentials.googleapis.com"];

    private readonly HttpListener server;
    private readonly Queue<Risposta> risposte;

    public ServizioFinto(params Risposta[] risposte)
    {
        this.risposte = new(risposte);
        (server, Locale) = Avvia();
        Http = new HttpClient(new Deviazione(Locale));
        _ = Servi();
    }

    private Uri Locale { get; }

    public HttpClient Http { get; }

    public List<Ricevuta> Ricevute { get; } = [];

    public ClientAzure Client => new(Http, Indirizzo, new IdentitaFinta());

    public void Dispose()
    {
        Http.Dispose();
        server.Close();
    }

    /// <summary>
    /// `HttpListener` non sa scegliersi una porta. Tra quando se ne trova una libera e quando la si usa può prenderla
    /// un'altra prova: allora se ne cerca un'altra.
    /// </summary>
    private static (HttpListener Server, Uri Locale) Avvia()
    {
        for (var tentativo = 1; ; tentativo++)
        {
            Uri locale;
            using (var libera = new TcpListener(IPAddress.Loopback, 0))
            {
                libera.Start();
                locale = new Uri($"http://localhost:{((IPEndPoint)libera.LocalEndpoint).Port}/");
            }

            var server = new HttpListener();
            server.Prefixes.Add(locale.ToString());
            try
            {
                server.Start();
                return (server, locale);
            }
            catch (HttpListenerException) when (tentativo < 20)
            {
                server.Close();
            }
        }
    }

    private async Task Servi()
    {
        try
        {
            while (true)
            {
                var contesto = await server.GetContextAsync();
                using var corpo = new MemoryStream();
                await contesto.Request.InputStream.CopyToAsync(corpo);
                Ricevute.Add(new(contesto.Request.HttpMethod, contesto.Request.RawUrl!, contesto.Request.ContentType, contesto.Request.Headers["Authorization"], corpo.ToArray(), contesto.Request.Headers["X-Host"]!));
                var risposta = risposte.Count > 0 ? risposte.Dequeue() : new Risposta(418);
                await Task.Delay(risposta.Prima);
                contesto.Response.StatusCode = risposta.Stato;
                contesto.Response.ContentType = risposta.Corpo.StartsWith("data: ", StringComparison.Ordinal) ? "text/event-stream" : "application/json";
                foreach (var (nome, valore) in risposta.Intestazioni)
                {
                    contesto.Response.Headers[nome] = valore;
                }

                await contesto.Response.OutputStream.WriteAsync(Encoding.UTF8.GetBytes(risposta.Corpo));
                contesto.Response.Close();
            }
        }
        catch (Exception e) when (e is HttpListenerException or ObjectDisposedException or InvalidOperationException)
        {
            // La prova è finita, o chi chiamava ha rinunciato.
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
