using System.Net;
using System.Net.Http.Headers;
using System.Text.Json.Nodes;

namespace Foresta.Api.Tests;

public class FamigliaTest(Ambiente ambiente)
{
    private static readonly byte[] Jpeg = [0xFF, 0xD8, 0xFF, 0xE0, 1, 2, 3];

    private static ByteArrayContent Foto(byte[] dati) =>
        new(dati) { Headers = { ContentType = new MediaTypeHeaderValue("image/jpeg") } };

    private static JsonObject Membro(JsonObject famiglia, string nome) =>
        famiglia["membri"]!.AsArray().Single(m => (string)m!["nome"]! == nome)!.AsObject();

    private static IEnumerable<string> Nomi(JsonNode aree) => aree.AsArray().Select(a => (string)a!["nome"]!);

    [Fact] // F-NUC-02, F-NUC-03, F-NUC-04, F-NUC-10
    public async Task Chi_crea_la_famiglia_ne_e_amministratore()
    {
        var persona = await ambiente.Entra();
        Assert.True((bool)(await persona.Io())["puoCreareFamiglia"]!);

        var famiglia = await persona.Crea("/v1/famiglia", new { nome = " Prova ", nomeMembro = "Anna", colore = "sole", areeIniziali = new[] { "area-auto" } });
        Assert.Equal("Prova", (string)famiglia["nome"]!);
        Assert.Equal(["Auto", "Altro"], Nomi(famiglia["aree"]!));
        Assert.Equal("amministratore", (string)Membro(famiglia, "Anna")["ruolo"]!);

        var io = await persona.Io();
        Assert.Equal((string)Membro(famiglia, "Anna")["id"]!, (string)io["membroId"]!);
        Assert.False((bool)io["puoCreareFamiglia"]!);
        await persona.Rifiutata(
            HttpStatusCode.Conflict, "gia_in_una_famiglia", HttpMethod.Post, "/v1/famiglia", new { nome = "Due", nomeMembro = "Anna", colore = "sole" }, Persona.NuovaChiave());

        var ospite = await ambiente.Entra("ospite");
        await ospite.Rifiutata(
            HttpStatusCode.Forbidden, "creazione_non_abilitata", HttpMethod.Post, "/v1/famiglia", new { nome = "Tre", nomeMembro = "Ugo", colore = "sole" }, Persona.NuovaChiave());
    }

    [Theory]
    [InlineData("""{"nome":" ","nomeMembro":"Anna","colore":"sole"}""")]
    [InlineData("""{"nome":"Prova","nomeMembro":"Anna"}""")]
    [InlineData("""{"nome":"Prova","nomeMembro":"Anna","colore":"verde"}""")]
    [InlineData("""{"nome":"Prova","nomeMembro":"Anna","colore":1}""")]
    [InlineData("""{"nome":"Prova","nomeMembro":"Anna","colore":"sole","areeIniziali":["area-altro"]}""")]
    [InlineData("""{"nome":"Prova","nomeMembro":"Anna","colore":"sole","areeIniziali":[null]}""")]
    [InlineData("""{"nome":"Prova","nomeMembro":"Anna","colore":"sole, petalo"}""")]
    [InlineData("""{"nome":"Prova","nomeMembro":"Anna","colore":"germoglio,cielo"}""")]
    [InlineData("non json")]
    public async Task Una_richiesta_malformata_risponde_400(string corpo)
    {
        var persona = await ambiente.Entra();
        await persona.Rifiutata(
            HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Post, "/v1/famiglia", new StringContent(corpo, new MediaTypeHeaderValue("application/json")), Persona.NuovaChiave());
    }

