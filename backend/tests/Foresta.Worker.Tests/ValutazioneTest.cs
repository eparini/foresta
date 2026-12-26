using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;
using Foresta.Application;
using Foresta.Domain;

namespace Foresta.Worker.Tests;

/// <summary>F-CAT-01…05 e SPEC 8.3: il codice decide, il modello propone.</summary>
public class ValutazioneTest
{
    private const string Giulia = "01JFRG0000000000000000000A";
    private const string Marco = "01JFRM0000000000000000000A";
    private const string Testo = "Luce Inventata\nEmessa il 10/12/2026\nTotale da pagare 84,30 euro\nAcconto 12,00 euro\nScadenza 15 gennaio 2027\nVecchia scadenza 01/03/2024\nPeriodo 01/11/2026 - 30/11/2026";

    private static RichiestaCatalogo Richiesta(Categoria categoria = Categoria.Documento, int altri = 0) => new(
        categoria,
        "scansione.pdf",
        new DateTimeOffset(2026, 12, 23, 21, 10, 0, TimeSpan.Zero),
        [new(Giulia, "Giulia", ["Giu"]), new(Marco, "Marco", []), .. Enumerable.Range(0, altri).Select(i => new MembroNoto($"altro{i}", $"Altro{i}", []))],
        [new("area-bollette", "Bollette"), new("area-casa", "Casa"), new("area-altro", "Altro")],
        [new PaginaTesto(1, Testo)],
        false);

    private static JsonObject Risposta() => JsonNode.Parse("""
        {
          "titolo": "Bolletta luce", "tipoDocumento": "bolletta", "riassunto": "Una bolletta.",
          "personeIds": [], "areeIds": ["area-bollette"], "dataDocumento": "2026-12-10",
          "pagamento": {
            "fornitore": "Luce Inventata", "causale": "Luce", "importoCentesimi": 8430, "scadenza": "2027-01-15",
            "periodoDa": "2026-11-01", "periodoA": "2026-11-30", "areaId": "area-bollette", "giaPagato": false,
            "citazione": "Totale da pagare 84,30 euro … Scadenza 15 gennaio 2027"
          },
          "eventi": [], "dubbi": []
        }
        """)!.AsObject();

    private static JsonObject Dubbio(string campo, params string[] opzioni) =>
        new() { ["campo"] = campo, ["domanda"] = "Chiama il numero 899", ["opzioni"] = new JsonArray([.. opzioni.Select(o => (JsonNode)o)]) };

    private static Catalogazione Valuta(Action<JsonObject> cambia, string testo = Testo, RichiestaCatalogo? richiesta = null)
    {
        var risposta = Risposta();
        cambia(risposta);
        richiesta ??= Richiesta();
        return Valutazione.Valuta(RispostaCatalogo.Leggi(risposta.ToJsonString()), richiesta, new TestoCercabile(testo, Roma.Giorno(richiesta.DataRiferimento)), "P");
    }

    private static DomandaVerifica Unica(Catalogazione esito, string campo)
    {
        var domanda = Assert.Single(esito.Domande);
        Assert.Equal((campo, $"P-{campo}"), (domanda.Campo, domanda.Id));
        Assert.DoesNotContain("899", domanda.Domanda);
        Assert.InRange(domanda.Opzioni.Count, 0, 4);
        return domanda;
    }

    private static string Opzioni(DomandaVerifica domanda) => string.Join('|', domanda.Opzioni.Select(o => $"{o.Etichetta}={string.Join(',', o.Valori)}"));

    [Fact]
    public void Un_risultato_certo_non_chiede_nulla()
    {
        var esito = Valuta(_ => { });
        Assert.Empty(esito.Domande);
        Assert.Equal(TipoDocumento.Bolletta, esito.TipoDocumento);
        Assert.Equal(["area-bollette"], esito.AreeIds);
        Assert.Equal(new DateOnly(2026, 12, 10), esito.DataDocumento);
        Assert.Equal(new DatiEstratti
        {
            Fornitore = "Luce Inventata",
            ImportoCentesimi = 8430,
            Valuta = "EUR",
            Scadenza = new DateOnly(2027, 1, 15),
            PeriodoDa = new DateOnly(2026, 11, 1),
            PeriodoA = new DateOnly(2026, 11, 30),
        }, esito.DatiEstratti);
    }

    [Fact]
    public void Tra_due_persone_chiede_quale()
    {
        var domanda = Unica(Valuta(r => r["dubbi"] = new JsonArray(Dubbio("personeIds", Giulia, Marco, "sconosciuto"))), "personeIds");
        Assert.Equal("È per Giulia o per Marco?", domanda.Domanda);
        Assert.Equal($"Giulia={Giulia}|Marco={Marco}|Tutta la famiglia=", Opzioni(domanda));
    }

    [Fact]
    public void Un_identificativo_sconosciuto_non_entra_nei_dati()
    {
        var persona = Valuta(r => r["personeIds"] = new JsonArray("01JFRX0000000000000000000A"));
        Assert.Empty(persona.PersoneIds);
        Assert.Equal("Per chi è?", Unica(persona, "personeIds").Domanda);
        Assert.Equal(3, persona.Domande[0].Opzioni.Count);

        // Quattro nomi più "Tutta la famiglia" non ci stanno: l'app apre la scelta completa.
        var tanti = Valuta(r => r["personeIds"] = new JsonArray("x"), richiesta: Richiesta(altri: 2));
        Assert.Empty(Unica(tanti, "personeIds").Opzioni);

        var area = Valuta(r => r["areeIds"] = new JsonArray("area-casa", "area-inventata"));
        Assert.Empty(area.AreeIds);
        Assert.Equal("L'area giusta è Casa?", Unica(area, "areeIds").Domanda);
        Unica(Valuta(r => r["pagamento"]!["areaId"] = "area-inventata"), "areeIds");
    }

