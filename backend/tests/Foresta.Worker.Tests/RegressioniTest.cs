using System.Text.Json.Nodes;
using Foresta.Application;
using Foresta.Domain;

namespace Foresta.Worker.Tests;

/// <summary>SPEC 8.3 su testi inventati in cui numeri, date e valute si leggono male. Un valore falso confermato è un difetto grave, una domanda no.</summary>
public class RegressioniTest
{
    private static Catalogazione Valuta(string testo, string citazione, long importo, string? scadenza, string? documento = null, Categoria categoria = Categoria.Documento, string? descritto = null)
    {
        var risposta = new JsonObject
        {
            ["titolo"] = "t",
            ["tipoDocumento"] = "bolletta",
            ["riassunto"] = "r",
            ["personeIds"] = new JsonArray(),
            ["areeIds"] = new JsonArray(),
            ["dataDocumento"] = documento,
            ["pagamento"] = new JsonObject
            {
                ["fornitore"] = "f",
                ["causale"] = "c",
                ["importoCentesimi"] = importo,
                ["scadenza"] = scadenza,
                ["periodoDa"] = null,
                ["periodoA"] = null,
                ["areaId"] = "area-casa",
                ["giaPagato"] = false,
                ["citazione"] = citazione,
            },
            ["eventi"] = new JsonArray(),
            ["dubbi"] = new JsonArray(),
        };
        var richiesta = new RichiestaCatalogo(
            categoria, "f.pdf", new DateTimeOffset(2026, 12, 23, 21, 10, 0, TimeSpan.Zero), [], [new("area-casa", "Casa")], [new PaginaTesto(1, testo)], false);
        return Valutazione.Valuta(RispostaCatalogo.Leggi(risposta.ToJsonString()), richiesta, new TestoCercabile(testo, Roma.Giorno(richiesta.DataRiferimento), descritto), "P");
    }

    private static string[] Proposte(Catalogazione esito, string campo) =>
        [.. esito.Domande.Where(d => d.Campo == campo).SelectMany(d => d.Opzioni).SelectMany(o => o.Valori)];

