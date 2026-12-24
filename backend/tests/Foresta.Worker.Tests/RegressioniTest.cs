using System.Text.Json.Nodes;
using Foresta.Application;
using Foresta.Domain;

namespace Foresta.Worker.Tests;

/// <summary>SPEC 8.3 su testi inventati in cui numeri, date e valute si leggono male. Un valore falso confermato è un difetto grave, una domanda no.</summary>
public class RegressioniTest
{
    private static Catalogazione Valuta(string testo, string citazione, long importo, string? scadenza, string? documento = null)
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
            Categoria.Documento, "f.pdf", new DateTimeOffset(2026, 12, 23, 21, 10, 0, TimeSpan.Zero), [], [new("area-casa", "Casa")], [new PaginaTesto(1, testo)], false);
        return Valutazione.Valuta(RispostaCatalogo.Leggi(risposta.ToJsonString()), richiesta, new TestoCercabile(testo, Roma.Giorno(richiesta.DataRiferimento)), "P");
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
        { "intero", "Quota 25 euro\nentro venerdì 15 gennaio", "Quota 25 euro\nentro venerdì 15 gennaio", 2500, true },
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