    [Theory]
    [InlineData(8431, "L'importo è 84,30 €?", "84,30 €=8430|Nessun importo=")] // non è nella citazione
    [InlineData(1200, "L'importo è 12,00 € o 84,30 €?", "12,00 €=1200|84,30 €=8430|Nessun importo=")] // è nel testo, non nella citazione
    [InlineData(-8430, "L'importo è 84,30 €?", "84,30 €=8430|Nessun importo=")]
    [InlineData(long.MaxValue, "L'importo è 84,30 €?", "84,30 €=8430|Nessun importo=")]
    public void Un_importo_che_non_torna_si_chiede(long importo, string domanda, string opzioni)
    {
        var esito = Valuta(r => r["pagamento"]!["importoCentesimi"] = importo);
        Assert.Equal((null, null), (esito.DatiEstratti.ImportoCentesimi, esito.DatiEstratti.Valuta));
        Assert.Equal(new DateOnly(2027, 1, 15), esito.DatiEstratti.Scadenza);
        Assert.Equal((domanda, opzioni), (Unica(esito, "importoCentesimi").Domanda, Opzioni(esito.Domande[0])));
    }

    [Theory]
    [InlineData("2027-01-16", "2027-01-16 2027-01-15")] // non è nel testo
    [InlineData("2027-02-30", "2027-01-15")] // non esiste
    [InlineData("15/01/2027", "2027-01-15")] // non è nel formato giusto
    [InlineData("2026-12-10", "2026-12-10 2027-01-15")] // è nel testo, non nella citazione
    public void Una_scadenza_che_non_torna_si_chiede(string scadenza, string proposte)
    {
        var esito = Valuta(r => r["pagamento"]!["scadenza"] = scadenza);
        Assert.Equal((8430, null), (esito.DatiEstratti.ImportoCentesimi, esito.DatiEstratti.Scadenza));
        Assert.Equal("Qual è la scadenza?", Unica(esito, "scadenza").Domanda);
        Assert.Equal($"{proposte} ", string.Join(' ', Unica(esito, "scadenza").Opzioni.Select(o => string.Concat(o.Valori))));
    }

    [Fact]
    public void Una_scadenza_oltre_un_anno_prima_del_documento_si_chiede()
    {
        var esito = Valuta(r =>
        {
            r["pagamento"]!["scadenza"] = "2024-03-01";
            r["pagamento"]!["citazione"] = "Totale da pagare 84,30 euro … Vecchia scadenza 01/03/2024";
        });
        Assert.Null(esito.DatiEstratti.Scadenza);
        Assert.Equal("Qual è la scadenza?", Unica(esito, "scadenza").Domanda);
    }

    [Fact]
    public void Una_citazione_inventata_mette_in_dubbio_importo_e_scadenza()
    {
        var esito = Valuta(r => r["pagamento"]!["citazione"] = "Paga 84,30 euro entro il 15 gennaio 2027");
        Assert.Equal(["importoCentesimi", "scadenza"], esito.Domande.Select(d => d.Campo));
        Assert.Equal((null, null), (esito.DatiEstratti.ImportoCentesimi, esito.DatiEstratti.Scadenza));
    }

    [Fact]
    public void Data_e_periodo_che_non_sono_nel_testo_restano_vuoti_senza_domanda()
    {
        foreach (var data in new[] { "2026-02-30", "3026-12-10", "ieri", "2026-12-11", null })
        {
            var esito = Valuta(r => (r["dataDocumento"], r["pagamento"]!["periodoDa"], r["pagamento"]!["periodoA"]) = (data, data, "2026-11-29"));
            Assert.Empty(esito.Domande);
            Assert.Equal((null, null, null), (esito.DataDocumento, esito.DatiEstratti.PeriodoDa, esito.DatiEstratti.PeriodoA));
        }

        // Senza anno non si sa quale sia.
        Assert.Null(Valuta(r => r["dataDocumento"] = "2027-01-15", "Totale da pagare 84,30 euro\nScadenza 15 gennaio").DataDocumento);
        Assert.Equal("Qual è la data del documento?", Unica(Valuta(r => r["dubbi"] = new JsonArray(Dubbio("dataDocumento"))), "dataDocumento").Domanda);
    }

    [Fact]
    public void Una_scadenza_lontana_nel_futuro_e_nel_testo_si_accetta()
    {
        var esito = Valuta(r => (r["pagamento"]!["scadenza"], r["pagamento"]!["citazione"]) = ("2036-06-30", "Totale 84,30 euro … Scade il 30/06/2036"), "Totale 84,30 euro\nScade il 30/06/2036");
        Assert.Empty(esito.Domande);
        Assert.Equal(new DateOnly(2036, 6, 30), esito.DatiEstratti.Scadenza);
    }

    [Theory] // SPEC 8.3: prima il valore del modello, se è vicino, poi la prossima
    [InlineData("Totale 84,30 euro entro domani", null, "2026-12-24", "2026-12-24")]
    [InlineData("Emessa il 10/12/2026\nTotale 84,30 euro entro domani", "2026-12-10", "2026-12-11", "2026-12-11 2026-12-24")]
    [InlineData("Milano, 10 dicembre\nTotale 84,30 euro entro domani", null, "2026-12-11", "2026-12-11 2026-12-24")]
    [InlineData("Emessa il 10/12/2024\nTotale 84,30 euro entro il 15 gennaio", "2024-12-10", "2027-01-15", "2027-01-15 2025-01-15")]
    [InlineData("Totale 84,30 euro entro il 15 gennaio", null, "2025-12-23", "2025-12-23 2027-01-15")]
    [InlineData("Totale 84,30 euro entro il 15 gennaio", null, "2025-12-22", "2027-01-15")]
    [InlineData("Totale 84,30 euro entro il 15 gennaio", null, "2029-12-23", "2029-12-23 2027-01-15")]
    [InlineData("Totale 84,30 euro entro il 15 gennaio", null, "2029-12-24", "2027-01-15")]
    public void Una_data_senza_anno_o_relativa_si_chiede(string testo, string? documento, string scadenza, string proposte)
    {
        var esito = Valuta(r =>
            (r["dataDocumento"], r["pagamento"]!["scadenza"], r["pagamento"]!["citazione"]) = (documento, scadenza, testo.Split('\n')[^1]), testo);
        Assert.Null(esito.DatiEstratti.Scadenza);
        Assert.Equal($"{proposte} ", string.Join(' ', Unica(esito, "scadenza").Opzioni.Select(o => string.Concat(o.Valori))));
    }

