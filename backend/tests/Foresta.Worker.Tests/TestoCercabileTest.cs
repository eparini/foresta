using System.Globalization;
using System.Text;
using Foresta.Application;

namespace Foresta.Worker.Tests;

/// <summary>SPEC 8.3: importi e date si leggono interi dal testo, la citazione dice solo dove.</summary>
public class TestoCercabileTest
{
    /// <summary>Un giovedì.</summary>
    private static readonly DateOnly Oggi = new(2026, 12, 24);

    private static TestoCercabile Leggi(string testo) => new(testo, Oggi);

    private static string Scritta(DateOnly data) => data.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);

    /// <summary>Con un punto interrogativo ciò che si può solo proporre.</summary>
    private static string Importi(string testo) =>
        string.Join(' ', Leggi(testo).Importi.Where(i => i.Centesimi is not null).Select(i => $"{i.Centesimi}{(i.Certo ? "" : "?")}"));

    private static string Date(string testo) => string.Join(' ', Leggi(testo).Date.Select(d => Scritta(d.Valore) + (d.Certa ? "" : "?")));

    [Theory]
    [InlineData("Totale 84,30 euro", "8430")]
    [InlineData("Totale € 1.234,56", "123456")]
    [InlineData("€1.234", "123400")]
    [InlineData("84.30 €", "8430")]
    [InlineData("84,30€", "8430")]
    [InlineData("EUR84,30", "8430")]
    [InlineData("€. 84,30", "8430")]
    [InlineData("Euro 84,30.", "8430")]
    [InlineData("euro 84", "8400")]
    [InlineData("€ 25", "2500")]
    [InlineData("25.000 euro", "2500000")]
    [InlineData("1,234.56 EUR", "123456")]
    [InlineData("1.234.567,89 €", "123456789")]
    [InlineData("1'234,50 euro", "123450")]
    [InlineData("1234,56", "123456")]
    [InlineData("0,00 €", "0")]
    [InlineData("quota di 25 euro a testa", "2500")]
    [InlineData("84,30 euro/mese", "8430")]
    [InlineData("acconto 10,00\nsaldo 20,50", "1000 2050")]
    [InlineData("Totale 84,30 entro il 15/01/2027", "8430")]
    [InlineData("€ 1\u00A0234,56 e 1\u202F234 euro e 1\u2009234\u2009567,00 €", "123456 123400 123456700")]
    [InlineData("€ 1 234,56", "123456")]
    public void Importi_in_euro(string testo, string attesi) => Assert.Equal(attesi, Importi(testo));

    [Theory] // Nel dubbio si propone, ma non si accetta
    [InlineData("2 150,00", "215000?")]
    [InlineData("1 234,56 euro", "123456?")]
    [InlineData("- 84,30 euro", "8430?")]
    [InlineData("-84,30 euro", "8430?")]
    [InlineData("− 84,30 €", "8430?")]
    [InlineData("€ -84,30", "8430?")]
    [InlineData("- € 84,30", "8430?")]
    [InlineData("€ 84,30-", "8430?")]
    [InlineData("84,30 € -", "8430?")]
    [InlineData("84.30", "8430?")]
    [InlineData("consumo 84,30 kWh", "8430?")]
    [InlineData("84,30\nTotal USD", "8430?")]
    [InlineData("sconto 10,00 saldo", "1000?")]
    public void Importi_incerti(string testo, string attesi) => Assert.Equal(attesi, Importi(testo));

    [Theory]
    [InlineData("entro il 15/01/2027")]
    [InlineData("entro il 15.01.2027 o 15-01-27")]
    [InlineData("consumo 120 kWh, iva 22%")]
    [InlineData("tasso 12,50 % e 3,20 per cento e 4,10‰")]
    [InlineData("ore 16.30, alle 8.15, 16:30")]
    [InlineData("84,30 $ oppure usd 12,00 o £ 9,99 e 5,00 CHF")]
    [InlineData("84,30 PLN")]
    [InlineData("codice 1234567890123")]
    [InlineData("a4,30 b")]
    [InlineData("84,3 euro")]
    [InlineData("€ 1.234,5")]
    [InlineData("8¹ euro e 1½ euro")]
    [InlineData("1.23.456 euro")]
    [InlineData("99999999999999999999,00 euro")]
    [InlineData("123.456.789.012.345.678.901 euro")]
    [InlineData("184.467.440.737.095.600,46 euro")]
    [InlineData("٨٤,٣٠ euro e १२ €")]
    public void Non_sono_importi_in_euro(string testo) => Assert.Equal("", Importi(testo));

    [Theory]
    [InlineData("il 15/01/2027", "2027-01-15")]
    [InlineData("scadenza:15/01/2027", "2027-01-15")]
    [InlineData("il 5.1.27", "2027-01-05")]
    [InlineData("2027-01-15", "2027-01-15")]
    [InlineData("2027/01/15", "2027-01-15")]
    [InlineData("15 gennaio 2027", "2027-01-15")]
    [InlineData("15 gennaio, 2027", "2027-01-15")]
    [InlineData("15 gennaio del 2027", "2027-01-15")]
    [InlineData("15 gennaio 27", "2027-01-15")]
    [InlineData("15 gennaio 24", "2024-01-15")]
    [InlineData("15 gennaio '24, poi", "2024-01-15")]
    [InlineData("15-gen-2027 e 15/gen/2027", "2027-01-15 2027-01-15")]
    [InlineData("l'8 marzo 2027", "2027-03-08")]
    [InlineData("1° marzo 2027", "2027-03-01")]
    [InlineData("1º marzo 2027", "2027-03-01")]
    [InlineData("15 GEN. 2027", "2027-01-15")]
    [InlineData("entro il 15 gennaio", "2027-01-15")]
    [InlineData("entro il 15 gennaio alle 10:30", "2027-01-15")]
    [InlineData("entro il 24/12", "2026-12-24")]
    [InlineData("il 23/12", "2027-12-23")]
    [InlineData("il 29 febbraio", "2028-02-29")]
    [InlineData("domani", "2026-12-25")]
    [InlineData("dopodomani", "2026-12-26")]
    [InlineData("giovedì", "2026-12-31")]
    [InlineData("venerdì", "2026-12-25")]
    [InlineData("giovedì 15 gennaio 2027", "2027-01-15")]
    public void Date_scritte(string testo, string attese) => Assert.Equal(attese, Date(testo));

    [Theory]
    [InlineData("1 5/01/2027", "2027-01-05?")]
    [InlineData("15/01/20 27", "2020-01-15?")]
    [InlineData("15 gennaio 24 rate", "2024-01-15?")]
    [InlineData("15 gennaio scorso", "2027-01-15?")]
    [InlineData("15 gennaio 9999", "2027-01-15?")]
    [InlineData("ogni giovedì", "2026-12-31?")]
    [InlineData("domenica scorsa", "2026-12-27?")]
    public void Date_incerte(string testo, string attese) => Assert.Equal(attese, Date(testo));

    [Theory]
    [InlineData("31/02/2027 e 10/13/2027 e 0/1/2027")]
    [InlineData("84,30 euro e 12.50 €")]
    [InlineData("rata 1/12")]
    [InlineData("15012027")]
    [InlineData("15 / 01 / 2027")]
    [InlineData("١٢/١٢/٢٠٢٦")]
    [InlineData("15/01/9999")]
    public void Non_sono_date(string testo) => Assert.Equal("", Date(testo));

    [Theory] // SPEC 8.3
    [InlineData("[10/12/2026, 08:15] Ada: entro domani", "2026-12-10 2026-12-11")]
    [InlineData("10/12/26, 08:15 - Ada: entro domani", "2026-12-10 2026-12-11")]
    [InlineData("Inviato: giovedì 10 dicembre 2026 08:15\nEntro domani", "2026-12-10 2026-12-11")]
    [InlineData("[10/12/2026, 08:15] Ada: ciao\n[12/12/2026, 08:15] Ada: entro domani", "2026-12-10 2026-12-12 2026-12-13")]
    [InlineData("Visita del 10/12/2026, 08:15. Entro domani", "2026-12-10 2026-12-25")]
    public void Domani_si_conta_dal_messaggio(string testo, string attese) => Assert.Equal(attese, Date(testo));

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
        Assert.Equal(trovata, Leggi("Totale: 84,30 euro.\nQuesta è l'ultima rata").Cerca(citazione) is not null);

    [Theory] // Il ritaglio da solo direbbe altro
    [InlineData("Totale 1.284,30 euro", "284,30 euro", "128430", "")]
    [InlineData("Totale 184,30 euro", "84,30 euro", "18430", "")]
    [InlineData("Totale 84,30 USD", "Totale 84,30", "", "")]
    [InlineData("Totale - 84,30 euro", "84,30 euro", "", "")]
    [InlineData("Scadenza 15/01/2027", "5/01/2027", "", "2027-01-15")]
    [InlineData("Scadenza 15 gennaio 2024", "Scadenza 15 gennaio", "", "2024-01-15")]
    [InlineData("Totale 12\r84,30 euro", "84,30 euro", "8430", "")]
    [InlineData("Pagina 1\f84,30 euro", "84,30 euro", "8430", "")]
    public void La_citazione_conferma_solo_valori_interi(string testo, string citazione, string importi, string date)
    {
        var riscontro = Leggi(testo).Cerca(citazione)!;
        Assert.Equal((importi, date), (string.Join(' ', riscontro.Importi), string.Join(' ', riscontro.Date.Select(d => Scritta(d.Valore)))));
    }

    [Fact]
    public void Un_pezzo_ripetuto_con_valori_diversi_non_conferma_nulla()
    {
        var testo = Leggi("Rata 10,00 euro il 15/01/2027\nRata 20,00 euro il 15/02/2027\nSaldo 5,00 euro\nSaldo 5,00 euro");
        Assert.Empty(testo.Cerca("0,00 euro il 15/0")!.Importi);
        Assert.Empty(testo.Cerca("0,00 euro il 15/0")!.Date);
        Assert.Equal([500], testo.Cerca("Saldo 5,00 euro")!.Importi);
        Assert.Equal([1000], testo.Cerca("Rata 10,00 euro")!.Importi);
    }

    /// <summary>
    /// Testi a caso, sempre gli stessi: di ognuno si sa che cosa c'è scritto. Qualunque pezzo se ne
    /// citi, non deve confermare un importo o una data diversi.
    /// </summary>
    [Fact]
    public void Nessun_ritaglio_conferma_un_valore_diverso()
    {
        var caso = new Random(20261224);
        string[] mesi = ["gennaio", "febbraio", "marzo", "aprile", "maggio", "giugno", "luglio", "agosto", "settembre", "ottobre", "novembre", "dicembre"];
        var confermati = 0;
        for (var giro = 0; giro < 400; giro++)
        {
            var (testo, importi, date) = (new StringBuilder(), new HashSet<long>(), new HashSet<DateOnly>());
            for (var i = 0; i < 3; i++)
            {
                var centesimi = caso.NextInt64((long)Math.Pow(10, caso.Next(3, 9)));
                var (intero, decimali) = (centesimi / 100, (centesimi % 100).ToString("00", CultureInfo.InvariantCulture));
                var gruppi = intero.ToString("#,##0", CultureInfo.InvariantCulture);
                var numero = $"{gruppi.Replace(",", (string[])[".", "", "\u00A0", "\u202F"] is var s ? s[caso.Next(4)] : "")},{decimali}";
                var (forma, vale) = caso.Next(8) switch
                {
                    0 => ($"€ {numero}", true),
                    1 => ($"€{numero}", true),
                    2 => ($"{numero}€", true),
                    3 => ($"- {numero} euro", false),
                    4 => ($"{numero} USD", false),
                    5 => ($"{numero} %", false),
                    _ => ($"{numero} euro", true),
                };
                if (vale)
                {
                    importi.Add(centesimi);
                }

                var data = new DateOnly(2000, 1, 1).AddDays(caso.Next(15_000));
                date.Add(data);
                var scritta = caso.Next(6) switch
                {
                    0 => data.ToString("dd/MM/yyyy", CultureInfo.InvariantCulture),
                    1 => data.ToString("d.M.yyyy", CultureInfo.InvariantCulture),
                    2 => data.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture),
                    3 => data.ToString("dd-MM-yy", CultureInfo.InvariantCulture),
                    4 => $"{data.Day} {mesi[data.Month - 1]} {data.Year}",
                    _ => $"{data.Day} {mesi[data.Month - 1][..3]} {data.Year % 100:00}",
                };
                testo.Append("Voce ").Append(forma).Append(caso.Next(2) == 0 ? "\n" : " scade il ").Append(scritta).Append('\n');
            }

            var scritto = testo.ToString();
            var cercabile = Leggi(scritto);
            for (var i = 0; i < 60; i++)
            {
                var inizio = caso.Next(scritto.Length - 3);
                var pezzo = scritto.Substring(inizio, caso.Next(3, Math.Min(60, scritto.Length - inizio) + 1));
                if (cercabile.Cerca(pezzo) is not { } riscontro)
                {
                    // Solo se, tolti gli spazi e la punteggiatura ai lati, ne resta troppo poco.
                    Assert.True(pezzo.Trim(' ', '\n', '.', '\u00A0', '\u202F').Length < 3, $"«{pezzo}» non trovato in «{scritto}»");
                    continue;
                }

                Assert.All(riscontro.Importi, v => Assert.True(importi.Contains(v), $"{v} da «{pezzo}» in «{scritto}»"));
                Assert.All(riscontro.Date, d => Assert.True(date.Contains(d.Valore), $"{d} da «{pezzo}» in «{scritto}»"));
                confermati += riscontro.Importi.Count + riscontro.Date.Count;
            }
        }

        Assert.True(confermati > 10_000, $"Troppo pochi per provare qualcosa: {confermati}");
    }

    [Theory] // Se il tempo crescesse con il quadrato della lunghezza, qui non si finirebbe
    [InlineData(".111")]
    [InlineData("'111")]
    [InlineData("1")]
    [InlineData(" ")]
    [InlineData("€ ")]
    [InlineData("$1")]
    [InlineData("1 ")]
    [InlineData("1/1/")]
    [InlineData("111 ")]
    [InlineData("111\u00A0")]
    [InlineData("11 gennaio ")]
    [InlineData("11 gennaio 24 ")]
    [InlineData("euro")]
    [InlineData("[ ")]
    [InlineData("-1")]
    [InlineData("domani ")]
    [InlineData("e\u0301\u0302")]
    [InlineData("\u0301")]
    [InlineData("10/12/2026 08:15 ")]
    public void Un_testo_enorme_non_blocca_la_ricerca(string pezzo)
    {
        var testo = Leggi(new StringBuilder().Insert(0, pezzo, 2_000_000 / pezzo.Length).ToString());
        testo.Cerca(new StringBuilder().Insert(0, pezzo, 2000 / pezzo.Length).ToString());
        testo.Cerca("111 … 1/1 … 11 gennaio … zzz");
    }
}
