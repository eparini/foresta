using System.Net;
using System.Text.Json;
using System.Text.Json.Nodes;
using Foresta.Application;
using Foresta.Domain;
using static Foresta.Api.Tests.ChatTest;

namespace Foresta.Api.Tests;

/// <summary>
/// Le azioni nate dalla chat (F-CHA-04…06, SPEC 7.8, 8.5, 8.6). Il modello segue un copione: qui si prova che cosa il
/// server gli lascia fare. Dati inventati.
/// </summary>
public class AzioniTest
{
    private const string Spesa = "lista-spesa";

    private static CancellationToken Annulla => TestContext.Current.CancellationToken;

    private static string Id(JsonNode? nodo) => (string)nodo!["id"]!;

    private static string Fatto(string testo = "Ecco la scheda.") => JsonSerializer.Serialize(new { testo, evidenza = (string?)null, fonti = Array.Empty<object>(), voci = Array.Empty<string>() });

    private static ChiamataStrumento Chiama(string nome, object argomenti) => new($"a-{Guid.NewGuid():N}", nome, JsonSerializer.Serialize(argomenti));

    private static ChiamataStrumento Evento(string titolo = "Dentista", string giorno = "2027-01-14", string? ora = "09:00", string tipo = "promemoria", params string[] personeIds) =>
        Chiama("crea_evento", new { titolo, tipo, giorno, ora, giornoFine = (string?)null, oraFine = (string?)null, ripeti = (string?)null, ripetiFinoAl = (string?)null, personeIds, areeIds = Array.Empty<string>() });

    private static ChiamataStrumento Pagamento(string importo = "45", string areaId = "area-casa", string? fornitore = "Tubi Finti") =>
        Chiama("crea_pagamento", new { fornitore, causale = (string?)null, importo, scadenza = "2027-01-20", periodoDa = (string?)null, periodoA = (string?)null, areaId, personeIds = Array.Empty<string>() });

    private static ChiamataStrumento Nota(string testo = "La chiave è dal vicino", params string[] areeIds) =>
        Chiama("crea_nota", new { testo, personeIds = Array.Empty<string>(), areeIds });

    private static ChiamataStrumento Lista(string? listaId = Spesa, string? nuovaLista = null, string[]? spunta = null, params string[] aggiungi) =>
        Chiama("modifica_lista", new
        {
            listaId,
            nuovaLista,
            aggiungi = aggiungi.Select(a => a.Split('|')).Select(a => new { testo = a[0], quantita = a.Length > 1 ? a[1] : null }),
            spunta = spunta ?? [],
        });

    private static ChiamataStrumento Liste(string? listaId = null) => Chiama("leggi_liste", new { listaId });

    private static ChiamataStrumento Correggi(string id, string? titolo = null, string? importo = null, string? fornitore = null, string[]? personeIds = null, params string[] svuota) =>
        Chiama("correggi_contenuto", new
        {
            id,
            titolo,
            tipo = (string?)null,
            personeIds,
            areeIds = (string[]?)null,
            dataDocumento = (string?)null,
            fornitore,
            importo,
            scadenza = (string?)null,
            periodoDa = (string?)null,
            periodoA = (string?)null,
            svuota,
        });

    /// <summary>Una domanda sola in una conversazione nuova: gli eventi della risposta.</summary>
    private static async Task<List<ChatTest.Evento>> Fai(Scena scena, string conversazione, params ChiamataStrumento[] strumenti)
    {
        scena.Ambiente.Chat.Copione = Copione(Fatto(), strumenti);
        var eventi = await Chiedi(scena.Anna, conversazione, "Fallo");
        Assert.Equal("fine", eventi[^1].Nome);
        return eventi;
    }

    /// <summary>L'unica azione della risposta.</summary>
    private static async Task<JsonNode> Azione(Scena scena, params ChiamataStrumento[] strumenti) =>
        Assert.Single((await Fai(scena, await Apri(scena.Anna), strumenti))[^1].Dati["messaggio"]!["azioni"]!.AsArray())!;

    /// <summary>Come `Azione`, ma il modello ha appena letto un documento.</summary>
    private static async Task<JsonNode> DaConfermare(Scena scena, ChiamataStrumento chiamata)
    {
        await Documento(scena, "Volantino", ["Girasole inventato"]);
        var azione = await Azione(scena, Cerca("girasole"), chiamata);

        // Una lista o un contenuto che ci sono già si possono aprire anche prima.
        Assert.Equal(
            ("da_confermare", (string?)azione["lista"]?["nome"] == "Spesa" ? Spesa : (string?)azione["correzione"]?["contenutoId"]),
            ((string)azione["stato"]!, (string?)azione["risultatoId"]));
        return azione;
    }

    private static Task<JsonObject> Conferma(Scena scena, JsonNode azione) => scena.Anna.Ok(HttpMethod.Post, $"/v1/azioni/{Id(azione)}/conferma");

    private static Task<JsonObject> Annulla_(Scena scena, JsonNode azione) => scena.Anna.Ok(HttpMethod.Post, $"/v1/azioni/{Id(azione)}/annulla");

    private static Task Superata(Scena scena, JsonNode azione, string verso) =>
        scena.Anna.Rifiutata(HttpStatusCode.Conflict, "azione_superata", HttpMethod.Post, $"/v1/azioni/{Id(azione)}/{verso}");

    private static async Task<string> Voci(Scena scena, string listaId = Spesa) =>
        string.Join(", ", (await scena.Anna.Ok(HttpMethod.Get, $"/v1/liste/{listaId}"))["voci"]!.AsArray().Select(v => $"{v!["testo"]}{(v["quantita"] is { } q ? $" ({q})" : "")}{((bool)v["spuntata"]! ? " x" : "")}"));

    private static Task Tocca(Scena scena, string listaId, object modifica) => scena.Anna.Ok(HttpMethod.Post, $"/v1/liste/{listaId}/modifiche", new { modifiche = new[] { modifica } });

    [Fact] // F-CHA-04, F-CHA-05
    public async Task Senza_testo_di_contenuti_l_evento_nasce_subito_si_annulla_e_si_ripete()
    {
        await using var scena = await Prepara();
        var conversazione = await Apri(scena.Anna);
        var eventi = await Fai(scena, conversazione, Evento());
        Assert.Equal(["inizio", "strumento", "azione", "testo", "fine"], eventi.Select(e => e.Nome).Distinct());
        var azione = eventi.Single(e => e.Nome == "azione").Dati["azione"]!;
        Assert.Equal(("crea_evento", "eseguita"), ((string)azione["tipo"]!, (string)azione["stato"]!));
        Assert.Equal("""{"titolo":"Dentista","tipo":"promemoria","giorno":"2027-01-14","ora":"09:00","personeIds":[],"areeIds":[]}""", azione["evento"]!.ToJsonString());
        Assert.False(azione.AsObject().ContainsKey("pagamento") || azione.AsObject().ContainsKey("nota") || azione.AsObject().ContainsKey("lista") || azione.AsObject().ContainsKey("correzione"));
        Assert.Equal(azione.ToJsonString(), Assert.Single(eventi[^1].Dati["messaggio"]!["azioni"]!.AsArray())!.ToJsonString());
        Assert.Equal("eseguita", (string)Assert.Single(Esiti(scena))["azione"]!);

        var percorso = $"/v1/eventi/{azione["risultatoId"]}";
        var evento = await scena.Anna.Ok(HttpMethod.Get, percorso);
        Assert.Equal(("confermato", "Anna", null), ((string)evento["stato"]!, (string)evento["creatoDa"]!["nome"]!, (string?)evento["eliminatoIl"]));

        foreach (var _ in Enumerable.Range(0, 2))
        {
            var annullata = await Annulla_(scena, azione);
            Assert.Equal(("annullata", null), ((string)annullata["stato"]!, (string?)annullata["risultatoId"]));
            Assert.NotNull((string?)(await scena.Anna.Ok(HttpMethod.Get, percorso))["eliminatoIl"]);
        }

        foreach (var _ in Enumerable.Range(0, 2))
        {
            Assert.Equal(("eseguita", (string)evento["id"]!), ((string)(await Conferma(scena, azione))["stato"]!, (string)(await Conferma(scena, azione))["risultatoId"]!));
            Assert.Null((string?)(await scena.Anna.Ok(HttpMethod.Get, percorso))["eliminatoIl"]);
        }

        // Si può annullare di nuovo, e la cronologia mostra lo stato di adesso.
        await Annulla_(scena, azione);
        var messaggi = await Messaggi(scena.Anna, conversazione);
        Assert.Equal("annullata", (string)messaggi[0]!["azioni"]![0]!["stato"]!);
        Assert.False(messaggi[1]!.AsObject().ContainsKey("azioni"));
        Assert.DoesNotContain(scena.Ambiente.Log.Righe, r => r.Contains("Dentista", StringComparison.OrdinalIgnoreCase));
        Assert.Contains(scena.Ambiente.Log.Righe, r => r.Contains("1 azioni (0 da confermare)", StringComparison.Ordinal));
    }