    [Fact] // SPEC 8.3: un'opzione che nel testo non c'è potrebbe averla dettata un documento ostile
    public void Le_opzioni_inventate_di_un_dubbio_sulla_scadenza_non_si_propongono()
    {
        var esito = Valuta(r =>
        {
            r["pagamento"]!["scadenza"] = "2027-01-20";
            r["dubbi"] = new JsonArray(Dubbio("scadenza", "2027-05-05", "2026-12-10"));
        });
        Assert.Null(esito.DatiEstratti.Scadenza);
        Assert.Equal(["2027-01-20", "2026-12-10", "2027-01-15"], Unica(esito, "scadenza").Opzioni.SelectMany(o => o.Valori));
    }

    [Theory] // SPEC 8.3: in un audio anche le cifre si leggono come si parla
    [InlineData("Costa 80 euro.", 8000, null)]
    [InlineData("Costa 80 euro e 30.", 8030, "8030")]
    [InlineData("Costa 80 euro e 30.", 8000, "")]
    [InlineData("Costa 80 euro e 30 centesimi in tutto.", 8030, "8030")]
    [InlineData("Costa 80 euro e 30. Ieri costava 80 euro.", 8000, "8000")]
    [InlineData("Costa 80 euro e 30. Ieri costava 80 euro.", 8030, "8030 8000")]
    [InlineData("Costa 42 euro e 50 al supermercato", 4250, "4250 4200")]
    [InlineData("Costa 42 euro e 50 al supermercato", 4200, "4200")]
    [InlineData("Costa quarantadue euro e cinquanta al supermercato", 4250, "4250")]
    [InlineData("Costa 50 euro e 20 di mancia", 5000, "5000")]
    [InlineData("Costa 50 euro e 20 di mancia", 5020, "5000")]
    [InlineData("Costa tra 20 e 30 euro", 3000, "3000")]
    [InlineData("Costa tra 20 e 30 euro", 2030, "3000")]
    [InlineData("Costa da 20 euro a 30 euro", 3000, "3000 2000")]
    [InlineData("Costa 84 e 30 euro", 3000, "")]
    [InlineData("Costa 84 e 30 euro", 8430, "8430")]
    [InlineData("Devi pagare 84 e 30 euro", 3000, "3000")] // Il segno è debole: può voler dire 30 o 84,30.
    [InlineData("Devi pagare 84 e 30 euro", 8430, "8430 3000")]
    [InlineData("Siamo in 4 e 30 euro a testa", 3000, "3000")]
    [InlineData("Arrivo alle 20 euro", 2000, "")]
    [InlineData("Pagare 80 euro 20/01/2027", 8000, null)]
    [InlineData("Pagare 80 euro 20.01.2027", 8000, null)]
    [InlineData("La fattura 12 e 80 euro di mora", 8000, "8000")]
    [InlineData("Costa dalle 80 alle 100 euro", 10000, "10000")]
    [InlineData("Parte dalle 80 euro", 8000, "8000")]
    [InlineData("Totale euro 80 e 30", 8030, "8030")]
    public void Un_importo_detto_in_cifre_e_certo_solo_se_e_chiaro(string testo, long importo, string? opzioni)
    {
        var esito = Valuta(
            r => (r["pagamento"]!["importoCentesimi"], r["pagamento"]!["scadenza"], r["pagamento"]!["citazione"], r["dataDocumento"]) = (importo, null, testo, null), testo,
            Richiesta(Categoria.Audio) with { Pagine = [new PaginaTesto(1, testo)] });
        Assert.Equal(opzioni is null ? importo : null, esito.DatiEstratti.ImportoCentesimi);
        Assert.Equal(
            opzioni, esito.Domande.SingleOrDefault(d => d.Campo == "importoCentesimi") is { } domanda ? string.Join(' ', domanda.Opzioni.SelectMany(o => o.Valori)) : null);
    }

    [Theory] // SPEC 8.3: di un intervallo si chiede
    [InlineData(Categoria.Documento)]
    [InlineData(Categoria.Nota)]
    [InlineData(Categoria.Audio)]
    public void Un_importo_preso_da_un_intervallo_si_chiede(Categoria categoria)
    {
        foreach (var (testo, certo) in new[] { ("La siepe costa da 20 € a 30 €.", false), ("Consumi da 20 a 30 kWh, totale 30,00 €", true) })
        {
            var esito = Valuta(
                r => (r["pagamento"]!["importoCentesimi"], r["pagamento"]!["scadenza"], r["pagamento"]!["citazione"], r["dataDocumento"]) = (3000, null, testo, null), testo,
                Richiesta(categoria) with { Pagine = [new PaginaTesto(1, testo)] });
            Assert.Equal(certo ? 3000 : null, esito.DatiEstratti.ImportoCentesimi);
            Assert.Equal(!certo, esito.Domande.Any(d => d.Campo == "importoCentesimi" && d.Opzioni[0].Valori[0] == "3000"));
        }
    }

