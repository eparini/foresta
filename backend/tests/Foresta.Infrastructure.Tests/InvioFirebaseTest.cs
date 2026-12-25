using System.Text.Json.Nodes;
using System.Web;
using Foresta.Application;
using Foresta.Domain;
using Foresta.Infrastructure.Notifiche;

namespace Foresta.Infrastructure.Tests;

/// <summary>
/// SPEC 10, con un server finto al posto di Google. Formati dalla documentazione di FCM HTTP v1 e della Workload Identity
/// Federation, letti il 25 dicembre 2026.
/// </summary>
public class InvioFirebaseTest
{
    private const string Fid = "fid-inventato-0123456";
    private const string Provider = "//iam.googleapis.com/projects/123/locations/global/workloadIdentityPools/azure/providers/worker";
    private static readonly MessaggioNotifica Messaggio = new(TipoNotifica.NuoviContenuti, "01JFRG0000000000000000000A", "01JFRG0000000000000000000B");
    private static readonly Risposta Scambio = new(200, """{"access_token":"federato","issued_token_type":"x","token_type":"Bearer","expires_in":3599}""");
    private static readonly Risposta Riuscita = new(200, """{"name":"projects/foresta-inventata/messages/1"}""");

    private static CancellationToken Annulla => TestContext.Current.CancellationToken;

    private static Risposta Rilascio(string token = "google", int minuti = 60) =>
        new(200, $$"""{"accessToken":"{{token}}","expireTime":"{{DateTime.UtcNow.AddMinutes(minuti):yyyy-MM-ddTHH:mm:ssZ}}"}""");

    private static Risposta Errore(int stato, string codice, params (string, string)[] intestazioni) =>
        new(stato, $$$"""{"error":{"code":{{{stato}}},"message":"testo da non riportare","status":"X","details":[{"@type":"type.googleapis.com/google.rpc.BadRequest"},{"@type":"type.googleapis.com/google.firebase.fcm.v1.FcmError","errorCode":"{{{codice}}}"}]}}""", default, intestazioni);

    private static InvioFirebase Invio(ServizioFinto servizio) => new(
        servizio.Http,
        new IdentitaGoogleCloud(servizio.Http, new IdentitaFinta(), new("api://foresta-inventata", Provider, "notifiche@foresta-inventata.iam.gserviceaccount.com"), TimeProvider.System),
        "foresta-inventata");

    [Fact] // F-NOT-04
    public async Task Verso_google_vanno_solo_tipo_e_identificativi()
    {
        using var servizio = new ServizioFinto(Scambio, Rilascio(), Riuscita, Riuscita);
        var invio = Invio(servizio);
        Assert.Equal(EsitoInvio.Inviato, await invio.Invia(Fid, Messaggio, Annulla));
        Assert.Equal(EsitoInvio.Inviato, await invio.Invia(Fid, Messaggio with { Tipo = TipoNotifica.Promemoria, Durata = TimeSpan.FromSeconds(3600.7) }, Annulla));

        // Il token si chiede una volta sola.
        Assert.Equal(4, servizio.Ricevute.Count);
        var (sts, iam, primo, secondo) = (servizio.Ricevute[0], servizio.Ricevute[1], servizio.Ricevute[2], servizio.Ricevute[3]);
        Assert.Equal(("POST", "sts.googleapis.com", "/v1/token", "application/x-www-form-urlencoded", null), (sts.Metodo, sts.Host, sts.Percorso, sts.Tipo, sts.Autorizzazione));
        var modulo = HttpUtility.ParseQueryString(sts.Testo);
        Assert.Equal(
            (Provider, "urn:ietf:params:oauth:grant-type:token-exchange", "urn:ietf:params:oauth:token-type:access_token", "https://www.googleapis.com/auth/cloud-platform", "urn:ietf:params:oauth:token-type:jwt", "token-inventato api://foresta-inventata/.default"),
            (modulo["audience"], modulo["grant_type"], modulo["requested_token_type"], modulo["scope"], modulo["subject_token_type"], modulo["subject_token"]));
        Assert.Equal(
            ("iamcredentials.googleapis.com", "/v1/projects/-/serviceAccounts/notifiche%40foresta-inventata.iam.gserviceaccount.com:generateAccessToken", "Bearer federato", """{"scope":["https://www.googleapis.com/auth/firebase.messaging"]}"""),
            (iam.Host, iam.Percorso, iam.Autorizzazione, iam.Testo));

        Assert.Equal(("POST", "fcm.googleapis.com", "/v1/projects/foresta-inventata/messages:send", "Bearer google"), (primo.Metodo, primo.Host, primo.Percorso, primo.Autorizzazione));
        AssertJson("""{"message":{"fid":"fid-inventato-0123456","data":{"tipo":"nuovi_contenuti","notificaId":"01JFRG0000000000000000000A","membroId":"01JFRG0000000000000000000B"},"android":{"priority":"high"}}}""", primo.Testo);
        AssertJson("""{"message":{"fid":"fid-inventato-0123456","data":{"tipo":"promemoria","notificaId":"01JFRG0000000000000000000A","membroId":"01JFRG0000000000000000000B"},"android":{"priority":"high","ttl":"3600s"}}}""", secondo.Testo);

        static void AssertJson(string atteso, string trovato) => Assert.True(JsonNode.DeepEquals(JsonNode.Parse(atteso), JsonNode.Parse(trovato)), trovato);
    }