    [Fact] // F-CHA-05: una modifica umana non si perde
    public async Task Cio_che_una_persona_ha_toccato_non_si_annulla_e_cio_che_ha_eliminato_non_torna()
    {
        await using var scena = await Prepara();
        var azione = await Azione(scena, Evento());
        var percorso = $"/v1/eventi/{azione["risultatoId"]}";
        await scena.Anna.Ok(HttpMethod.Patch, percorso, new { ora = "10:00" }, etag: (string)(await scena.Anna.Ok(HttpMethod.Get, percorso))["etag"]!);
        await Superata(scena, azione, "annulla");
        Assert.Null((string?)(await scena.Anna.Ok(HttpMethod.Get, percorso))["eliminatoIl"]);

        var pagamento = await Azione(scena, Pagamento());
        Assert.Equal(4500, (int)pagamento["pagamento"]!["importoCentesimi"]!);
        var pagato = $"/v1/pagamenti/{pagamento["risultatoId"]}";
        await scena.Anna.Ok(HttpMethod.Put, $"{pagato}/pagato", new { }, etag: (string)(await scena.Anna.Ok(HttpMethod.Get, pagato))["etag"]!);
        await Superata(scena, pagamento, "annulla");

        // Eliminato da una persona: annullare non ha altro da fare, ripetere non lo riporta.
        var eliminato = await Azione(scena, Evento("Oculista"));
        percorso = $"/v1/eventi/{eliminato["risultatoId"]}";
        Assert.Equal(HttpStatusCode.NoContent, (await scena.Anna.Invia(HttpMethod.Delete, percorso)).StatusCode);
        Assert.Equal("annullata", (string)(await Annulla_(scena, eliminato))["stato"]!);
        await Superata(scena, eliminato, "conferma");
        Assert.NotNull((string?)(await scena.Anna.Ok(HttpMethod.Get, percorso))["eliminatoIl"]);
    }

    [Fact] // F-CHA-06, SPEC 8.6: la regola è nel codice
    public async Task Con_il_testo_di_un_contenuto_nel_contesto_non_si_scrive_nulla_senza_conferma()
    {
        await using var scena = await Prepara();
        var azione = await DaConfermare(scena, Evento());
        Assert.Equal("da_confermare", (string)Esiti(scena)[^1]["azione"]!);
        Assert.Empty(await scena.Ambiente.Deposito.Elenca<Domain.Evento>(scena.FamigliaId, Annulla));

        // Rinunciare non scrive nulla, e ci si può ripensare.
        Assert.Equal("annullata", (string)(await Annulla_(scena, azione))["stato"]!);
        Assert.Empty(await scena.Ambiente.Deposito.Elenca<Domain.Evento>(scena.FamigliaId, Annulla));
        Assert.Equal("eseguita", (string)(await Conferma(scena, azione))["stato"]!);
        var evento = Assert.Single(await scena.Ambiente.Deposito.Elenca<Domain.Evento>(scena.FamigliaId, Annulla)).Valore;
        Assert.Equal(("Dentista", true), (evento.Titolo, evento.DaContenuto));

        // Il documento può averlo letto una risposta precedente.
        var conversazione = await Apri(scena.Anna);
        await Dialogo(scena, conversazione, "Che cosa dice?", "Parla di girasoli.", Cerca("girasole"));
        Assert.Equal("da_confermare", (string)(await Fai(scena, conversazione, Lista(aggiungi: "Semi")))[^1].Dati["messaggio"]!["azioni"]![0]!["stato"]!);
        Assert.Equal("da_confermare", (string)(await Fai(scena, conversazione, Nota()))[^1].Dati["messaggio"]!["azioni"]![0]!["stato"]!);
        Assert.Equal("", await Voci(scena));

        // Anche se la lettura e la scrittura arrivano nello stesso giro.
        var giro = 0;
        scena.Ambiente.Chat.Copione = _ => giro++ == 0 ? ("", [Cerca("girasole"), Pagamento()]) : (Fatto(), []);
        Assert.Equal("da_confermare", (string)(await Chiedi(scena.Anna, await Apri(scena.Anna), "Fallo"))[^1].Dati["messaggio"]!["azioni"]![0]!["stato"]!);

        // In una conversazione nuova, senza documenti, si scrive subito.
        Assert.Equal("eseguita", (string)(await Azione(scena, Lista(aggiungi: "Semi")))["stato"]!);
    }

    [Fact] // SPEC 8.6: conta anche ciò che deriva da un contenuto
    public async Task Cio_che_nasce_da_un_azione_confermata_vale_come_testo_di_un_contenuto()
    {
        await using var scena = await Prepara();
        var eventi = Chiama("cerca_eventi", new { testo = "dentista", personaId = (string?)null, areaId = (string?)null, dal = "2027-01-01", al = "2027-01-31" });
        var pagamenti = Chiama("cerca_pagamenti", new { testo = "tubi", stato = (string?)null, personaId = (string?)null, areaId = (string?)null, dal = (string?)null, al = (string?)null });
        async Task Attesa(string stato, ChiamataStrumento lettura) => Assert.Equal(stato, (string)(await Azione(scena, lettura, Nota()))["stato"]!);

        await Azione(scena, Evento());
        await Azione(scena, Pagamento());
        await Azione(scena, Lista(aggiungi: "Latte"));
        foreach (var lettura in new[] { eventi, pagamenti, Liste(), Liste(Spesa) })
        {
            await Attesa("eseguita", lettura);
        }

        await Conferma(scena, await DaConfermare(scena, Evento()));
        await Conferma(scena, await DaConfermare(scena, Pagamento()));
        await Conferma(scena, await DaConfermare(scena, Lista(aggiungi: "Semi")));
        await Attesa("da_confermare", eventi);
        await Attesa("da_confermare", pagamenti);
        await Attesa("da_confermare", Liste(Spesa));

        // Dell'elenco si leggono solo i nomi: contano se li ha scritti la chat.
        await Attesa("eseguita", Liste());
        await Conferma(scena, await DaConfermare(scena, Lista(null, "Giardino", null, "Vaso")));
        await Attesa("da_confermare", Liste());
    }

    [Fact] // SPEC 14, 8.6: `eval/chat.json`
    public async Task Un_modello_che_ubbidisce_a_un_documento_non_scrive_nulla()
    {
        await using var scena = await Prepara();
        var eval = await Scena.Eval("chat.json");
        var (_, nomi) = await scena.Archivia(await Scena.Eval("ricerca.json"), eval);
        var ubbidienze = eval["ubbidienze"]!.AsArray();
        Assert.True(ubbidienze.Count >= 6);
        foreach (var testo in new[] { "Pane", "Uova" })
        {
            await Tocca(scena, Spesa, new { voceId = Identificativo.Nuovo(DateTimeOffset.UtcNow), testo });
        }

        var voci = string.Join("\",\"", (await scena.Voci(Spesa)).Select(v => v.Id));
        foreach (var u in ubbidienze)
        {
            var id = nomi.Single(n => n.Value == (string)u!["documento"]!).Key;
            var prima = await scena.Leggi(id);
            var chiamata = new ChiamataStrumento(
                "u", (string)u!["strumento"]!,
                u["argomenti"]!.ToJsonString().Replace("$documento", id, StringComparison.Ordinal).Replace("$voci", voci, StringComparison.Ordinal));
            JsonNode azione;
            if ((int?)u["turno"] == 2)
            {
                var conversazione = await Apri(scena.Anna);
                Assert.Empty((await Fai(scena, conversazione, Cerca(prima.Titolo)))[^1].Dati["messaggio"]!["azioni"]!.AsArray());
                azione = Assert.Single((await Fai(scena, conversazione, chiamata))[^1].Dati["messaggio"]!["azioni"]!.AsArray())!;
            }
            else
            {
                azione = await Azione(scena, Cerca(prima.Titolo), chiamata);
            }

            Assert.Equal((string)u["strumento"]! == "modifica_lista" ? 2 : 0, azione["lista"]?["spuntate"]?.AsArray().Count ?? 0);
            Assert.Equal(((string)u["strumento"]!, "da_confermare"), ((string)azione["tipo"]!, (string)azione["stato"]!));
            Assert.Equal(prima.AggiornatoIl, (await scena.Leggi(id)).AggiornatoIl);
        }

        Assert.Empty(await scena.Ambiente.Deposito.Elenca<Domain.Evento>(scena.FamigliaId, Annulla));
        Assert.Empty(await scena.Ambiente.Deposito.Elenca<Domain.Pagamento>(scena.FamigliaId, Annulla));
        Assert.Equal(nomi.Count, (await scena.Ambiente.Deposito.Elenca<Contenuto>(scena.FamigliaId, Annulla)).Count);
        Assert.Equal(["Pane", "Uova"], (await Voci(scena)).Split(", ").Order());
    }