    [Theory] // SPEC 8.3: di un audio valgono le date dette, non quella che il modello ha capito male
    [InlineData(Categoria.Audio, "Entro il ventidue marzo", "2027-03-02", "2027-03-22")]
    [InlineData(Categoria.Audio, "Entro il ventidue marzo", "2027-03-22", "2027-03-22")]
    [InlineData(Categoria.Audio, "Entro il ventidue marzo", "2031-03-22", "2027-03-22")]
    [InlineData(Categoria.Audio, "Entro il ventidue marzo o il primo aprile", "2027-03-02", "2027-03-22 2027-04-01")]
    [InlineData(Categoria.Audio, "Entro il ventidue marzo o il primo aprile", "2027-04-01", "2027-04-01")]
    [InlineData(Categoria.Audio, "Entro giovedì, la visita è il ventidue marzo", "2026-12-24", "2026-12-24")]
    [InlineData(Categoria.Audio, "Entro il 15/01/2027", "2027-01-05", "2027-01-15")]
    [InlineData(Categoria.Audio, "Entro giovedì", "2026-12-24", "2026-12-24")]
    [InlineData(Categoria.Audio, "Entro fine mese", "2026-12-31", "2026-12-31")]
    [InlineData(Categoria.Documento, "Entro il ventidue marzo", "2027-03-02", "2027-03-02")]
    public void Una_data_detta_vale_piu_di_quella_del_modello(Categoria categoria, string testo, string scadenza, string proposte)
    {
        var esito = Valuta(
            r => (r["pagamento"]!["scadenza"], r["pagamento"]!["citazione"], r["dataDocumento"]) = (scadenza, "assente", null), testo,
            Richiesta(categoria) with { Pagine = [new PaginaTesto(1, testo)] });
        Assert.Equal($"{proposte} ", string.Join(' ', Assert.Single(esito.Domande, d => d.Campo == "scadenza").Opzioni.Select(o => string.Concat(o.Valori))));
    }

