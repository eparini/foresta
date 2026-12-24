using Foresta.Application;
using Foresta.Domain;

namespace Foresta.Worker.Tests;

/// <summary>SPEC 8.2: divisione in frammenti, testo del vettore, parole da cercare e fusione.</summary>
public class FrammentazioneTest
{
    private static IReadOnlyList<Frammentazione.Pezzo> Dividi(int? pagine, params PaginaTesto[] testi) =>
        Frammentazione.Dividi(new TestoEstratto { VersioneFile = "", PagineTotali = pagine, Pagine = testi });

    [Fact]
    public void I_frammenti_coprono_tutto_si_sovrappongono_e_non_spezzano_le_parole()
    {
        var parole = Enumerable.Range(0, 3000).Select(i => $"parola{i}" + (i % 40 == 39 ? "\n" : " ")).ToList();
        var pezzi = Dividi(1, new PaginaTesto(1, string.Concat(parole)));
        Assert.True(pezzi.Count > 15);
        Assert.Equal(Enumerable.Range(0, pezzi.Count), pezzi.Select(p => p.Ordine));
        Assert.All(pezzi, p => Assert.InRange(p.Testo.Length, 1, Frammentazione.Caratteri));
        Assert.All(pezzi.SkipLast(1), p => Assert.True(p.Testo.Length > Frammentazione.Caratteri / 2));

        var insiemi = pezzi.Select(p => p.Testo.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries)).ToList();
        var attese = parole.Select(p => p.Trim()).ToHashSet();
        Assert.All(insiemi, i => Assert.Subset(attese, i.ToHashSet()));
        Assert.Equal(attese, insiemi.SelectMany(i => i).ToHashSet());

