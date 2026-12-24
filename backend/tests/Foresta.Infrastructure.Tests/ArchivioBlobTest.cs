using System.Net;
using System.Text;
using System.Web;
using Azure.Core;
using Azure.Core.Pipeline;
using Azure.Storage.Blobs;
using Foresta.Application;

namespace Foresta.Infrastructure.Tests;

/// <summary>SPEC 11: in Azure non ci sono chiavi, si firma con la delega. Azure è finto: nessuna risorsa reale.</summary>
public class ArchivioBlobTest
{
    [Fact]
    public async Task In_azure_firma_con_una_chiave_di_delega_per_un_solo_file()
    {
        var annulla = TestContext.Current.CancellationToken;
        var azure = new AzureFinto();
        using var archivio = Archivio(azure);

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

    [Theory] // SPEC 7.1
    [InlineData("success", 7L, 7L)]
    [InlineData("success", 0L, 0L)]
    [InlineData("pending", 0L, null)]
    [InlineData("failed", 0L, null)]
    [InlineData("aborted", 0L, null)]
    public async Task Una_copia_vale_solo_se_e_conclusa(string stato, long dimensione, long? attesi)
    {
        using var archivio = Archivio(new CopiaFinta(HttpStatusCode.Accepted, stato, dimensione));
        var copia = archivio.Copia("F/C/caricamento", "\"v1\"", "F/C/originale-1.pdf", TestContext.Current.CancellationToken);
        if (attesi is { } byteAttesi)
        {
            Assert.Equal(byteAttesi, await copia);
        }
        else
        {
            await Assert.ThrowsAsync<IOException>(() => copia);
        }
    }

    [Theory]
    [InlineData(HttpStatusCode.NotFound, true)]
    [InlineData(HttpStatusCode.PreconditionFailed, false)]
    [InlineData(HttpStatusCode.Conflict, false)]
    public async Task Una_copia_segnala_se_l_origine_e_cambiata(HttpStatusCode risposta, bool mancante)
    {
        using var archivio = Archivio(new CopiaFinta(risposta, "", 0));
        var errore = await Assert.ThrowsAsync<FileCambiato>(() =>
            archivio.Copia("F/C/caricamento", "\"v1\"", "F/C/originale-1.pdf", TestContext.Current.CancellationToken));
        Assert.Equal(mancante, errore.Mancante);
    }

    private static ArchivioBlob Archivio(HttpMessageHandler azure) => new(
        new BlobServiceClient(
            new Uri("https://prova.blob.core.windows.net"), new Identita(), new BlobClientOptions { Transport = new HttpClientTransport(new HttpClient(azure)) }),
        TimeProvider.System);

    /// <summary>Accetta solo una copia sincrona, di quella versione e su un nome che non esiste.</summary>
    private sealed class CopiaFinta(HttpStatusCode risposta, string stato, long dimensione) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage richiesta, CancellationToken annulla)
        {
            if (richiesta.RequestUri!.Query.Contains("comp=userdelegationkey"))
            {
                return Task.FromResult(ChiaveDelega());
            }

            string Intestazione(string nome) => Assert.Single(richiesta.Headers.GetValues(nome));
            var esito = new HttpResponseMessage(HttpStatusCode.OK) { Content = new ByteArrayContent([]) };
            if (richiesta.Method == HttpMethod.Put)
            {
                Assert.Equal(("true", "\"v1\"", "*"), (Intestazione("x-ms-requires-sync"), Intestazione("x-ms-source-if-match"), Intestazione("If-None-Match")));
                Assert.Contains("sp=r&", Intestazione("x-ms-copy-source"));
                esito.StatusCode = risposta;
            }

            esito.Headers.Add("ETag", "\"v2\"");
            esito.Headers.Add("x-ms-copy-id", "copia");
            esito.Headers.Add("x-ms-copy-status", stato);
            esito.Content.Headers.ContentLength = richiesta.Method == HttpMethod.Head ? dimensione : 0;
            esito.Content.Headers.LastModified = DateTimeOffset.UtcNow;
            return Task.FromResult(esito);
        }
    }

    private static HttpResponseMessage ChiaveDelega()
    {
        var fine = DateTimeOffset.UtcNow.AddDays(1).ToString("yyyy-MM-ddTHH:mm:ssZ");
        var xml = $"""
            <?xml version="1.0" encoding="utf-8"?><UserDelegationKey><SignedOid>identita</SignedOid><SignedTid>tenant</SignedTid>
            <SignedStart>2026-01-01T00:00:00Z</SignedStart><SignedExpiry>{fine}</SignedExpiry><SignedService>b</SignedService>
            <SignedVersion>2024-11-04</SignedVersion><Value>{Convert.ToBase64String(new byte[32])}</Value></UserDelegationKey>
            """;
        return new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent(xml, Encoding.UTF8, "application/xml") };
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
            return Task.FromResult(ChiaveDelega());
        }
    }
}