    [Theory]
    [InlineData(404, "UNREGISTERED", EsitoInvio.NonRegistrato)]
    [InlineData(400, "INVALID_ARGUMENT", EsitoInvio.Rifiutato)]
    public async Task Un_telefono_che_non_c_e_piu_non_e_un_guasto(int stato, string codice, EsitoInvio atteso)
    {
        using var servizio = new ServizioFinto(Scambio, Rilascio(), Errore(stato, codice));
        Assert.Equal(atteso, await Invio(servizio).Invia(Fid, Messaggio, Annulla));
    }

    [Theory]
    [InlineData(429, "QUOTA_EXCEEDED", "fcm_429_QUOTA_EXCEEDED")]
    [InlineData(503, "UNAVAILABLE", "fcm_503_UNAVAILABLE")]
    [InlineData(403, "SENDER_ID_MISMATCH", "fcm_403_SENDER_ID_MISMATCH")]
    [InlineData(404, "Fornitore Energia", "fcm_404")] // Mai testo del servizio nei log
    public async Task Gli_altri_errori_si_riprovano(int stato, string codice, string motivo)
    {
        using var servizio = new ServizioFinto(Scambio, Rilascio(), Errore(stato, codice, ("Retry-After", "90")));
        var errore = await Assert.ThrowsAsync<ServizioNonDisponibile>(() => Invio(servizio).Invia(Fid, Messaggio, Annulla));
        Assert.Equal((motivo, TimeSpan.FromSeconds(90)), (errore.Motivo, errore.Attesa));
    }

    [Theory]
    [InlineData("")]
    [InlineData("<html>")]
    [InlineData("""{"error":{"code":404,"status":"NOT_FOUND"}}""")]
    public async Task Un_404_senza_il_codice_di_firebase_non_fa_dimenticare_il_telefono(string corpo)
    {
        using var servizio = new ServizioFinto(Scambio, Rilascio(), new(404, corpo));
        Assert.Equal("fcm_404", (await Assert.ThrowsAsync<ServizioNonDisponibile>(() => Invio(servizio).Invia(Fid, Messaggio, Annulla))).Motivo);
    }

    [Fact]
    public async Task Il_token_si_rinnova_quando_scade_o_non_vale_piu()
    {
        using var servizio = new ServizioFinto(
            Scambio, Rilascio("breve", 3), Riuscita, Scambio, Rilascio("rifiutato"), new(401, "{}"), Scambio, Rilascio("nuovo"), Riuscita);
        var invio = Invio(servizio);
        await invio.Invia(Fid, Messaggio, Annulla);
        Assert.Equal("fcm_401", (await Assert.ThrowsAsync<ServizioNonDisponibile>(() => invio.Invia(Fid, Messaggio, Annulla))).Motivo);
        Assert.Equal(EsitoInvio.Inviato, await invio.Invia(Fid, Messaggio, Annulla));
        Assert.Equal(["Bearer breve", "Bearer rifiutato", "Bearer nuovo"], servizio.Ricevute.Where(r => r.Host.StartsWith("fcm", StringComparison.Ordinal)).Select(r => r.Autorizzazione));
    }

    [Fact]
    public async Task Un_accesso_negato_da_google_si_riprova_senza_dire_altro()
    {
        using var servizio = new ServizioFinto(new(403, """{"error":"segreto"}"""), Scambio, new(403, "{}"), Scambio, new(200, "{}"));
        var invio = Invio(servizio);
        foreach (var motivo in new[] { "sts_403", "iam_403", "iam_risposta" })
        {
            var errore = await Assert.ThrowsAsync<ServizioNonDisponibile>(() => invio.Invia(Fid, Messaggio, Annulla));
            Assert.Equal(motivo, errore.Motivo);
            Assert.DoesNotContain("segreto", errore.ToString());
        }
    }

    [Fact]
    public async Task Senza_rete_o_annullato()
    {
        using var chiuso = new HttpClient(new SocketsHttpHandler { ConnectCallback = (_, _) => throw new IOException("giu") });
        var invio = new InvioFirebase(chiuso, new IdentitaGoogleCloud(chiuso, new IdentitaFinta(), new("api://x", Provider, "a@b.iam.gserviceaccount.com"), TimeProvider.System), "foresta-inventata");
        await Assert.ThrowsAsync<ServizioNonDisponibile>(() => invio.Invia(Fid, Messaggio, Annulla));
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => invio.Invia(Fid, Messaggio, new CancellationToken(true)));
    }
}
