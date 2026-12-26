using System.Globalization;
using System.Text;
using System.Text.RegularExpressions;
using Foresta.Application;

namespace Foresta.Worker.Tests;

/// <summary>SPEC 8.3: importi e date si leggono interi dal testo, la citazione dice solo dove.</summary>
public class TestoCercabileTest
{
    private static readonly CultureInfo Italiano = CultureInfo.GetCultureInfo("it-IT");

    /// <summary>Un giovedì.</summary>
    private static readonly DateOnly Oggi = new(2026, 12, 24);

    private static TestoCercabile Leggi(string testo) => new(testo, Oggi);

    private static string Scritta(DateOnly data) => data.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);

    private static string Importi(IEnumerable<ImportoTrovato> importi) => string.Join(' ', importi.Where(i => i.Certo).Select(i => i.Centesimi));

    private static string Date(IEnumerable<DataTrovata> date) => string.Join(' ', date.Where(d => d.Certa).Select(d => Scritta(d.Valore)));

    [Theory]
    [InlineData("Totale 84,30 euro", "8430")]
    [InlineData("Totale € 1.234,56", "123456")]
    [InlineData("€1.234", "123400")]
    [InlineData("84,30€", "8430")]
    [InlineData("EUR84,30", "8430")]
    [InlineData("Euro 84,30.", "8430")]
    [InlineData("euro 84", "8400")]
    [InlineData("25.000 euro", "2500000")]
    [InlineData("1.234.567,89 €", "123456789")]
    [InlineData("1234,56 €", "123456")]
    [InlineData("0,00 €", "0")]
    [InlineData("Quota di 25 euro per la gita", "2500")]
    [InlineData("L'importo è 25 euro\nCordiali saluti", "2500")]
    [InlineData("Totale € 25.", "2500")]
    [InlineData("Totale:\u00A0€\u00A084,30, entro il 15/01/2027", "8430")]
    [InlineData("€ 69,10 € 15,20 € 84,30", "6910 1520 8430")]
    [InlineData("Scadenza 15/01/2027 € 84,30", "8430")]
    [InlineData("Scadenza 15 gennaio 2027\n84,30 €", "8430")]
    [InlineData("84,30 € 15 gennaio 2027", "8430")]
    [InlineData("Totale 84,30\nPagare 84,30 €", "8430 8430")]
    public void Importi_certi(string testo, string attesi) => Assert.Equal(attesi, Importi(Leggi(testo).Importi));

    [Theory] // SPEC 8.3: di un intervallo non si sa quale dei due valga
    [InlineData("Costa tra 20 e 30 euro")]
    [InlineData("Costa fra 20 e 30 €")]
    [InlineData("Costa tra 20 euro e 30 euro")]
    [InlineData("Costa tra € 20 e € 30")]
    [InlineData("Costa tra i 20 e i 30 euro")]
    [InlineData("Costa tra 20,50 e 30,00 euro")]
    [InlineData("Costa tra 1.000 e 1.500,00 euro")]
    [InlineData("Costa tra 1000 e 1500 euro")]
    [InlineData("Costa tra venti e 30 euro")]
    [InlineData("Tra 20\ne 30 euro")]
    [InlineData("Costa da 20 a 30 €")]
    [InlineData("Costa da 20 € a 30 €")]
    [InlineData("Costa da 20 euro\nai 30 euro")]
    [InlineData("Costa dai 20 ai 30 euro")]
    [InlineData("Costa dalle 80 alle 100 euro")]
    [InlineData("Costa da € 20,00 a € 30,00.")]
    [InlineData("Costa da 20 fino a 30 euro")]
    [InlineData("Costa da un minimo di 20 a un massimo di 30 euro")]
    [InlineData("Da 84,30 a 90 euro")]
    [InlineData("Costa tra circa 20 e 30 euro")]
    [InlineData("Costa tra 20 e circa 30 euro")]
    [InlineData("Costa tra i circa 20 e i circa 30 euro")]
    [InlineData("Costa tra 20 euro circa e 30 euro circa")]
    [InlineData("Costa da circa 20 euro a circa 30 euro")]
    [InlineData("Costa da un minimo di circa 20 euro a un massimo di 30 euro")]
    [InlineData("Costa da 20 euro alle 30 euro")]
    [InlineData("Costa da 10 euro alle 12 euro")]
    [InlineData("Costa dalle 10 euro alle 12")]
    [InlineData("Costa da 5 euro alle 10 mila euro")]
    [InlineData("Costa da 5 euro alle 10mila euro")]
    [InlineData("Costa da 10 euro alle 15 o 20 euro")]
    [InlineData("Costa da 10 euro alle 15 oppure venti euro")]
    [InlineData("Costa da 10 euro alle 20 / 25 euro")]
    [InlineData("Costa da 10 euro alle 20/25 euro")]
    [InlineData("Costa da 10 euro a 20/25 euro")]
    [InlineData("Costa da 10 euro alle 20 - 25 euro")]
    [InlineData("Costa da 10 euro alle 20 circa euro")]
    [InlineData("Costa da 10 euro alle 20 max")]
    [InlineData("Costa dai 10 euro alle 20 a persona")]
    [InlineData("Costa dagli 8 euro alle 20 a persona")]
    [InlineData("Stimato tra 80 euro e 84,30 euro\nTotale 84,30")]
    [InlineData("Totale 84,30\nStimato tra 80 euro e 84,30 euro")]
    [InlineData("Costa 20-30 €")]
    [InlineData("Costa 20 - 30 €")]
    [InlineData("Costa 20–30 €")]
    [InlineData("Costa 20 € - 30 €")]
    [InlineData("Costa €20-€30")]
    [InlineData("Costa 20,00-30,00 €")]
    [InlineData("Costa 20 €-30 €")]
    [InlineData("Costa 20/30 €")]
    public void Un_intervallo_non_e_mai_certo(string testo) => Assert.Equal("", Importi(Leggi(testo).Importi));

    [Theory] // Ciò che somiglia a un intervallo, ma non lo è
    [InlineData("Periodo dal 20 al 30 marzo 84,30 €", "8430")]
    [InlineData("Periodo da 1 a 31 marzo 84,30 €", "8430")]
    [InlineData("Periodo da 01/01/2027 a 31/01/2027 € 84,30", "8430")]
    [InlineData("Periodo da 01/2027 a 03/2027, totale 84,30 €", "8430")]
    [InlineData("Consumi da 100 a 200 kWh\nTotale 84,30 €", "8430")]
    [InlineData("Fascia da 0 a 100 kWh: € 84,30", "8430")]
    [InlineData("Orario da 8 a 12\nTotale 84,30 €", "8430")]
    [InlineData("Piani da 1 a\n\n84,30 €", "8430")]
    [InlineData("Contratto 20-30\nTotale 84,30 €", "8430")]
    [InlineData("Contratto da 3 anni\n€ 84,30 a rata", "")]
    [InlineData("Entro 30 giorni da oggi e 84,30 euro", "8430")]
    [InlineData("Rata 2 di 3 a 84,30 euro", "8430")]
    [InlineData("Aperto dalle 8 alle 12\nTotale 84,30 €", "8430")]
    [InlineData("Una bolletta da 84,30 euro", "8430")]
    [InlineData("Biglietto da 20 euro alle 18:30", "2000")]
    [InlineData("Biglietto da 20 euro alle 18.30", "2000")]
    [InlineData("Biglietto da 20 euro alle 12", "2000")]
    [InlineData("Biglietto da 20 euro alle 12, in piazza", "2000")]
    [InlineData("Biglietto da 20 euro alle 9 di sera", "2000")]
    [InlineData("Biglietto da 20 euro alle cinque", "2000")]
    [InlineData("Biglietto da 20 euro alle 12 o alle 14", "2000")]
    [InlineData("Stimato tra 84,30 e 90 euro\nSaldo 84,30 euro\nTotale 84,30", "8430 8430")]
    [InlineData("Bolletta e canone 84,30 euro", "8430")]
    [InlineData("Pagare tra 30 giorni 84,30 euro", "8430")]
    [InlineData("€ 20,00\n€ 30,00", "2000 3000")]
    [InlineData("Acconto 20,00 €\nSaldo 30,00 €", "2000 3000")]
    [InlineData("Stimato tra 80 e 90 euro\nTotale 84,30 euro", "8430")]
    [InlineData("Totale 84,30 euro\nStimato tra 80 e 90 euro", "8430")]
    [InlineData("Stimato tra 84,30 e 90 euro\nTotale 84,30 euro", "8430")]
    public void Un_importo_vicino_a_un_falso_intervallo_resta_certo(string testo, string attesi) => Assert.Equal(attesi, Importi(Leggi(testo).Importi));

    [Theory] // Si possono proporre, mai confermare
    [InlineData("1234,56")]
    [InlineData("84.30 €")]
    [InlineData("1,234.56 EUR")]
    [InlineData("1'234,50 euro")]
    [InlineData("€ 1 234,56")]
    [InlineData("€ 1\u00A0234,56")]
    [InlineData("84,3 euro")]
    [InlineData("€ 1.234,5")]
    [InlineData("1.23.456 euro")]
    [InlineData("0284,30 euro")]
    [InlineData("- 84,30 euro")]
    [InlineData("−84,30 €")]
    [InlineData("€ -84,30")]
    [InlineData("- € 84,30")]
    [InlineData("Conguaglio -€ 84,30")]
    [InlineData("Conguaglio\n- € 84,30")]
    [InlineData("Conguaglio -\n€ 84,30")]
    [InlineData("Bolletta luce - € 84,30")]
    [InlineData("€ 84,30-")]
    [InlineData("€ 25,\nentro")]
    [InlineData("€ 25.\nEntro")]
    [InlineData("€ 25 miliardi")]
    [InlineData("(migliaia di euro)\nTotale € 84,30")]
    [InlineData("Quota 398\nPagina 2\n€")]
    [InlineData("Quota di 25 euro a testa")]
    [InlineData("84,30 € -")]
    [InlineData("(€ 84,30)")]
    [InlineData("25 € 300")]
    [InlineData("1 € 284,30")]
    [InlineData("€ 84,30 kWh")]
    [InlineData("84,30 €/kWh")]
    [InlineData("€ 84,30%")]
    [InlineData("k€ 25")]
    [InlineData("25 k€")]
    [InlineData("in mila € 25,00")]
    [InlineData("€ 25,00\nmilioni")]
    [InlineData("Importo\t84,30\t€")]
    [InlineData("84,30\n\n€")]
    [InlineData("Totale 84 euro e 30 centesimi")]
    [InlineData("Totale 84 virgola 30 euro")]
    [InlineData("Conguaglio meno 84,30 euro")]
    [InlineData("€ 6,00 1 rata")]
    [InlineData("Quote 10,00 5 €")]
    [InlineData("84,30 $ oppure usd 12,00 o £ 9,99")]
    [InlineData("a4,30 €")]
    [InlineData("8¹ euro e 1½ euro")]
    [InlineData("٨4,30 euro e १२ €")]
    [InlineData("99999999999999999999,00 euro")]
    [InlineData("123.456.789.012.345.678.901 euro")]
    [InlineData("184.467.440.737.095.600,46 euro")]
    [InlineData("Totale - 84,30\nPagare 84,30 $")]
    public void Importi_incerti(string testo) => Assert.Equal("", Importi(Leggi(testo).Importi));

    [Theory]
    [InlineData("il 15/01/2027", "2027-01-15")]
    [InlineData("scadenza:15/01/2027", "2027-01-15")]
    [InlineData("il 5.1.27", "2027-01-05")]
    [InlineData("2027-01-15", "2027-01-15")]
    [InlineData("15 gennaio 2027", "2027-01-15")]
    [InlineData("15 gennaio\n2024", "2024-01-15")]
    [InlineData("15 GEN. 2027", "2027-01-15")]
    [InlineData("l'8 marzo 2027", "")]
    [InlineData("1° marzo 2027", "2027-03-01")]
    [InlineData("1º marzo 2027", "2027-03-01")]
    [InlineData("dal 01/11/2026 - 30/11/2026", "2026-11-01 2026-11-30")]
    [InlineData("entro venerdì 15 gennaio 2027", "2027-01-15")]
    public void Date_certe(string testo, string attese) => Assert.Equal(attese, Date(Leggi(testo).Date));

    [Theory]
    [InlineData("1 5/01/2027")]
    [InlineData("15/01/20 27")]
    [InlineData("15 gennaio 27")]
    [InlineData("15 gennaio 24 rate")]
    [InlineData("15 gennaio scorso")]
    [InlineData("15 gennaio 9999")]
    [InlineData("ogni giovedì")]
    [InlineData("domenica scorsa")]
    [InlineData("31/02/2027 e 10/13/2027 e 0/1/2027")]
    [InlineData("rata 1/12")]
    [InlineData("entro il 15 gennaio")]
    [InlineData("entro il 24/12")]
    [InlineData("domani")]
    [InlineData("entro giovedì")]
    [InlineData("entro giovedì 15 gennaio 2027")]
    [InlineData("15/01/2027 (lun)")]
    [InlineData("15-01-27")]
    [InlineData("17/09/20\nPagina 2\n27")]
    [InlineData("17/09/19")]
    [InlineData("15012027")]
    [InlineData("15 / 01 / 2027")]
    [InlineData("١٢/١٢/٢٠٢٦")]
    public void Date_incerte(string testo) => Assert.Equal("", Date(Leggi(testo).Date));

    [Theory] // La prima è la prossima
    [InlineData("entro il 15 gennaio", "2027-01-15")]
    [InlineData("entro il 24/12", "2026-12-24")]
    [InlineData("entro il 15 dicembre", "2027-12-15 2026-12-15")]
    [InlineData("il 29 febbraio", "2028-02-29")]
    [InlineData("entro giovedì", "2026-12-31")]
    [InlineData("dopodomani", "2026-12-26")]
    [InlineData("entro oggi", "2026-12-24")]
    [InlineData("Emessa il 10/12/2024, entro il 15 gennaio", "2027-01-15 2025-01-15")]
    [InlineData("Entro il 15 gennaio. Bolletta dicembre '24", "2027-01-15 2025-01-15")]
    [InlineData("Anno 2024: entro il 15 gennaio", "2027-01-15 2024-01-15")]
    [InlineData("Inviato il 10/12/2026: entro domani", "2026-12-25 2026-12-11")]
    public void Date_da_proporre(string testo, string attese) =>
        Assert.Equal(attese, string.Join(' ', Leggi(testo).Date.Where(d => d is { Certa: false, Intera: false }).Select(d => Scritta(d.Valore))));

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
    [InlineData("Totale - 84,30 euro", "84,30 euro", "", "")]
    [InlineData("Scadenza 15/01/2027", "5/01/2027", "", "2027-01-15")]
    [InlineData("Scadenza 15 gennaio 2024", "Scadenza 15 gennaio", "", "2024-01-15")]
    public void La_citazione_conferma_solo_valori_interi(string testo, string citazione, string importi, string date)
    {
        var riscontro = Leggi(testo).Cerca(citazione)!;
        Assert.Equal((importi, date), (Importi(riscontro.Importi), Date(riscontro.Date)));
    }

    [Fact]
    public void Un_pezzo_ripetuto_con_valori_diversi_non_conferma_nulla()
    {
        var testo = Leggi("Rata 10,00 euro il 15/01/2027\nRata 20,00 euro il 15/02/2027\nSaldo 5,00 euro\nSaldo 5,00 euro");
        var riscontro = testo.Cerca("0,00 euro il 15/0")!;
        Assert.Equal(("", ""), (Importi(riscontro.Importi), Date(riscontro.Date)));
        Assert.Equal([1000, 2000], riscontro.Importi.Select(i => i.Centesimi));
        Assert.Equal("500", Importi(testo.Cerca("Saldo 5,00 euro")!.Importi));
        Assert.Equal("1000", Importi(testo.Cerca("Rata 10,00 euro")!.Importi));
    }

    /// <summary>
    /// Testi a caso, sempre gli stessi, rovinati in ogni posizione come può fare una lettura sbagliata.
    /// Il codice può perdere un valore, mai confermarne uno diverso da quello scritto.
    /// </summary>
    [Fact]
    public void Un_testo_rovinato_non_conferma_mai_un_altro_valore()
    {
        var caso = new Random(20261224);
        string[] spazi = [" ", "\n", "\t", "\f", "\r\n", "\n\n", "\u00A0", "  "];
        string[] separatori = [".", ",", "'", "’", "-", "/", ";", ":", "·", "‚", "_", "=", " . ", " , ", "-\n", ".\n", ",\n", "\n.", "\n,", " - ", "\t.", "(", ")", "%"];
        string[] cifre = ["7", " 7 ", "7 ", " 7", "7\n", "\n7", "7.", ".7", "7,", ",7"];
        var (intatti, confermati) = (0, 0);
        for (var giro = 0; giro < 250; giro++)
        {
            var centesimi = caso.NextInt64(1, (long)Math.Pow(10, caso.Next(3, 10)));
            var tondo = caso.Next(4) == 0;
            centesimi = tondo ? centesimi * 100 : centesimi;
            var numero = (centesimi / 100m).ToString((caso.Next(2) == 0 ? "#,##0" : "0") + (tondo ? "" : ".00"), Italiano);
            var importo = caso.Next(4) switch { 0 => $"€ {numero}", 1 => $"{numero} €", 2 => $"Euro {numero}", _ => $"{numero} euro" };
            var data = new DateOnly(2000, 1, 1).AddDays(caso.Next(15_000));
            var forma = caso.Next(6);
            var scritta = data.ToString((forma == 3 && data.Year is 2019 or 2020 ? 0 : forma) switch { 0 => "dd/MM/yyyy", 1 => "d.M.yyyy", 2 => "yyyy-MM-dd", 3 => "dd/MM/yy", 4 => "d MMMM yyyy", _ => "dd MMM yyyy" }, Italiano);
            var testo = $"Voce {importo}{(caso.Next(2) == 0 && !tondo ? "\n" : " entro il ")}{scritta} fine";

            var letto = Leggi(testo);
            Assert.True(Importi(letto.Importi) == $"{centesimi}" && Date(letto.Date) == Scritta(data), testo);
            intatti++;
            for (var i = 0; i <= testo.Length; i++)
            {
                foreach (var (aggiunta, conCifra) in spazi.Concat(separatori).Select(a => (a, false)).Concat(cifre.Select(a => (a, true))))
                {
                    var rovinato = testo.Insert(i, aggiunta);
                    letto = Leggi(rovinato);

                    // Una cifra o un segno attaccati possono formare un altro numero scritto davvero: "1284" con una virgola è "12,84".
                    // Vale solo se lo spazio aggiunto insieme non ha spezzato quello di prima.
                    var staccata = aggiunta.Trim() == aggiunta
                        || (aggiunta.TrimEnd() == aggiunta && !Numerico(testo, i - 1)) || (aggiunta.TrimStart() == aggiunta && !Numerico(testo, i));
                    var scritto = Attorno(rovinato, i + aggiunta.Length - aggiunta.TrimStart().Length, aggiunta.Trim().Length).Trim('.', ',');
                    var ammessi = new HashSet<string> { $"{centesimi}", conCifra ? "700" : "" };
                    if (staccata && Regex.IsMatch(scritto, @"^[0-9]{1,3}(\.[0-9]{3})*(,[0-9]{2})?$|^[0-9]+(,[0-9]{2})?$"))
                    {
                        ammessi.Add($"{(long)(decimal.Parse(scritto, Italiano) * 100)}");
                    }

                    Assert.All(letto.Importi.Where(v => v.Certo), v => Assert.True(ammessi.Contains($"{v.Centesimi}"), $"{v.Centesimi} in «{rovinato}», era «{testo}»"));
                    Assert.All(
                        letto.Date.Where(d => d.Certa),
                        d => Assert.True(d.Valore == data || (conCifra && staccata && Forme(d.Valore).Any(f => Regex.Replace(rovinato, @"\s+", " ").Contains(f, StringComparison.OrdinalIgnoreCase))), $"{d.Valore:O} in «{rovinato}», era «{testo}»"));
                    confermati += letto.Importi.Count(v => v.Certo);
                }
            }
        }

        Assert.True(confermati > intatti * 100, $"Troppo pochi per provare qualcosa: {confermati}");

        static bool Numerico(string testo, int i) => i >= 0 && i < testo.Length && (char.IsAsciiDigit(testo[i]) || testo[i] is '.' or ',');

        static string Attorno(string testo, int inizio, int lunghezza)
        {
            var fine = inizio + lunghezza;
            while (Numerico(testo, inizio - 1))
            {
                inizio--;
            }

            while (Numerico(testo, fine))
            {
                fine++;
            }

            return testo[inizio..fine];
        }

        static IEnumerable<string> Forme(DateOnly data) =>
            from forma in new[] { "dd/MM/yyyy", "d.M.yyyy", "d.MM.yyyy", "dd.M.yyyy", "dd.MM.yyyy", "yyyy-MM-dd", "dd/MM/yy", "d MMMM yyyy", "dd MMM yyyy" }
            select data.ToString(forma, Italiano);
    }

    [Fact] // Più rovine insieme, e ogni ritaglio come citazione
    public void Nessuna_citazione_di_un_testo_rovinato_conferma_un_altro_valore()
    {
        var caso = new Random(8430);
        string[] rovine = [" ", "\n", "\t", ".\n", "\n.", " - ", " ·", "_", ";", "\n\n"];
        var confermati = 0;
        for (var giro = 0; giro < 3000; giro++)
        {
            var centesimi = caso.NextInt64(100, 100_000_000);
            var data = new DateOnly(2000, 1, 1).AddDays(caso.Next(15_000));
            var testo = $"Voce € {(centesimi / 100m).ToString("#,##0.00", Italiano)}\nScadenza {data.ToString("d/M/yyyy", Italiano)}";
            for (var i = caso.Next(4); i > 0; i--)
            {
                testo = testo.Insert(caso.Next(testo.Length), rovine[caso.Next(rovine.Length)]);
            }

            var letto = Leggi(testo);
            for (var i = 0; i < 20; i++)
            {
                var inizio = caso.Next(testo.Length - 3);
                var riscontro = letto.Cerca(testo.Substring(inizio, caso.Next(3, testo.Length - inizio)));
                Assert.All(riscontro?.Importi.Where(v => v.Certo) ?? [], v => Assert.True(v.Centesimi == centesimi, $"{v.Centesimi} in «{testo}»"));
                Assert.All(riscontro?.Date.Where(d => d.Certa) ?? [], d => Assert.True(d.Valore == data, $"{d.Valore:O} in «{testo}»"));
                confermati += riscontro?.Importi.Count(v => v.Certo) ?? 0;
            }
        }

        Assert.True(confermati > 5_000, $"Troppo pochi per provare qualcosa: {confermati}");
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
    [InlineData("€ 1 ")]
    [InlineData("il 1/1 ")]
    [InlineData("1,1 ")]
    [InlineData("1a")]
    [InlineData("1 -")]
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
