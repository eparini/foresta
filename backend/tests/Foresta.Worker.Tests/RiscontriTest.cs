using System.Globalization;
using Foresta.Application;

namespace Foresta.Worker.Tests;

/// <summary>SPEC 8.3: importi, date e citazioni si cercano nel testo.</summary>
public class RiscontriTest
{
    [Theory]
    [InlineData("Totale 84,30 euro", "8430")]
    [InlineData("Totale € 1.234,56", "123456")]
    [InlineData("€1.234", "123400")]
    [InlineData("84.30 €", "8430")]
    [InlineData("1,234.56 EUR", "123456")]
    [InlineData("0,00 €", "0")]
    [InlineData("quota di 25 euro a testa", "2500")]
    [InlineData("acconto 10,00 saldo 20,50", "1000 2050")]
    [InlineData("entro il 15/01/2027", "")]
    [InlineData("entro il 15.01.2027 o 15-01-27", "")]
    [InlineData("consumo 120 kWh, iva 22%", "")]
    [InlineData("84,30 $ oppure usd 12,00", "")]
    [InlineData("codice 1234567890123", "")]
    [InlineData("a4,30 b", "")]
    [InlineData("99999999999999999999,00 euro", "")]
    public void Importi(string testo, string attesi) =>
        Assert.Equal(attesi, string.Join(' ', Riscontri.Importi(Riscontri.Normalizza(testo)).Order()));

    [Theory]
    [InlineData("il 15/01/2027", "2027-01-15")]
    [InlineData("il 5.1.27", "2027-01-05")]
    [InlineData("2027-01-15", "2027-01-15")]
    [InlineData("15 gennaio 2027", "2027-01-15")]
    [InlineData("1° marzo 2027", "2027-03-01")]
    [InlineData("1º marzo 2027", "2027-03-01")]
    [InlineData("15 GEN. 2027", "2027-01-15")]
    [InlineData("entro il 15 gennaio", "2027-01-15")]
    [InlineData("entro il 24/12", "2026-12-24")]
    [InlineData("il 23/12", "2027-12-23")]
    [InlineData("il 29 febbraio", "2028-02-29")]
    [InlineData("domani", "2026-12-25")]
    [InlineData("dopodomani", "2026-12-26")]
    [InlineData("giovedì", "2026-12-31")]
    [InlineData("venerdì", "2026-12-25")]
    [InlineData("31/02/2027 e 10/13/2027 e 0/1/2027", "")]
    [InlineData("84,30 euro e 12.50 €", "")]
    public void Date(string testo, string attese)
    {
        var giovedi = new DateOnly(2026, 12, 24);
        var trovate = Riscontri.Date(Riscontri.Normalizza(testo), [giovedi]);
        Assert.Equal(attese, string.Join(' ', trovate.Order().Select(d => d.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture))));
    }

    [Theory]
    [InlineData("totale: 84,30 EURO", true)]
    [InlineData("Totale:  84,30\neuro", true)]
    [InlineData("Totale: 84,30 … l’ultima rata", true)]
    [InlineData("l'ultima rata [...] Totale", true)]
    [InlineData("Totale: 84,31", false)]
    [InlineData("Totale: 84,30 … inventato", false)]
    [InlineData("", false)]
    [InlineData("…", false)]
    [InlineData("a", false)]
    public void Citazioni(string citazione, bool trovata) =>
        Assert.Equal(trovata, Riscontri.Citato(citazione, Riscontri.Normalizza("Totale: 84,30 euro.\nQuesta è l'ultima rata")));

    [Fact]
    public void Un_testo_rovinato_si_ripulisce()
    {
        Assert.Equal("a\uFFFDb\nc", Riscontri.Pulisci("a\uD800b\n\0\u202E\u200Bc"));
        Assert.Equal("a b", Riscontri.Riga(" a \r\n b ", 10));
        Assert.Equal("abc…", Riscontri.Riga("abcdefgh", 4));
        Assert.Equal("ab…", Riscontri.Riga("ab😀cdefgh", 4));
    }

    [Fact]
    public void Un_testo_enorme_non_blocca_la_ricerca()
    {
        var testo = Riscontri.Normalizza(string.Concat(Enumerable.Repeat("1.111.111.111 11/11 , 1 ", 80_000)));
        Riscontri.Importi(testo);
        Riscontri.Date(testo, [new DateOnly(2026, 12, 24)]);
        Riscontri.Importi(new string('1', 200_000));
        Riscontri.Date(new string(' ', 200_000) + new string('1', 200_000), []);
    }
}
