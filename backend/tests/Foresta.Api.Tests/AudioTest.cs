using System.Net;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.Json.Nodes;
using Foresta.Application;
using Foresta.Domain;
using Foresta.Prove;
using Foresta.Worker;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Logging;

namespace Foresta.Api.Tests;

/// <summary>Audio dal caricamento alla chat (F-ACQ-02, F-ACQ-03, F-ACQ-06, F-CAT-*), con la trascrizione simulata.</summary>
public class AudioTest
{
    private const string Contenuti = "/v1/contenuti";

    private static CancellationToken Annulla => TestContext.Current.CancellationToken;

    private static Task<Scena> Prepara(params (string Nome, string Valore)[] valori) => Scena.Prepara("foresta-prove-chat", valori.ToDictionary(v => v.Nome, v => v.Valore));

    private static Task<string> Vocale(Scena scena, TimeSpan durata, params string[] battute) => Aggiungi(scena, Audio.Ogg(durata, battute));

    private static async Task<string> Aggiungi(Scena scena, byte[] dati, string mime = "audio/ogg")
    {
        var creato = await scena.Anna.Crea(Contenuti, new
        {
            origine = "registrazione",
            file = new { nomeOriginale = "voce.x", mime, @byte = dati.Length, sha256 = Convert.ToHexStringLower(SHA256.HashData(dati)) },
        });
        var id = (string)creato["contenuto"]!["id"]!;
        Assert.True(await scena.Ambiente.Carica(creato["caricamento"]!, dati));
        await scena.Anna.Ok(HttpMethod.Post, $"{Contenuti}/{id}/completa");
        return id;
    }

    private static Task<EsitoLavoro> Elabora(Scena scena, string id) =>
        scena.Ambiente.Services.GetRequiredService<Elaboratore>().Elabora(new LavoroContenuto(scena.FamigliaId, id), Annulla);

    private static Task<JsonObject> Vedi(Scena scena, string id) => scena.Anna.Ok(HttpMethod.Get, $"{Contenuti}/{id}");

    private static async Task<(int? Durata, bool Trascrivibile, bool Ricercabile)> DatiFile(Scena scena, string id) =>
        (await Vedi(scena, id))["file"]! is var f ? ((int?)f["durataSecondi"], (bool)f["trascrivibile"]!, (bool)f["testoRicercabile"]!) : default;

    private static async Task<(int Durata, (int, string)[] Battute)> Trascrizione(Scena scena, string id)
    {
        var vista = await scena.Anna.Ok(HttpMethod.Get, $"{Contenuti}/{id}/trascrizione");
        return ((int)vista["durataSecondi"]!, [.. vista["battute"]!.AsArray().Select(b => ((int)b!["inizioSecondi"]!, (string)b["testo"]!))]);
    }

