using System.Net;

namespace Foresta.Api.Tests;

public class AccessoTest(Ambiente ambiente)
{
    private static readonly HttpMethod Post = HttpMethod.Post;
    private static readonly HttpMethod Get = HttpMethod.Get;

    private static object Refresh(Persona p) => new { refreshToken = (string)p.Sessione["refreshToken"]! };

    [Fact] // F-NUC-01
    public async Task Senza_token_valido_non_si_entra()
    {
        var persona = await ambiente.Entra();
        await persona.Rifiutata(HttpStatusCode.Unauthorized, "token_google_non_valido", Post, "/v1/auth/google", new { idToken = "falso" });
        await persona.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", Post, "/v1/auth/google", new { });
        await persona.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", Post, "/v1/auth/google", new { idToken = (string?)null });

        persona.Usa(new() { ["tokenAccesso"] = "eyJhbGciOiJub25lIn0.eyJzdWIiOiJ4In0." });
        await persona.Rifiutata(HttpStatusCode.Unauthorized, "sessione_non_valida", Get, "/v1/io");
    }

    [Fact] // F-NUC-02
    public async Task Un_account_nuovo_non_vede_alcun_nucleo()
    {
        var persona = await ambiente.Entra("ospite");
        var io = await persona.Io();
        Assert.Null(io["membroId"]);
        Assert.True(io.ContainsKey("ruolo"));
        Assert.Empty(io["invitiRicevuti"]!.AsArray());
        Assert.False((bool)io["puoCreareFamiglia"]!);
        await persona.Rifiutata(HttpStatusCode.NotFound, "non_trovato", Get, "/v1/famiglia");
    }

    [Fact] // SPEC 11
    public async Task Il_token_di_accesso_dura_30_minuti_e_si_rinnova()
    {
        await using var separato = new Ambiente();
        var persona = await separato.Entra();
        var id = (string)(await persona.Io())["utenteId"]!;

        separato.Orologio.Avanza(TimeSpan.FromMinutes(30));
        await persona.Rifiutata(HttpStatusCode.Unauthorized, "sessione_non_valida", Get, "/v1/io");

        persona.Usa(await persona.Ok(Post, "/v1/auth/rinnova", Refresh(persona)));
        Assert.Equal(id, (string)(await persona.Io())["utenteId"]!);

        separato.Orologio.Avanza(TimeSpan.FromDays(60));
        await persona.Rifiutata(HttpStatusCode.Unauthorized, "sessione_non_valida", Post, "/v1/auth/rinnova", Refresh(persona));
    }

    [Fact]
    public async Task Un_rinnovo_ripetuto_subito_da_lo_stesso_token_dopo_chiude_tutto()
    {
        await using var separato = new Ambiente();
        var persona = await separato.Entra();
        var vecchio = Refresh(persona);

        var insieme = await Task.WhenAll(Enumerable.Range(0, 4).Select(_ => persona.Ok(Post, "/v1/auth/rinnova", vecchio)));
        Assert.Single(insieme.Select(s => (string)s["refreshToken"]!).Distinct());
        persona.Usa(insieme[0]);
        await persona.Io();

        separato.Orologio.Avanza(TimeSpan.FromSeconds(61));
        await persona.Rifiutata(HttpStatusCode.Unauthorized, "sessione_non_valida", Post, "/v1/auth/rinnova", vecchio);
        await persona.Rifiutata(HttpStatusCode.Unauthorized, "sessione_non_valida", Post, "/v1/auth/rinnova", Refresh(persona));
        await persona.Rifiutata(HttpStatusCode.Unauthorized, "sessione_non_valida", Get, "/v1/io");
    }

    [Fact]
    public async Task Un_refresh_token_inventato_non_vale()
    {
        var persona = await ambiente.Entra();
        foreach (var falso in new[] { "", "a.b.c", "01JFRX0000000000000000000A.01JFRX0000000000000000000A." + new string('A', 43) })
        {
            await persona.Rifiutata(HttpStatusCode.Unauthorized, "sessione_non_valida", Post, "/v1/auth/rinnova", new { refreshToken = falso });
        }
    }

    [Fact]
    public async Task Uscire_chiude_solo_questa_sessione_e_si_puo_ripetere()
    {
        var persona = await ambiente.Entra();
        var prima = persona.Sessione;
        await persona.Accedi();
        var seconda = persona.Sessione;

        persona.Usa(prima);
        await persona.Ok(Post, "/v1/auth/esci", Refresh(persona));
        await persona.Ok(Post, "/v1/auth/esci", Refresh(persona));
        await persona.Rifiutata(HttpStatusCode.Unauthorized, "sessione_non_valida", Get, "/v1/io");

        persona.Usa(seconda);
        await persona.Io();
    }

    [Fact] // SPEC 11
    public async Task Troppi_accessi_vengono_fermati()
    {
        await using var separato = new Ambiente { AccessiAlMinuto = 2 };
        await separato.Entra();
        var persona = await separato.Entra();

        // Chi ha una sessione ha un limite suo.
        await persona.Io();
        var anonimo = new Persona(separato.CreateClient(), "ospite@example.com");
        var risposta = await anonimo.Invia(Post, "/v1/auth/google", new { idToken = "ospite@example.com" });
        Assert.NotNull(risposta.Headers.RetryAfter);
        await anonimo.Rifiutata(HttpStatusCode.TooManyRequests, "troppe_richieste", Post, "/v1/auth/google", new { idToken = "ospite@example.com" });
        await persona.Ok(Post, "/v1/auth/rinnova", Refresh(persona));
    }
}