    /// <summary>Nome, testo, citazione, importo, scadenza e data proposti dal modello, e il valore giusto da proporre se il testo lo contiene.</summary>
    public static TheoryData<string, string, string, long, string?, string?, string?> Falsi => new()
    {
        { "a capo dopo il punto", "Totale 1.\n284,30 euro", "284,30 euro", 28430, null, null, "128430" },
        { "idem, citazione fedele", "Totale 1.\n284,30 euro", "Totale 1.\n284,30 euro", 28430, null, null, "128430" },
        { "a capo prima del punto", "Totale 1\n.284,30 euro", "284,30 euro", 28430, null, null, "128430" },
        { "a capo senza punto", "Totale 1\n284,30 euro", "284,30 euro", 28430, null, null, "128430" },
        { "a capo dopo la virgola", "Totale 84,\n30 euro", "30 euro", 3000, null, null, "8430" },
        { "a capo dopo la virgola 2", "Totale 1.284,\n30 euro", "Totale 1.284,\n30 euro", 3000, null, null, "128430" },
        { "migliaia tonde", "Totale 25.\n300 euro", "300 euro", 30000, null, null, "2530000" },
        { "dopo le cifre", "Totale € 12\n84,30", "84,30", 8430, null, null, "128430" },
        { "a capo prima virgola", "Totale € 84\n,30", "€ 84", 8400, null, null, "8430" },
        { "€ poi a capo", "Totale € 1.\n284,30", "€ 1.\n284,30", 28430, null, null, "128430" },
        { "€ poi a capo, 1", "Totale € 1.\n284,30", "€ 1.\n284,30", 100, null, null, "128430" },
        { "trattino a capo", "Totale 1-\n284,30 euro", "284,30 euro", 28430, null, null, "128430" },
        { "tab", "Totale 1.\t284,30 euro", "284,30 euro", 28430, null, null, "128430" },
        { "tab senza punto", "Totale 1\t284,30 euro", "284,30 euro", 28430, null, null, "128430" },
        { "due spazi", "Totale 1.  284,30 euro", "284,30 euro", 28430, null, null, "128430" },
        { "spazi attorno", "Totale 1 . 284,30 euro", "284,30 euro", 28430, null, null, "128430" },
        { "ocr 1", "Totale 1 84,30 euro", "84,30 euro", 8430, null, null, "18430" },
        { "ocr 2", "Totale 1.2 84,30 euro", "84,30 euro", 8430, null, null, "128430" },
        { "ocr 3", "Totale 1.28 4,30 euro", "4,30 euro", 430, null, null, "128430" },
        { "cifre distanziate", "Totale 1 2 3 euro", "3 euro", 300, null, null, "12300" },
        { "punto alto", "Totale 1·284,30 euro", "284,30 euro", 28430, null, null, "128430" },
        { "virgola bassa", "Totale 1‚284,30 euro", "284,30 euro", 28430, null, null, "128430" },
        { "sottolineato", "Totale 1_284,30 euro", "284,30 euro", 28430, null, null, "128430" },
        { "punto e virgola", "Totale 1;284,30 euro", "284,30 euro", 28430, null, null, "128430" },
        { "uguale", "Totale 1=284,30 euro", "284,30 euro", 28430, null, null, "128430" },
        { "giorno a capo", "Totale 84,30 euro. Scadenza 1\n5/01/2027", "84,30 euro … 5/01/2027", 8430, "2027-01-05", null, "2027-01-15" },
        { "anno a capo num", "Totale 84,30 euro. Scadenza 15/01/20\n27", "84,30 euro … 15/01/20", 8430, "2020-01-15", null, "2027-01-15" },
        { "anno a capo lett", "Totale 84,30 euro. Scadenza 15 gennaio\n2024", "84,30 euro … 15 gennaio", 8430, "2027-01-15", null, "2024-01-15" },
        { "anno a capo lett 2 cifre", "Totale 84,30 euro. Scadenza 15 gennaio\n24", "84,30 euro … 15 gennaio", 8430, "2027-01-15", null, "2024-01-15" },
        { "anno dopo parola", "Totale 84,30 euro. Scadenza 15 gennaio (2024)", "84,30 euro … 15 gennaio", 8430, "2027-01-15", null, "2024-01-15" },
        { "anno dopo parola 2", "Totale 84,30 euro. Scadenza 15 gennaio dell'anno 2024", "84,30 euro … 15 gennaio", 8430, "2027-01-15", null, "2024-01-15" },
        { "anno prima", "Totale 84,30 euro. Anno 2024: scadenza 15 gennaio", "84,30 euro … scadenza 15 gennaio", 8430, "2027-01-15", null, "2024-01-15" },
        { "documento 2024 in lettere", "Bolletta dicembre 2024 Totale 84,30 euro entro il 15 gennaio", "84,30 euro entro il 15 gennaio", 8430, "2027-01-15", "2024-12-01", "2025-01-15" },
        { "data doc omessa", "Emessa il 10/12/2024\nTotale 84,30 euro entro il 15 gennaio", "84,30 euro entro il 15 gennaio", 8430, "2027-01-15", null, "2025-01-15" },
        { "unita prima", "Consumo kWh 84,30", "Consumo kWh 84,30", 8430, null, null, null },
        { "unita prima mc", "Consumo mc: 84,30\nTotale 20,00 euro", "mc: 84,30", 8430, null, null, null },
        { "% prima", "Aliquota % 22,00\nTotale 20,00 euro", "% 22,00", 2200, null, null, null },
        { "% a capo", "Sconto 12,50\n%", "Sconto 12,50", 1250, null, null, null },
        { "Fr.", "Totale Fr. 84,30", "Totale Fr. 84,30", 8430, null, null, null },
        { "Rs", "Totale Rs 84,30", "Totale Rs 84,30", 8430, null, null, null },
        { "meno a capo", "Conguaglio -\n84,30 euro", "84,30 euro", 8430, null, null, "8430" },
        { "parentesi", "Conguaglio (84,30) euro", "(84,30) euro", 8430, null, null, "8430" },
        { "parentesi 2", "Conguaglio (84,30 euro)", "(84,30 euro)", 8430, null, null, "8430" },
        { "milioni", "Fatturato 84,30 milioni di euro", "84,30 milioni", 8430, null, null, null },
        { "mila", "Valore 25 mila euro", "25 mila euro", 2500, null, null, "2500000" },
        { "mila 2", "Valore 25,00 euro mila", "25,00 euro mila", 2500, null, null, "2500000" },
        { "€ mila", "Valore in € 25 mila", "€ 25 mila", 2500, null, null, "2500000" },
    };

    [Theory]
    [MemberData(nameof(Falsi))]
    public void Un_valore_non_scritto_nel_documento_non_si_conferma(
        string nome, string testo, string citazione, long importo, string? scadenza, string? documento, string? giusto)
    {
        var esito = Valuta(testo, citazione, importo, scadenza, documento);
        var campo = scadenza is null ? "importoCentesimi" : "scadenza";
        Assert.True(scadenza is null ? esito.DatiEstratti.ImportoCentesimi is null : esito.DatiEstratti.Scadenza is null, nome);
        Assert.Contains(esito.Domande, d => d.Campo == campo);
        if (giusto is not null)
        {
            Assert.Contains(giusto, Proposte(esito, campo));
        }
    }