    [Fact]
    public async Task La_stessa_chiave_crea_una_volta_sola()
    {
        var persona = await ambiente.Entra();
        var corpo = new { nome = "Prova", nomeMembro = "Anna", colore = "bosco" };
        var chiave = Persona.NuovaChiave();
        var insieme = await Task.WhenAll(Enumerable.Range(0, 3).Select(_ => persona.Ok(HttpMethod.Post, "/v1/famiglia", corpo, chiave)));
        Assert.Single(insieme.Select(f => (string)f["id"]!).Distinct());

        foreach (var (percorso, primo, altro) in new (string, object, object)[]
        {
            ("/v1/famiglia/membri", new { nome = "Lia", colore = "sole" }, new { nome = "Leo", colore = "sole" }),
            ("/v1/famiglia/aree", new { nome = "Orto" }, new { nome = "Viaggi" }),
            ("/v1/famiglia/inviti", new { email = "x@example.com", nome = "X", colore = "sole" }, new { email = "y@example.com", nome = "X", colore = "sole" }),
        })
        {
            chiave = Persona.NuovaChiave();
            var creata = await persona.Ok(HttpMethod.Post, percorso, primo, chiave);
            Assert.Equal((string)creata["id"]!, (string)(await persona.Ok(HttpMethod.Post, percorso, primo, chiave))["id"]!);
            await persona.Rifiutata(HttpStatusCode.Conflict, "chiave_riutilizzata", HttpMethod.Post, percorso, altro, chiave);
            await persona.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Post, percorso, primo);
        }

