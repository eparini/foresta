using System.Net;
using System.Text.Json.Nodes;

namespace Foresta.Api.Tests;

public class InvitiTest(Ambiente ambiente)
{
    private static readonly HttpMethod Post = HttpMethod.Post;

    private static object Verso(Persona p) => new { email = p.Email.ToUpperInvariant(), nome = "Bruno", colore = "cielo" };

    [Fact] // F-NUC-02, F-NUC-05
    public async Task L_invito_mostra_il_minimo_e_fa_entrare()
    {
        var (anna, famiglia) = await ambiente.EntraConFamiglia();
        var bruno = await ambiente.Entra("ospite");
        var invito = await anna.Crea("/v1/famiglia/inviti", Verso(bruno));

        var ricevuto = Assert.Single((await bruno.Io())["invitiRicevuti"]!.AsArray())!.AsObject();
        Assert.Equal(["famigliaNome", "id", "invitatoDa", "membri", "scadeIl"], ricevuto.Select(p => p.Key).Order());
        Assert.Equal("Anna", (string)ricevuto["invitatoDa"]!);

        var percorso = $"/v1/inviti/{invito["id"]}/accetta";
        Assert.Equal((string)famiglia["id"]!, (string)(await bruno.Ok(Post, percorso))["id"]!);
        await bruno.Ok(Post, percorso);
        var dopo = await bruno.Famiglia();
        Assert.Equal((2, 0), (dopo["membri"]!.AsArray().Count, dopo["inviti"]!.AsArray().Count));
        Assert.Equal("membro", (string)(await bruno.Io())["ruolo"]!);

        // Un invito già usato non riapre la porta a chi è stato rimosso.
        await anna.Ok(HttpMethod.Delete, $"/v1/famiglia/membri/{(await bruno.Io())["membroId"]}");
        await bruno.Accedi();
        Assert.Empty((await bruno.Io())["invitiRicevuti"]!.AsArray());
        await bruno.Rifiutata(HttpStatusCode.Gone, "invito_non_valido", Post, percorso);
    }

    [Fact] // F-NUC-07
    public async Task Collegare_un_account_conserva_il_membro()
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        var lia = await anna.Crea("/v1/famiglia/membri", new { nome = "Lia", colore = "sole", soprannomi = new[] { "Lietta" } });
        var persona = await ambiente.Entra("ospite");
        var corpo = new { email = persona.Email, membroId = (string)lia["id"]! };
        var invito = await anna.Crea("/v1/famiglia/inviti", corpo);
        Assert.Equal(("Lia", (string)lia["id"]!), ((string)invito["nome"]!, (string)invito["membroId"]!));
        await anna.Rifiutata(HttpStatusCode.Conflict, "gia_presente", Post, "/v1/famiglia/inviti", new { email = "z@example.com", membroId = (string)lia["id"]! }, Persona.NuovaChiave());