    /// <summary>Testo, che è anche la citazione, e importo letto dal modello.</summary>
    public static TheoryData<string, long> ImportiAmbigui => new()
    {
        { "Totale € 84\u00b3\u2070", 843000 },
        { "Prezzo 24\u2079\u2070 €", 249000 },
        { "Prezzo € 84\u00bd", 8400 },
        { "Prezzo €84\u00b9", 84100 },
        { "Bonus sociale - € 20,00", 2000 },
        { "Totale a credito - € 84,30", 8430 },
        { "Rimborso - €84,30", 8430 },
        { "Totale \u2212 € 84,30", 8430 },
        { "Totale \u2013 € 84,30", 8430 },
        { "Quota di 12 euro e cinquanta", 1200 },
        { "Quota di 12 euro e cinquanta centesimi", 1200 },
        { "Quota di 12 euro cinquanta", 1200 },
        { "Quota: 12 €, cinquanta centesimi", 1200 },
        { "Prezzo 1.799 euro al litro", 179900 },
        { "Totale € 84,30 a credito", 8430 },
        { "Totale l 284,30 €", 28430 },
        { "Totale duemila 284,30 €", 28430 },
        { "Totale centomila\n84 euro", 8400 },
        { "importi in migliaia di euro\nTotale € 84,30", 8430 },
        { "Totale € 84,30\nx 12 rate", 8430 },
        { "Totale € 25\n000", 2500 },
        { "Totale € 25\n.000", 2500 },
        { "Totale 84,30 € cent", 8430 },
        { "84,30\neuro\nmila", 8430 },
        { "€ 25 (mila)", 2500 },
        { "€ 25 M", 2500 },
        { "€ 25, milioni", 2500 },
        { "€ 25. 000", 2500 },
        { "€ 25 : 30", 2500 },
        { "€ 84 | 30", 8400 },
        { "| € 84 | , | 30 |", 8400 },
        { "€ 1.284 | 30", 128400 },
        { "Totale € 84 30", 8400 },
        { "- (€ 84,30)", 8430 },
        { "meno di 84,30 €", 8430 },
        { "Totale -\n€ 84,30", 8430 },
        { "Totale - \t€ 84,30", 8430 },
        { "€ 84,30 DR", 8430 },
        { "84,30 euro in meno", 8430 },
        { "+/- € 84,30", 8430 },
        { "€ 84,30 * 3", 8430 },
        { "3 x 84,30 €", 8430 },
        { "3x 84,30 €", 8430 },
        { "€ 84,30 - scadenza", 8430 },
        { "€ 84,30 - sconto", 8430 },
        { "€ 84,30 -\nscadenza", 8430 },
        { "€ 2,\nPagina 2\n51", 200 },
        { "€ 2,\nentro", 200 },
        { "Quota 25 euro e il resto\ncinquanta centesimi", 2500 },
        { "Quota 12 euro\ne cinquanta", 1200 },
        { "Quota 12 euro (cinquanta)", 1200 },
        { "€ 84,30\na credito", 8430 },
        { "Totale a Suo credito € 84,30", 8430 },
        { "Totale € 84,30\nImporto a\ntuo credito", 8430 },
        { "Saldo a vostro credito\n84,30 euro", 8430 },
        { "Importo a credito: 84,30 €", 8430 },
        { "Importo che ti rimborseremo € 84,30", 8430 },
        { "RIMBORSO\nTotale € 84,30", 8430 },
        { "Nota di credito\nTotale € 84,30", 8430 },
        { "(migliaia di euro)\nTotale € 84,30", 8430 },
        { "Quota € 25\ne cinquanta", 2500 },
        { "€ 25\nottantamila", 2500 },
        { "Totale € cento 84,30", 8430 },
        { "Sconto del 10 € 84,30", 8430 },
        { "84,30 € l'uno", 8430 },
    };

    [Theory]
    [MemberData(nameof(ImportiAmbigui))]
    public void Un_importo_ambiguo_non_si_conferma(string testo, long importo)
    {
        var esito = Valuta(testo, testo, importo, null);
        Assert.Null(esito.DatiEstratti.ImportoCentesimi);
        Assert.Contains(esito.Domande, d => d.Campo == "importoCentesimi");
    }

    [Theory] // F-PAG-01: parole simili che non parlano di soldi da ricevere
    [InlineData("Carta di credito\nTotale € 84,30")]
    [InlineData("Credito residuo 5,00 €\nTotale € 84,30")]
    [InlineData("Totale € 84,30\nAddebito su carta di credito")]
    public void Un_credito_che_non_c_entra_non_fa_domande(string testo)
    {
        var esito = Valuta(testo, "Totale € 84,30", 8430, null);
        Assert.Empty(esito.Domande);
        Assert.Equal(8430, esito.DatiEstratti.ImportoCentesimi);
    }

    [Theory] // SPEC 8.2, 8.3: ciò che un modello dice di vedere si propone, ma non è mai certo
    [InlineData("", "Totale da pagare 84,30 euro, Scadenza 15 gennaio 2027", false)]
    [InlineData("Saldo 84,30", "Totale da pagare 84,30 euro, Scadenza 15 gennaio 2027", false)]
    [InlineData("Totale da pagare 84,30", "euro, Scadenza 15 gennaio 2027", false)]
    [InlineData("Totale da pagare 84,30 euro, Scadenza 15 gennaio 2027", "Un foglio con scritto 84,30 euro", true)]
    [InlineData("Totale da pagare 84,30 euro, Scadenza 15 gennaio 2027", "Una nota di credito", false)]
    [InlineData("Totale da pagare 84,30 euro, Scadenza 15 gennaio 2027\nImporto a", "Suo credito", false)]
    public void Una_descrizione_non_rende_certo_nulla(string letto, string descritto, bool certo)
    {
        var esito = Valuta(letto, "Totale da pagare 84,30 euro, Scadenza 15 gennaio 2027", 8430, "2027-01-15", "2027-01-15", descritto: descritto);
        Assert.Equal(certo ? 8430 : null, esito.DatiEstratti.ImportoCentesimi);
        Assert.Equal(certo, !esito.Domande.Any(d => d.Campo == "importoCentesimi"));
        if (!letto.StartsWith("Totale", StringComparison.Ordinal))
        {
            Assert.Null(esito.DatiEstratti.Scadenza);
            Assert.Null(esito.DataDocumento);
            Assert.Contains("8430", Proposte(esito, "importoCentesimi"));
            Assert.Contains("2027-01-15", Proposte(esito, "scadenza"));
        }
    }