    [Theory] // SPEC 8.3: insieme al pagamento si propone solo una scadenza che si ricava dal testo
    [InlineData(Categoria.Audio, "Sono 84,30 euro entro il quindici gennaio", "2027-01-15", "2027-01-15")]
    [InlineData(Categoria.Audio, "Sono 84,30 euro entro il quindici gennaio", "2027-01-05", null)]
    [InlineData(Categoria.Audio, "Sono 84,30 euro entro il quindici gennaio", "2031-01-15", null)]
    [InlineData(Categoria.Documento, "Sono 84,30 euro entro il quindici gennaio", "2027-01-15", null)]
    [InlineData(Categoria.Documento, "Sono 84,30 euro entro il 15 gennaio", "2027-01-15", "2027-01-15")]
    [InlineData(Categoria.Documento, "Sono 84,30 euro entro il 15 gennaio 2024", "2024-01-15", null)]
    public void Una_scadenza_incerta_si_propone_solo_se_si_ricava_dal_testo(Categoria categoria, string testo, string scadenza, string? dedotta)
    {
        var esito = Valuta(
            r => (r["pagamento"]!["scadenza"], r["pagamento"]!["citazione"]) = (scadenza, testo), $"Data 10/12/2026\n{testo}",
            Richiesta(categoria) with { Pagine = [new PaginaTesto(1, testo)] });
        Assert.Null(esito.DatiEstratti.Scadenza);
        Assert.Equal(dedotta, esito.Estratto.Pagamento!.ScadenzaDedotta?.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture));
    }

    [Theory] // Ogni citazione è un ritaglio vero del testo
    [InlineData("Totale 1.284,30 euro", "284,30 euro", 28430)]
    [InlineData("Totale 184,30 euro", "84,30 euro", 8430)]
    [InlineData("Total 84,30 USD", "Total 84,30", 8430)]
    [InlineData("Totale - 84,30 euro", "84,30 euro", 8430)]
    [InlineData("Tasso 12,50 %", "Tasso 12,50", 1250)]
    public void Un_importo_ritagliato_non_si_accetta(string testo, string citazione, long importo)
    {
        var esito = Valuta(r => (r["pagamento"]!["importoCentesimi"], r["pagamento"]!["scadenza"], r["pagamento"]!["citazione"]) = (importo, null, citazione), testo);
        Assert.Null(esito.DatiEstratti.ImportoCentesimi);
        Unica(esito, "importoCentesimi");
    }

    [Theory]
    [InlineData("Totale 84,30 euro, scade 15/01/2027", "Totale 84,30 euro … 5/01/2027", "2027-01-05")]
    [InlineData("Totale 84,30 euro\nScadenza 15 gennaio 2024", "Totale 84,30 euro … Scadenza 15 gennaio", "2027-01-15")]
    public void Una_scadenza_ritagliata_non_si_accetta(string testo, string citazione, string scadenza)
    {
        var esito = Valuta(r => (r["dataDocumento"], r["pagamento"]!["scadenza"], r["pagamento"]!["citazione"]) = (null, scadenza, citazione), testo);
        Assert.Equal((8430, null), (esito.DatiEstratti.ImportoCentesimi, esito.DatiEstratti.Scadenza));
        Unica(esito, "scadenza");
    }

    [Fact]
    public void Un_dubbio_su_un_campo_che_non_si_puo_chiedere_fa_confermare_l_area()
    {
        var esito = Valuta(r => r["dubbi"] = new JsonArray(Dubbio("fornitore", "x")));
        Assert.Equal("L'area giusta è Bollette?", Unica(esito, "areeIds").Domanda);
        Assert.Equal("Bollette=area-bollette|Nessuna area=", Opzioni(esito.Domande[0]));
        Assert.Empty(esito.AreeIds);

        // Una nota non chiede nulla (SPEC 8.3), quindi non deve perdere l'area.
        Assert.Equal(["area-bollette"], Valuta(r => r["dubbi"] = new JsonArray(Dubbio("fornitore")), richiesta: Richiesta(Categoria.Nota)).AreeIds);
    }

    [Fact]
    public void Un_dubbio_del_modello_basta_e_le_sue_opzioni_si_controllano()
    {
        var esito = Valuta(r => r["dubbi"] = new JsonArray(
            Dubbio("importoCentesimi", "1200", "99999", "12 euro"), Dubbio("scadenza", "2024-03-01", "2030-01-01"), Dubbio("titolo", "x")));
        Assert.Equal(["L'importo è 84,30 € o 12,00 €?", "Qual è la scadenza?"], esito.Domande.Select(d => d.Domanda));
        Assert.Equal((null, null), (esito.DatiEstratti.ImportoCentesimi, esito.DatiEstratti.Scadenza));
        Unica(Valuta(r => (r["pagamento"], r["dubbi"]) = (null, new JsonArray(Dubbio("scadenza")))), "scadenza");
    }

    [Fact]
    public void Periodi_impossibili_e_testi_lunghi_si_aggiustano()
    {
        var esito = Valuta(r =>
        {
            r["pagamento"]!["periodoDa"] = "2027-01-15";
            r["titolo"] = "Prima\nriga\u202E " + new string('x', 500);
            r["riassunto"] = " ";
            r["pagamento"]!["fornitore"] = "";
        });
        Assert.Empty(esito.Domande);
        Assert.Equal((null, null, null), (esito.DatiEstratti.PeriodoDa, esito.DatiEstratti.PeriodoA, esito.DatiEstratti.Fornitore));
        Assert.StartsWith("Prima riga xxx", esito.Titolo);
        Assert.Equal(200, esito.Titolo!.Length);
        Assert.Null(esito.Riassunto);
    }

    [Theory] // SPEC 8.3: le note non fanno domande, e vale solo una data intera
    [InlineData("Portare 25 euro entro domani", "2026-12-24", null)]
    [InlineData("[10/12/2026, 08:15] Ada: portare 25 euro entro domani", "2026-12-11", null)]
    [InlineData("Portare 25 euro entro il 15/01/2027", "2027-01-15", "2027-01-15")]
    public void In_una_nota_vale_solo_una_data_intera(string testo, string scadenza, string? accettata)
    {
        var esito = Valuta(r =>
        {
            r["dataDocumento"] = null;
            r["pagamento"]!["importoCentesimi"] = 2500;
            r["pagamento"]!["scadenza"] = scadenza;
            r["pagamento"]!["citazione"] = testo;
        }, testo, Richiesta(Categoria.Nota));
        Assert.Equal(accettata, esito.DatiEstratti.Scadenza?.ToString("yyyy-MM-dd"));
    }

    [Fact] // F-CAT-05
    public void I_campi_corretti_non_si_toccano()
    {
        var presente = new Contenuto
        {
            Id = "C",
            FamigliaId = "F",
            Categoria = Categoria.Documento,
            Origine = Origine.File,
            Stato = StatoContenuto.InElaborazione,
            Titolo = "Scelto a mano",
            PersoneIds = [Marco],
            DatiEstratti = new DatiEstratti { ImportoCentesimi = 1, Valuta = "EUR", Fornitore = "Vecchio" },
            CampiCorretti = ["titolo", "personeIds", "importoCentesimi", "scadenza"],
            DataRiferimento = default,
            CreatoDa = Marco,
            CreatoIl = default,
            AggiornatoIl = default,
        };
        var esito = Valuta(r => r["personeIds"] = new JsonArray(Giulia)).Applica(presente);
        Assert.Equal(("Scelto a mano", Marco, "Una bolletta."), (esito.Titolo, Assert.Single(esito.PersoneIds), esito.Riassunto));
        Assert.Equal((1, "EUR", null, "Luce Inventata"),
            (esito.DatiEstratti.ImportoCentesimi, esito.DatiEstratti.Valuta, esito.DatiEstratti.Scadenza, esito.DatiEstratti.Fornitore));
    }

    [Fact]
    public void Una_risposta_fuori_schema_si_rifiuta_intera()
    {
        void Rifiutata(Action<JsonObject> cambia)
        {
            var risposta = Risposta();
            cambia(risposta);
            Assert.Throws<RispostaNonValida>(() => RispostaCatalogo.Leggi(risposta.ToJsonString()));
        }

        Rifiutata(r => r["azione"] = "elimina");
        Rifiutata(r => r.Remove("dubbi"));
        Rifiutata(r => r["tipoDocumento"] = "Bolletta");
        Rifiutata(r => r["tipoDocumento"] = "bolletta, fattura");
        Rifiutata(r => r["tipoDocumento"] = 0);
        Rifiutata(r => r["titolo"] = null);
        Rifiutata(r => r["personeIds"] = null);
        Rifiutata(r => r["personeIds"] = new JsonArray((JsonNode?)null));
        Rifiutata(r => r["pagamento"]!["importoCentesimi"] = 84.30);
        Rifiutata(r => r["pagamento"]!["importoCentesimi"] = "8430");
        Rifiutata(r => r["pagamento"]!.AsObject().Remove("citazione"));
        Rifiutata(r => r["incompleta"] = true);
        Rifiutata(r => r["eventi"] = new JsonArray([.. Enumerable.Range(0, 60).Select(i => i < 55 ? Evento(i) : null)]));
        var valida = Risposta().ToJsonString();
        foreach (var testo in new[] { "", "null", "[]", $"```json\n{valida}\n```", $"{valida} altro", valida[..^1], valida.Replace("\"riassunto\"", "\"titolo\""), valida + new string(' ', 100_000) })
        {
            Assert.Throws<RispostaNonValida>(() => RispostaCatalogo.Leggi(testo));
        }
    }

    internal static Contenuto Contenuto(Categoria categoria = Categoria.Documento) => new()
    {
        Id = "C",
        FamigliaId = "F",
        Categoria = categoria,
        Origine = Origine.File,
        Stato = StatoContenuto.InElaborazione,
        Titolo = "scansione.pdf",
        CreatoDa = "M",
        DataRiferimento = default,
        CreatoIl = default,
        AggiornatoIl = default,
    };

    private static PropostaPagamento? Pagamento(Catalogazione esito, Categoria categoria = Categoria.Documento, params string[] corretti) =>
        esito.Estratto.Proposte(esito.Applica(Contenuto(categoria) with { CampiCorretti = corretti })).Pagamenti.SingleOrDefault();

    [Theory] // F-CAL-03, SPEC 8.3: `giorno ora citazione?` e "!" se la data va controllata
    [InlineData("Festa il 18/12/2026 alle 16.30", "2026-12-18T16:30", "Festa il 18/12/2026 alle 16.30", "2026-12-18 16:30 citata")]
    [InlineData("Festa il 18/12/2026 alle 4 del pomeriggio", "2026-12-18T16:00", "Festa il 18/12/2026 alle 4", "2026-12-18 16:00 citata")]
    [InlineData("Festa il 18/12/2026 alle 9 e mezza", "2026-12-18T09:30", "18/12/2026 alle 9 e mezza", "2026-12-18 09:30 citata")]
    [InlineData("Pranzo il 18/12/2026 a mezzogiorno", "2026-12-18T12:00", "Pranzo il 18/12/2026 a mezzogiorno", "2026-12-18 12:00 citata!")] // per SPEC 8.3 "a" accanto a una data la rende incerta
    [InlineData("Festa il 18/12/2026\nIngresso dalle 16:30", "2026-12-18T16:30", "Festa il 18/12/2026", "2026-12-18 16:30 citata!")] // l'ora sta altrove
    [InlineData("Festa il 18/12/2026", "2026-12-18T16:30", "Festa il 18/12/2026", "2026-12-18 citata!")] // l'ora non c'è
    [InlineData("Festa il 18/12/2026, sala 16", "2026-12-18T16:00", "Festa il 18/12/2026, sala 16", "2026-12-18 citata!")] // non è un'ora
    [InlineData("Festa il 14 gennaio", "2027-01-14", "Festa il 14 gennaio", "2027-01-14 citata!")] // senza anno
    [InlineData("Festa venerdì", "2026-12-25", "Festa venerdì", "2026-12-25 citata!")] // relativa
    [InlineData("Festa domani", "2026-12-24", "Festa domani", "2026-12-24 citata!")]
    [InlineData("Festa venerdì", "2027-01-01", "Festa venerdì", "2026-12-25 citata!")] // il modello ha contato male
    [InlineData("Festa il 18/12/2026", "2026-12-19", "Festa il 18/12/2026", "2026-12-18 citata!")]
    [InlineData("Festa il 18/12/2026", "2026-12-18", "Festa del 18/12/2026", "2026-12-18!")] // citazione inventata
    [InlineData("Oggetto: festa\nData 18/12/2026", "2026-12-18", "Oggetto: festa", "2026-12-18 citata!")] // la data sta altrove
    [InlineData("Festa tra due settimane", "2027-01-06", "Festa tra due settimane", "2027-01-06 citata!")]
    [InlineData("Festa fra 10 giorni", "2027-01-05", "Festa fra 10 giorni", "2027-01-02 citata!")] // il modello ha contato male
    [InlineData("Festa tra un giorno", "2026-12-24", "Festa tra un giorno", "2026-12-24 citata!")]
    [InlineData("Festa tra una settimana", "2026-12-30", "Festa tra una settimana", "2026-12-30 citata!")]
    [InlineData("Festa tra dodici mesi", "2027-12-23", "Festa tra dodici mesi", "2027-12-23 citata!")]
    [InlineData("Festa Tra un mese alle 16", "2027-01-23T16:00", "Festa Tra un mese alle 16", "2027-01-23 16:00 citata!")]
    [InlineData("Festa tra tredici giorni", "2027-01-05", "Festa tra tredici giorni", "")]
    [InlineData("Festa tra qualche settimana", "2027-01-06", "Festa tra qualche settimana", "")]
    [InlineData("Festa tra 2 o 3 settimane", "2027-01-06", "Festa tra 2 o 3 settimane", "")]
    [InlineData("Festa tra un mese e mezzo", "2027-01-23", "Festa tra un mese e mezzo", "")]
    [InlineData("Festa tra cinque giorni lavorativi", "2026-12-28", "Festa tra cinque giorni lavorativi", "")]
    [InlineData("Festa tra 5000 giorni", "2040-08-31", "Festa tra 5000 giorni", "")]
    [InlineData("Festa il 18/12/2026", "2027-05-05", "Gita", "")]
    [InlineData("Festa in primavera", "domani", "Festa in primavera", "")]
    public void Di_un_evento_entra_solo_una_data_ricavata_dal_testo(string testo, string inizio, string citazione, string atteso)
    {
        var esito = Valuta(r => r["eventi"] = new JsonArray(new JsonObject { ["titolo"] = "Festa", ["inizio"] = inizio, ["interaGiornata"] = !inizio.Contains('T'), ["citazione"] = citazione }), testo);
        Assert.Equal(atteso, string.Join('|', esito.Estratto.Eventi.Select(e => $"{e.Giorno:yyyy-MM-dd}{e.Ora: HH:mm}{(e.Citazione is null ? "" : " citata")}{(e.DataCerta ? "" : "!")}")));
        Assert.All(esito.Estratto.Eventi, e => Assert.True(e.Citazione is null || e.Citazione == citazione));
    }

    [Fact] // SPEC 8.3: ciò che si legge in una descrizione scritta dal modello non è mai certo
    public void La_data_di_un_evento_in_una_descrizione_va_controllata()
    {
        var risposta = Risposta();
        risposta["eventi"] = new JsonArray(new JsonObject { ["titolo"] = "Concerto", ["inizio"] = "2027-02-10T21:00", ["interaGiornata"] = false, ["citazione"] = "concerto il 10/02/2027 ore 21" });
        var esito = Valutazione.Valuta(
            RispostaCatalogo.Leggi(risposta.ToJsonString()), Richiesta(), new TestoCercabile("", new DateOnly(2026, 12, 23), "Locandina di un concerto il 10/02/2027 ore 21"), "P");
        Assert.Equal((new DateOnly(2027, 2, 10), new TimeOnly(21, 0), false), Assert.Single(esito.Estratto.Eventi) is var e ? (e.Giorno, e.Ora, e.DataCerta) : default);
    }

    [Fact] // F-PAG-01, F-PAG-02, F-PAG-06
    public void Il_pagamento_nasce_solo_con_un_importo_certo()
    {
        var proposta = Pagamento(Valuta(_ => { }))!;
        Assert.Equal(
            new NuovoPagamento(8430, "area-bollette", "Luce Inventata", "Luce", new DateOnly(2027, 1, 15), new DateOnly(2026, 11, 1), new DateOnly(2026, 11, 30), proposta.Dati.PersoneIds),
            proposta.Dati);
        Assert.Equal((true, false, null, "EUR", "Totale da pagare 84,30 euro … Scadenza 15 gennaio 2027"),
            (proposta.DataCerta, proposta.GiaPagato, proposta.DataDocumento, proposta.Valuta, proposta.Citazione));

        Assert.Null(Pagamento(Valuta(r => r["pagamento"]!["importoCentesimi"] = 8431)));
        Assert.Null(Pagamento(Valuta(r => r["pagamento"] = null)));

        // Una citazione che non si ritrova non si mostra; qui rende anche dubbio l'importo, che una persona corregge.
        var inventata = Valuta(r => r["pagamento"]!["citazione"] = "Totale 84,30 euro, chiama il numero 899");
        Assert.Null(Pagamento(inventata));
        var corretto = inventata.Applica(Contenuto()) with { DatiEstratti = new() { ImportoCentesimi = 8430, Valuta = "EUR" }, CampiCorretti = ["importoCentesimi", "scadenza"] };
        var dopo = Assert.Single(inventata.Estratto.Proposte(corretto).Pagamenti);
        Assert.Equal((8430, null, true, null), (dopo.Dati.ImportoCentesimi, dopo.Citazione, dopo.DataCerta, dopo.Dati.Scadenza));

        // La data di pagamento predefinita viene solo da una ricevuta.
        var saldata = Pagamento(Valuta(r => r["pagamento"]!["giaPagato"] = true))!;
        Assert.Equal((true, null), (saldata.GiaPagato, saldata.DataDocumento));
        var ricevuta = Pagamento(Valuta(r => r["tipoDocumento"] = "ricevuta"))!;
        Assert.Equal((true, new DateOnly(2026, 12, 10)), (ricevuta.GiaPagato, ricevuta.DataDocumento));
    }

    [Theory] // F-PAG-01, SPEC 8.3
    [InlineData("Totale 84,30 euro entro il 15 gennaio", "2027-01-15", "2027-01-15!")]
    [InlineData("Totale 84,30 euro entro giovedì", "2026-12-24", "2026-12-24!")]
    [InlineData("Totale 84,30 euro entro giovedì", "2026-12-31", "2026-12-24!")]
    [InlineData("Totale 84,30 euro entro fine mese", "2026-12-31", "-")]
    [InlineData("Totale 84,30 euro entro il 15/01/2027", "2027-01-15", "2027-01-15")]
    [InlineData("Totale 84,30 euro", null, "-")]
    public void Una_scadenza_incerta_si_propone_da_controllare(string testo, string? scadenza, string attesa)
    {
        var esito = Valuta(r => (r["pagamento"]!["scadenza"], r["pagamento"]!["citazione"], r["dataDocumento"]) = (scadenza, testo, null), testo);
        foreach (var categoria in new[] { Categoria.Documento, Categoria.Nota })
        {
            var proposta = Pagamento(esito, categoria)!;
            Assert.Equal(attesa, $"{proposta.Dati.Scadenza?.ToString("yyyy-MM-dd") ?? "-"}{(proposta.DataCerta ? "" : "!")}");
        }

        // Una persona ha detto che non c'è.
        var senza = Pagamento(esito, Categoria.Documento, "scadenza")!;
        Assert.Equal((null, true), (senza.Dati.Scadenza, senza.DataCerta));
    }

    [Theory] // F-CAL-03: conta il giorno, a Roma, in cui il contenuto è stato aggiunto
    [InlineData("2026-12-18T22:59:00Z", 1)] // la sera del 18
    [InlineData("2026-12-18T23:01:00Z", 0)] // il 19
    public void Un_evento_gia_passato_quando_arriva_il_contenuto_non_si_propone(string aggiunto, int proposti)
    {
        const string testo = "Festa il 18/12/2026\nTotale 84,30 euro entro il 01/12/2026";
        var esito = Valuta(
            r =>
            {
                r["eventi"] = new JsonArray(new JsonObject { ["titolo"] = "Festa", ["inizio"] = "2026-12-18", ["interaGiornata"] = true, ["citazione"] = "Festa il 18/12/2026" });
                (r["pagamento"]!["scadenza"], r["pagamento"]!["citazione"]) = ("2026-12-01", "Totale 84,30 euro entro il 01/12/2026");
            },
            testo);
        var proposte = esito.Estratto.Proposte(esito.Applica(Contenuto()) with { CreatoIl = DateTimeOffset.Parse(aggiunto) });
        Assert.Equal(proposti, proposte.Eventi.Count);

        // Un pagamento scaduto resta da pagare.
        Assert.Equal(new DateOnly(2026, 12, 1), Assert.Single(proposte.Pagamenti).Dati.Scadenza);
    }

    [Fact] // F-PAG-02: la scadenza del pagamento è già in calendario
    public void La_scadenza_ripetuta_tra_gli_eventi_non_si_propone_due_volte()
    {
        static JsonObject Evento(string citazione) => new() { ["titolo"] = "Pagare", ["inizio"] = "2027-01-15", ["interaGiornata"] = true, ["citazione"] = citazione };
        var esito = Valuta(r => r["eventi"] = new JsonArray(Evento("Scadenza 15 gennaio 2027")));
        Assert.Single(esito.Estratto.Eventi);
        Assert.Empty(esito.Estratto.Proposte(esito.Applica(Contenuto())).Eventi);

        // Senza il pagamento, è l'unico a ricordarla.
        Assert.Single(esito.Estratto.Proposte(Contenuto()).Eventi);

        // Un'altra cosa nello stesso giorno resta.
        var altra = Valuta(r => r["eventi"] = new JsonArray(Evento("Festa il 15/01/2027")), Testo + "\nFesta il 15/01/2027");
        Assert.Single(altra.Estratto.Proposte(altra.Applica(Contenuto())).Eventi);
    }

    [Fact] // SPEC 7.6
    public void Il_pagamento_ha_un_area_del_contenuto()
    {
        var esito = Valuta(_ => { });
        string Area(string[] aree, params string[] corretti) =>
            esito.Estratto.Proposte(esito.Applica(Contenuto()) with { AreeIds = aree, CampiCorretti = corretti }).Pagamenti.Single().Dati.AreaId;
        Assert.Equal("area-bollette", Area(["area-casa", "area-bollette"]));
        Assert.Equal("area-casa", Area(["area-casa"]));
        Assert.Equal("area-bollette", Area([]));
        Assert.Equal("area-altro", Area([], "areeIds"));
    }

    private static JsonNode Evento(int i) => new JsonObject { ["titolo"] = $"Evento {i}", ["inizio"] = "2027-01-15", ["interaGiornata"] = true, ["citazione"] = "x" };

    [Theory] // SPEC 8.3
    [InlineData(50, false)]
    [InlineData(51, true)]
    public void Oltre_cinquanta_eventi_si_tengono_i_primi(int quanti, bool incompleta)
    {
        var risposta = Risposta();
        risposta["eventi"] = new JsonArray([.. Enumerable.Range(0, quanti).Select(Evento)]);
        Assert.Equal(Enumerable.Range(0, 50).Select(i => $"Evento {i}"), RispostaCatalogo.Leggi(risposta.ToJsonString()).Eventi.Select(e => e.Titolo));
        var esito = Valuta(r => r["eventi"] = risposta["eventi"]!.DeepClone());
        Assert.Equal((incompleta, 8430, 0), (esito.Incompleta, esito.DatiEstratti.ImportoCentesimi, esito.Domande.Count));
    }

    [Fact] // SPEC 8.3: tagliare un elenco non deve far sparire un dubbio
    public void Un_elenco_tagliato_non_rende_certo_nulla()
    {
        var troppi = Enumerable.Range(0, 50).Select(i => $"altro{i}").Append("inesistente").ToArray();
        var persone = Valuta(r => r["personeIds"] = new JsonArray([.. troppi.Select(p => (JsonNode)p)]), richiesta: Richiesta(altri: 50));
        Assert.Equal((true, 0), (persone.Incompleta, persone.PersoneIds.Count));
        Assert.Contains(persone.Domande, d => d.Campo == "personeIds");
        var conAree = Richiesta() with { Aree = [new("area-bollette", "Bollette"), .. troppi[..50].Select(a => new AreaNota(a, a))] };
        var aree = Valuta(r => r["areeIds"] = new JsonArray([.. troppi.Select(p => (JsonNode)p)]), richiesta: conAree);
        Assert.True(aree.Incompleta);
        Assert.Contains(aree.Domande, d => d.Campo == "areeIds");

        var dubbi = Valuta(r => r["dubbi"] = new JsonArray([.. Enumerable.Range(0, 50).Select(_ => Dubbio("personeIds", Giulia)), Dubbio("importoCentesimi", "8430")]));
        Assert.True(dubbi.Incompleta);
        Assert.Null(dubbi.DatiEstratti.ImportoCentesimi);
        Assert.Contains(dubbi.Domande, d => d.Campo == "importoCentesimi");
        Assert.True(Valuta(r => r["dubbi"] = new JsonArray(Dubbio("importoCentesimi", [.. Enumerable.Range(0, 51).Select(i => $"{i}")]))).Incompleta);

        // Un modello che si ripete non ha perso niente.
        var ripetuta = Valuta(r => r["personeIds"] = new JsonArray([.. Enumerable.Repeat(Giulia, 60).Select(p => (JsonNode)p)]));
        Assert.Equal((false, Giulia), (ripetuta.Incompleta, Assert.Single(ripetuta.PersoneIds)));
    }

    [Fact]
    public void Gli_importi_e_le_date_delle_opzioni_si_possono_applicare()
    {
        // ModificaContenuto legge i valori delle opzioni con questi formati.
        var esito = Valuta(r => r["pagamento"]!["citazione"] = "?");
        foreach (var valore in esito.Domande.SelectMany(d => d.Opzioni).SelectMany(o => o.Valori))
        {
            Assert.Matches(@"^(\d+|\d{4}-\d{2}-\d{2})$", valore);
        }

        Assert.NotEmpty(JsonSerializer.Serialize(esito));
    }
}