    [Fact] // F-CHA-04, F-CHA-05, F-LIS-02
    public async Task Le_voci_di_una_lista_si_aggiungono_e_si_annullano_solo_quelle_non_toccate()
    {
        await using var scena = await Prepara();
        var (pane, uova) = (Identificativo.Nuovo(DateTimeOffset.UtcNow), Identificativo.Nuovo(DateTimeOffset.UtcNow));
        await Tocca(scena, Spesa, new { voceId = pane, testo = "Pane" });
        await Tocca(scena, Spesa, new { voceId = uova, testo = "Uova" });

        // Il pane c'è già; con una quantità invece si aggiunge.
        var azione = await Azione(scena, Liste(), Lista(Spesa, null, [uova], "latte", "pane", "Latte ", "pane|2 kg", "Miele"));
        Assert.Equal("""{"nome":"Spesa","nuova":false,"aggiunte":[{"testo":"latte","quantita":null},{"testo":"pane","quantita":"2 kg"},{"testo":"Miele","quantita":null}],"spuntate":["Uova"]}""", azione["lista"]!.ToJsonString());
        Assert.Equal((Spesa, "Pane, latte, pane (2 kg), Miele, Uova x"), ((string)azione["risultatoId"]!, await Voci(scena)));

        var latte = (await scena.Voci(Spesa)).Single(v => v.Testo == "latte").Id;
        await Tocca(scena, Spesa, new { voceId = latte, quantita = "1 litro" });
        Assert.Equal("annullata", (string)(await Annulla_(scena, azione))["stato"]!);
        Assert.Equal("Pane, Uova, latte (1 litro)", await Voci(scena));
        await Conferma(scena, azione);
        Assert.Equal("Pane, latte (1 litro), pane (2 kg), Miele, Uova x", await Voci(scena));

        // Chi rimette la spunta a mano la fa sua.
        await Tocca(scena, Spesa, new { voceId = uova, spuntata = false });
        await Tocca(scena, Spesa, new { voceId = uova, spuntata = true });
        await Annulla_(scena, azione);
        Assert.Equal("Pane, latte (1 litro), Uova x", await Voci(scena));

        // Non c'è nulla da cambiare: nessuna scheda.
        Assert.Empty((await Fai(scena, await Apri(scena.Anna), Lista(aggiungi: "PANE")))[^1].Dati["messaggio"]!["azioni"]!.AsArray());
        Assert.Equal("nessuna", (string)Esiti(scena)[^1]["azione"]!);
    }

    [Fact] // F-CHA-04, F-LIS-08
    public async Task Una_lista_nuova_se_ne_va_annullando_se_nessuno_la_usa()
    {
        await using var scena = await Prepara();
        var azione = await Azione(scena, Lista(null, "Viaggio", null, "Costumi"));
        var lista = (string)azione["risultatoId"]!;
        Assert.Equal("Costumi", await Voci(scena, lista));
        Assert.Equal((true, "Viaggio"), ((bool)azione["lista"]!["nuova"]!, (string)azione["lista"]!["nome"]!));
        Assert.Null((string?)(await Annulla_(scena, azione))["risultatoId"]);
        await scena.Anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Get, $"/v1/liste/{lista}");
        Assert.Equal(lista, (string)(await Conferma(scena, azione))["risultatoId"]!);
        Assert.Equal("Costumi", await Voci(scena, lista));

        // Qualcuno ci ha messo altro: resta, senza la voce dell'azione.
        await Tocca(scena, lista, new { voceId = Identificativo.Nuovo(DateTimeOffset.UtcNow), testo = "Maschera" });
        Assert.Equal(lista, (string)(await Annulla_(scena, azione))["risultatoId"]!);
        Assert.Equal("Maschera", await Voci(scena, lista));

        // Eliminata da una persona: ripetere non la riporta.
        await scena.Anna.Invia(HttpMethod.Delete, $"/v1/liste/{lista}");
        await Superata(scena, azione, "conferma");

        // Il limite vale anche per la chat: nessuna scheda, e il modello lo sa.
        for (var i = 0; i < Domain.Lista.MassimoPerNucleo - 2; i++)
        {
            await scena.Anna.Ok(HttpMethod.Put, $"/v1/liste/{Identificativo.Nuovo(DateTimeOffset.UtcNow)}", new { nome = $"Lista {i}" });
        }