    [Theory] // SPEC 8.3, F-CAL-03: un importo o una data non dicono a che ora è
    [InlineData("Gita, costo 16.30 euro", "16:30", false)]
    [InlineData("Gita, costo 16.30€", "16:30", false)]
    [InlineData("Gita, costo € 16.30", "16:30", false)]
    [InlineData("Gita, costo euro 16.30", "16:30", false)]
    [InlineData("Avviso del 15.01.2027", "15:01", false)]
    [InlineData("Avviso 15.01.27", "15:01", false)]
    [InlineData("Gita il 15.01", "15:01", false)]
    [InlineData("Gita il 15.01.2027 alle 16.30", "16:30", true)]
    [InlineData("Gita alle 16.30.", "16:30", true)]
    [InlineData("Gita 16.30, costo 5 euro", "16:30", true)]
    [InlineData("Riunione 9.00-10.30", "10:30", true)]
    [InlineData("Riunione dalle 9.00 alle 10.30", "09:00", true)]
    [InlineData("Gita 16:30 € 5,00", "16:30", true)]
    public void Un_importo_o_una_data_non_sono_un_ora(string testo, string ora, bool scritta)
    {
        var cercabile = new TestoCercabile(testo, new DateOnly(2026, 12, 24));
        var cercata = TimeOnly.ParseExact(ora, "HH:mm", System.Globalization.CultureInfo.InvariantCulture);
        Assert.Equal((scritta, scritta), (cercabile.ContieneOra(cercata, null), cercabile.ContieneOra(cercata, testo)));
    }

    /// <summary>F-PAG-01: soldi da ricevere, anche accanto a una frase di rito.</summary>
    public static TheoryData<string> CreditiVeri =>
    [
        "Nota di accredito n. 5\nTotale € 84,30",
        "Storno fattura 12\nTotale € 84,30",
        "Totale € 84,30\nFattura stornata",
        "Le verranno restituiti\nTotale € 84,30",
        "Totale € 84,30\nIl deposito sarà restituito",
        "Totale € 84,30\nL'importo Le verrà interamente restituito",
        "Totale € 84,30\nTi restituiremo questa somma",
        "Totale € 84,30\nImporto a\ntuo credito",
        "Totale bolletta € 84,30\nLa bolletta è a credito: non deve pagare nulla",
        "Totale € 84,30\nNota di credito, eventuale rimborso su richiesta",
        "Nota di credito a storno di eventuali importi a credito\nTotale € 84,30",
        "Eventuale nota di credito\nTotale € 84,30",
        "Totale € 84,30\nEventuali rimborsi seguono altre regole. Questo importo è a Suo credito",
        "Totale € 84,30\nIn caso di rimborso ritardato chiami il numero verde: il rimborso è già disposto",
        "Totale € 84,30\nNon è necessario chiedere il rimborso: lo riceverà a credito",
        "Totale € 84,30\nNon deve chiedere il rimborso, sarà rimborsato in automatico",
        "Totale € 84,30\nPer eventuali dubbi sul rimborso chiami il numero verde",
        "Totale € 84,30\nIn caso di domande sul Suo rimborso scriva a prova@example.com",
        "Totale € 84,30\nNon è un importo da pagare ma un rimborso",
        "Totale € 84,30\nNon risultano fatture insolute\nSaldo a credito",
        "Non risultano altri importi\nTotale a credito\nTotale € 84,30",
        "Totale € 84,30\nIl rimborso non è ancora stato accreditato",
        "Rimborso del deposito cauzionale\nTotale € 84,30",
        "Totale € 84,30\nRestituzione deposito: importo a Suo credito",
        "Totale € 84,30\nLe rimborseremo il deposito",
        "Rimborso spese mediche\nTotale € 84,30",
        "Rimborso spese\nNota spese di dicembre\nTotale € 84,30",
        "Totale € 84,30\nIl deposito sarà rimborsato con questo importo",
        "Totale € 84,30\nRate scadute: non risultano\nRimborso",
        "Totale € 84,30\nRimborso delle spese sanitarie sostenute",
        "Totale € 84,30\nPuò chiedere il rimborso di € 84,30 allo sportello",
        "Eventuale rimborso: € 84,30\nTotale € 84,30",
        "Totale € 84,30\nLa Sua richiesta di rimborso è stata accolta",
        "Totale € 84,30\nPer il rimborso non deve fare nulla",
        "Totale € 84,30\nSomma rimborsata sul conto",
        "Conguaglio a vostro credito\nTotale € 84,30",
        "Totale € 84,30\nSaldo a credito del cliente",
        "Accredito per rimborsi\nTotale € 84,30",
        "Totale € 84,30\nL'importo a credito non è stato ancora rimborsato",
        "Totale € 84,30\nSe non si presenta in banca il rimborso arriverà per posta",
        "Rimborso spese bancarie\nImporto accreditato € 84,30",
        "Oggetto: rimborso spese di istruttoria non dovute\nImporto € 84,30",
        "Rimborso spese di spedizione per reso\nTotale € 84,30",
        "Bolletta di chiusura\nIl deposito cauzionale verrà rimborsato entro 30 giorni\nImporto € 84,30",
        "Il rimborso del deposito cauzionale avverrà il 10/01/2027\nImporto € 84,30",
        "Può richiedere il rimborso presso ogni ufficio postale\nImporto € 84,30",
        "Per chiedere il rimborso presenti questo avviso allo sportello\nImporto € 84,30",
        "Totale € 84,30\nMorosità: nessuna eventuale\nRimborso",
        "Accredito per resi e rimborsi\nImporto € 84,30",
        "Per informazioni sui rimborsi già disposti chiami il numero verde\nImporto € 84,30",
        "In caso di recesso il rimborso avviene entro 14 giorni\nImporto accreditato € 84,30",
        "Importo € 84,30\nSe non risulta alcun rimborso entro il 10/01/2027 ci scriva",
        "Importo € 84,30\nQualora entro trenta giorni non risultino accrediti e non risulta alcun rimborso ci chiami",
        "Importo € 84,30\nNon è previsto alcun rimborso oltre a questo",
        "Importo € 84,30\nNon sono previsti rimborsi ulteriori",
        "Nessun rimborso è stato ancora incassato\nImporto € 84,30",
        "Non sono previsti rimborsi in contanti: riceverà un bonifico\nImporto € 84,30",
        "Non si effettuano rimborsi allo sportello, la somma arriva sul conto\nImporto € 84,30",
        "Eventuali rimborsi\nConguaglio 2026\nImporto € 84,30",
        "Eventuali importi a credito: vedi totale\nImporto € 84,30",
        "Eventuali somme a credito sono incluse in questo accredito\nImporto € 84,30",
        "Non risultano somme a credito\nda versare\nImporto € 84,30",
    ];