        await persona.Ok(Post, $"/v1/inviti/{invito["id"]}/accetta");
        Assert.Equal((string)lia["id"]!, (string)(await persona.Io())["membroId"]!);
        var collegata = (await anna.Famiglia())["membri"]!.AsArray().Single(m => (string)m!["nome"]! == "Lia")!;
        Assert.True((bool)collegata["haAccount"]!);
        Assert.Equal("Lietta", (string)collegata["soprannomi"]![0]!);
        await anna.Rifiutata(HttpStatusCode.Conflict, "stato_non_compatibile", Post, "/v1/famiglia/inviti", new { email = "z@example.com", membroId = (string)lia["id"]! }, Persona.NuovaChiave());
    }

    [Fact]
    public async Task Un_membro_rimosso_non_si_raggiunge_con_un_invito_in_attesa()
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        var lia = await anna.Crea("/v1/famiglia/membri", new { nome = "Lia", colore = "sole" });
        var persona = await ambiente.Entra("ospite");
        var invito = await anna.Crea("/v1/famiglia/inviti", new { email = persona.Email, membroId = (string)lia["id"]! });
        await anna.Ok(HttpMethod.Delete, $"/v1/famiglia/membri/{lia["id"]}");

        Assert.Empty((await persona.Io())["invitiRicevuti"]!.AsArray());
        Assert.Empty((await anna.Famiglia())["inviti"]!.AsArray());
        await persona.Rifiutata(HttpStatusCode.NotFound, "non_trovato", Post, $"/v1/inviti/{invito["id"]}/accetta");
    }

    [Fact] // F-NUC-05, F-IMP-06
    public async Task Un_invito_scaduto_revocato_o_rifiutato_non_vale()
    {
        await using var separato = new Ambiente();
        var (anna, _) = await separato.EntraConFamiglia();
        var bruno = await separato.Entra("ospite");

        async Task<string> Invita() => (string)(await anna.Crea("/v1/famiglia/inviti", Verso(bruno)))["id"]!;
        async Task NonVale(string id)
        {
            Assert.Empty((await bruno.Io())["invitiRicevuti"]!.AsArray());
            Assert.Empty((await anna.Famiglia())["inviti"]!.AsArray());
            await bruno.Rifiutata(HttpStatusCode.Gone, "invito_non_valido", Post, $"/v1/inviti/{id}/accetta");
        }

        var revocato = await Invita();
        await anna.Rifiutata(HttpStatusCode.Conflict, "gia_presente", Post, "/v1/famiglia/inviti", Verso(bruno), Persona.NuovaChiave());
        await anna.Ok(HttpMethod.Delete, $"/v1/famiglia/inviti/{revocato}");
        await NonVale(revocato);

        var rifiutato = await Invita();
        await bruno.Ok(Post, $"/v1/inviti/{rifiutato}/rifiuta");
        await bruno.Ok(Post, $"/v1/inviti/{rifiutato}/rifiuta");
        await NonVale(rifiutato);

        var scaduto = await Invita();
        separato.Orologio.Avanza(TimeSpan.FromDays(7));
        await anna.Accedi();
        await bruno.Accedi();
        await NonVale(scaduto);
        await Invita();
    }

    [Theory] // Utente, membro, invito, conferma: ci si può fermare dopo ognuno
    [InlineData(1, false)]
    [InlineData(2, true)]
    [InlineData(3, true)]
    public async Task Un_accettazione_interrotta_si_ripete(int scritture, bool dentro)
    {
        await using var separato = new Ambiente();
        var (anna, _) = await separato.EntraConFamiglia();
        var bruno = await separato.Entra("ospite");
        var id = await InterrompiAccettazione(separato, anna, bruno, scritture);

        Assert.Equal(dentro, (await bruno.Io())["membroId"] is not null);
        Assert.Equal(dentro ? 0 : 1, (await bruno.Io())["invitiRicevuti"]!.AsArray().Count);
        Assert.Equal(dentro ? 0 : 1, (await anna.Famiglia())["inviti"]!.AsArray().Count);

        await bruno.Ok(Post, $"/v1/inviti/{id}/accetta");
        Assert.Equal(2, (await anna.Famiglia())["membri"]!.AsArray().Count);
        Assert.Empty((await anna.Famiglia())["inviti"]!.AsArray());
    }

    [Theory]
    [InlineData("revoca")]
    [InlineData("rifiuta")]
    [InlineData("scade")]
    [InlineData("altro nucleo")]
    [InlineData("crea")]
    public async Task Un_accettazione_interrotta_non_blocca_nessuno(string poi)
    {
        await using var separato = new Ambiente();
        var (anna, _) = await separato.EntraConFamiglia();
        var (carlo, _) = await separato.EntraConFamiglia();
        var bruno = await separato.Entra();
        var daCarlo = await carlo.Crea("/v1/famiglia/inviti", Verso(bruno));
        var id = await InterrompiAccettazione(separato, anna, bruno, 1);

        switch (poi)
        {
            case "revoca":
                await anna.Ok(HttpMethod.Delete, $"/v1/famiglia/inviti/{id}");
                break;
            case "rifiuta":
                await bruno.Ok(Post, $"/v1/inviti/{id}/rifiuta");
                break;
            case "scade":
                separato.Orologio.Avanza(TimeSpan.FromDays(7));
                await anna.Accedi();
                await bruno.Accedi();
                break;
            case "altro nucleo":
                await bruno.Ok(Post, $"/v1/inviti/{daCarlo["id"]}/accetta");
                await bruno.Rifiutata(HttpStatusCode.Conflict, "gia_in_una_famiglia", Post, $"/v1/inviti/{id}/accetta");
                return;
            case "crea":
                Assert.True((bool)(await bruno.Io())["puoCreareFamiglia"]!);
                await bruno.CreaFamiglia();
                return;
        }

        await bruno.Rifiutata(HttpStatusCode.Gone, "invito_non_valido", Post, $"/v1/inviti/{id}/accetta");
        Assert.Single((await anna.Famiglia())["membri"]!.AsArray());
    }

    [Fact]
    public async Task Revocare_o_rifiutare_non_finge_di_escludere_chi_e_gia_entrato()
    {
        await using var separato = new Ambiente();
        var (anna, _) = await separato.EntraConFamiglia();
        var bruno = await separato.Entra("ospite");
        var id = await InterrompiAccettazione(separato, anna, bruno, 2);
        await anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Delete, $"/v1/famiglia/inviti/{id}");
        await bruno.Ok(Post, $"/v1/inviti/{id}/accetta");

        var carla = await separato.Entra("ospite");
        id = await InterrompiAccettazione(separato, anna, carla, 2);
        await carla.Rifiutata(HttpStatusCode.Gone, "invito_non_valido", Post, $"/v1/inviti/{id}/rifiuta");
        await carla.Ok(Post, $"/v1/inviti/{id}/accetta");
        Assert.Equal(3, (await anna.Famiglia())["membri"]!.AsArray().Count);
    }

    [Fact]
    public async Task La_stessa_accettazione_in_parallelo_riesce_sempre()
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        for (var giro = 0; giro < 8; giro++)
        {
            var bruno = await ambiente.Entra("ospite");
            var invito = await anna.Crea("/v1/famiglia/inviti", Verso(bruno));
            await Task.WhenAll(Enumerable.Range(0, 3).Select(_ => bruno.Ok(Post, $"/v1/inviti/{invito["id"]}/accetta")));
        }

        Assert.Equal("Anna", (string)(await anna.Famiglia())["membri"]![0]!["nome"]!);
        var id = (string)(await anna.Famiglia())["membri"]!.AsArray().First(m => (string)m!["ruolo"]! == "membro")!["id"]!;
        await Task.WhenAll(Enumerable.Range(0, 3).Select(_ => anna.Ok(HttpMethod.Delete, $"/v1/famiglia/membri/{id}")));
        Assert.Equal(8, (await anna.Famiglia())["membri"]!.AsArray().Count);
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task Una_revoca_durante_l_accettazione_vince(bool collegato)
    {
        await using var separato = new Ambiente();
        var (anna, _) = await separato.EntraConFamiglia();
        var bruno = await separato.Entra("ospite");
        var lia = await anna.Crea("/v1/famiglia/membri", new { nome = "Lia", colore = "sole" });
        var invito = await anna.Crea("/v1/famiglia/inviti", collegato ? new { email = bruno.Email, membroId = (string)lia["id"]! } : Verso(bruno));

        // La revoca arriva quando il membro è già scritto e l'invito non è ancora segnato.
        separato.Deposito.DopoScrittura = (typeof(Domain.Membro), async () =>
        {
            var deposito = separato.Deposito;
            var letto = await deposito.Leggi<Domain.Invito>(bruno.Email, (string)invito["id"]!, CancellationToken.None);
            await deposito.Scrivi(bruno.Email, [new Application.Scrittura.Sostituisci(letto!.Valore with { Stato = Domain.StatoInvito.Revocato }, letto.Etag)], CancellationToken.None);
        }
        );
        await bruno.Rifiutata(HttpStatusCode.Gone, "invito_non_valido", Post, $"/v1/inviti/{invito["id"]}/accetta");

        Assert.Null((await bruno.Io())["membroId"]);
        var membri = (await anna.Famiglia())["membri"]!.AsArray();
        Assert.Equal(["Anna", "Lia"], membri.Select(m => (string)m!["nome"]!).Order());
        Assert.Single(membri, m => (bool)m!["haAccount"]!);
    }

    private static async Task<string> InterrompiAccettazione(Ambiente ambiente, Persona da, Persona verso, int scritture)
    {
        var invito = await da.Crea("/v1/famiglia/inviti", Verso(verso));
        ambiente.Deposito.ScrittureRimaste = scritture;
        await verso.Rifiutata(HttpStatusCode.InternalServerError, "errore_interno", Post, $"/v1/inviti/{invito["id"]}/accetta");
        ambiente.Deposito.ScrittureRimaste = int.MaxValue;
        return (string)invito["id"]!;
    }

    [Fact]
    public async Task Inviti_contemporanei_alla_stessa_email_ne_lasciano_uno()
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        for (var giro = 1; giro <= 3; giro++)
        {
            var corpo = new { email = $"x{giro}-{Guid.NewGuid():N}@example.com", nome = "X", colore = "sole" };
            var esiti = await Task.WhenAll(Enumerable.Range(0, 5).Select(_ => anna.Invia(Post, "/v1/famiglia/inviti", corpo, Persona.NuovaChiave())));
            Assert.Single(esiti, e => e.StatusCode == HttpStatusCode.Created);
            Assert.Equal(giro, (await anna.Famiglia())["inviti"]!.AsArray().Count);
        }
    }

    [Fact]
    public async Task Due_inviti_accettati_insieme_portano_in_un_solo_nucleo()
    {
        for (var giro = 0; giro < 5; giro++)
        {
            var (anna, _) = await ambiente.EntraConFamiglia();
            var (carlo, _) = await ambiente.EntraConFamiglia();
            var bruno = await ambiente.Entra("ospite");
            var inviti = new[] { await anna.Crea("/v1/famiglia/inviti", Verso(bruno)), await carlo.Crea("/v1/famiglia/inviti", Verso(bruno)) };

            var esiti = await Task.WhenAll(inviti.Select(i => bruno.Invia(Post, $"/v1/inviti/{i["id"]}/accetta")));

            // Chi non riesce trova ancora il suo invito, a meno che non fosse già stato segnato.
            Assert.Contains(esiti, e => e.IsSuccessStatusCode);
            Assert.NotNull((await bruno.Io())["membroId"]);
            JsonObject[] famiglie = [await anna.Famiglia(), await carlo.Famiglia()];
            Assert.Equal(3, famiglie.Sum(f => f["membri"]!.AsArray().Count));
        }
    }
}