    private static Task SenzaTrascrizione(Persona persona, string id) => persona.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Get, $"{Contenuti}/{id}/trascrizione");

    [Fact] // F-ACQ-06, F-CAT-01, F-PAG-01
    public async Task Un_vocale_si_trascrive_si_cataloga_e_propone_un_pagamento()
    {
        await using var scena = await Prepara();
        var id = await Vocale(scena, TimeSpan.FromSeconds(95), "0|Ciao, è arrivata la bolletta della luce.", "42|Totale da pagare 84,30 euro", "75|Scadenza 15 gennaio 2027.");
        await SenzaTrascrizione(scena.Anna, id);

        var log = new ElaborazioneTest.Registro();
        scena.Ambiente.Services.GetRequiredService<ILoggerFactory>().AddProvider(log);
        var ciclo = scena.Ambiente.Services.GetRequiredService<CicloCoda>();
        for (var i = 0; i < 200 && (await scena.Leggi(id)).Stato == StatoContenuto.InElaborazione; i++)
        {
            await ciclo.TrattaProssimo(Annulla);
        }

        var vista = await Vedi(scena, id);
        Assert.Equal(("pronto", "bolletta", 8430, "2027-01-15"),
            ((string)vista["stato"]!, (string)vista["tipoDocumento"]!, (long)vista["datiEstratti"]!["importoCentesimi"]!, (string)vista["datiEstratti"]!["scadenza"]!));
        Assert.Equal((95, false, true), await DatiFile(scena, id));
        var (durata, battute) = await Trascrizione(scena, id);
        Assert.Equal(95, durata);
        Assert.Equal([(0, "Ciao, è arrivata la bolletta della luce."), (42, "Totale da pagare 84,30 euro"), (75, "Scadenza 15 gennaio 2027.")], battute);
        Assert.Equal(8430, (long)Assert.Single(vista["collegati"]!["pagamenti"]!.AsArray())!["importoCentesimi"]!);

        Assert.NotEmpty(log.Righe);
        Assert.DoesNotContain(log.Righe, r => r.Contains("bolletta", StringComparison.OrdinalIgnoreCase) || r.Contains("84,30", StringComparison.Ordinal) || r.Contains("voce.x", StringComparison.Ordinal));
    }

    [Fact] // SPEC 8.3
    public async Task Cio_che_e_detto_in_lettere_si_propone_e_non_e_mai_certo()
    {
        await using var scena = await Prepara();
        var anno = Roma.Giorno(scena.Ambiente.Orologio.GetUtcNow()).Year + 1;
        scena.Ambiente.Modello.Cambia = json =>
        {
            var risposta = JsonNode.Parse(json)!;
            risposta["pagamento"] = JsonNode.Parse(JsonSerializer.Serialize(new
            {
                fornitore = "Idraulico",
                causale = "Riparazione",
                importoCentesimi = 28430,
                scadenza = $"{anno}-01-15",
                periodoDa = (string?)null,
                periodoA = (string?)null,
                areaId = "area-casa",
                giaPagato = false,
                citazione = "duecento ottantaquattro euro e trenta … quindici gennaio",
            }));
            risposta["areeIds"] = new JsonArray("area-casa");
            risposta["eventi"] = JsonNode.Parse(JsonSerializer.Serialize(new[]
            {
                new { titolo = "Visita", inizio = $"{anno}-02-01", interaGiornata = true, citazione = "il primo febbraio" },
                new { titolo = "Mai detta", inizio = $"{anno}-03-09", interaGiornata = true, citazione = "il primo febbraio" },
            }));

            // 999,00 non l'ha detto nessuno: non si propone.
            risposta["dubbi"] = new JsonArray(new JsonObject { ["campo"] = "importoCentesimi", ["domanda"] = "Quale?", ["opzioni"] = new JsonArray("28430", "99900") });
            return risposta.ToJsonString();
        };
        string[] battute = ["Sono duecento ottantaquattro euro e trenta,", "da pagare entro il quindici gennaio.", "La visita è il primo febbraio."];
        var id = await Vocale(scena, TimeSpan.FromSeconds(9), battute);
        await Elabora(scena, id);

        var contenuto = await scena.Leggi(id);
        Assert.Equal((StatoContenuto.DaVerificare, null, null), (contenuto.Stato, contenuto.DatiEstratti.ImportoCentesimi, contenuto.DatiEstratti.Scadenza));
        Assert.Equal("L'importo è 284,30 €?", contenuto.DomandaVerifica!.Domanda);
        Assert.Equal([$"{anno}-01-15"], contenuto.AltreDomande.Single(d => d.Campo == "scadenza").Opzioni[0].Valori);
        var eventi = (await Vedi(scena, id))["collegati"]!["eventi"]!.AsArray();
        var visita = Assert.Single(eventi, e => (string)e!["titolo"]! == "Visita")!;
        Assert.Equal(("proposto", $"{anno}-02-01", false), ((string)visita["stato"]!, (string)visita["giorno"]!, (bool)visita["provenienza"]!["dataCerta"]!));
        Assert.DoesNotContain(eventi, e => (string)e!["titolo"]! == "Mai detta");

        // In un documento le stesse parole non bastano: lì le cifre si scrivono.
        var nota = Identificativo.Nuovo(scena.Ambiente.Orologio.GetUtcNow());
        await scena.Pronto("Lettera", battute, c => c with { Id = nota, Stato = StatoContenuto.InElaborazione });
        await Elabora(scena, nota);
        Assert.Equal("Qual è l'importo?", (await scena.Leggi(nota)).DomandaVerifica!.Domanda);
    }

    [Fact] // F-ACQ-03
    public async Task Oltre_sessanta_minuti_va_in_errore_senza_spendere()
    {
        await using var scena = await Prepara();
        var lungo = await Vocale(scena, TimeSpan.FromMinutes(61), "Ciao");
        var esito = await Elabora(scena, lungo);
        Assert.Equal((TipoEsito.NonLeggibile, 0, 0, 0), (esito.Tipo, esito.Costo, esito.CostoPossibile, scena.Ambiente.Trascrizione.Chiamate));
        var vista = await Vedi(scena, lungo);
        Assert.Equal(("errore", "audio_troppo_lungo"), ((string)vista["stato"]!, (string)vista["elaborazione"]!["errore"]!));
        Assert.Equal((3660, false, true), await DatiFile(scena, lungo));
        await SenzaTrascrizione(scena.Anna, lungo);

        // Un Vorbis dice solo un minuto, ma i suoi pacchetti possono durarne più di 60.
        var incerto = await Aggiungi(scena, Vorbis(TimeSpan.FromMinutes(1), pagine: 73));
        esito = await Elabora(scena, incerto);
        Assert.Equal((TipoEsito.NonLeggibile, 0, 0, 0), (esito.Tipo, esito.Costo, esito.CostoPossibile, scena.Ambiente.Trascrizione.Chiamate));
        Assert.Equal("audio_troppo_lungo", (string)(await Vedi(scena, incerto))["elaborazione"]!["errore"]!);
        Assert.Equal((60, false, true), await DatiFile(scena, incerto));

        // Si ascolta lo stesso.
        await scena.Anna.Ok(HttpMethod.Get, $"{Contenuti}/{lungo}/file");

        // Chi registra fino al limite può superarlo di un attimo.
        var giusto = await Vocale(scena, TimeSpan.FromMinutes(60) + TimeSpan.FromSeconds(2), "Ciao");
        Assert.Equal((TipoEsito.Concluso, 1), ((await Elabora(scena, giusto)).Tipo, scena.Ambiente.Trascrizione.Chiamate));
    }

    [Fact] // SPEC 11
    public async Task La_durata_si_prenota_prima_nel_tetto_del_giorno()
    {
        await using var scena = await Prepara();
        var id = await Vocale(scena, TimeSpan.FromMinutes(50), "Ciao a tutti");
        var budget = scena.Ambiente.Services.GetRequiredService<BudgetAi>();
        var tetto = new ImpostazioniElaborazione().TettoGiornalieroCentesimi * 10_000L;
        var stima = scena.Ambiente.Trascrizione.Stima(TimeSpan.FromMinutes(50));
        await budget.Spendi(scena.FamigliaId, tetto - stima + 1, () => Task.FromResult(tetto - stima + 1), c => c, Annulla);
        Assert.Equal((TipoEsito.Rinviato, 0), ((await Elabora(scena, id)).Tipo, scena.Ambiente.Trascrizione.Chiamate));
        Assert.NotNull((await Vedi(scena, id))["elaborazione"]!["rinviataAl"]);

        scena.Ambiente.Orologio.Avanza(TimeSpan.FromDays(1));
        Assert.Equal((TipoEsito.Concluso, 1), ((await Elabora(scena, id)).Tipo, scena.Ambiente.Trascrizione.Chiamate));

        // Un Vorbis che dice un minuto e può durarne più di cinquanta: si prenotano tutti.
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromDays(1));
        await scena.Anna.Accedi();
        var dubbio = await Aggiungi(scena, Vorbis(TimeSpan.FromMinutes(1), pagine: 60));
        await budget.Spendi(scena.FamigliaId, tetto - stima + 1, () => Task.FromResult(tetto - stima + 1), c => c, Annulla);
        Assert.Equal((TipoEsito.Rinviato, 1), ((await Elabora(scena, dubbio)).Tipo, scena.Ambiente.Trascrizione.Chiamate));
        Assert.Equal((60, false, true), await DatiFile(scena, dubbio));
    }

    /// <summary>Dichiara una durata, ma ogni pagina può contenere fino a 51,2 secondi.</summary>
    private static byte[] Vorbis(TimeSpan dichiarata, int pagine)
    {
        using var file = new MemoryStream();
        Audio.Pagina(file, 0, [[1, .. "vorbis"u8, 0, 0, 0, 0, 1, 0x40, 0x1F, 0, 0, .. new byte[12], 0xD6, 1]]);
        for (var i = 0; i < pagine; i++)
        {
            Audio.Pagina(file, (long)dichiarata.TotalSeconds * 8_000, [.. Enumerable.Repeat(new byte[2], 100)]);
        }

        return file.ToArray();
    }

    [Fact] // SPEC 11: se il servizio dice un'altra durata, si conta la più lunga
    public async Task Si_conta_la_durata_piu_lunga_tra_la_propria_e_quella_del_servizio()
    {
        await using var scena = await Prepara();
        scena.Ambiente.Modello.Durante = () => throw new ServizioNonDisponibile();
        foreach (var (minuti, battuta, contati) in new[] { (50, "0|Ciao", 3000), (1, "597|Ciao", 600) })
        {
            var id = await Vocale(scena, TimeSpan.FromMinutes(minuti), battuta);
            var esito = await Elabora(scena, id);
            Assert.Equal(scena.Ambiente.Trascrizione.Stima(TimeSpan.FromSeconds(contati)), esito.Costo);
        }
    }

    [Fact] // SPEC 8.1, 8.4
    public async Task Un_guasto_dopo_la_trascrizione_non_la_fa_ripagare()
    {
        await using var scena = await Prepara();
        var id = await Vocale(scena, TimeSpan.FromSeconds(5), "Compra il latte");
        scena.Ambiente.Trascrizione.Guasto = new ServizioNonDisponibile();
        Assert.Equal(TipoEsito.DaRiprovare, (await Elabora(scena, id)).Tipo);

        scena.Ambiente.Trascrizione.Guasto = null;
        scena.Ambiente.Modello.Durante = () => throw new ServizioNonDisponibile();
        Assert.Equal(TipoEsito.DaRiprovare, (await Elabora(scena, id)).Tipo);
        Assert.Equal((5, false, true), await DatiFile(scena, id));

        scena.Ambiente.Modello.Durante = null;
        Assert.Equal((TipoEsito.Concluso, 2), ((await Elabora(scena, id)).Tipo, scena.Ambiente.Trascrizione.Chiamate));
        Assert.Equal([(0, "Compra il latte")], (await Trascrizione(scena, id)).Battute);
    }

    [Fact] // F-ACQ-02
    public async Task Un_m4a_si_invia_come_aac_e_se_e_rifiutato_resta_ascoltabile()
    {
        await using var scena = await Prepara();
        var id = await Aggiungi(scena, Audio.M4a([[1, 2, 3], .. Enumerable.Repeat(new byte[20], 60), Audio.Testo("0|Ci vediamo alle dieci")]), "audio/mp4");
        Assert.Equal((TipoEsito.Concluso, "audio/aac"), ((await Elabora(scena, id)).Tipo, scena.Ambiente.Trascrizione.Mime));
        Assert.Equal([(0, "Ci vediamo alle dieci")], (await Trascrizione(scena, id)).Battute);
        Assert.Equal((1, false, true), await DatiFile(scena, id));

        scena.Ambiente.Trascrizione.Guasto = new FileNonLeggibile(ErroreElaborazione.FileIlleggibile) { ForsePagato = true };
        var rifiutato = await Aggiungi(scena, Audio.M4a([[1], .. Enumerable.Repeat(new byte[20], 60)], "alac"), "audio/mp4");
        var esito = await Elabora(scena, rifiutato);
        Assert.Equal((TipoEsito.NonLeggibile, "audio/mp4", true), (esito.Tipo, scena.Ambiente.Trascrizione.Mime, esito.CostoPossibile > 0));
        Assert.Equal("file_illeggibile", (string)(await Vedi(scena, rifiutato))["elaborazione"]!["errore"]!);
        await scena.Anna.Ok(HttpMethod.Get, $"{Contenuti}/{rifiutato}/file");
    }

    [Fact] // F-ACQ-06: contratto, `battute` vuoto
    public async Task Un_audio_senza_parole_e_pronto_e_non_si_ritrascrive()
    {
        await using var scena = await Prepara();
        var id = await Vocale(scena, TimeSpan.FromSeconds(5), "0| ", "1| ");
        Assert.Equal((TipoEsito.Concluso, 0), ((await Elabora(scena, id)).Tipo, scena.Ambiente.Modello.Chiamate));
        Assert.Equal((5, false, true), await DatiFile(scena, id));
        Assert.Empty((await Trascrizione(scena, id)).Battute);
        await scena.Anna.Rifiutata(HttpStatusCode.Conflict, "stato_non_compatibile", HttpMethod.Post, $"{Contenuti}/{id}/riprova");

        await scena.Allinea(id);
        Assert.True(Assert.Single(await scena.Frammenti(id)).Scheda);
    }

    [Fact] // SPEC 8.4, F-CAT-06
    public async Task Un_audio_vecchio_si_trascrive_solo_se_lo_chiede_una_persona()
    {
        await using var scena = await Prepara();
        var id = await Vocale(scena, TimeSpan.FromSeconds(5), "Buon compleanno");

        // Com'era prima della fase 4: pronto, senza testo e senza durata.
        var letto = (await scena.Ambiente.Deposito.Leggi<Contenuto>(scena.FamigliaId, id, Annulla))!;
        await scena.Ambiente.Deposito.Scrivi(
            scena.FamigliaId, [new Scrittura.Sostituisci(letto.Valore with { Stato = StatoContenuto.Pronto, Elaborazione = new() { Tentativi = 1, TentativiInvio = 1 } }, letto.Etag)], Annulla);
        Assert.Equal((null, true, true), await DatiFile(scena, id));
        await SenzaTrascrizione(scena.Anna, id);

        // Né il messaggio rimasto in coda, né il job, né una correzione, né un giro nel cestino.
        await scena.Correggi(id, new { titolo = "Auguri" });
        await scena.Anna.Ok(HttpMethod.Delete, $"{Contenuti}/{id}");
        Assert.False((await scena.Leggi(id)).Consultabile);
        await scena.Anna.Rifiutata(HttpStatusCode.Conflict, "stato_non_compatibile", HttpMethod.Post, $"{Contenuti}/{id}/riprova");
        await scena.Anna.Ok(HttpMethod.Post, $"{Contenuti}/{id}/ripristina");
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromHours(2));
        await scena.Job();
        Assert.Equal((TipoEsito.Superato, 0), ((await Elabora(scena, id)).Tipo, scena.Ambiente.Trascrizione.Chiamate));

        await scena.Anna.Accedi();
        var volte = scena.Ambiente.Coda.Volte(id);
        var vista = await scena.Anna.Ok(HttpMethod.Post, $"{Contenuti}/{id}/riprova");
        Assert.Equal(("in_elaborazione", false, volte + 1), ((string)vista["stato"]!, (bool)vista["file"]!["trascrivibile"]!, scena.Ambiente.Coda.Volte(id)));

        // Due tocchi: una trascrizione sola.
        await scena.Anna.Ok(HttpMethod.Post, $"{Contenuti}/{id}/riprova");
        Assert.Equal(TipoEsito.Concluso, (await Elabora(scena, id)).Tipo);
        Assert.Equal((TipoEsito.Superato, 1), ((await Elabora(scena, id)).Tipo, scena.Ambiente.Trascrizione.Chiamate));
        Assert.Equal((5, false, true), await DatiFile(scena, id));

        // Il titolo scelto da una persona resta (F-CAT-05).
        Assert.Equal("Auguri", (await scena.Leggi(id)).Titolo);
        await scena.Anna.Rifiutata(HttpStatusCode.Conflict, "stato_non_compatibile", HttpMethod.Post, $"{Contenuti}/{id}/riprova");
    }

    [Fact] // SPEC 12
    public async Task La_trascrizione_di_un_altro_nucleo_non_esiste()
    {
        await using var scena = await Prepara();
        var id = await Vocale(scena, TimeSpan.FromSeconds(5), "Segreto");
        await Elabora(scena, id);
        Assert.Single((await Trascrizione(scena, id)).Battute);

        var (bruno, _) = await scena.Ambiente.EntraConFamiglia();
        await SenzaTrascrizione(bruno, id);
        await SenzaTrascrizione(await scena.Ambiente.Entra(), id);
        await SenzaTrascrizione(scena.Anna, await scena.Pronto("Un documento", ["testo"]));
        await SenzaTrascrizione(scena.Anna, "inventato");
        Assert.Equal(HttpStatusCode.Unauthorized, (await scena.Ambiente.CreateClient().GetAsync($"{Contenuti}/{id}/trascrizione", Annulla)).StatusCode);
    }

    [Fact] // F-CHA-02
    public async Task La_chat_cita_il_secondo_giusto_e_solo_se_lo_ha_letto()
    {
        await using var scena = await Prepara();

        // Abbastanza lungo da stare in più frammenti, con ciò che si cerca lontano dall'inizio.
        var battute = Enumerable.Range(0, 90).Select(i => $"{i * 7}|Parliamo di altre faccende di casa, numero {i}.").ToArray();
        battute[70] = "490|Il codice del cancello è girasole.";
        var id = await Vocale(scena, TimeSpan.FromMinutes(11), battute);
        await Elabora(scena, id);
        await scena.Allinea(id);
        var frammenti = (await scena.Frammenti(id)).OrderBy(f => f.Ordine).ToList();
        Assert.True(frammenti.Count > 2);
        Assert.All(frammenti, f => Assert.Equal((f.Testo.Split('\n').Length, null, (double)f.Secondi![0]), (f.Secondi.Count, f.Pagina, f.InizioSecondi)));
        var frammento = Assert.Single(frammenti, f => f.Testo.Contains("girasole", StringComparison.Ordinal));
        Assert.Equal(490, frammento.Secondi![Array.FindIndex(frammento.Testo.Split('\n'), r => r.Contains("girasole", StringComparison.Ordinal))]);

        // Con i vettori ogni ricerca restituirebbe tutto.
        scena.Ambiente.Vettori.Guasto = new ServizioNonDisponibile();
        var conversazione = await ChatTest.Apri(scena.Anna);
        async Task<JsonNode> Cita(object fonte, params ChiamataStrumento[] strumenti)
        {
            scena.Ambiente.Chat.Copione = ChatTest.Copione(JsonSerializer.Serialize(new { testo = "Girasole.", evidenza = (string?)null, fonti = new[] { fonte }, voci = Array.Empty<string>() }), strumenti);
            var eventi = await ChatTest.Chiedi(scena.Anna, conversazione, "Qual è il codice?");
            return Assert.Single(eventi[^1].Dati["messaggio"]!["fonti"]!.AsArray())!;
        }

        var fonte = await Cita(new { id, pagina = (int?)null, secondo = 490 }, ChatTest.Cerca("codice cancello girasole"));
        Assert.Equal((490, null, "ogg", "audio"), ((int?)fonte["secondo"], (int?)fonte["pagina"], (string)fonte["estensione"]!, (string)fonte["categoria"]!));
        var brani = ChatTest.Esiti(scena)[0]["trovati"]![0]!["brani"]!.AsArray();
        Assert.Equal(490, (int)Assert.Single(brani, b => ((string)b!["testo"]!).Contains("girasole", StringComparison.Ordinal))!["secondo"]!);

        // Vale anche nella domanda dopo; un secondo inventato no, e nemmeno scritto come pagina.
        Assert.Equal(490, (int?)(await Cita(new { id, pagina = (int?)null, secondo = 490 }))["secondo"]);
        fonte = await Cita(new { id, pagina = 490, secondo = 491 });
        Assert.Equal((null, null), ((int?)fonte["secondo"], (int?)fonte["pagina"]));

        // Letto per intero.
        await Cita(new { id, pagina = (int?)null, secondo = 0 }, new ChiamataStrumento("l", "leggi_contenuto", JsonSerializer.Serialize(new { id, daPagina = (int?)null, daParte = (int?)null, aPagina = (int?)null })));
        var pagine = ChatTest.Esiti(scena)[^1]["pagine"]!.AsArray();
        Assert.Equal(battute.Length, pagine.Count);
        Assert.Equal(490, (int)pagine[70]!["secondo"]!);
    }
}