    [Theory]
    [MemberData(nameof(CreditiVeri))]
    public void Un_credito_vero_si_chiede_anche_accanto_a_una_frase_di_rito(string testo)
    {
        var esito = Valuta(testo, "€ 84,30", 8430, null);
        Assert.Null(esito.DatiEstratti.ImportoCentesimi);
        Assert.Contains(esito.Domande, d => d.Campo == "importoCentesimi");
    }

    /// <summary>Testo dopo l'importo e scadenza letta dal modello.</summary>
    public static TheoryData<string, string> ScadenzeAmbigue => new()
    {
        { "entro il 15 dicembre", "2027-12-15" },
        { "entro il 15 dicembre", "2026-12-15" },
        { "entro mercoledì 15 gennaio", "2027-01-15" },
        { "entro venerdì 15 gennaio", "2027-01-15" },
        { "Milano, 10 dicembre\nentro domani", "2026-12-24" },
        { "10/12 08:15 Ada: entro domani", "2026-12-24" },
        { "Ieri 08:15 Ada: entro domani", "2026-12-24" },
        { "Lunedì 14 dicembre\nentro giovedì", "2026-12-24" },
        { "dicembre\nentro domani", "2026-12-24" },
        { "entro dopo domani", "2026-12-24" },
        { "entro giovedì a otto", "2026-12-24" },
        { "Periodo 11/24, entro il 15 gennaio", "2027-01-15" },
        { "Bolletta 12/24 entro il 15 gennaio", "2027-01-15" },
        { "A.S. 24/25\nentro il 15 gennaio", "2027-01-15" },
        { "Anno scolastico 2024-25\nentro il 15 gennaio", "2027-01-15" },
        { "nov. 24\nentro il 15 gennaio", "2027-01-15" },
        { "nov. 2024\nentro il 15 gennaio", "2027-01-15" },
        { "dicembre-24\nentro il 15 gennaio", "2027-01-15" },
        { "entro il 24 dicembre (dell'anno prossimo)", "2026-12-24" },
        { "entro il 24 dicembre, anno prossimo", "2026-12-24" },
        { "entro il 24 dicembre\ndell'anno prossimo", "2026-12-24" },
        { "entro lunedì\nprossimo", "2026-12-28" },
        { "entro lunedì, 11 gennaio", "2026-12-28" },
        { "entro lunedì (11 gennaio)", "2026-12-28" },
        { "Lunedì 11 gennaio riunione, quota entro lunedì", "2026-12-28" },
        { "scad 27-01-15", "2015-01-27" },
        { "scadenza 15/01/2027-31/01/2027", "2027-01-15" },
        { "entro il 15 gennaio 2027 o 2028", "2027-01-15" },
        { "scadenza 15/01/2\n027", "2027-01-15" },
        { "il primo o 5 gennaio 2027", "2027-01-05" },
        { "entro il 15 gennaio duemilaventiquattro", "2027-01-15" },
        { "entro il 15 gennaio\nduemilaventiquattro", "2027-01-15" },
        { "Fattura 241/24 entro il 15 gennaio", "2027-01-15" },
        { "Fattura del 3/11/24 entro il 15 gennaio", "2027-01-15" },
        { "scadenza lunedì 15/01/2027", "2027-01-15" },
        { "scadenza 15 gennaio 2027 (gio)", "2027-01-15" },
        { "Lunedì 14 dicembre\nentro giovedì", "2026-12-17" },
        { "Milano, 10 dicembre\nentro domani", "2026-12-11" },
        { "entro dopo domani", "2026-12-25" },
        { "Periodo 11/24, entro il 15 gennaio", "2025-01-15" },
        { "entro mercoledì 15 gennaio", "2025-01-15" },
        { "entro giovedì ventuno gennaio", "2027-01-21" },
        { "scadenza il quindici gennaio 2027", "2027-01-15" },
        { "Scadenza martedì 15/01/2027", "2027-01-15" },
        { "Scadenza 15/01/2027 (martedì)", "2027-01-15" },
        { "Scadenza 32 15/01/2027", "2027-01-15" },
        { "Scadenza 1 15/01/2027", "2027-01-15" },
        { "Scadenza 15/01/27/B", "2027-01-15" },
    };

