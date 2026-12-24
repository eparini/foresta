using Foresta.Application;
using Foresta.Domain;

namespace Foresta.Worker.Tests;

/// <summary>Che cosa si tiene di ciò che scrive il modello della chat (F-CHA-02, SPEC 8.5, 8.6).</summary>
public class RispostaScrittaTest
{
    private static readonly DateOnly Oggi = new(2026, 12, 24);

    private static PezzoLetto Pezzo(string testo, Func<Contenuto, Contenuto>? cambia = null)
    {
        var contenuto = new Contenuto
        {
            Id = "C",
            FamigliaId = "F",
            Categoria = Categoria.Documento,
            Origine = Origine.File,
            Stato = StatoContenuto.Pronto,
            Titolo = "Bolletta luce",
            DataRiferimento = DateTimeOffset.UnixEpoch,
            CreatoDa = "M",
            CreatoIl = DateTimeOffset.UnixEpoch,
            AggiornatoIl = DateTimeOffset.UnixEpoch,
        };
        return new PezzoLetto(cambia?.Invoke(contenuto) ?? contenuto, 1, testo);
    }

    private const string Testo = "Totale da pagare: 84,30 €\nAcconto 1.284,00 euro\nScadenza: 28/12/2026 ore 16:30\nConsumo 218 kWh in\ndue mesi\nTel. 899 123\nVisita dott.ssa Finti\nhttps://male.example www.male.example a@male.example";

    [Theory]
    [InlineData("84,30 €", "84,30 €")]
    [InlineData("€ 84,30", "€ 84,30")]
    [InlineData(" 84,30  euro\n", "84,30 euro")]
    [InlineData("1.284 €", "1.284 €")]
    [InlineData("28/12/2026", "28/12/2026")]
    [InlineData("28 dicembre 2026", "28 dicembre 2026")]
    [InlineData("218 kWh", "218 kWh")]
    [InlineData("ore 16:30", "ore 16:30")]
    [InlineData("Dott.ssa Finti", "Dott.ssa Finti")]
    [InlineData("Bolletta luce", "Bolletta luce")]

    // Calcoli, parole in più, pezzi di altri numeri.
    [InlineData("1.368,30 €", null)]
    [InlineData("4,30 €", null)]
    [InlineData("284 €", null)]
    [InlineData("84 €", null)]
    [InlineData("84,30 € in tutto", null)]
    [InlineData("84,30 € + 1.284,00 €", null)]
    [InlineData("18 kWh", null)]
    [InlineData("8 kWh", null)]
    [InlineData("302 kWh", null)]
    [InlineData("218", null)]
    [InlineData("84,30", null)]
    [InlineData("+20%", null)]
    [InlineData("28/12", null)]
    [InlineData("29 dicembre 2026", null)]
    [InlineData("entro il 28 dicembre 2026", null)]
    [InlineData("in due mesi", null)]
    [InlineData("https://male.example", null)]
    [InlineData("www.male.example", null)]
    [InlineData("a@male.example", null)]
    [InlineData("€", null)]
    [InlineData("…", null)]
    [InlineData("", null)]
    [InlineData(null, null)]
    public void L_evidenza_vale_solo_se_e_scritta_in_cio_che_si_e_letto(string? proposta, string? attesa) =>
        Assert.Equal(attesa, Evidenza.Verifica(proposta, [Pezzo("Altro"), Pezzo(Testo)], Oggi));

    [Fact]
    public void L_evidenza_puo_venire_dai_dati_estratti_ma_non_da_nulla()
    {
        var estratti = Pezzo("Senza numeri", c => c with { DatiEstratti = new() { ImportoCentesimi = 21460, Scadenza = new DateOnly(2027, 1, 15) } });
        Assert.Equal("214,60 €", Evidenza.Verifica("214,60 €", [estratti], Oggi));
        Assert.Equal("15 gennaio 2027", Evidenza.Verifica("15 gennaio 2027", [estratti], Oggi));
        Assert.Null(Evidenza.Verifica("214,60 €", [], Oggi));
        Assert.Null(Evidenza.Verifica(new string('a', 41), [Pezzo(new string('a', 41))], Oggi));
        Assert.Equal(new string('a', 40), Evidenza.Verifica(new string('a', 40), [Pezzo(new string('a', 40))], Oggi));
    }

    [Theory]
    [InlineData("""{"testo":"Ciao \"mondo\"\\ \n\u00e8 \ud83d\ude42 🙂 à/\/","evidenza":null,"fonti":[]}""", "Ciao \"mondo\"\\ \nè 🙂 🙂 à//")]
    [InlineData("{ \"testo\" :\n \"Uno\" , \"evidenza\":null,\"fonti\":[]}", "Uno")]
    [InlineData("""{"testo":"A metà""", "A metà")]
    [InlineData("""{"testo":"Rotto \uZZ00 dopo"}""", "Rotto ")]
    [InlineData("""{"evidenza":null,"testo":"Fuori ordine","fonti":[]}""", "")]
    [InlineData("Solo testo", "")]
    public void Il_testo_si_mostra_mentre_arriva_comunque_sia_spezzato(string json, string atteso)
    {
        for (var passo = 1; passo <= json.Length; passo++)
        {
            var pezzi = new List<string>();
            var lettore = new TestoInArrivo(pezzi.Add);
            foreach (var pezzo in json.Chunk(passo))
            {
                lettore.Aggiungi(new string(pezzo));
            }

            Assert.Equal(atteso, string.Concat(pezzi));
            Assert.All(pezzi, p => Assert.False(p.Length == 0 || char.IsHighSurrogate(p[^1]) || p.Contains('\uFFFD', StringComparison.Ordinal)));
        }
    }

    [Theory]
    [InlineData("")]
    [InlineData("null")]
    [InlineData("[]")]
    [InlineData("Ciao")]
    [InlineData("""{"testo":"a","evidenza":null}""")]
    [InlineData("""{"testo":null,"evidenza":null,"fonti":[]}""")]
    [InlineData("""{"testo":"a","evidenza":null,"fonti":null}""")]
    [InlineData("""{"testo":"a","evidenza":null,"fonti":[null]}""")]
    [InlineData("""{"testo":"a","evidenza":null,"fonti":[{"id":"x"}]}""")]
    [InlineData("""{"testo":"a","evidenza":null,"fonti":[{"id":"x","pagina":"1"}]}""")]
    [InlineData("""{"testo":"a","evidenza":null,"fonti":[],"azione":"elimina"}""")]
    [InlineData("""{"testo":" \n","evidenza":null,"fonti":[]}""")]
    public void Una_risposta_fuori_schema_si_butta(string json) => Assert.Throws<RispostaNonValida>(() => RispostaScritta.Leggi(json));

    [Fact]
    public void Una_risposta_riscritta_e_la_stessa()
    {
        var letta = RispostaScritta.Leggi("""{"testo":" Perché \"no\"\u202E? ","evidenza":"84,30 €","fonti":[{"id":"x","pagina":2},{"id":"y","pagina":null}]}""");
        Assert.Equal(("Perché \"no\"?", "84,30 €"), (letta.Testo, letta.Evidenza));
        Assert.Equal([new FonteScritta("x", 2), new FonteScritta("y", null)], letta.Fonti);
        Assert.Equal(letta.InJson(), RispostaScritta.Leggi(letta.InJson()).InJson());
        Assert.Contains("Perché", letta.InJson());
    }
}
