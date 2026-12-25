using System.Net;
using System.Text.Json.Nodes;
using Foresta.Application;
using Foresta.Domain;

namespace Foresta.Api.Tests;

/// <summary>F-LIS-01…08, dall'API.</summary>
public class ListeTest(Ambiente ambiente)
{
    private const string Spesa = "/v1/liste/lista-spesa";

    private static CancellationToken Annulla => TestContext.Current.CancellationToken;

    private static string Nuovo() => Identificativo.Nuovo(DateTimeOffset.UtcNow);

    private static Task<JsonObject> Modifica(Persona chi, string lista, params object[] modifiche) => chi.Ok(HttpMethod.Post, $"{lista}/modifiche", new { modifiche });

    /// <summary>Le voci come testo: quantità tra parentesi, x se è spuntata.</summary>
    private static string Voci(JsonNode lista) => string.Join(", ", lista["voci"]!.AsArray().Select(v =>
        (string)v!["testo"]! + ((string?)v["quantita"] is { } q ? $" ({q})" : "") + ((bool)v["spuntata"]! ? " x" : "")));

    private static async Task<string> Nomi(Persona chi) =>
        string.Join(", ", (await chi.Ok(HttpMethod.Get, "/v1/liste"))["liste"]!.AsArray().Select(l => (string)l!["nome"]!));

    private static async Task<(HttpStatusCode Stato, string? Etag)> Chiedi(HttpClient client, Persona chi, string percorso, string? etag)
    {
        var richiesta = new HttpRequestMessage(HttpMethod.Get, percorso);
        richiesta.Headers.Authorization = new("Bearer", (string)chi.Sessione["tokenAccesso"]!);
        if (etag is not null)
        {
            Assert.True(richiesta.Headers.TryAddWithoutValidation("If-None-Match", etag));
        }

        var risposta = await client.SendAsync(richiesta, Annulla);
        if (risposta.StatusCode == HttpStatusCode.NotModified)
        {
            Assert.Empty(await risposta.Content.ReadAsByteArrayAsync(Annulla));
        }

        return (risposta.StatusCode, risposta.Headers.ETag?.ToString());
    }

    [Theory] // F-LIS-01: comunque si arrivi la prima volta.
    [InlineData("elenco")]
    [InlineData("una")]
    [InlineData("voci")]
    [InlineData("nome")]
    [InlineData("nuova")]
    public async Task Le_liste_iniziali_ci_sono_sempre(string prima)
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        var attese = "Spesa, Farmacia";
        switch (prima)
        {
            case "una":
                Assert.Equal("Farmacia", (string?)(await anna.Ok(HttpMethod.Get, "/v1/liste/lista-farmacia"))["nome"]);
                break;
            case "voci":
                Assert.Equal("Latte", Voci(await Modifica(anna, Spesa, new { voceId = Nuovo(), testo = "Latte" })));
                break;
            case "nome":
                await anna.Ok(HttpMethod.Put, Spesa, new { nome = "Mercato" });
                attese = "Mercato, Farmacia";
                break;
            case "nuova":
                await anna.Ok(HttpMethod.Put, $"/v1/liste/{Nuovo()}", new { nome = "Vacanze" });
                attese = "Spesa, Farmacia, Vacanze";
                break;
        }