    [Theory]
    [MemberData(nameof(ScadenzeAmbigue))]
    public void Una_scadenza_ambigua_non_si_conferma(string testo, string scadenza)
    {
        var esito = Valuta($"Quota € 84,30\n{testo}", $"€ 84,30 … {testo}", 8430, scadenza);
        Assert.Null(esito.DatiEstratti.Scadenza);
        var domanda = Assert.Single(esito.Domande, d => d.Campo == "scadenza");
        Assert.Equal("Qual è la scadenza?", domanda.Domanda);
        Assert.True(string.CompareOrdinal(scadenza, "2025-12-23") < 0 || Proposte(esito, "scadenza")[0] == scadenza);
    }

    /// <summary>Note e scadenza letta dal modello, giusta o sbagliata: una data dedotta si scarta comunque.</summary>
    public static TheoryData<string, string> Note => new()
    {
        { "Cena giovedì grasso", "2026-12-24" },
        { "Pranzo venerdì santo", "2026-12-25" },
        { "Recita domenica delle Palme", "2026-12-27" },
        { "Festa martedì grasso", "2026-12-29" },
        { "Quota entro giovedì ventuno", "2026-12-24" },
        { "Quota entro giovedì ventuno gennaio", "2026-12-24" },
        { "Primo giovedì di scuola", "2026-12-24" },
        { "Riunione il secondo giovedì di gennaio", "2026-12-24" },
        { "Quota entro giovedì", "2026-12-24" },
        { "Quota entro domani", "2026-12-24" },
        { "Entro dopo domani", "2026-12-24" },
        { "Entro giovedì a otto", "2026-12-24" },
        { "Entro giovedì prossimo", "2026-12-24" },
        { "Ieri Ada: entro domani", "2026-12-24" },
        { "Entro il 15 gennaio", "2027-01-15" },
        { "Entro mercoledì 15 gennaio", "2027-01-15" },
        { "Entro il 15 dicembre", "2027-12-15" },
        { "Entro il 15 gennaio duemilaventiquattro", "2027-01-15" },
        { "Entro il 15 gennaio del 24", "2027-01-15" },
        { "Entro il 15 gennaio 24", "2027-01-15" },
        { "[10/12/2026, 08:15] Ada: entro domani", "2026-12-11" },
        { "[10/12/2026, 08:15] Ada: entro domani", "2026-12-24" },
        { "10/12 08:15 Ada: entro domani", "2026-12-24" },
        { "[08:15, 10/12/2026] Ada: entro domani", "2026-12-24" },
        { "12/10/26, 8:15 AM - Ada: entro domani", "2026-10-13" },
        { "Il 10 Ada scrive: entro domani", "2026-12-24" },
        { "Giovedì sera cena, conferma entro domani", "2026-12-24" },
        { "Lun 14: quota entro giovedì", "2026-12-24" },
        { "lun. quota entro giovedì", "2026-12-24" },
        { "Entro domani, anzi sabato", "2026-12-24" },
        { "Da pagare entro fine gennaio, promemoria domani", "2026-12-24" },
        { "Se oggi è martedì", "2026-12-29" },
        { "Entro la mezzanotte di oggi", "2026-12-23" },
        { "Sabato e domenica chiuso", "2026-12-26" },
        { "Riunione avvenuta giovedì", "2026-12-24" },
        { "Giovedì era chiuso: quota", "2026-12-24" },
        { "Giovedì ho pagato", "2026-12-24" },
    };

    [Theory]
    [MemberData(nameof(Note))]
    public void Una_data_dedotta_in_una_nota_si_scarta(string testo, string scadenza) =>
        Assert.Null(Valuta($"{testo}, 25 euro", $"{testo}, 25 euro", 2500, scadenza, null, Categoria.Nota).DatiEstratti.Scadenza);