        var famiglia = await persona.Famiglia();
        Assert.Equal((2, 8, 1), (famiglia["membri"]!.AsArray().Count, famiglia["aree"]!.AsArray().Count, famiglia["inviti"]!.AsArray().Count));
    }

    [Theory]
    [InlineData(1)]
    [InlineData(2)]
    public async Task Una_creazione_interrotta_si_riprende(int scritture)
    {
        await using var separato = new Ambiente();
        var persona = await separato.Entra();
        var corpo = new { nome = "Prova", nomeMembro = "Anna", colore = "bosco" };
        var chiave = Persona.NuovaChiave();

        separato.Deposito.ScrittureRimaste = scritture;
        await persona.Rifiutata(HttpStatusCode.InternalServerError, "errore_interno", HttpMethod.Post, "/v1/famiglia", corpo, chiave);
        separato.Deposito.ScrittureRimaste = int.MaxValue;

        var famiglia = await persona.Ok(HttpMethod.Post, "/v1/famiglia", corpo, chiave);
        Assert.Equal((string)famiglia["id"]!, (string)(await persona.Famiglia())["id"]!);
        Assert.Single(famiglia["membri"]!.AsArray());
    }

    [Fact] // F-NUC-06, F-IMP-04, F-IMP-07, F-NUC-12
    public async Task Ognuno_modifica_se_stesso_l_amministratore_tutti()
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        var (bruno, brunoId) = await ambiente.Aggiungi(anna);
        var lia = await anna.Crea("/v1/famiglia/membri", new { nome = "Lia", colore = "sole", soprannomi = new[] { "Lietta" } });
        Assert.False((bool)lia["haAccount"]!);

        var percorsoLia = $"/v1/famiglia/membri/{lia["id"]}";
        var etagLia = (string)lia["etag"]!;
        var cambiata = await anna.Ok(HttpMethod.Patch, percorsoLia, new { colore = "petalo" }, etag: etagLia);
        Assert.Equal(("Lia", "petalo", "Lietta"), ((string)cambiata["nome"]!, (string)cambiata["colore"]!, (string)cambiata["soprannomi"]![0]!));
        await anna.Rifiutata(HttpStatusCode.PreconditionFailed, "versione_superata", HttpMethod.Patch, percorsoLia, new { nome = "X" }, etag: etagLia);
        await anna.Rifiutata((HttpStatusCode)428, "versione_mancante", HttpMethod.Patch, percorsoLia, new { nome = "X" });
        var etagNuovo = (string)cambiata["etag"]!;
        await anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Patch, percorsoLia, new { }, etag: etagNuovo);
        await anna.Rifiutata(HttpStatusCode.Conflict, "stato_non_compatibile", HttpMethod.Patch, percorsoLia, new { ruolo = "amministratore" }, etag: etagNuovo);

        var etagBruno = (string)Membro(await bruno.Famiglia(), "Bruno")["etag"]!;
        await bruno.Rifiutata(HttpStatusCode.Forbidden, "solo_amministratore", HttpMethod.Patch, percorsoLia, new { nome = "X" }, etag: etagNuovo);
        await bruno.Rifiutata(HttpStatusCode.Forbidden, "solo_amministratore", HttpMethod.Patch, $"/v1/famiglia/membri/{brunoId}", new { ruolo = "amministratore" }, etag: etagBruno);
        var rinominato = await bruno.Ok(HttpMethod.Patch, $"/v1/famiglia/membri/{brunoId}", new { nome = "Bru" }, etag: etagBruno);

        var promosso = await anna.Ok(HttpMethod.Patch, $"/v1/famiglia/membri/{brunoId}", new { ruolo = "amministratore" }, etag: (string)rinominato["etag"]!);
        Assert.Equal("amministratore", (string)promosso["ruolo"]!);
        await bruno.Crea("/v1/famiglia/membri", new { nome = "Leo", colore = "sole" });
    }

    [Fact] // F-NUC-04, F-IMP-07
    public async Task Chi_non_e_amministratore_non_gestisce_il_nucleo()
    {
        var (anna, famiglia) = await ambiente.EntraConFamiglia();
        var (bruno, _) = await ambiente.Aggiungi(anna);
        var annaId = Membro(famiglia, "Anna")["id"];
        await anna.Crea("/v1/famiglia/inviti", new { email = "attesa@example.com", nome = "Attesa", colore = "lilla" });

        foreach (var (metodo, percorso, corpo) in new (HttpMethod, string, object?)[]
        {
            (HttpMethod.Post, "/v1/famiglia/membri", new { nome = "X", colore = "sole" }),
            (HttpMethod.Delete, $"/v1/famiglia/membri/{annaId}", null),
            (HttpMethod.Put, $"/v1/famiglia/membri/{annaId}/foto", Foto(Jpeg)),
            (HttpMethod.Delete, $"/v1/famiglia/membri/{annaId}/foto", null),
            (HttpMethod.Post, "/v1/famiglia/inviti", new { email = "x@example.com", nome = "X", colore = "sole" }),
            (HttpMethod.Delete, "/v1/famiglia/inviti/01JFRX0000000000000000000A", null),
            (HttpMethod.Post, "/v1/famiglia/aree", new { nome = "Orto" }),
            (HttpMethod.Patch, "/v1/famiglia/aree/area-casa", new { nome = "Orto" }),
            (HttpMethod.Put, "/v1/famiglia/ordine-aree", new { areeIds = new[] { "area-casa" } }),
        })
        {
            await bruno.Rifiutata(HttpStatusCode.Forbidden, "solo_amministratore", metodo, percorso, corpo, Persona.NuovaChiave(), "\"x\"");
        }

        // L'email di chi è invitato la vede solo l'amministratore.
        Assert.Equal("attesa@example.com", (string)(await anna.Famiglia())["inviti"]![0]!["email"]!);
        Assert.Null((await bruno.Famiglia())["inviti"]![0]!["email"]);
    }

    [Fact] // F-NUC-08
    public async Task Rimuovere_un_membro_chiude_subito_le_sue_sessioni()
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        var (bruno, brunoId) = await ambiente.Aggiungi(anna);
        await anna.Ok(HttpMethod.Delete, $"/v1/famiglia/membri/{brunoId}");

        await bruno.Rifiutata(HttpStatusCode.Unauthorized, "sessione_non_valida", HttpMethod.Get, "/v1/famiglia");
        await bruno.Rifiutata(HttpStatusCode.Unauthorized, "sessione_non_valida", HttpMethod.Post, "/v1/auth/rinnova", new { refreshToken = (string)bruno.Sessione["refreshToken"]! });
        await bruno.Accedi();
        Assert.Null((await bruno.Io())["membroId"]);
        await bruno.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Get, "/v1/famiglia");
        await anna.Ok(HttpMethod.Delete, $"/v1/famiglia/membri/{brunoId}");
        await anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Get, $"/v1/famiglia/membri/{brunoId}/foto");
        Assert.Single((await anna.Famiglia())["membri"]!.AsArray());

        // Può essere invitato di nuovo: nasce un altro membro.
        var invito = await anna.Crea("/v1/famiglia/inviti", new { email = bruno.Email, nome = "Bruno", colore = "cielo" });
        await bruno.Ok(HttpMethod.Post, $"/v1/inviti/{invito["id"]}/accetta");
        Assert.NotEqual(brunoId, (string)(await bruno.Io())["membroId"]!);
    }

    [Fact] // F-NUC-09
    public async Task Resta_sempre_un_amministratore_anche_con_richieste_contemporanee()
    {
        var (anna, famiglia) = await ambiente.EntraConFamiglia();
        var annaId = (string)Membro(famiglia, "Anna")["id"]!;
        await anna.Rifiutata(HttpStatusCode.Conflict, "ultimo_amministratore", HttpMethod.Delete, $"/v1/famiglia/membri/{annaId}");

        for (var giro = 0; giro < 5; giro++)
        {
            var (bruno, brunoId) = await ambiente.Aggiungi(anna, $"Bruno{giro}");
            famiglia = await anna.Famiglia();
            var promosso = await anna.Ok(HttpMethod.Patch, $"/v1/famiglia/membri/{brunoId}", new { ruolo = "amministratore" }, etag: (string)Membro(famiglia, $"Bruno{giro}")["etag"]!);

            var esiti = await Task.WhenAll(
                anna.Invia(HttpMethod.Patch, $"/v1/famiglia/membri/{brunoId}", new { ruolo = "membro" }, etag: (string)promosso["etag"]!),
                bruno.Invia(HttpMethod.Patch, $"/v1/famiglia/membri/{annaId}", new { ruolo = "membro" }, etag: (string)Membro(famiglia, "Anna")["etag"]!));
            Assert.Contains(esiti, e => !e.IsSuccessStatusCode);

            famiglia = await anna.Famiglia();
            Assert.Contains(famiglia["membri"]!.AsArray(), m => (string?)m!["ruolo"] == "amministratore");
            if ((string)Membro(famiglia, "Anna")["ruolo"]! == "membro")
            {
                await bruno.Ok(HttpMethod.Patch, $"/v1/famiglia/membri/{annaId}", new { ruolo = "amministratore" }, etag: (string)Membro(famiglia, "Anna")["etag"]!);
            }

            // Il giro successivo riparte da un solo amministratore.
            await anna.Ok(HttpMethod.Delete, $"/v1/famiglia/membri/{brunoId}");
        }
    }

    [Fact] // F-IMP-05
    public async Task Una_rimozione_interrotta_si_riprende()
    {
        await using var separato = new Ambiente();
        var (anna, famiglia) = await separato.EntraConFamiglia();
        var lia = await anna.Crea("/v1/famiglia/membri", new { nome = "Lia", colore = "sole" });
        var percorso = $"/v1/famiglia/membri/{lia["id"]}";
        await anna.Ok(HttpMethod.Put, $"{percorso}/foto", Foto(Jpeg));
        var annulla = TestContext.Current.CancellationToken;
        Assert.Single(await separato.Archivio.Elenca($"{famiglia["id"]}/membri/", annulla));
        var invito = new { email = "lia@example.com", membroId = (string)lia["id"]! };
        await anna.Crea("/v1/famiglia/inviti", invito);

        // Passa la rimozione, non l'eliminazione dell'invito.
        separato.Deposito.ScrittureRimaste = 1;
        await anna.Rifiutata(HttpStatusCode.InternalServerError, "errore_interno", HttpMethod.Delete, percorso);
        separato.Deposito.ScrittureRimaste = int.MaxValue;
        Assert.Empty((await anna.Famiglia())["inviti"]!.AsArray());
        await anna.Ok(HttpMethod.Delete, percorso);
        await anna.Crea("/v1/famiglia/inviti", new { invito.email, nome = "Lia", colore = "sole" });

        Assert.Empty(await separato.Archivio.Elenca($"{famiglia["id"]}/membri/", annulla));
    }

    [Theory]
    [InlineData("image/jpeg")]
    [InlineData("text/html")]
    public async Task Gli_errori_sono_json_anche_se_si_chiede_altro(string accept)
    {
        var (anna, famiglia) = await ambiente.EntraConFamiglia();
        var client = ambiente.CreateClient();
        client.DefaultRequestHeaders.Accept.ParseAdd(accept);
        var percorso = $"/v1/famiglia/membri/{Membro(famiglia, "Anna")["id"]}/foto";
        await new Persona(client, "").Rifiutata(HttpStatusCode.Unauthorized, "sessione_non_valida", HttpMethod.Get, percorso);
        var persona = new Persona(client, "");
        persona.Usa(anna.Sessione);
        await persona.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Get, percorso);
        foreach (var strano in new[] { "a%5Cb", "%20", "a%0Ab" })
        {
            await persona.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Get, $"/v1/famiglia/membri/{strano}/foto");
            await persona.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Post, $"/v1/inviti/{strano}/accetta");
        }
    }

    [Fact]
    public async Task Modifiche_contemporanee_alle_aree_non_si_sovrappongono()
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        var esiti = await Task.WhenAll(Enumerable.Range(0, 3).Select(_ =>
            anna.Invia(HttpMethod.Post, "/v1/famiglia/aree", new { nome = "Orto" }, Persona.NuovaChiave())));
        Assert.Single(esiti, e => e.StatusCode == HttpStatusCode.Created);
        Assert.Equal(["Casa", "Auto", "Salute", "Scuola", "Redditi", "Bollette", "Orto", "Altro"], Nomi((await anna.Famiglia())["aree"]!));

        // Due aree diverse che prendono insieme lo stesso nome: solo la famiglia, riscritta, lo impedisce.
        for (var giro = 0; giro < 5; giro++)
        {
            var aree = (await anna.Famiglia())["aree"]!.AsArray();
            var rinomine = await Task.WhenAll(new[] { "area-casa", "area-auto" }.Select(id => anna.Invia(
                HttpMethod.Patch, $"/v1/famiglia/aree/{id}", new { nome = $"Nome {giro}" }, etag: (string)aree.Single(a => (string)a!["id"]! == id)!["etag"]!)));
            Assert.Single(rinomine, e => e.IsSuccessStatusCode);
        }

        for (var i = 8; i < 50; i++)
        {
            await anna.Crea("/v1/famiglia/aree", new { nome = $"Area {i}" });
        }

        await anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Post, "/v1/famiglia/aree", new { nome = "Una di troppo" }, Persona.NuovaChiave());
        var ids = (await anna.Famiglia())["aree"]!.AsArray().Select(a => (string)a!["id"]!).Reverse().ToArray();
        await anna.Ok(HttpMethod.Put, "/v1/famiglia/ordine-aree", new { areeIds = ids });
    }

    [Fact] // F-NUC-06, F-IMP-04
    public async Task La_foto_si_imposta_si_legge_e_si_toglie()
    {
        var (anna, famiglia) = await ambiente.EntraConFamiglia();
        var percorso = $"/v1/famiglia/membri/{Membro(famiglia, "Anna")["id"]}/foto";
        await anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Get, percorso);

        var prima = await anna.Ok(HttpMethod.Put, percorso, Foto(Jpeg));
        var seconda = await anna.Ok(HttpMethod.Put, percorso, Foto([.. Jpeg, 9]));
        Assert.NotEqual((string)prima["fotoVersione"]!, (string)seconda["fotoVersione"]!);
        var letta = await anna.Invia(HttpMethod.Get, percorso);
        Assert.Equal("image/jpeg", letta.Content.Headers.ContentType?.MediaType);
        Assert.Equal([.. Jpeg, 9], await letta.Content.ReadAsByteArrayAsync(TestContext.Current.CancellationToken));

        await anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Put, percorso, Foto([1, 2, 3, 4]));
        await anna.Rifiutata(HttpStatusCode.RequestEntityTooLarge, "file_troppo_grande", HttpMethod.Put, percorso, Foto([.. Jpeg, .. new byte[1024 * 1024]]));
        await anna.Ok(HttpMethod.Delete, percorso);
        await anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Get, percorso);
    }

    [Fact] // F-NUC-10
    public async Task Le_aree_si_aggiungono_rinominano_ordinano_e_archiviano()
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        var orto = await anna.Crea("/v1/famiglia/aree", new { nome = "Orto" });
        var aree = (await anna.Famiglia())["aree"]!;
        Assert.Equal(["Casa", "Auto", "Salute", "Scuola", "Redditi", "Bollette", "Orto", "Altro"], Nomi(aree));

        await anna.Rifiutata(HttpStatusCode.Conflict, "nome_gia_usato", HttpMethod.Post, "/v1/famiglia/aree", new { nome = "orto" }, Persona.NuovaChiave());
        var percorso = $"/v1/famiglia/aree/{orto["id"]}";
        var giardino = await anna.Ok(HttpMethod.Patch, percorso, new { nome = "Giardino" }, etag: (string)orto["etag"]!);
        await anna.Rifiutata(HttpStatusCode.PreconditionFailed, "versione_superata", HttpMethod.Patch, percorso, new { nome = "X" }, etag: (string)orto["etag"]!);
        await anna.Rifiutata(HttpStatusCode.Conflict, "area_protetta", HttpMethod.Patch, "/v1/famiglia/aree/area-altro", new { archiviata = true }, etag: (string)aree.AsArray()[^1]!["etag"]!);

        var archiviata = await anna.Ok(HttpMethod.Patch, percorso, new { archiviata = true }, etag: (string)giardino["etag"]!);
        Assert.True((bool)archiviata["archiviata"]!);
        var ids = new[] { "area-altro", "area-bollette", "area-casa", "area-auto", "area-salute", "area-scuola", "area-redditi" };
        await anna.Rifiutata(HttpStatusCode.Conflict, "elenco_aree_superato", HttpMethod.Put, "/v1/famiglia/ordine-aree", new { areeIds = ids[1..] });
        await anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Put, "/v1/famiglia/ordine-aree", new { areeIds = ids.Append("area-casa") });
        await anna.Ok(HttpMethod.Put, "/v1/famiglia/ordine-aree", new { areeIds = ids });
        Assert.Equal(["Altro", "Bollette", "Casa", "Auto", "Salute", "Scuola", "Redditi", "Giardino"], Nomi((await anna.Famiglia())["aree"]!));
    }

    [Fact] // Accettazione di 4.1 e vincolo di CLAUDE.md: ogni percorso con un identificativo di un altro nucleo
    public async Task Le_risorse_di_un_altro_nucleo_non_esistono()
    {
        var (anna, famiglia) = await ambiente.EntraConFamiglia();
        var (carlo, _) = await ambiente.EntraConFamiglia();
        var membro = Membro(famiglia, "Anna");
        var invito = await anna.Crea("/v1/famiglia/inviti", new { email = "terza@example.com", nome = "Terza", colore = "sole" });
        var area = await anna.Crea("/v1/famiglia/aree", new { nome = "Orto" });
        await anna.Ok(HttpMethod.Put, $"/v1/famiglia/membri/{membro["id"]}/foto", Foto(Jpeg));
        var prima = (await anna.Famiglia()).ToJsonString();

        foreach (var (metodo, percorso, corpo) in new (HttpMethod, string, object?)[]
        {
            (HttpMethod.Patch, $"/v1/famiglia/membri/{membro["id"]}", new { nome = "X" }),
            (HttpMethod.Delete, $"/v1/famiglia/membri/{membro["id"]}", null),
            (HttpMethod.Get, $"/v1/famiglia/membri/{membro["id"]}/foto", null),
            (HttpMethod.Put, $"/v1/famiglia/membri/{membro["id"]}/foto", Foto(Jpeg)),
            (HttpMethod.Delete, $"/v1/famiglia/membri/{membro["id"]}/foto", null),
            (HttpMethod.Post, "/v1/famiglia/inviti", new { email = "x@example.com", membroId = (string)membro["id"]! }),
            (HttpMethod.Delete, $"/v1/famiglia/inviti/{invito["id"]}", null),
            (HttpMethod.Post, $"/v1/inviti/{invito["id"]}/accetta", null),
            (HttpMethod.Post, $"/v1/inviti/{invito["id"]}/rifiuta", null),
            (HttpMethod.Patch, $"/v1/famiglia/aree/{area["id"]}", new { nome = "X" }),
        })
        {
            await carlo.Rifiutata(HttpStatusCode.NotFound, "non_trovato", metodo, percorso, corpo, Persona.NuovaChiave(), (string)membro["etag"]!);
        }

        Assert.NotEqual((string)famiglia["id"]!, (string)(await carlo.Famiglia())["id"]!);
        Assert.Equal(prima, (await anna.Famiglia()).ToJsonString());
    }
}