        Assert.Equal(attese, await Nomi(anna));
    }

    [Fact] // F-LIS-01
    public async Task Due_prime_aperture_insieme_creano_le_liste_iniziali_una_volta_sola()
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        Assert.All(await Task.WhenAll(Enumerable.Range(0, 6).Select(_ => Nomi(anna))), n => Assert.Equal("Spesa, Farmacia", n));
    }

    [Fact] // F-LIS-01, F-ELI-01
    public async Task Le_liste_iniziali_eliminate_non_tornano()
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        await anna.Ok(HttpMethod.Delete, Spesa);
        await anna.Ok(HttpMethod.Delete, Spesa);
        await anna.Ok(HttpMethod.Delete, "/v1/liste/lista-farmacia");
        Assert.Equal("", await Nomi(anna));
        await anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Get, Spesa);
        await anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Post, $"{Spesa}/modifiche", new { modifiche = new[] { new { voceId = Nuovo(), testo = "Latte" } } });
        await anna.Rifiutata(HttpStatusCode.Conflict, "stato_non_compatibile", HttpMethod.Put, Spesa, new { nome = "Spesa" });
        Assert.Equal("Spesa", (string?)(await anna.Ok(HttpMethod.Post, $"{Spesa}/ripristina"))["nome"]);
        await anna.Ok(HttpMethod.Post, $"{Spesa}/ripristina");
        Assert.Equal("Spesa", await Nomi(anna));
    }

    [Fact] // F-LIS-01
    public async Task Una_lista_si_crea_e_si_rinomina_con_la_stessa_richiesta()
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        var lista = $"/v1/liste/{Nuovo()}";
        var creata = await anna.Ok(HttpMethod.Put, lista, new { nome = "  Vacanze " });
        Assert.Equal(("Vacanze", ""), ((string)creata["nome"]!, Voci(creata)));
        Assert.Equal((string?)creata["etag"], (string?)(await anna.Ok(HttpMethod.Put, lista, new { nome = "Vacanze" }))["etag"]);
        await Modifica(anna, lista, new { voceId = Nuovo(), testo = "Tenda" });
        var rinominata = await anna.Ok(HttpMethod.Put, lista, new { nome = "Mare" });
        Assert.Equal(("Mare", "Tenda"), ((string)rinominata["nome"]!, Voci(rinominata)));
        await anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Put, lista, new { nome = " " });
        await anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Put, "/v1/liste/lista-inventata", new { nome = "x" });
    }

    [Fact] // F-LIS-08
    public async Task Al_massimo_trenta_liste_anche_se_nascono_insieme()
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        var ids = Enumerable.Range(0, 28).Select(_ => Nuovo()).ToList();
        foreach (var id in ids.Take(26))
        {
            await anna.Ok(HttpMethod.Put, $"/v1/liste/{id}", new { nome = "Uguale" });
        }

        var insieme = await Task.WhenAll(ids.Skip(26).Append(Nuovo()).Append(Nuovo()).Select(id => anna.Invia(HttpMethod.Put, $"/v1/liste/{id}", new { nome = "Ultima" })));
        Assert.Equal([200, 200, 409, 409], insieme.Select(r => (int)r.StatusCode).Order());
        await anna.Rifiutata(HttpStatusCode.Conflict, "limite_raggiunto", HttpMethod.Put, $"/v1/liste/{Nuovo()}", new { nome = "x" });

        // Cambiare nome si può, e un posto lasciato libero si può riprendere una volta sola.
        await anna.Ok(HttpMethod.Put, $"/v1/liste/{ids[0]}", new { nome = "Altro nome" });
        await anna.Ok(HttpMethod.Delete, Spesa);
        await anna.Ok(HttpMethod.Put, $"/v1/liste/{Nuovo()}", new { nome = "Al suo posto" });
        await anna.Rifiutata(HttpStatusCode.Conflict, "limite_raggiunto", HttpMethod.Post, $"{Spesa}/ripristina");
    }

    [Fact] // F-LIS-02, F-LIS-07
    public async Task Le_modifiche_cambiano_solo_i_campi_indicati()
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        var (bruno, brunoId) = await ambiente.Aggiungi(anna);
        var (latte, pane, uova) = (Nuovo(), Nuovo(), Nuovo());
        await Modifica(anna, Spesa,
            new { voceId = latte, testo = " Latte ", quantita = "2 litri" }, new { voceId = pane, testo = "Pane" }, new { voceId = uova, testo = "Uova" });

        // Uno spunta, l'altro corregge: non si perde nulla.
        await Modifica(bruno, Spesa, new { voceId = latte, spuntata = true });
        var dopo = await Modifica(anna, Spesa, new { voceId = latte, testo = "Latte intero" });
        Assert.Equal("Pane, Uova, Latte intero (2 litri) x", Voci(dopo));
        var spuntata = dopo["voci"]![2]!;
        Assert.Equal(("Anna", brunoId, "Bruno"), ((string)spuntata["creataDa"]!["nome"]!, (string)spuntata["spuntataDa"]!["membroId"]!, (string)spuntata["spuntataDa"]!["nome"]!));
        Assert.Null(dopo["voci"]![0]!["spuntataDa"]);

        // Le spuntate dall'ultima, anche nella stessa richiesta. Rispuntarla non cambia chi è stato.
        dopo = await Modifica(anna, Spesa, new { voceId = uova, spuntata = true }, new { voceId = pane, spuntata = true }, new { voceId = latte, spuntata = true });
        Assert.Equal("Pane x, Uova x, Latte intero (2 litri) x", Voci(dopo));
        Assert.Equal("Bruno", (string?)dopo["voci"]![2]!["spuntataDa"]!["nome"]);

        // Tolta la spunta torna al suo posto; la quantità vuota si toglie.
        Assert.Equal("Latte intero, Pane x, Uova x", Voci(await Modifica(anna, Spesa, new { voceId = latte, spuntata = false, quantita = "" })));
    }

    [Fact] // F-LIS-05, F-LIS-07
    public async Task Una_voce_eliminata_resta_eliminata_finche_qualcuno_non_la_ripristina()
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        var (latte, pane, mai) = (Nuovo(), Nuovo(), Nuovo());
        await Modifica(anna, Spesa, new { voceId = latte, testo = "Latte", quantita = "2" }, new { voceId = pane, testo = "Pane" });
        Assert.Equal("Pane", Voci(await Modifica(anna, Spesa, new { voceId = latte, eliminata = true })));

        // Le modifiche di un telefono rimasto senza rete, e di una voce mai esistita.
        Assert.Equal("Pane", Voci(await Modifica(anna, Spesa,
            new { voceId = latte, testo = "Latte", quantita = "3" }, new { voceId = latte, spuntata = true }, new { voceId = mai, spuntata = true }, new { voceId = mai, eliminata = false })));
        Assert.Equal("Latte (2), Pane", Voci(await Modifica(anna, Spesa, new { voceId = latte, eliminata = false })));

        // Aggiunta e già tolta senza rete: la stessa aggiunta, arrivata tardi, non la fa comparire.
        Assert.Equal("Latte (2), Pane", Voci(await Modifica(anna, Spesa, new { voceId = mai, testo = "Burro", eliminata = true })));
        Assert.Equal("Latte (2), Pane", Voci(await Modifica(anna, Spesa, new { voceId = mai, testo = "Burro" })));

        // L'ordine è quello inviato.
        Assert.Equal("Latte (2)", Voci(await Modifica(anna, Spesa, new { voceId = pane, eliminata = true }, new { voceId = pane, eliminata = false }, new { voceId = pane, eliminata = true })));
    }

    [Fact] // F-LIS-05, F-LIS-08
    public async Task Le_modifiche_valgono_tutte_o_nessuna()
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        var ids = Enumerable.Range(0, 301).Select(_ => Nuovo()).ToList();
        await Modifica(anna, Spesa, [.. ids.Take(299).Select(id => new { voceId = id, testo = "x" })]);
        await anna.Rifiutata(HttpStatusCode.Conflict, "limite_raggiunto", HttpMethod.Post, $"{Spesa}/modifiche",
            new { modifiche = new object[] { new { voceId = ids[0], testo = "cambiata" }, new { voceId = ids[299], testo = "y" }, new { voceId = ids[300], testo = "z" } } });
        var rimasta = await anna.Ok(HttpMethod.Get, Spesa);
        Assert.Equal(299, rimasta["voci"]!.AsArray().Count);
        Assert.DoesNotContain("cambiata", rimasta.ToJsonString());

        // Le eliminate non contano, e nemmeno ciò che torna sotto il limite nella stessa richiesta.
        Assert.Equal(300, (await Modifica(anna, Spesa, new { voceId = ids[299], testo = "y" }, new { voceId = ids[300], testo = "z" }, new { voceId = ids[0], eliminata = true }))["voci"]!.AsArray().Count);
        await anna.Rifiutata(HttpStatusCode.Conflict, "limite_raggiunto", HttpMethod.Post, $"{Spesa}/modifiche", new { modifiche = new[] { new { voceId = ids[0], eliminata = false } } });

        foreach (var sbagliate in new object[]
        {
            Array.Empty<object>(), Enumerable.Range(0, 301).Select(i => new { voceId = ids[i], spuntata = true }), new object?[] { null }, new[] { new { voceId = "x" } },
            new[] { new { voceId = ids[1], testo = " " } }, new[] { new { voceId = ids[1], testo = new string('a', 201) } }, new[] { new { voceId = ids[1], quantita = new string('1', 41) } },
        })
        {
            await anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Post, $"{Spesa}/modifiche", new { modifiche = sbagliate });
        }
    }

    [Fact] // F-LIS-04, F-LIS-05
    public async Task Ripetere_non_cambia_nulla_e_chi_ha_gia_tutto_riceve_304_con_una_lettura()
    {
        var (anna, famiglia) = await ambiente.EntraConFamiglia();
        var famigliaId = (string)famiglia["id"]!;
        using var client = ambiente.CreateClient();
        object[] modifiche = [new { voceId = Nuovo(), testo = "Latte", spuntata = true }, new { voceId = Nuovo(), testo = "Pane" }];
        var etag = (string)(await Modifica(anna, Spesa, modifiche))["etag"]!;
        var elenco = (await Chiedi(client, anna, "/v1/liste", null)).Etag!;
        Assert.Equal(etag, (string?)(await Modifica(anna, Spesa, modifiche))["etag"]);
        Assert.Equal((HttpStatusCode.OK, etag), await Chiedi(client, anna, Spesa, null));

        ambiente.Deposito.Segui(famigliaId);
        Assert.Equal((HttpStatusCode.NotModified, etag), await Chiedi(client, anna, Spesa, etag));
        Assert.Equal((HttpStatusCode.NotModified, etag), await Chiedi(client, anna, Spesa, $"\"altro\", W/{etag}"));
        Assert.Equal((HttpStatusCode.NotModified, elenco), await Chiedi(client, anna, "/v1/liste", elenco));

        // Il membro lo rilegge la sessione, a ogni richiesta.
        Assert.Equal(["Lista", "Lista", "RegistroListe"], ambiente.Deposito.Seguite(famigliaId).Where(l => l != "Membro"));

        await Modifica(anna, "/v1/liste/lista-farmacia", new { voceId = Nuovo(), testo = "Cerotti" });
        Assert.Equal(HttpStatusCode.NotModified, (await Chiedi(client, anna, Spesa, etag)).Stato);
        Assert.Equal(HttpStatusCode.OK, (await Chiedi(client, anna, "/v1/liste", elenco)).Stato);
        await Modifica(anna, Spesa, new { voceId = Nuovo(), testo = "Uova" });
        var (stato, nuovo) = await Chiedi(client, anna, Spesa, etag);
        Assert.Equal(HttpStatusCode.OK, stato);
        Assert.NotEqual(etag, nuovo);
    }

    [Theory] // F-LIS-05, F-LIS-07: nessuna modifica si perde, e "riprova" non si confonde con "lista eliminata"
    [InlineData(8)]
    [InlineData(20)]
    [InlineData(40)]
    public async Task Tante_modifiche_insieme_a_liste_diverse_arrivano_tutte(int quante)
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        var (bruno, _) = await ambiente.Aggiungi(anna);
        await Nomi(anna);
        var rimaste = Enumerable.Range(0, quante).Select(i => (Chi: i % 3 == 0 ? bruno : anna, Lista: i % 2 == 0 ? Spesa : "/v1/liste/lista-farmacia", Voce: new { voceId = Nuovo(), testo = $"Voce {i}" })).ToList();
        for (var giro = 0; rimaste.Count > 0; giro++)
        {
            Assert.True(giro < 20);
            var orologio = System.Diagnostics.Stopwatch.StartNew();
            var risposte = await Task.WhenAll(rimaste.Select(r => r.Chi.Invia(HttpMethod.Post, $"{r.Lista}/modifiche", new { modifiche = new[] { r.Voce } })));
            TestContext.Current.SendDiagnosticMessage($"{quante} insieme, giro {giro}: {string.Join(", ", risposte.GroupBy(r => (int)r.StatusCode).Select(g => $"{g.Count()} volte {g.Key}"))} in {orologio.ElapsedMilliseconds} ms");
            Assert.All(risposte, r => Assert.True(r.StatusCode == HttpStatusCode.OK || (r.StatusCode == HttpStatusCode.ServiceUnavailable && r.Headers.RetryAfter is not null)));
            rimaste = [.. rimaste.Where((_, i) => risposte[i].StatusCode != HttpStatusCode.OK)];
        }

        var arrivate = (await Task.WhenAll(new[] { Spesa, "/v1/liste/lista-farmacia" }.Select(l => anna.Ok(HttpMethod.Get, l)))).SelectMany(l => l["voci"]!.AsArray()).Select(v => (string)v!["testo"]!);
        Assert.Equal(Enumerable.Range(0, quante).Select(i => $"Voce {i}").Order(), arrivate.Order());
    }

    [Fact] // F-LIS-02, F-LIS-05: l'app conserva le modifiche e le rimanda uguali
    public async Task Se_i_tentativi_finiscono_risponde_503_non_salva_nulla_e_ripetere_va_a_buon_fine()
    {
        // Un ambiente suo: le altre prove scrivono insieme a questa.
        await using var scena = await Scena.Prepara("foresta-prove-agenda");
        var anna = scena.Anna;
        await Nomi(anna);
        var eventi = "/v1/eventi";
        var evento = new { titolo = "Dentista", giorno = "2027-01-14" };
        var (voce, nuova, chiave) = (new { modifiche = new[] { new { voceId = Nuovo(), testo = "Latte" } } }, $"/v1/liste/{Nuovo()}", Persona.NuovaChiave());
        (Type Tipo, HttpMethod Metodo, string Percorso, object? Corpo, string? Chiave)[] richieste =
        [
            (typeof(Lista), HttpMethod.Post, $"{Spesa}/modifiche", voce, null),
            (typeof(Lista), HttpMethod.Put, nuova, new { nome = "Vacanze" }, null),
            (typeof(Domain.Evento), HttpMethod.Post, eventi, evento, chiave),
            (typeof(Contenuto), HttpMethod.Post, "/v1/contenuti", new { origine = "scritta", nota = new { testo = "Una volta sola" } }, Persona.NuovaChiave()),
        ];
        foreach (var (tipo, metodo, percorso, corpo, sua) in richieste)
        {
            var prima = (await anna.Ok(HttpMethod.Get, "/v1/liste")).ToJsonString();
            scena.Ambiente.Deposito.Conteso = tipo;
            var risposta = await anna.Invia(metodo, percorso, corpo, sua);
            scena.Ambiente.Deposito.Conteso = null;
            Assert.Equal((HttpStatusCode.ServiceUnavailable, "1"), (risposta.StatusCode, risposta.Headers.RetryAfter?.ToString()));
            Assert.Equal("scritture_in_corso", (string)JsonNode.Parse(await risposta.Content.ReadAsStringAsync(Annulla))!["codice"]!);
            Assert.Equal(prima, (await anna.Ok(HttpMethod.Get, "/v1/liste")).ToJsonString());

            // Due volte: anche se la prima risposta si perde non nasce un doppione.
            await anna.Ok(metodo, percorso, corpo, sua);
            await anna.Ok(metodo, percorso, corpo, sua);
        }

        Assert.Equal("Latte", Voci(await anna.Ok(HttpMethod.Get, Spesa)));
        Assert.Equal("Spesa, Farmacia, Vacanze", await Nomi(anna));
        Assert.Single(await scena.Ambiente.Deposito.Elenca<Domain.Evento>(scena.FamigliaId, Annulla));
        Assert.Single(await scena.Ambiente.Deposito.Elenca<Contenuto>(scena.FamigliaId, Annulla), c => c.Valore.Categoria == Categoria.Nota);
    }

    [Fact] // F-LIS-02
    public async Task I_testi_stanno_su_una_riga_senza_caratteri_invisibili()
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        await Modifica(anna, Spesa, new { voceId = Nuovo(), testo = " Latte\n\u202Eintero\0 ", quantita = "2\tlitri" });
        Assert.Equal("Latte intero (2 litri)", Voci(await anna.Ok(HttpMethod.Get, Spesa)));
        Assert.Equal("Per casa", (string)(await anna.Ok(HttpMethod.Put, $"/v1/liste/{Nuovo()}", new { nome = "Per\r\ncasa\u200B" }))["nome"]!);
        foreach (var testo in new[] { "\0\u202E", new string('a', 201), new string('a', 5000), $"{new string('a', 195)} {new string('b', 5)}" })
        {
            await anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Post, $"{Spesa}/modifiche", new { modifiche = new[] { new { voceId = Nuovo(), testo } } });
        }
    }

    [Fact] // F-LIS-07
    public async Task Le_modifiche_contemporanee_si_applicano_tutte()
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        var (bruno, _) = await ambiente.Aggiungi(anna);
        var comune = Nuovo();
        await Modifica(anna, Spesa, new { voceId = comune, testo = "Latte" });
        await Task.WhenAll(
            Modifica(anna, Spesa, new { voceId = comune, testo = "Latte intero" }),
            Modifica(bruno, Spesa, new { voceId = comune, spuntata = true }),
            Modifica(anna, Spesa, new { voceId = comune, quantita = "2" }),
            Modifica(bruno, Spesa, new { voceId = Nuovo(), testo = "Pane" }),
            Modifica(anna, "/v1/liste/lista-farmacia", new { voceId = Nuovo(), testo = "Cerotti" }));
        Assert.Equal("Pane, Latte intero (2) x", Voci(await anna.Ok(HttpMethod.Get, Spesa)));
        Assert.Equal("Cerotti", Voci(await anna.Ok(HttpMethod.Get, "/v1/liste/lista-farmacia")));
    }

    [Fact]
    public async Task Le_liste_di_un_altro_nucleo_non_esistono()
    {
        var (anna, _) = await ambiente.EntraConFamiglia();
        var (estranea, _) = await ambiente.EntraConFamiglia();
        var lista = $"/v1/liste/{Nuovo()}";
        var voce = Nuovo();
        await anna.Ok(HttpMethod.Put, lista, new { nome = "Regali" });
        await Modifica(anna, lista, new { voceId = voce, testo = "Trenino" });
        var prima = (await anna.Ok(HttpMethod.Get, lista)).ToJsonString();

        await estranea.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Get, lista);
        await estranea.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Post, $"{lista}/modifiche", new { modifiche = new[] { new { voceId = voce, testo = "x" } } });
        await estranea.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Delete, lista);
        await estranea.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Post, $"{lista}/ripristina");
        Assert.Equal("Spesa, Farmacia", await Nomi(estranea));

        // Lo stesso identificativo è un'altra lista, vuota.
        Assert.Equal("", Voci(await estranea.Ok(HttpMethod.Put, lista, new { nome = "Mia" })));
        await estranea.Ok(HttpMethod.Delete, lista);
        await Modifica(estranea, Spesa, new { voceId = voce, testo = "Altro" });
        Assert.Equal(prima, (await anna.Ok(HttpMethod.Get, lista)).ToJsonString());
        Assert.Equal("", Voci(await anna.Ok(HttpMethod.Get, Spesa)));

        var senzaNucleo = await ambiente.Entra();
        foreach (var (metodo, percorso, corpo) in new (HttpMethod, string, object?)[]
        {
            (HttpMethod.Get, "/v1/liste", null), (HttpMethod.Get, lista, null), (HttpMethod.Put, lista, new { nome = "x" }), (HttpMethod.Delete, lista, null),
            (HttpMethod.Post, $"{lista}/ripristina", null), (HttpMethod.Post, $"{lista}/modifiche", new { modifiche = new[] { new { voceId = voce, testo = "x" } } }),
        })
        {
            await senzaNucleo.Rifiutata(HttpStatusCode.NotFound, "non_trovato", metodo, percorso, corpo);
        }
    }

    [Fact] // F-LIS-06, SPEC 11
    public async Task Le_liste_non_notificano_e_non_finiscono_nei_log()
    {
        await using var scena = await Scena.Prepara("foresta-prove-liste");
        await scena.Ambiente.Aggiungi(scena.Anna);
        var lista = $"/v1/liste/{Nuovo()}";
        await scena.Anna.Ok(HttpMethod.Put, lista, new { nome = "Segretissima" });
        await Modifica(scena.Anna, lista, new { voceId = Nuovo(), testo = "Sorpresa", quantita = "quarantadue" });
        await scena.Anna.Invia(HttpMethod.Post, $"{lista}/modifiche", new { modifiche = new[] { new { voceId = "x", testo = "Sorpresa" } } });
        await scena.Anna.Ok(HttpMethod.Delete, lista);
        Assert.Empty(scena.Ambiente.Coda.Notifiche);
        Assert.DoesNotContain(scena.Ambiente.Log.Righe, r => r.Contains("Segretissima") || r.Contains("Sorpresa") || r.Contains("quarantadue"));
    }

    [Fact] // F-ELI-02, SPEC 7.7, 10
    public async Task Il_job_cancella_voci_e_liste_eliminate_da_trenta_giorni()
    {
        await using var scena = await Scena.Prepara("foresta-prove-liste");
        var (anna, orologio) = (scena.Anna, scena.Ambiente.Orologio);
        var (vecchia, recente, viva) = (Nuovo(), Nuovo(), Nuovo());
        await Modifica(anna, Spesa, new { voceId = vecchia, testo = "Vecchia" }, new { voceId = recente, testo = "Recente" }, new { voceId = viva, testo = "Viva" });
        await Modifica(anna, Spesa, new { voceId = vecchia, eliminata = true });
        await anna.Ok(HttpMethod.Delete, "/v1/liste/lista-farmacia");
        orologio.Avanza(TimeSpan.FromDays(29));
        await anna.Accedi();
        await Modifica(anna, Spesa, new { voceId = recente, eliminata = true });
        var ora = Roma.Locale(orologio.GetUtcNow()).Hour;
        orologio.Avanza(TimeSpan.FromHours((4 - ora + 24) % 24));
        await anna.Accedi();

        // Il giorno prima non succede nulla.
        var etag = (string)(await anna.Ok(HttpMethod.Get, Spesa))["etag"]!;
        if ((await scena.Leggi<Lista>("lista-farmacia"))!.EliminatoIl + Lista.PermanenzaEliminate > orologio.GetUtcNow())
        {
            Assert.Equal(0, (await scena.Job()).Liste);
            Assert.Equal(etag, (string?)(await anna.Ok(HttpMethod.Get, Spesa))["etag"]);
        }

        orologio.Avanza(TimeSpan.FromDays(1));
        await anna.Accedi();
        await anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Post, "/v1/liste/lista-farmacia/ripristina");
        Assert.Equal("Viva", Voci(await Modifica(anna, Spesa, new { voceId = vecchia, eliminata = false })));
        Assert.Contains(await scena.Voci("lista-spesa"), v => v.Testo == "Vecchia");
        Assert.InRange((await scena.Job()).Liste, 2, int.MaxValue);
        Assert.Equal(["Recente", "Viva"], (await scena.Voci("lista-spesa")).Select(v => v.Testo));
        Assert.Null(await scena.Leggi<Lista>("lista-farmacia"));
        Assert.Equal("Recente, Viva", Voci(await Modifica(anna, Spesa, new { voceId = recente, eliminata = false })));

        // Quella iniziale non torna, nemmeno se la chiede un telefono rimasto indietro.
        Assert.Equal("Spesa", await Nomi(anna));
        await anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Get, "/v1/liste/lista-farmacia");
        await anna.Rifiutata(HttpStatusCode.Conflict, "stato_non_compatibile", HttpMethod.Put, "/v1/liste/lista-farmacia", new { nome = "Farmacia" });
        Assert.Equal(0, (await scena.Job()).Liste);
    }

    [Fact] // SPEC 7.7
    public void Delle_voci_eliminate_si_dimenticano_le_piu_vecchie_oltre_il_limite()
    {
        var adesso = DateTimeOffset.UtcNow;
        var lista = Lista.Iniziali("F", adesso)[0];
        for (var i = 0; i < Lista.MassimoEliminate + 10; i++)
        {
            lista = lista.Applica([new ModificaVoce($"{i}", "x", Eliminata: true)], "M", adesso);
        }

        Assert.Equal(Enumerable.Range(10, Lista.MassimoEliminate).Select(i => $"{i}"), lista.Voci.Select(v => v.Id));
    }
}