    [Theory] // Limiti noti: il valore è scritto così, ma è il senso della frase a essere un altro
    [InlineData("Hai speso 84,30 euro\nin meno", 8430, null)]
    [InlineData("valori in €/1000\nTotale € 84,30", 8430, null)]
    [InlineData("Totale € 84,30 per il 50%", 8430, null)]
    [InlineData("€ 1.284\nal litro", 128400, null)]
    [InlineData("Quota € 84,30\nnato il 15/01/2027", 8430, "2027-01-15")]
    [InlineData("Quota € 84,30\nart. 15.01.27", 8430, "2027-01-15")]
    public void Il_senso_della_frase_non_si_controlla(string testo, long importo, string? scadenza)
    {
        var esito = Valuta(testo, testo, importo, scadenza);
        Assert.Empty(esito.Domande);
        Assert.Equal((importo, scadenza), (esito.DatiEstratti.ImportoCentesimi, esito.DatiEstratti.Scadenza?.ToString("yyyy-MM-dd")));
    }

    /// <summary>Una data senza anno o relativa non si conferma mai, anche quando il modello la conta bene. In un file si chiede, e la prima proposta è la sua.</summary>
    [Theory]
    [InlineData(Categoria.Documento)]
    [InlineData(Categoria.Nota)]
    public void Nessuna_data_senza_anno_o_relativa_si_conferma(Categoria categoria)
    {
        string[] date = ["il 15 gennaio", "il 15 gen", "il 15/01", "il 15/1", "il 1° marzo", "il 24 dicembre", "il 24/12", "oggi", "stasera", "domani", "dopodomani", "giovedì", "venerdì", "venerdì 15 gennaio"];
        string[] contorni = ["{0}", "Scadenza 2026/2027\n{0}", "Emessa il 10/12/2026\n{0}", "[23/12/2026, 08:15] Ada: {0}", "{0}\nDicembre 2026", "Anno 2027\n{0}", "Giovedì 24 dicembre 2026\n{0}"];
        var riferimento = new DateOnly(2026, 12, 23);
        foreach (var testo in from d in date from c in contorni select string.Format(null, c, $"€ 84,30 entro {d}"))
        {
            for (var giorno = -365; giorno <= 440; giorno++)
            {
                var data = $"{riferimento.AddDays(giorno):yyyy-MM-dd}";

                // Le date scritte intere sono altre, e la citazione non le comprende.
                var esito = Valuta(testo, testo[testo.IndexOf("€ 84,30", StringComparison.Ordinal)..].Split('\n')[0], 8430, data, null, categoria);
                Assert.True(esito.DatiEstratti.Scadenza is null, $"{data} in «{testo}»");
                Assert.True(Proposte(esito, "scadenza")[0] == data, $"{data} non è la prima in «{testo}»");
            }
        }
    }

