using System.Text;
using Foresta.Application;

namespace Foresta.Worker.Tests;

/// <summary>F-ESP-01: nomi dei file e celle degli indici, da testi scritti da chiunque.</summary>
public class IndiciEsportazioneTest
{
    [Theory]
    [InlineData("Bolletta luce", "Bolletta luce")]
    [InlineData("../../etc/passwd", "etc passwd")]
    [InlineData("..\\..\\Windows\\x", "Windows x")]
    [InlineData("C:\\a", "C a")]
    [InlineData("a/b", "a b")]
    [InlineData("  spazi   e\ta capo\r\n ", "spazi e a capo")]
    [InlineData("...", "Senza nome")]
    [InlineData("", "Senza nome")]
    [InlineData("\u202e\u200b", "Senza nome")]
    [InlineData("fattura\u202efdp.exe", "fattura fdp.exe")]
    [InlineData("fine. . ", "fine")]
    [InlineData("CON", "_CON")]
    [InlineData("nul.txt", "_nul.txt")]
    [InlineData("com1 .x", "_com1 .x")]
    [InlineData("LPT²", "_LPT²")]
    [InlineData("Console", "Console")]
    [InlineData("<a>:\"|?*b", "a b")]
    [InlineData("caffe\u0300", "caffè")]
    [InlineData("a\0b", "a b")]
    [InlineData("mezzo\ud83d", "mezzo")]
    public void I_nomi_si_possono_estrarre_ovunque(string nome, string atteso) => Assert.Equal(atteso, NomiEsportazione.Cartella(nome));

    [Fact]
    public void Un_titolo_lungo_si_taglia_senza_spezzare_un_carattere_e_l_estensione_resta()
    {
        var giorno = new DateOnly(2026, 12, 25);
        Assert.Equal($"2026-12-25 {new string('a', 80)}.pdf", NomiEsportazione.File(giorno, new string('a', 300), "pdf"));
        Assert.Equal($"2026-12-25 {new string('a', 79)}.pdf", NomiEsportazione.File(giorno, $"{new string('a', 79)}🎄🎄", "pdf"));
        Assert.Equal("2026-12-25 Senza titolo.pdf", NomiEsportazione.File(giorno, "/", "p/d.f"));
    }

    [Fact]
    public void Due_nomi_uguali_per_Windows_ne_hanno_uno_a_testa()
    {
        var usati = new HashSet<string>(NomiEsportazione.Confronto);
        Assert.Equal(["Luce.pdf", "LUCE (2).pdf", "luce (2) (2).pdf", "luce (3).pdf"], new[] { "Luce.pdf", "LUCE.pdf", "luce (2).pdf", "luce.pdf" }.Select(n => NomiEsportazione.Unico(n, usati, cartella: false)));
        Assert.Equal("Dott. Rossi", NomiEsportazione.Unico("Dott. Rossi", usati, cartella: true));
        Assert.Equal("dott. rossi (2)", NomiEsportazione.Unico("dott. rossi", usati, cartella: true));
    }

    [Theory]
    [InlineData("=1+1", "'=1+1")]
    [InlineData("+39 02", "'+39 02")]
    [InlineData("-2", "'-2")]
    [InlineData("@SUM(A1)", "'@SUM(A1)")]
    [InlineData(" =1", "' =1")]
    [InlineData("\u200b\u00a0=1", "'\u200b\u00a0=1")]
    [InlineData("\t=1", "'\t=1")]
    [InlineData("\rciao", "'\rciao")]
    [InlineData("\0=1", "'=1")]
    [InlineData("＝1", "'＝1")]
    [InlineData("a=1", "a=1")]
    [InlineData("a;\"b\"\nc", "a;\"\"b\"\"\nc")]
    [InlineData("", "")]
    public async Task Una_cella_non_diventa_mai_una_formula(string testo, string atteso) => Assert.Equal($"\"{atteso}\"\r\n", await Riga(testo));

    [Fact]
    public async Task Numeri_giorni_e_istanti_hanno_una_forma_sola()
    {
        Assert.Equal(
            "84,30;-0,05;;2026-12-25;09:05;2026-12-25 00:30;sì;no;3\r\n",
            await Riga(ScrittoreCsv.Euro(8430), ScrittoreCsv.Euro(-5), ScrittoreCsv.Euro(null), new DateOnly(2026, 12, 25), new TimeOnly(9, 5), new DateTimeOffset(2026, 12, 24, 23, 30, 0, TimeSpan.Zero), true, false, 3));
    }

    private static async Task<string> Riga(params object?[] celle)
    {
        using var dati = new MemoryStream();
        await using (var csv = new ScrittoreCsv(dati))
        {
            await csv.Riga(celle);
        }

        Assert.Equal([0xEF, 0xBB, 0xBF], dati.ToArray()[..3]);
        return Encoding.UTF8.GetString(dati.ToArray()[3..]);
    }
}