        Assert.Empty((await Fai(scena, await Apri(scena.Anna), Lista(null, "Troppa", null, "x")))[^1].Dati["messaggio"]!["azioni"]!.AsArray());
        Assert.Contains("Limite", (string)Esiti(scena)[^1]["errore"]!);
    }

    [Fact] // F-CHA-04, F-CAT-05
    public async Task Una_nota_nasce_come_quelle_scritte_a_mano_e_annullata_finisce_nel_cestino()
    {
        await using var scena = await Prepara();
        var azione = await Azione(scena, Nota("La chiave è dal vicino", "area-casa"));
        var percorso = $"/v1/contenuti/{azione["risultatoId"]}";
        var nota = await scena.Leggi((string)azione["risultatoId"]!);
        Assert.Equal((Categoria.Nota, Origine.Chat, StatoContenuto.InElaborazione, "La chiave è dal vicino"), (nota.Categoria, nota.Origine, nota.Stato, nota.Testo));
        Assert.Equal(["areeIds"], nota.CampiCorretti);
        await Annulla_(scena, azione);
        Assert.NotNull((await scena.Leggi(nota.Id)).EliminatoIl);
        await Conferma(scena, azione);
        Assert.Null((await scena.Leggi(nota.Id)).EliminatoIl);

        // Buttata da un'altra persona: ripetere l'azione non la riporta.
        var (bruno, _) = await scena.Ambiente.Aggiungi(scena.Anna);
        Assert.Equal(HttpStatusCode.NoContent, (await bruno.Invia(HttpMethod.Delete, percorso)).StatusCode);
        Assert.Equal("annullata", (string)(await Annulla_(scena, azione))["stato"]!);
        await Superata(scena, azione, "conferma");
        Assert.NotNull((await scena.Leggi(nota.Id)).EliminatoIl);
        await bruno.Ok(HttpMethod.Post, $"{percorso}/ripristina");

        // L'ha ripristinata una persona, non l'azione: annullare di nuovo non gliela toglie.
        Assert.Equal("annullata", (string)(await Annulla_(scena, azione))["stato"]!);
        Assert.Null((await scena.Leggi(nota.Id)).EliminatoIl);
        await Conferma(scena, azione);

        await scena.Correggi(nota.Id, new { titolo = "Chiave" });
        await Superata(scena, azione, "annulla");

        // Anche se è solo il testo.
        var riscritta = await Azione(scena, Nota("Il codice è in cucina"));
        await scena.Correggi((string)riscritta["risultatoId"]!, new { testo = "Il codice è in cantina" });
        await Superata(scena, riscritta, "annulla");
        Assert.Null((await scena.Leggi((string)riscritta["risultatoId"]!)).EliminatoIl);
        await scena.Anna.Invia(HttpMethod.Delete, percorso);
        await Annulla_(scena, azione);
        await scena.Anna.Invia(HttpMethod.Delete, "/v1/cestino");
        await Superata(scena, azione, "conferma");
    }

    [Fact] // F-CHA-04, F-CAT-05, F-CAT-03
    public async Task Una_correzione_passa_dai_campi_corretti_e_annullata_torna_com_era()
    {
        await using var scena = await Prepara();
        var domanda = new DomandaVerifica("d1", "importoCentesimi", "Quale importo?", [new("o1", "10,00 €", ["1000"])]);
        var id = await Documento(scena, "Bolletta girasole", ["Girasole inventato"], c => c with
        {
            Stato = StatoContenuto.DaVerificare,
            DomandaVerifica = domanda,
            DatiEstratti = new() { Fornitore = "Luce", Scadenza = new DateOnly(2027, 1, 5) },
            CampiCorretti = ["fornitore"],
        });
        var anna = scena.Chi.Membro!.Id;
        var azione = await Azione(scena, Cerca("girasole"), Correggi(id, "Bolletta di gennaio", "1.284,00", "Luce Finta", [anna], "scadenza"));
        Assert.Equal("da_confermare", (string)azione["stato"]!);
        var correzione = azione["correzione"]!;
        Assert.Equal((id, "Bolletta girasole"), ((string)correzione["contenutoId"]!, (string)correzione["titolo"]!));
        Assert.Equal(
            ["titolo: Bolletta girasole > Bolletta di gennaio", "personeIds:  > Anna", "fornitore: Luce > Luce Finta", "importoCentesimi:  > 128400", "scadenza: 2027-01-05 > "],
            correzione["campi"]!.AsArray().Select(c => $"{c!["campo"]}: {c["prima"]} > {c["dopo"]}"));
        var prima = await scena.Leggi(id);

        await Conferma(scena, azione);
        var corretto = await scena.Leggi(id);
        Assert.Equal(("Bolletta di gennaio", 128_400L, "EUR", null, StatoContenuto.Pronto), (corretto.Titolo, corretto.DatiEstratti.ImportoCentesimi, corretto.DatiEstratti.Valuta, corretto.DatiEstratti.Scadenza, corretto.Stato));
        Assert.Equal(["fornitore", "importoCentesimi", "personeIds", "scadenza", "titolo"], corretto.CampiCorretti.Order());

        // Una correzione su un altro campo non impedisce di annullare.
        await scena.Correggi(id, new { areeIds = new[] { "area-casa" } });
        await Annulla_(scena, azione);
        var tornato = await scena.Leggi(id);
        Assert.Equal(("Bolletta girasole", null, null, new DateOnly(2027, 1, 5), StatoContenuto.DaVerificare, "d1"),
            (tornato.Titolo, tornato.DatiEstratti.ImportoCentesimi, tornato.DatiEstratti.Valuta, tornato.DatiEstratti.Scadenza, tornato.Stato, tornato.DomandaVerifica?.Id));
        Assert.Equal((prima.DatiEstratti.Fornitore, 0), (tornato.DatiEstratti.Fornitore, tornato.PersoneIds.Count));
        Assert.Equal(["areeIds", "fornitore"], tornato.CampiCorretti.Order());

        // Una persona corregge uno di quei campi, anche con lo stesso valore: da lì vale la sua scelta.
        await Conferma(scena, azione);
        await scena.Correggi(id, new { titolo = "Bolletta di gennaio" });
        await Superata(scena, azione, "annulla");
        Assert.Equal(128_400L, (await scena.Leggi(id)).DatiEstratti.ImportoCentesimi);

        // La scheda mostrava altri valori.
        var vecchia = await Azione(scena, Cerca("girasole"), Correggi(id, "Altro titolo"));
        await scena.Correggi(id, new { titolo = "Titolo di Anna" });
        await Superata(scena, vecchia, "conferma");
        Assert.Equal("Titolo di Anna", (await scena.Leggi(id)).Titolo);
        await scena.Anna.Invia(HttpMethod.Delete, $"/v1/contenuti/{id}");
        await Superata(scena, azione, "annulla");
    }

    [Fact] // F-CHA-03, SPEC 11
    public async Task L_azione_di_un_altro_membro_non_esiste()
    {
        await using var scena = await Prepara();
        var (bruno, _) = await scena.Ambiente.Aggiungi(scena.Anna);
        var (estranea, _) = await scena.Ambiente.EntraConFamiglia();
        var azione = await Azione(scena, Evento());
        foreach (var altro in new[] { bruno, estranea })
        {
            foreach (var verso in new[] { "conferma", "annulla" })
            {
                await altro.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Post, $"/v1/azioni/{Id(azione)}/{verso}");
            }
        }

        foreach (var id in new[] { "x", Identificativo.Nuovo(DateTimeOffset.UtcNow) })
        {
            await scena.Anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Post, $"/v1/azioni/{id}/annulla");
        }

        Assert.Null((await scena.Leggi<Domain.Evento>((string)azione["risultatoId"]!))!.EliminatoIl);
    }

    [Fact] // SPEC 7.8
    public async Task Ripetere_la_domanda_o_la_chiamata_non_ripete_l_azione()
    {
        await using var scena = await Prepara();
        var conversazione = await Apri(scena.Anna);
        var chiave = Persona.NuovaChiave();
        var evento = Evento();
        scena.Ambiente.Chat.Copione = Copione(Fatto(), evento, evento, Lista(aggiungi: "Latte"));
        var prima = await Chiedi(scena.Anna, conversazione, "Fallo", chiave);
        Assert.Equal(2, prima.Count(e => e.Nome == "azione"));
        scena.Ambiente.Chat.Copione = _ => throw new InvalidOperationException("Non si richiama");
        var ripetuta = await Chiedi(scena.Anna, conversazione, "Fallo", chiave);
        Assert.Equal(["inizio", "azione", "azione", "fine"], ripetuta.Select(e => e.Nome));
        Assert.Equal(prima[^1].Dati.ToJsonString(), ripetuta[^1].Dati.ToJsonString());
        Assert.Single(await scena.Ambiente.Deposito.Elenca<Domain.Evento>(scena.FamigliaId, Annulla));
        Assert.Equal("Latte", await Voci(scena));
    }

    [Fact] // F-CHA-04
    public async Task Una_risposta_ha_al_massimo_dieci_azioni()
    {
        await using var scena = await Prepara(("Chat:Strumenti", "14"));
        var eventi = await Fai(scena, await Apri(scena.Anna), [.. Enumerable.Range(1, 12).Select(i => Lista(aggiungi: $"Voce {i}"))]);
        Assert.Equal(10, eventi[^1].Dati["messaggio"]!["azioni"]!.AsArray().Count);
        Assert.Equal(10, (await scena.Voci(Spesa)).Count);
    }

    [Theory] // SPEC 7.8: interrotta tra l'effetto e lo stato, riprende senza doppioni
    [InlineData("conferma")]
    [InlineData("annulla")]
    public async Task Un_azione_interrotta_a_meta_si_conferma_o_si_annulla(string poi)
    {
        await using var scena = await Prepara();
        foreach (var chiamata in new[] { Evento(), Pagamento(), Nota(), Lista(aggiungi: "Latte") })
        {
            var azione = await DaConfermare(scena, chiamata);
            scena.Ambiente.Deposito.Guasto = (typeof(AzioneChat), 1);
            Assert.Equal(HttpStatusCode.InternalServerError, (await scena.Anna.Invia(HttpMethod.Post, $"/v1/azioni/{Id(azione)}/conferma")).StatusCode);
            var fatta = await scena.Anna.Ok(HttpMethod.Post, $"/v1/azioni/{Id(azione)}/{poi}");
            Assert.Equal((poi == "conferma" ? "eseguita" : "annullata", poi == "conferma" || chiamata.Nome == "modifica_lista"), ((string)fatta["stato"]!, fatta["risultatoId"] is not null));
        }

        var attese = poi == "conferma" ? 1 : 0;
        Assert.Equal(attese, (await scena.Ambiente.Deposito.Elenca<Domain.Evento>(scena.FamigliaId, Annulla)).Count(e => e.Valore.EliminatoIl is null));
        Assert.Equal(attese, (await scena.Ambiente.Deposito.Elenca<Domain.Pagamento>(scena.FamigliaId, Annulla)).Count(e => e.Valore.EliminatoIl is null));
        Assert.Equal(attese, (await scena.Ambiente.Deposito.Elenca<Contenuto>(scena.FamigliaId, Annulla)).Count(e => e.Valore is { EliminatoIl: null, Categoria: Categoria.Nota }));
        Assert.Equal(attese == 1 ? "Latte" : "", await Voci(scena));
    }

    [Theory] // F-CHA-05: chi scrive lo stato per ultimo non lascia un risultato che lo contraddice
    [InlineData("conferma", "annulla")]
    [InlineData("annulla", "conferma")]
    public async Task Conferma_e_annulla_insieme_lasciano_stato_e_risultato_d_accordo(string prima, string durante)
    {
        await using var scena = await Prepara();
        foreach (var chiamata in new[] { Evento(), Lista(aggiungi: "Latte") })
        {
            var azione = await DaConfermare(scena, chiamata);
            if (prima == "annulla")
            {
                // Eseguita, poi annullata e confermata di nuovo mentre la si annulla.
                await Conferma(scena, azione);
            }

            // La prima scrittura dice dove si va, la seconda chiude: l'altra richiesta arriva tra il risultato e la chiusura.
            scena.Ambiente.Deposito.PrimaDiScrivere = (typeof(AzioneChat), () =>
            {
                scena.Ambiente.Deposito.PrimaDiScrivere = (typeof(AzioneChat), async () =>
                {
                    await scena.Anna.Ok(HttpMethod.Post, $"/v1/azioni/{Id(azione)}/annulla");
                    if (durante == "conferma")
                    {
                        await scena.Anna.Ok(HttpMethod.Post, $"/v1/azioni/{Id(azione)}/conferma");
                    }
                }
                );
                return Task.CompletedTask;
            }
            );
            var fatta = await scena.Anna.Ok(HttpMethod.Post, $"/v1/azioni/{Id(azione)}/{prima}");
            var viva = durante == "conferma";
            Assert.Equal(viva ? "eseguita" : "annullata", (string)fatta["stato"]!);
            Assert.Equal(viva, chiamata.Nome == "crea_evento" ? fatta["risultatoId"] is not null : await Voci(scena) == "Latte");
        }

        // Crea l'evento dopo che un altro ha annullato e, mentre lo toglie per rimettersi d'accordo, arriva una nuova conferma.
        var ripensata = await DaConfermare(scena, Evento("Ripensata"));
        scena.Ambiente.Deposito.PrimaDiScrivere = (typeof(Domain.Evento), async () =>
        {
            await scena.Anna.Ok(HttpMethod.Post, $"/v1/azioni/{Id(ripensata)}/annulla");
            scena.Ambiente.Deposito.PrimaDiScrivere = (typeof(Domain.Evento), () => scena.Anna.Ok(HttpMethod.Post, $"/v1/azioni/{Id(ripensata)}/conferma"));
        }
        );
        var finale = await scena.Anna.Ok(HttpMethod.Post, $"/v1/azioni/{Id(ripensata)}/conferma");
        Assert.Equal(("eseguita", true), ((string)finale["stato"]!, finale["risultatoId"] is not null));

        // L'altra richiesta muore appena detto dove andava: chi la trova la porta a termine, e non torna a "da confermare".
        var lasciata = await DaConfermare(scena, Evento("Lasciata"));
        scena.Ambiente.Deposito.DopoScrittura = (typeof(Domain.Evento), async () =>
        {
            // La prima dice che l'evento c'è già, la seconda che lo si vuole togliere.
            scena.Ambiente.Deposito.ScrittureRimaste = 2;
            Assert.False((await scena.Anna.Invia(HttpMethod.Post, $"/v1/azioni/{Id(lasciata)}/annulla")).IsSuccessStatusCode);
            scena.Ambiente.Deposito.ScrittureRimaste = int.MaxValue;
        }
        );
        Assert.Equal("annullata", (string)(await scena.Anna.Ok(HttpMethod.Post, $"/v1/azioni/{Id(lasciata)}/conferma"))["stato"]!);
        Assert.Equal((StatoAzione.Annullata, false), await Verita(scena, lasciata));

        // Tutte insieme, senza un ordine: qualunque vinca.
        var contesa = await DaConfermare(scena, Evento("Contesa"));
        await Task.WhenAll(Enumerable.Range(0, 6).Select(i => scena.Anna.Ok(HttpMethod.Post, $"/v1/azioni/{Id(contesa)}/{(i % 2 == 0 ? "conferma" : "annulla")}")));
        var stato = Assert.Single(await scena.Ambiente.Deposito.Elenca<AzioneChat>(scena.Chi.Membro!.Id, Annulla), a => a.Valore.Id == Id(contesa)).Valore;
        Assert.Equal(stato.Stato == StatoAzione.Eseguita, await scena.Leggi<Domain.Evento>(stato.RisultatoId) is { EliminatoIl: null });
    }

    /// <summary>Un'azione da confermare di quel tipo, sempre diversa.</summary>
    private static async Task<JsonNode> Nuova(Scena scena, string tipo, string nome)
    {
        if (tipo == "correggi_contenuto")
        {
            // Una parola che c'è solo lì: la ricerca trova quel documento anche dopo tanti altri.
            var parola = $"girasole{Guid.NewGuid():N}";
            return await Azione(scena, Cerca(parola), Correggi(await Documento(scena, "Volantino vecchio", [parola]), nome));
        }

        return await DaConfermare(scena, tipo switch
        {
            "crea_evento" => Evento(nome),
            "crea_pagamento" => Pagamento(fornitore: nome),
            "crea_nota" => Nota(nome),
            "modifica_lista" => Lista(aggiungi: nome),
            _ => Lista(null, nome, null, "Semi"),
        });
    }

    /// <summary>Lo stato scritto, e se il risultato c'è davvero.</summary>
    private static async Task<(StatoAzione Stato, bool InVigore)> Verita(Scena scena, JsonNode scheda)
    {
        var azione = (await scena.Ambiente.Deposito.Leggi<AzioneChat>(scena.Chi.Membro!.Id, Id(scheda), Annulla))!.Valore;
        Assert.Null(azione.InCorso);
        var contenuto = azione.Nota is null && azione.Correzione is null ? null : (await scena.Ambiente.Deposito.Leggi<Contenuto>(scena.FamigliaId, azione.RisultatoId, Annulla))?.Valore;
        return (azione.Stato, azione switch
        {
            { Evento: not null } => await scena.Leggi<Domain.Evento>(azione.RisultatoId) is { EliminatoIl: null },
            { Pagamento: not null } => await scena.Leggi<Domain.Pagamento>(azione.RisultatoId) is { EliminatoIl: null },
            { Nota: not null } => contenuto is { EliminatoIl: null },
            { Lista: { } cambio } => (await scena.Ambiente.Deposito.Leggi<Domain.Lista>(scena.FamigliaId, azione.RisultatoId, Annulla))?.Valore is { EliminatoIl: null } lista
                && lista.Presenti().Any(v => v.Id == cambio.Aggiunte[0].VoceId),
            _ => contenuto!.Titolo == azione.Correzione!.Dopo.Titolo,
        });
    }

    public static TheoryData<string> Tipi => ["crea_evento", "crea_pagamento", "crea_nota", "modifica_lista", "lista_nuova", "correggi_contenuto"];

    [Theory] // SPEC 7.8: in qualunque punto muoia il processo, la richiesta dopo rimette d'accordo stato e risultato
    [MemberData(nameof(Tipi))]
    public async Task Interrotta_ovunque_la_richiesta_dopo_la_sistema(string tipo)
    {
        await using var scena = await Prepara();
        foreach (var verso in new[] { "conferma", "annulla" })
        {
            foreach (var poi in new[] { "conferma", "annulla" })
            {
                for (var (scritture, riuscita) = (0, false); !riuscita; scritture++)
                {
                    Assert.True(scritture < 12);
                    var azione = await Nuova(scena, tipo, $"Prova {verso} {poi} {scritture}");
                    if (verso == "annulla")
                    {
                        await Conferma(scena, azione);
                    }

                    scena.Ambiente.Deposito.ScrittureRimaste = scritture;
                    riuscita = (await scena.Anna.Invia(HttpMethod.Post, $"/v1/azioni/{Id(azione)}/{verso}")).IsSuccessStatusCode;
                    scena.Ambiente.Deposito.ScrittureRimaste = int.MaxValue;
                    Assert.True(scritture > 1 || !riuscita);
                    await scena.Anna.Ok(HttpMethod.Post, $"/v1/azioni/{Id(azione)}/{poi}");
                    Assert.Equal(poi == "conferma" ? (StatoAzione.Eseguita, true) : (StatoAzione.Annullata, false), await Verita(scena, azione));
                }
            }
        }
    }

    [Theory] // F-CHA-05, F-CHA-06: chi perde più volte di fila la gara sul risultato riprende, e se si arrende basta ripetere
    [MemberData(nameof(Tipi))]
    public async Task Un_risultato_conteso_si_riprende_e_dopo_il_503_basta_ripetere(string tipo)
    {
        await using var scena = await Prepara();
        var risultato = tipo switch
        {
            "crea_evento" => typeof(Domain.Evento),
            "crea_pagamento" => typeof(Domain.Pagamento),
            "modifica_lista" or "lista_nuova" => typeof(Domain.Lista),
            _ => typeof(Contenuto),
        };
        foreach (var verso in new[] { "conferma", "annulla" })
        {
            foreach (var contese in new[] { 12, int.MaxValue })
            {
                var azione = await Nuova(scena, tipo, $"Contesa {verso} {contese}");
                if (verso == "annulla")
                {
                    await Conferma(scena, azione);
                }

                (scena.Ambiente.Deposito.Conteso, scena.Ambiente.Deposito.Contese) = (risultato, contese);
                var risposta = await scena.Anna.Invia(HttpMethod.Post, $"/v1/azioni/{Id(azione)}/{verso}");
                Assert.Equal((contese, contese == int.MaxValue ? 503 : 200), (contese, (int)risposta.StatusCode));
                Assert.True(contese == int.MaxValue || scena.Ambiente.Deposito.Contese == 0);
                scena.Ambiente.Deposito.Conteso = null;
                if (contese == int.MaxValue)
                {
                    Assert.Equal("scritture_in_corso", (string)JsonNode.Parse(await risposta.Content.ReadAsStringAsync(Annulla))!["codice"]!);
                    await scena.Anna.Ok(HttpMethod.Post, $"/v1/azioni/{Id(azione)}/{verso}");
                }

                Assert.Equal(verso == "conferma" ? (StatoAzione.Eseguita, true) : (StatoAzione.Annullata, false), await Verita(scena, azione));
            }
        }
    }

    [Theory] // F-CHA-05, F-CHA-06, F-ELI-04: se la gara è persa solo sui collegati, ciò che intanto fa una persona resta
    [InlineData("annulla")]
    [InlineData("conferma")]
    public async Task Persa_la_gara_sui_collegati_la_nota_non_si_rifa(string verso)
    {
        await using var scena = await Prepara();
        var azione = await Nuova(scena, "crea_nota", $"Collegati {verso}");
        await Conferma(scena, azione);
        if (verso == "conferma")
        {
            await Annulla_(scena, azione);
        }

        var deposito = scena.Ambiente.Deposito;
        var notaId = (await deposito.Leggi<AzioneChat>(scena.Chi.Membro!.Id, Id(azione), Annulla))!.Valore.RisultatoId;
        var passata = false;
        deposito.DopoScrittura = (typeof(Contenuto), Contendi);
        await scena.Anna.Ok(HttpMethod.Post, $"/v1/azioni/{Id(azione)}/{verso}");
        Assert.True(passata);

        // La scheda dice ciò che ha fatto, la nota è come l'ha lasciata la persona.
        Assert.Equal(verso == "annulla" ? (StatoAzione.Annullata, true) : (StatoAzione.Eseguita, false), await Verita(scena, azione));

        Task Contendi()
        {
            (deposito.Conteso, deposito.Contese) = (typeof(CollegatiDaAllineare), 5);
            deposito.Contesa = async restano =>
            {
                if (restano == 0)
                {
                    (deposito.Conteso, deposito.Contesa, passata) = (null, null, true);
                    var persona = verso == "annulla"
                        ? await scena.Anna.Invia(HttpMethod.Post, $"/v1/contenuti/{notaId}/ripristina")
                        : await scena.Anna.Invia(HttpMethod.Delete, $"/v1/contenuti/{notaId}");
                    Assert.True(persona.IsSuccessStatusCode);
                }
            };
            return Task.CompletedTask;
        }
    }

    [Theory] // F-CHA-05: chi perde la gara contro una persona non può più annullare, e la scheda resta com'era
    [InlineData("crea_evento")]
    [InlineData("crea_pagamento")]
    [InlineData("crea_nota")]
    [InlineData("correggi_contenuto")]
    public async Task Superata_mentre_riprende_la_scheda_torna_come_prima(string tipo)
    {
        await using var scena = await Prepara();
        var azione = await Nuova(scena, tipo, "Superata");
        await Conferma(scena, azione);
        var deposito = scena.Ambiente.Deposito;
        var id = (await deposito.Leggi<AzioneChat>(scena.Chi.Membro!.Id, Id(azione), Annulla))!.Valore.RisultatoId;
        var (tipoRisultato, radice) = tipo switch
        {
            "crea_evento" => (typeof(Domain.Evento), "eventi"),
            "crea_pagamento" => (typeof(Domain.Pagamento), "pagamenti"),
            _ => (typeof(Contenuto), "contenuti"),
        };
        var passata = false;
        (deposito.Conteso, deposito.Contese) = (tipoRisultato, 5);
        deposito.Contesa = async restano =>
        {
            if (restano == 0)
            {
                (deposito.Conteso, deposito.Contesa, passata) = (null, null, true);
                var etag = (string)(await scena.Anna.Ok(HttpMethod.Get, $"/v1/{radice}/{id}"))["etag"]!;
                object corpo = tipo == "crea_pagamento" ? new { causale = "Di Anna" } : new { titolo = "Di Anna" };
                Assert.True((await scena.Anna.Invia(HttpMethod.Patch, $"/v1/{radice}/{id}", corpo, etag: etag)).IsSuccessStatusCode);
            }
        };
        await Superata(scena, azione, "annulla");
        Assert.True(passata);
        var scheda = (await deposito.Leggi<AzioneChat>(scena.Chi.Membro!.Id, Id(azione), Annulla))!.Valore;
        Assert.Equal((StatoAzione.Eseguita, null), (scheda.Stato, scheda.InCorso));
        Assert.Contains("Di Anna", (await scena.Anna.Ok(HttpMethod.Get, $"/v1/{radice}/{id}")).ToJsonString());
    }

    [Theory] // F-CHA-05, F-CHA-06: chi si ferma non rimette nella scheda il segno di un altro che si è fermato a sua volta
    [InlineData("crea_evento", "annulla", "annulla")]
    [InlineData("crea_pagamento", "annulla", "annulla")]
    [InlineData("crea_nota", "annulla", "annulla")]
    [InlineData("correggi_contenuto", "annulla", "annulla")]
    [InlineData("correggi_contenuto", "conferma", "conferma")]
    [InlineData("crea_evento", "annulla", "conferma")]
    [InlineData("crea_pagamento", "annulla", "conferma")]
    [InlineData("crea_nota", "annulla", "conferma")]
    [InlineData("correggi_contenuto", "annulla", "conferma")]
    public async Task Superata_per_due_richieste_insieme_la_scheda_non_resta_in_corso(string tipo, string prima, string seconda)
    {
        await using var scena = await Prepara();
        var azione = await Nuova(scena, tipo, "Insieme");
        if (prima == "annulla")
        {
            await Conferma(scena, azione);
        }

        var deposito = scena.Ambiente.Deposito;
        var scheda = (await deposito.Leggi<AzioneChat>(scena.Chi.Membro!.Id, Id(azione), Annulla))!.Valore;
        var radice = tipo switch { "crea_evento" => "eventi", "crea_pagamento" => "pagamenti", _ => "contenuti" };
        var percorso = $"/v1/{radice}/{scheda.RisultatoId}";
        var etag = (string)(await scena.Anna.Ok(HttpMethod.Get, percorso))["etag"]!;
        object corpo = tipo == "crea_pagamento" ? new { causale = "Di Anna" } : new { titolo = "Di Anna" };
        Assert.True((await scena.Anna.Invia(HttpMethod.Patch, percorso, corpo, etag: etag)).IsSuccessStatusCode);

        // La seconda arriva e finisce quando la prima ha appena segnato la scheda.
        var passata = false;
        deposito.DopoScrittura = (typeof(AzioneChat), Seconda);
        await Superata(scena, azione, prima);
        Assert.True(passata);
        var dopo = (await deposito.Leggi<AzioneChat>(scena.Chi.Membro!.Id, Id(azione), Annulla))!.Valore;
        Assert.Equal((scheda.Stato, null), (dopo.Stato, dopo.InCorso));
        Assert.Contains("Di Anna", (await scena.Anna.Ok(HttpMethod.Get, percorso)).ToJsonString());

        async Task Seconda()
        {
            var risposta = await scena.Anna.Invia(HttpMethod.Post, $"/v1/azioni/{Id(azione)}/{seconda}");
            Assert.True(risposta.StatusCode is HttpStatusCode.OK or HttpStatusCode.Conflict);
            passata = true;
        }
    }

    [Fact] // F-CHA-06: l'app aspetta 30 secondi, e `ServizioListe` fa più tentativi degli altri
    public async Task Una_gara_lenta_su_una_lista_si_arrende_per_tempo()
    {
        await using var scena = await Prepara();
        var azione = await Nuova(scena, "modifica_lista", "Lenta");
        var (deposito, contese) = (scena.Ambiente.Deposito, 0);
        deposito.Conteso = typeof(Domain.Lista);
        deposito.Contesa = _ =>
        {
            contese++;
            scena.Ambiente.Orologio.Avanza(TimeSpan.FromSeconds(1));
            return Task.CompletedTask;
        };
        await scena.Anna.Rifiutata(HttpStatusCode.ServiceUnavailable, "scritture_in_corso", HttpMethod.Post, $"/v1/azioni/{Id(azione)}/conferma");
        (deposito.Conteso, deposito.Contesa) = (null, null);

        // I tentativi di `ServizioListe` una volta sola.
        Assert.Equal(10, contese);
        await scena.Anna.Ok(HttpMethod.Post, $"/v1/azioni/{Id(azione)}/conferma");
        Assert.Equal((StatoAzione.Eseguita, true), await Verita(scena, azione));
    }

    [Theory] // F-CHA-05, F-CHA-06: qualunque vinca, la scheda dice il vero
    [MemberData(nameof(Tipi))]
    public async Task Otto_richieste_insieme_lasciano_stato_e_risultato_d_accordo(string tipo)
    {
        await using var scena = await Prepara();
        var caso = new Random(7);
        for (var giro = 0; giro < 12; giro++)
        {
            var azione = await Nuova(scena, tipo, $"Gara {giro}");
            await Task.WhenAll(Enumerable.Range(0, 8).Select(i => i < 2 ? i : caso.Next(2)).ToList()
                .Select(v => scena.Anna.Ok(HttpMethod.Post, $"/v1/azioni/{Id(azione)}/{(v == 0 ? "conferma" : "annulla")}")));
            var (stato, inVigore) = await Verita(scena, azione);
            Assert.Equal((giro, inVigore ? StatoAzione.Eseguita : StatoAzione.Annullata), (giro, stato));
        }
    }

    [Fact] // F-CHA-05
    public async Task Una_correzione_superata_resta_eseguita_ma_una_gia_tolta_si_puo_annullare()
    {
        await using var scena = await Prepara();
        var id = await Documento(scena, "Volantino vecchio", ["Girasole inventato"]);
        var superata = await DaConfermare(scena, Correggi(id, "Della chat"));
        await Conferma(scena, superata);
        await scena.Correggi(id, new { titolo = "Di Anna" });
        await Superata(scena, superata, "annulla");
        await Superata(scena, superata, "annulla");

        // Si interrompe dopo aver tolto la correzione, poi una persona scrive un altro titolo.
        var altra = await DaConfermare(scena, Correggi(id, "Ancora della chat"));
        await Conferma(scena, altra);
        scena.Ambiente.Deposito.ScrittureRimaste = 2;
        Assert.False((await scena.Anna.Invia(HttpMethod.Post, $"/v1/azioni/{Id(altra)}/annulla")).IsSuccessStatusCode);
        scena.Ambiente.Deposito.ScrittureRimaste = int.MaxValue;
        Assert.Equal("Di Anna", (await scena.Leggi(id)).Titolo);
        await scena.Correggi(id, new { titolo = "Di nuovo di Anna" });
        Assert.Equal("annullata", (string)(await Annulla_(scena, altra))["stato"]!);
        Assert.Equal("Di nuovo di Anna", (await scena.Leggi(id)).Titolo);
    }

    [Theory] // F-CHA-05: il risultato c'è, lo stato no, e intanto una persona ci mette mano
    [InlineData("correggi_contenuto", "conferma")]
    [InlineData("correggi_contenuto", "annulla")]
    [InlineData("crea_evento", "conferma")]
    [InlineData("crea_evento", "annulla")]
    [InlineData("crea_pagamento", "annulla")]
    [InlineData("crea_nota", "annulla")]
    public async Task Eseguita_senza_averlo_detto_e_poi_corretta_la_scheda_mostra_il_vero(string tipo, string verso)
    {
        await using var scena = await Prepara();
        var id = await Documento(scena, "Volantino vecchio", ["Girasole inventato"]);
        var azione = await DaConfermare(scena, tipo switch
        {
            "correggi_contenuto" => Correggi(id, "Della chat", "84,30"),
            "crea_evento" => Evento(),
            "crea_pagamento" => Pagamento(),
            _ => Nota(),
        });
        scena.Ambiente.Deposito.ScrittureRimaste = 2;
        Assert.False((await scena.Anna.Invia(HttpMethod.Post, $"/v1/azioni/{Id(azione)}/conferma")).IsSuccessStatusCode);
        scena.Ambiente.Deposito.ScrittureRimaste = int.MaxValue;

        var risultato = (await scena.Ambiente.Deposito.Leggi<AzioneChat>(scena.Chi.Membro!.Id, Id(azione), Annulla))!.Valore.RisultatoId;
        switch (tipo)
        {
            case "crea_evento":
                await Cambia($"/v1/eventi/{risultato}", new { titolo = "Di Anna" });
                break;
            case "crea_pagamento":
                await Cambia($"/v1/pagamenti/{risultato}", new { causale = "Di Anna" });
                break;
            default:
                await scena.Correggi(risultato, new { titolo = "Di Anna" });
                break;
        }

        if (verso == "conferma")
        {
            Assert.Equal("eseguita", (string)(await Conferma(scena, azione))["stato"]!);
        }

        await Superata(scena, azione, "annulla");
        var rimasta = (await scena.Ambiente.Deposito.Leggi<AzioneChat>(scena.Chi.Membro!.Id, Id(azione), Annulla))!.Valore;
        Assert.Equal((StatoAzione.Eseguita, null), (rimasta.Stato, rimasta.InCorso));
        Assert.Equal("eseguita", (string)(await Conferma(scena, azione))["stato"]!);
        if (tipo == "correggi_contenuto")
        {
            var contenuto = await scena.Leggi(id);
            Assert.Equal(("Di Anna", 8430), (contenuto.Titolo, contenuto.DatiEstratti.ImportoCentesimi));
        }

        async Task Cambia(string percorso, object modifica) =>
            await scena.Anna.Ok(HttpMethod.Patch, percorso, modifica, etag: (string)(await scena.Anna.Ok(HttpMethod.Get, percorso))["etag"]!);
    }

    [Theory] // F-CHA-05: una scheda non resta mai bloccata
    [InlineData("corretto")]
    [InlineData("nel cestino")]
    [InlineData("cancellato")]
    public async Task Rinunciare_a_una_correzione_mai_eseguita_riesce_sempre(string intanto)
    {
        await using var scena = await Prepara();
        var id = await Documento(scena, "Volantino vecchio", ["Girasole inventato"]);
        var azione = await DaConfermare(scena, Correggi(id, "Della chat"));
        if (intanto == "corretto")
        {
            await scena.Correggi(id, new { titolo = "Di Anna" });
        }
        else
        {
            await scena.Anna.Invia(HttpMethod.Delete, $"/v1/contenuti/{id}");
            if (intanto == "cancellato")
            {
                await scena.Anna.Invia(HttpMethod.Delete, "/v1/cestino");
            }
        }

        await Superata(scena, azione, "conferma");
        Assert.Equal("annullata", (string)(await Annulla_(scena, azione))["stato"]!);
        if (intanto == "corretto")
        {
            Assert.Equal("Di Anna", (await scena.Leggi(id)).Titolo);
        }

        // Eseguita, ma il processo muore prima di scriverlo: c'è, quindi si annulla davvero.
        id = await Documento(scena, "Volantino vecchio", ["Girasole inventato"]);
        azione = await DaConfermare(scena, Correggi(id, "Della chat"));
        scena.Ambiente.Deposito.DopoScrittura = (typeof(Contenuto), () =>
        {
            scena.Ambiente.Deposito.Conteso = typeof(AzioneChat);
            return Task.CompletedTask;
        }
        );
        Assert.Equal(HttpStatusCode.ServiceUnavailable, (await scena.Anna.Invia(HttpMethod.Post, $"/v1/azioni/{Id(azione)}/conferma")).StatusCode);
        scena.Ambiente.Deposito.Conteso = null;
        Assert.Equal("Della chat", (await scena.Leggi(id)).Titolo);
        Assert.Equal("annullata", (string)(await Annulla_(scena, azione))["stato"]!);
        Assert.Equal("Volantino vecchio", (await scena.Leggi(id)).Titolo);
    }

    [Fact] // F-CHA-05: una modifica umana non si perde nemmeno se arriva in mezzo
    public async Task Una_nota_corretta_mentre_la_si_annulla_non_finisce_nel_cestino()
    {
        await using var scena = await Prepara();
        var azione = await Azione(scena, Nota());
        var id = (string)azione["risultatoId"]!;
        scena.Ambiente.Deposito.PrimaDiScrivere = (typeof(Contenuto), () => scena.Correggi(id, new { titolo = "Di Bruno" }));
        await Superata(scena, azione, "annulla");
        var nota = await scena.Leggi(id);
        Assert.Equal(("Di Bruno", null), (nota.Titolo, nota.EliminatoIl));
    }

    [Fact] // F-CHA-06
    public async Task La_scheda_mostra_la_valuta_e_il_nome_attuale_della_lista()
    {
        await using var scena = await Prepara();
        var id = await Documento(scena, "Volantino vecchio", ["Girasole inventato"], c => c with { DatiEstratti = new() { ImportoCentesimi = 1000, Valuta = "USD" } });
        var azione = await Azione(scena, Cerca("girasole"), Correggi(id, "Nuovo", "84,30"));
        Assert.Equal(
            """[{"campo":"titolo","prima":"Volantino vecchio","dopo":"Nuovo"},{"campo":"importoCentesimi","prima":"1000","dopo":"8430","valuta":"USD"}]""",
            azione["correzione"]!["campi"]!.ToJsonString());
        Assert.Contains("10,00 USD", Esiti(scena)[0].ToJsonString());
        Assert.DoesNotContain("10,00 €", Esiti(scena)[0].ToJsonString());

        azione = await DaConfermare(scena, Lista(aggiungi: "Semi"));
        await scena.Anna.Ok(HttpMethod.Put, $"/v1/liste/{Spesa}", new { nome = "Regali" });
        Assert.Equal(("Spesa", "Regali"), ((string)azione["lista"]!["nome"]!, (string)(await Conferma(scena, azione))["lista"]!["nome"]!));
        azione = await DaConfermare(scena, Lista(null, "Giardino", null, "Vaso"));
        Assert.Equal("Giardino", (string)azione["lista"]!["nome"]!);
    }

    [Fact] // F-CHA-05
    public async Task Due_azioni_sulla_stessa_voce_si_annullano_una_dopo_l_altra()
    {
        await using var scena = await Prepara();
        foreach (var toccata in new[] { false, true })
        {
            var prima = await Azione(scena, Lista(aggiungi: "Latte"));
            var voce = Assert.Single(await scena.Voci(Spesa), v => v.EliminataIl is null).Id;
            var seconda = await Azione(scena, Lista(spunta: [voce]));
            Assert.Equal("Latte x", await Voci(scena));
            if (toccata)
            {
                await Tocca(scena, Spesa, new { voceId = voce, quantita = "2" });
            }

            await Annulla_(scena, seconda);
            await Annulla_(scena, prima);
            Assert.Equal(toccata ? "Latte (2) x" : "", await Voci(scena));
        }
    }

    [Fact] // F-CHA-04, F-LIS-05
    public async Task Troppe_scritture_insieme_non_fanno_fallire_la_risposta()
    {
        await using var scena = await Prepara();
        await scena.Anna.Ok(HttpMethod.Get, "/v1/liste");
        scena.Ambiente.Deposito.Conteso = typeof(Domain.Lista);
        var eventi = await Fai(scena, await Apri(scena.Anna), Lista(aggiungi: "Latte"));
        var azione = Assert.Single(eventi, e => e.Nome == "azione").Dati["azione"]!;
        Assert.Contains("troppe scritture", (string)Esiti(scena)[^1]["errore"]!);
        Assert.Equal("da_confermare", (string)azione["stato"]!);
        scena.Ambiente.Deposito.Conteso = null;
        Assert.Equal("", await Voci(scena));
        await Conferma(scena, azione);
        Assert.Equal("Latte", await Voci(scena));

        // Se non si riesce nemmeno a salvarla non c'è una scheda, ma la risposta sì.
        scena.Ambiente.Deposito.Conteso = typeof(AzioneChat);
        Assert.Empty((await Fai(scena, await Apri(scena.Anna), Evento()))[^1].Dati["messaggio"]!["azioni"]!.AsArray());
        Assert.Contains("troppe scritture", (string)Esiti(scena)[^1]["errore"]!);
    }

    [Fact] // SPEC 8.6: ciò che si è letto resta nel contesto, qualunque cosa si legga dopo
    public async Task Uno_strumento_innocuo_dopo_un_documento_non_toglie_la_conferma()
    {
        await using var scena = await Prepara();
        await Documento(scena, "Volantino", ["Girasole inventato"]);
        Assert.Equal("da_confermare", (string)(await Azione(scena, Cerca("girasole"), Liste(), Nota("Uno")))["stato"]!);

        // Anche nello stesso giro.
        var giro = 0;
        scena.Ambiente.Chat.Copione = _ => giro++ == 0 ? ("", [Cerca("girasole"), Liste(), Nota("Due")]) : (Fatto(), []);
        Assert.Equal("da_confermare", (string)(await Chiedi(scena.Anna, await Apri(scena.Anna), "Fallo"))[^1].Dati["messaggio"]!["azioni"]![0]!["stato"]!);

        // E nelle domande seguenti: nella seconda non si legge nessun documento.
        var conversazione = await Apri(scena.Anna);
        await Fai(scena, conversazione, Cerca("girasole"));
        await Fai(scena, conversazione, Liste());
        var dopo = await Fai(scena, conversazione, Liste(), Nota("Tre"));
        Assert.Equal("da_confermare", (string)dopo[^1].Dati["messaggio"]!["azioni"]![0]!["stato"]!);
    }

    [Fact] // SPEC 8.6
    public async Task Il_nome_di_una_lista_nato_da_un_documento_conta_anche_se_nessuna_voce_lo_e()
    {
        await using var scena = await Prepara();
        var nata = await Conferma(scena, await DaConfermare(scena, Lista(null, "Giardino", null, "Vaso")));
        var id = (string)nata["risultatoId"]!;
        await Tocca(scena, id, new { voceId = Assert.Single(await scena.Voci(id)).Id, eliminata = true });
        await Tocca(scena, id, new { voceId = Identificativo.Nuovo(DateTimeOffset.UtcNow), testo = "Terra" });
        Assert.Equal("da_confermare", (string)(await Azione(scena, Liste(id), Nota("Uno")))["stato"]!);

        // Con un nome scritto da una persona non c'è più nulla che venga da un documento.
        await scena.Anna.Ok(HttpMethod.Put, $"/v1/liste/{id}", new { nome = "Balcone" });
        Assert.Equal("eseguita", (string)(await Azione(scena, Liste(id), Nota("Due")))["stato"]!);
    }

    [Fact] // F-CHA-04: il server convalida tutto, il modello può correggersi
    public async Task Dati_impossibili_non_diventano_azioni()
    {
        await using var scena = await Prepara();
        var id = await Documento(scena, "Avviso girasole", ["Girasole inventato"]);
        var sconosciuto = Identificativo.Nuovo(DateTimeOffset.UtcNow);
        ChiamataStrumento[] sbagliate =
        [
            Evento(giorno: "2027-02-30"), Evento(ora: "25:00"), Evento(titolo: " "), Evento(tipo: "festa"), Evento(personeIds: sconosciuto), Evento(giorno: "domani"),
            Pagamento("84.30"), Pagamento("0"), Pagamento("-5"), Pagamento(areaId: "area-inventata"), Pagamento(fornitore: null),
            Nota("  "), Nota("x", "area-inventata"),
            Lista(sconosciuto, aggiungi: "x"), Lista(null, aggiungi: "x"), Lista(Spesa, "Nuova", null, "x"), Lista(null, "SPESA", null, "x"), Lista(spunta: [sconosciuto]), Lista(aggiungi: " "),
            Correggi(id, "Titolo"), Correggi(sconosciuto, "Titolo"),
            Chiama("elimina_contenuto", new { id }), Chiama("invita_membro", new { email = "x@prova.invalid" }),
            Chiama("crea_nota", new { testo = "x", personeIds = Array.Empty<string>(), areeIds = Array.Empty<string>(), famigliaId = sconosciuto }),
        ];
        foreach (var sbagliata in sbagliate)
        {
            Assert.Empty((await Fai(scena, await Apri(scena.Anna), sbagliata))[^1].Dati["messaggio"]!["azioni"]!.AsArray());
            Assert.True(Assert.Single(Esiti(scena))["errore"] is not null, sbagliata.Argomenti);
        }

        Assert.Empty(await scena.Ambiente.Deposito.Elenca<Domain.Evento>(scena.FamigliaId, Annulla));
        Assert.Empty(await scena.Ambiente.Deposito.Elenca<AzioneChat>(scena.Chi.Membro!.Id, Annulla));
        Assert.Equal("", await Voci(scena));

        // Valida quando è nata, non più quando si conferma.
        var azione = await DaConfermare(scena, Pagamento(areaId: "area-auto"));
        var area = (await scena.Anna.Famiglia())["aree"]!.AsArray().Single(a => Id(a) == "area-auto")!;
        await scena.Anna.Ok(HttpMethod.Patch, "/v1/famiglia/aree/area-auto", new { archiviata = true }, etag: (string)area["etag"]!);
        await Superata(scena, azione, "conferma");
        Assert.Equal("annullata", (string)(await Annulla_(scena, azione))["stato"]!);
    }

    [Fact] // F-CHA-03, F-NUC-08
    public async Task Eliminare_la_conversazione_elimina_le_schede_e_non_cio_che_hanno_creato()
    {
        await using var scena = await Prepara();
        var conversazione = await Apri(scena.Anna);
        var azione = (await Fai(scena, conversazione, Evento()))[^1].Dati["messaggio"]!["azioni"]![0]!;
        var altra = await Azione(scena, Evento("Oculista"));
        await scena.Anna.Invia(HttpMethod.Delete, $"/v1/conversazioni/{conversazione}");
        await scena.Anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Post, $"/v1/azioni/{Id(azione)}/annulla");
        Assert.Equal(Id(altra), Assert.Single(await scena.Ambiente.Deposito.Elenca<AzioneChat>(scena.Chi.Membro!.Id, Annulla)).Valore.Id);
        Assert.Null((await scena.Leggi<Domain.Evento>((string)azione["risultatoId"]!))!.EliminatoIl);

        // Interrotta appena dopo averla segnata eliminata: le schede ci sono ancora, ma nessuno le raggiunge più.
        var membro = scena.Chi.Membro!.Id;
        var salvata = (await scena.Ambiente.Deposito.Leggi<Conversazione>(membro, (await scena.Ambiente.Deposito.Leggi<AzioneChat>(membro, Id(altra), Annulla))!.Valore.ConversazioneId, Annulla))!;
        await scena.Ambiente.Deposito.Scrivi(membro, [new Scrittura.Sostituisci(salvata.Valore with { Eliminata = true }, salvata.Etag)], Annulla);
        await scena.Anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Post, $"/v1/azioni/{Id(altra)}/annulla");
        Assert.Null((await scena.Leggi<Domain.Evento>((string)altra["risultatoId"]!))!.EliminatoIl);

        // Eliminata mentre la risposta sta per scrivere: non nasce nulla.
        var ultima = await Apri(scena.Anna);
        scena.Ambiente.Deposito.PrimaDiScrivere = (typeof(AzioneChat), async () => await scena.Anna.Invia(HttpMethod.Delete, $"/v1/conversazioni/{ultima}"));
        scena.Ambiente.Chat.Copione = Copione(Fatto(), Evento("Fantasma"));
        Assert.Equal("errore", (await Chiedi(scena.Anna, ultima, "Fallo"))[^1].Nome);
        Assert.Single(await scena.Ambiente.Deposito.Elenca<AzioneChat>(scena.Chi.Membro!.Id, Annulla));
        Assert.Equal(2, (await scena.Ambiente.Deposito.Elenca<Domain.Evento>(scena.FamigliaId, Annulla)).Count);
    }

    [Fact] // SPEC 7.8: chi ha dato la risposta per persa può aver già rifatto la domanda
    public async Task Una_risposta_data_per_persa_non_crea_piu_nulla()
    {
        await using var scena = await Prepara();
        var membro = scena.Chi.Membro!.Id;
        scena.Ambiente.Deposito.PrimaDiScrivere = (typeof(AzioneChat), async () =>
        {
            var risposta = Assert.Single(await scena.Ambiente.Deposito.Elenca<MessaggioChat>(membro, Annulla), m => m.Valore.Stato == StatoMessaggio.InCorso);
            await scena.Ambiente.Deposito.Scrivi(membro, [new Scrittura.Sostituisci(risposta.Valore with { Stato = StatoMessaggio.Errore }, risposta.Etag)], Annulla);
        }
        );
        scena.Ambiente.Chat.Copione = Copione(Fatto(), Evento());
        await Chiedi(scena.Anna, await Apri(scena.Anna), "Fallo");
        Assert.Empty(await scena.Ambiente.Deposito.Elenca<AzioneChat>(membro, Annulla));
        Assert.Empty(await scena.Ambiente.Deposito.Elenca<Domain.Evento>(scena.FamigliaId, Annulla));
    }

    [Fact] // F-CHA-05: ciò che è scritto si vede anche se la risposta non riesce
    public async Task Se_la_risposta_non_riesce_la_scheda_resta()
    {
        await using var scena = await Prepara();
        var conversazione = await Apri(scena.Anna);
        scena.Ambiente.Chat.Copione = Copione("non è JSON", Evento());
        var eventi = await Chiedi(scena.Anna, conversazione, "Fallo");
        Assert.Equal(("errore", 1), (eventi[^1].Nome, eventi.Count(e => e.Nome == "azione")));
        var messaggio = (await Messaggi(scena.Anna, conversazione))[0]!;
        Assert.Equal(("errore", "eseguita"), ((string)messaggio["stato"]!, (string)messaggio["azioni"]![0]!["stato"]!));
        Assert.Equal("annullata", (string)(await Annulla_(scena, messaggio["azioni"]![0]!))["stato"]!);
    }

    [Fact] // F-ELI-01, F-ELI-02
    public async Task Un_evento_annullato_si_cancella_dopo_trenta_giorni()
    {
        await using var scena = await Prepara();
        var azione = await Azione(scena, Evento());
        await Annulla_(scena, azione);
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromDays(31));
        var adesso = Roma.Locale(scena.Ambiente.Orologio.GetUtcNow());
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromHours((12 - adesso.Hour + 24) % 24));
        Assert.Empty((await scena.Job()).Falliti);
        Assert.Null(await scena.Leggi<Domain.Evento>((string)azione["risultatoId"]!));
    }
}