    /// <summary>Nome, testo, citazione, importo giusto (la scadenza è sempre il 15 gennaio 2027), e se passa senza domande.</summary>
    public static TheoryData<string, string, string, long, bool> Veri => new()
    {
        { "semplice", "Totale da pagare € 84,30\nScadenza 15/01/2027", "Totale da pagare € 84,30 … Scadenza 15/01/2027", 8430, true },
        { "riga unica", "TOTALE DA PAGARE 84,30 SCADENZA 15/01/2027", "TOTALE DA PAGARE 84,30 SCADENZA 15/01/2027", 8430, false },
        { "riga unica 2", "Totale bolletta 84,30 Data scadenza 15/01/2027", "Totale bolletta 84,30 Data scadenza 15/01/2027", 8430, false },
        { "riga unica 3", "Importo 84,30 Causale energia Scadenza 15/01/2027", "Importo 84,30 … Scadenza 15/01/2027", 8430, false },
        { "trattino", "Bolletta luce - € 84,30 - scadenza 15/01/2027", "€ 84,30 - scadenza 15/01/2027", 8430, false },
        { "trattino lungo", "Totale da pagare – 84,30 € entro il 15/01/2027", "84,30 € entro il 15/01/2027", 8430, false },
        { "due punti trattino", "Importo: - 84,30 €\nScadenza: 15/01/2027", "84,30 € … 15/01/2027", 8430, false },
        { "puntini", "Totale ........ 84,30\nScadenza ....... 15/01/2027", "Totale ........ 84,30 … Scadenza ....... 15/01/2027", 8430, false },
        { "puntini attaccati", "Totale.......84,30 €\nScadenza.......15/01/2027", "84,30 € … 15/01/2027", 8430, true },
        { "puntini attaccati €", "Totale.......€ 84,30\nScadenza.......15/01/2027", "Totale.......€ 84,30 … Scadenza.......15/01/2027", 8430, true },
        { "tab", "Imponibile\tIVA\tTotale\n69,10\t15,20\t84,30\nScadenza\t15/01/2027", "69,10\t15,20\t84,30 … 15/01/2027", 8430, false },
        { "spazi", "Imponibile IVA Totale\n69,10 15,20 84,30\nScadenza 15/01/2027", "69,10 15,20 84,30 … 15/01/2027", 8430, false },
        { "€ in riga", "€ 69,10 € 15,20 € 84,30\nScadenza 15/01/2027", "€ 84,30 … 15/01/2027", 8430, true },
        { "iva 22 poi totale", "Imponibile IVA% Totale\n100,00 22 122,00 €\nScadenza 15/01/2027", "122,00 € … 15/01/2027", 12200, false },
        { "quantita", "Descrizione Q.tà Importo\nCanone 1 122,00 €\nTotale 122,00 €\nScadenza 15/01/2027", "Totale 122,00 € … 15/01/2027", 12200, true },
        { "ripetuto", "Totale 84,30 €\nDa pagare entro il 15/01/2027\nBollettino\nEuro 84,30 scadenza 15/01/2027\nTotale 84,30 €", "Totale 84,30 € … entro il 15/01/2027", 8430, true },
        { "bonus", "Bonus sociale -20,00 €\nTotale da pagare 84,30 €\nScadenza 15/01/2027", "Totale da pagare 84,30 € … Scadenza 15/01/2027", 8430, true },
        { "eur", "IMPORTO EUR 84,30\nSCADENZA 15.01.2027", "IMPORTO EUR 84,30 … SCADENZA 15.01.2027", 8430, true },
        { "sconto", "Sconto 10% -9,37\nTotale 84,30\nScadenza 15/01/2027", "Totale 84,30 … Scadenza 15/01/2027", 8430, false },
        { "consumo", "Consumo 84,30 kWh prezzo 0,25 €/kWh\nTotale € 84,30\nScadenza 15 gennaio 2027", "Totale € 84,30 … Scadenza 15 gennaio 2027", 8430, true },
        { "migliaia", "Totale fattura € 1.284,30\nScadenza: 15 Gennaio 2027", "Totale fattura € 1.284,30 … Scadenza: 15 Gennaio 2027", 128430, true },
        { "asterischi", "Totale ***84,30*** €\nScad. 15/01/27", "***84,30*** … Scad. 15/01/27", 8430, false },
        { "bollettino", "sul C/C n. 12345678 di Euro 84,30\nTD 896 importo in lettere ottantaquattro/30\nscadenza 15/01/2027", "di Euro 84,30 … scadenza 15/01/2027", 8430, true },
        { "pagopa", "AVVISO DI PAGAMENTO\nEURO 84,30 entro il 15/01/2027\nCodice avviso 3010 0000 1234 5678 90", "EURO 84,30 entro il 15/01/2027", 8430, true },
        { "simbolo a capo", "Totale\n84,30\n€\nScadenza\n15/01/2027", "Totale\n84,30\n€ … Scadenza\n15/01/2027", 8430, true },
        { "elenco", "1. 84,30 €\nScadenza 15/01/2027", "84,30 € … 15/01/2027", 8430, false },
        { "voci", "Pagare 84,30 € 15/01/2027", "84,30 € 15/01/2027", 8430, true },
        { "dal al", "Totale 84,30 € scad. ven 15 gen 2027", "84,30 € scad. ven 15 gen 2027", 8430, true },
        { "dollari altrove", "Totale 84,30\nScadenza 15/01/2027\nAccettiamo anche USD", "Totale 84,30 … 15/01/2027", 8430, false },
        { "lira altrove", "Totale 84,30\nScadenza 15/01/2027\nVia Lira 3, tel 02", "Totale 84,30 … 15/01/2027", 8430, false },
        { "franco", "Gentile Franco Inventato\nTotale 84,30\nScadenza 15/01/2027", "Totale 84,30 … 15/01/2027", 8430, false },
        { "comma", "Totale 84,30 (IVA inclusa)\nScadenza 15/01/2027", "Totale 84,30 (IVA inclusa) … 15/01/2027", 8430, false },
        { "comprensivo", "Totale 84,30 comprensivo di IVA\nScadenza 15/01/2027", "Totale 84,30 comprensivo di IVA … 15/01/2027", 8430, false },
        { "intero", "Quota 25 euro\nentro venerdì 15 gennaio", "Quota 25 euro\nentro venerdì 15 gennaio", 2500, false },
        { "virgola trattini", "Totale € 84,--\nScadenza 15/01/2027", "Totale € 84,-- … 15/01/2027", 8400, false },
        { "citazione corta ambigua", "Rata 84,30 € 15/01/2027\nRata 84,30 € 15/02/2027", "84,30 € … 15/01/2027", 8430, true },
    };

    [Theory]
    [MemberData(nameof(Veri))]
    public void Un_valore_giusto_si_conferma_o_si_propone(string nome, string testo, string citazione, long importo, bool certo)
    {
        var esito = Valuta(testo, citazione, importo, "2027-01-15");
        Assert.True(certo == (esito.Domande.Count == 0), $"{nome}: {string.Join(' ', esito.Domande.Select(d => d.Domanda))}");
        Assert.True(esito.DatiEstratti.ImportoCentesimi == importo || Proposte(esito, "importoCentesimi").Contains($"{importo}"), nome);
        Assert.True(esito.DatiEstratti.Scadenza == new DateOnly(2027, 1, 15) || Proposte(esito, "scadenza").Contains("2027-01-15"), nome);
    }
}
