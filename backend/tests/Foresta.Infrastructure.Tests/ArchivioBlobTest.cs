using System.Net;
using System.Text;
using System.Web;
using Azure.Core;
using Azure.Core.Pipeline;
using Azure.Storage.Blobs;

namespace Foresta.Infrastructure.Tests;

/// <summary>SPEC 11: in Azure non ci sono chiavi, si firma con la delega. Azure è finto: nessuna risorsa reale.</summary>
public class ArchivioBlobTest
{
    [Fact]
    public async Task In_azure_firma_con_una_chiave_di_delega_per_un_solo_file()
    {
        var annulla = TestContext.Current.CancellationToken;
        var azure = new AzureFinto();
        var servizio = new BlobServiceClient(
            new Uri("https://prova.blob.core.windows.net"), new Identita(), new BlobClientOptions { Transport = new HttpClientTransport(new HttpClient(azure)) });
        using var archivio = new ArchivioBlob(servizio, TimeProvider.System);

        var scadeIl = DateTimeOffset.UtcNow.AddMinutes(15);
        var scrittura = await archivio.FirmaScrittura("F/C/caricamento", "application/pdf", scadeIl, annulla);
        var lettura = await archivio.FirmaLettura("F/C/originale.pdf", "application/pdf", scadeIl, annulla);

        Assert.StartsWith("https://prova.blob.core.windows.net/contenuti/F/C/caricamento?", scrittura.Url);
        var firma = HttpUtility.ParseQueryString(new Uri(scrittura.Url).Query);
        Assert.Equal(("w", "b", "https", "identita"), (firma["sp"], firma["sr"], firma["spr"], firma["skoid"]));
        Assert.Equal(scrittura.ScadeIl, DateTimeOffset.Parse(firma["se"]!));
        Assert.Equal("BlockBlob", scrittura.Intestazioni["x-ms-blob-type"]);
        firma = HttpUtility.ParseQueryString(new Uri(lettura.Url).Query);
        Assert.Equal(("r", "application/pdf", "attachment"), (firma["sp"], firma["rsct"], firma["rscd"]));

        // La chiave si riusa finché copre la scadenza della firma.
        Assert.Equal(1, azure.Richieste);
        await archivio.FirmaLettura("F/C/originale.pdf", "application/pdf", DateTimeOffset.UtcNow.AddDays(2), annulla);
        Assert.Equal(2, azure.Richieste);
    }

    private sealed class Identita : TokenCredential
    {
        public override AccessToken GetToken(TokenRequestContext contesto, CancellationToken annulla) => new("prova", DateTimeOffset.MaxValue);

        public override ValueTask<AccessToken> GetTokenAsync(TokenRequestContext contesto, CancellationToken annulla) => new(GetToken(contesto, annulla));
    }

    private sealed class AzureFinto : HttpMessageHandler
    {
        public int Richieste { get; private set; }

        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage richiesta, CancellationToken annulla)
        {
            Assert.Contains("comp=userdelegationkey", richiesta.RequestUri!.Query);
            Richieste++;
            var fine = DateTimeOffset.UtcNow.AddDays(1).ToString("yyyy-MM-ddTHH:mm:ssZ");
            var xml = $"""
                <?xml version="1.0" encoding="utf-8"?><UserDelegationKey><SignedOid>identita</SignedOid><SignedTid>tenant</SignedTid>
                <SignedStart>2026-01-01T00:00:00Z</SignedStart><SignedExpiry>{fine}</SignedExpiry><SignedService>b</SignedService>
                <SignedVersion>2024-11-04</SignedVersion><Value>{Convert.ToBase64String(new byte[32])}</Value></UserDelegationKey>
                """;
            return Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent(xml, Encoding.UTF8, "application/xml") });
        }
    }
}