        // Circa 80 token in comune tra un frammento e il successivo.
        Assert.All(insiemi.Zip(insiemi.Skip(1)), c => Assert.InRange(string.Join(' ', c.First.Intersect(c.Second)).Length, 200, Frammentazione.Sovrapposizione));
        Assert.Equal(pezzi, Dividi(1, new PaginaTesto(1, string.Concat(parole))));
    }

    [Fact]
    public void Un_frammento_non_attraversa_mai_due_pagine()
    {
        var pezzi = Dividi(4, new PaginaTesto(1, "Prima"), new PaginaTesto(2, " \n--- "), new PaginaTesto(3, new string('a', 1000) + " " + new string('b', 1000)), new PaginaTesto(4, "Quarta"));
        Assert.Equal([(0, 1), (1, 3), (2, 3), (3, 4)], pezzi.Select(p => (p.Ordine, p.Pagina!.Value)));
        Assert.Equal("Prima", pezzi[0].Testo);

        // Senza pagine vere il numero non si cita: un foglio, una nota, la descrizione di un'immagine.
        Assert.Equal([(null, "Spese")], Dividi(null, new PaginaTesto(2, "Totale", Nome: "Spese")).Select(p => (p.Pagina, p.Foglio)));
        Assert.Null(Assert.Single(Dividi(1, new PaginaTesto(2, "Un prato", OrigineTesto.Descrizione))).Pagina);
        Assert.Empty(Dividi(null));
    }

    [Fact]
    public void Un_testo_senza_spazi_si_divide_senza_rompere_i_caratteri()
    {
        var testo = "x" + string.Concat(Enumerable.Repeat("aa🌲", 3000));
        var pezzi = Dividi(null, new PaginaTesto(1, testo + "abc"));
        Assert.All(pezzi, p => Assert.False(char.IsLowSurrogate(p.Testo[0]) || char.IsHighSurrogate(p.Testo[^1])));
        Assert.Equal(testo.Length + 3, pezzi.Sum(p => p.Testo.Length));
        Assert.Equal(1001, Dividi(null, new PaginaTesto(1, new string('a', 1_800_000 + 1))).Count);
    }

    [Fact]
    public void Titolo_tipo_e_data_precedono_il_testo_del_vettore()
    {
        var contenuto = new Contenuto
        {
            Id = "C",
            FamigliaId = "F",
            Categoria = Categoria.Documento,
            Origine = Origine.File,
            Stato = StatoContenuto.Pronto,
            Titolo = "Bolletta\nluce",
            TipoDocumento = TipoDocumento.Bolletta,
            DataDocumento = new DateOnly(2026, 12, 10),
            DataRiferimento = default,
            CreatoDa = "M",
            CreatoIl = default,
            AggiornatoIl = default,
        };
        var pezzo = new Frammentazione.Pezzo(0, 1, "Totale 84,30", "Foglio1");
        Assert.Equal("Titolo: Bolletta luce\nTipo: bolletta\nData: 2026-12-10\nFoglio: Foglio1\n\nTotale 84,30", Frammentazione.PerVettore(contenuto, pezzo));
        Assert.Equal("Titolo: Bolletta luce\n\nTotale", Frammentazione.PerVettore(contenuto with { TipoDocumento = null, DataDocumento = null }, new(0, null, "Totale", null)));
        Assert.NotEqual(Frammentazione.Impronta("a", "testo"), Frammentazione.Impronta("b", "testo"));
        Assert.Equal("C-0003", Frammento.IdDi("C", 3));
    }

    [Theory]
    [InlineData("Quando è la festa della scuola?", "festa scuola")]
    [InlineData("Cosa devo comprare in farmacia secondo l'ultima ricetta di Giulia?", "comprare farmacia ultima ricetta giulia")]
    [InlineData("Quali spese mediche del 2026 posso portare al commercialista?", "spese mediche 2026 portare commercialista")]
    [InlineData("il 7 il 7 TV?!", "7 tv")]
    [InlineData("Dov'è la CU? E quant\u2019è l\u2019IVA dell'auto?", "cu iva auto")]
    [InlineData("All'asilo c'era un po' di caffe\u0300, cos'è?", "asilo caffè")]
    [InlineData("Quand'è la visita al Sant'Anna?", "visita sant anna")]
    [InlineData("la scritta 'all' tra apici", "scritta all apici")]
    [InlineData("?!", "")]
    public void Dalla_domanda_restano_le_parole_che_contano(string domanda, string attese) =>
        Assert.Equal(attese, string.Join(' ', TerminiRicerca.Di(domanda)));

    [Theory]
    [InlineData("spesa", "spese")]
    [InlineData("medica", "mediche")]
    [InlineData("bolletta", "bollette")]
    public void Singolare_e_plurale_hanno_la_stessa_radice(string uno, string altro) =>
        Assert.Equal(TerminiRicerca.Radice(uno), TerminiRicerca.Radice(altro));

    [Fact]
    public void La_fusione_premia_chi_compare_in_entrambe_le_classifiche()
    {
        Assert.Equal(12, TerminiRicerca.Di(string.Join(' ', Enumerable.Range(100, 50))).Count);
        Assert.Equal("lia", TerminiRicerca.Radice("lia"));
        Assert.Equal(["b", "a", "c", "d"], Fusione.Unisci(["a", "b"], ["c", "b", "d"]));
        Assert.Equal(["a", "b"], Fusione.Unisci(["a"], ["b"]));

        // Il termine raro vale più di quello comune.
        Assert.Equal(["tutti", "raro", "comune1", "comune2"], Fusione.PerTermini(
            [Trovati("comune2", [true, false]), Trovati("comune1", [true, false]), Trovati("raro", [false, true]), Trovati("tutti", [true, true])]));

        // Nel titolo vale meno che nel brano, ma più di niente.
        Assert.Equal(["b", "a", "c"], Fusione.PerTermini([Trovati("a", [false], true), Trovati("b", [true]), Trovati("c", [false])]));
        Assert.Empty(Fusione.PerTermini([]));

        static TerminiTrovati Trovati(string id, bool[] testo, bool titolo = false) => new(id, testo, [.. testo.Select(_ => titolo)]);
    }
}
