using Foresta.Domain;

namespace Foresta.Domain.Tests;

public class AgendaTest
{
    private static readonly DateTimeOffset Adesso = new(2026, 12, 25, 9, 0, 0, TimeSpan.Zero);

    private static DateOnly G(string giorno) => DateOnly.Parse(giorno, System.Globalization.CultureInfo.InvariantCulture);

    private static Evento Evento(string giorno, Ripetizione? ripetizione = null, string? fine = null) => new()
    {
        Id = "E",
        FamigliaId = "F",
        Stato = StatoEvento.Confermato,
        Tipo = TipoEvento.Evento,
        Titolo = "Prova",
        Giorno = G(giorno),
        GiornoFine = fine is null ? null : G(fine),
        Ripetizione = ripetizione,
        CreatoIl = Adesso,
    };

    private static Pagamento Pagamento(string id, StatoPagamento stato, string? contenuto = null) => new()
    {
        Id = id,
        FamigliaId = "F",
        Stato = stato,
        Fornitore = "Energia",
        FornitoreNormalizzato = "energia",
        ImportoCentesimi = 8430,
        AreaId = "area-bollette",
        Scadenza = G("2026-12-28"),
        ContenutoId = contenuto,
        CreatoIl = Adesso,
    };

    private static Pagamento Ricevuta => Pagamento("R", StatoPagamento.Proposto, "CR") with { PropostoPagato = true };

    private static void Viola(string codice, Action azione) => Assert.Equal(codice, Assert.Throws<RegolaViolata>(azione).Codice);

    [Theory] // F-CAL-04: si conta sempre dal giorno di partenza.
    [InlineData("2027-01-31", Frequenza.Mese, null, "2027-02-01", "2027-04-30", "2027-02-28 2027-03-31 2027-04-30")]
    [InlineData("2028-01-30", Frequenza.Mese, null, "2028-02-01", "2028-03-31", "2028-02-29 2028-03-30")]
    [InlineData("2028-02-29", Frequenza.Anno, null, "2031-01-01", "2032-12-31", "2031-02-28 2032-02-29")]
    [InlineData("2027-01-31", Frequenza.Settimana, null, "2027-02-08", "2027-02-14", "2027-02-14")]
    [InlineData("2027-01-31", Frequenza.Settimana, null, "2027-01-01", "2027-02-07", "2027-01-31 2027-02-07")]
    [InlineData("2027-01-31", Frequenza.Mese, "2027-03-31", "2027-01-01", "2027-12-31", "2027-01-31 2027-02-28 2027-03-31")]
    [InlineData("2027-01-31", Frequenza.Mese, "2027-03-30", "2027-01-01", "2027-12-31", "2027-01-31 2027-02-28")]
    [InlineData("2027-01-31", null, null, "2027-01-01", "2027-12-31", "2027-01-31")]
    [InlineData("2027-01-31", null, null, "2027-02-01", "2027-12-31", "")]
    [InlineData("1900-01-31", Frequenza.Mese, null, "2200-02-01", "2200-02-28", "2200-02-28")]
    public void Ricorrenze(string giorno, Frequenza? ogni, string? finoAl, string dal, string al, string attesi)
    {
        var evento = Evento(giorno, ogni is { } o ? new Ripetizione(o, finoAl is null ? null : G(finoAl)) : null);
        Assert.Equal(attesi.Split(' ', StringSplitOptions.RemoveEmptyEntries).Select(G), evento.Occorrenze(G(dal), G(al)));
    }

    [Theory] // F-CAL-01: un evento già cominciato c'è, con il suo giorno di inizio.
    [InlineData(null, "2027-01-12", "2027-01-20", "2027-01-10")]
    [InlineData(null, "2027-01-15", "2027-01-20", "2027-01-10")]
    [InlineData(null, "2027-01-16", "2027-01-20", "")]
    [InlineData(null, "2027-01-01", "2027-01-10", "2027-01-10")]
    [InlineData(null, "2027-01-01", "2027-01-09", "")]
    [InlineData(Frequenza.Mese, "2027-03-14", "2027-04-10", "2027-03-10 2027-04-10")]
    [InlineData(Frequenza.Settimana, "2027-01-22", "2027-01-23", "2027-01-17")]
    public void Eventi_di_piu_giorni(Frequenza? ogni, string dal, string al, string attesi)
    {
        var evento = Evento("2027-01-10", ogni is { } o ? new Ripetizione(o) : null, "2027-01-15");
        Assert.Equal(attesi.Split(' ', StringSplitOptions.RemoveEmptyEntries).Select(G), evento.Occorrenze(G(dal), G(al)));
    }

    [Theory] // F-CAL-04: la prima non ancora finita; se sono finite tutte, l'ultima
    [InlineData("2020-12-29", null, null, null, "2026-12-25", "2020-12-29")]
    [InlineData("2027-03-01", null, null, null, "2026-12-25", "2027-03-01")]
    [InlineData("2020-12-29", null, Frequenza.Anno, null, "2026-12-25", "2026-12-29")]
    [InlineData("2020-12-29", null, Frequenza.Anno, null, "2026-12-29", "2026-12-29")]
    [InlineData("2020-12-29", null, Frequenza.Anno, null, "2026-12-30", "2027-12-29")]
    [InlineData("2027-03-01", null, Frequenza.Settimana, null, "2026-12-25", "2027-03-01")]
    [InlineData("2026-12-21", "2026-12-23", Frequenza.Settimana, null, "2026-12-30", "2026-12-28")] // Cominciata e non finita.
    [InlineData("2026-12-21", "2026-12-23", Frequenza.Settimana, null, "2026-12-31", "2027-01-04")]
    [InlineData("2026-01-31", null, Frequenza.Mese, "2026-07-15", "2026-12-25", "2026-06-30")]
    [InlineData("2026-01-31", null, Frequenza.Mese, "2026-06-30", "2026-12-25", "2026-06-30")]
    [InlineData("2020-02-29", null, Frequenza.Anno, "2024-02-28", "2026-12-25", "2023-02-28")]
    [InlineData("2026-03-02", null, Frequenza.Anno, "2026-05-01", "2026-12-25", "2026-03-02")]
    [InlineData("2026-12-21", null, Frequenza.Settimana, "2026-12-28", "2026-12-25", "2026-12-28")]
    public void Prossima(string giorno, string? giornoFine, Frequenza? ogni, string? finoAl, string oggi, string attesa) =>
        Assert.Equal(G(attesa), Evento(giorno, ogni is { } o ? new Ripetizione(o, finoAl is null ? null : G(finoAl)) : null, giornoFine).Prossima(G(oggi)));

    [Theory] // SPEC 7.6
    [InlineData(2025, null, "2026-12-25", "2024-01-01", "2024-12-31")] // Finito, anche se quello prima è bisestile.
    [InlineData(2026, null, "2026-12-25", "2025-01-01", "2025-12-25")]
    [InlineData(2028, null, "2028-02-29", "2027-01-01", "2027-02-28")]
    [InlineData(2029, null, "2029-02-28", "2028-01-01", "2028-02-28")]
    [InlineData(2027, null, "2026-12-25", "2026-01-01", "2026-12-31")] // Non ancora cominciato.
    [InlineData(2026, null, "2026-01-01", "2025-01-01", "2025-01-01")]
    [InlineData(2026, null, "2026-12-31", "2025-01-01", "2025-12-31")]
    [InlineData(2026, 11, "2026-12-25", "2026-10-01", "2026-10-31")]
    [InlineData(2026, 12, "2026-12-25", "2026-11-01", "2026-11-25")]
    [InlineData(2026, 12, "2026-12-31", "2026-11-01", "2026-11-30")]
    [InlineData(2027, 3, "2027-03-30", "2027-02-01", "2027-02-28")]
    [InlineData(2027, 1, "2027-01-10", "2026-12-01", "2026-12-10")]
    public void Periodo_precedente(int anno, int? mese, string oggi, string dal, string al) =>
        Assert.Equal(new Periodo(G(dal), G(al)), Periodo.Precedente(anno, mese, G(oggi)));

    [Theory] // F-CHA-01: un periodo qualsiasi, con le scadenze future già note se manca oggi
    [InlineData("2027-01-01", "2027-01-31", true, null, "2026-01-01", "2026-01-31")]
    [InlineData("2027-01-01", "2027-01-31", true, "2027-01-10", "2026-01-01", "2026-01-10")]
    [InlineData("2028-02-01", "2028-02-29", true, null, "2027-02-01", "2027-02-28")]
    [InlineData("2029-02-01", "2029-02-28", true, null, "2028-02-01", "2028-02-29")]
    [InlineData("2027-03-01", "2027-03-31", false, "2027-12-25", "2027-02-01", "2027-02-28")]
    [InlineData("2027-03-10", "2027-03-20", false, null, "2027-02-10", "2027-02-20")]
    [InlineData("2025-02-28", "2025-02-28", true, null, "2024-02-28", "2024-02-28")]
    [InlineData("2028-02-29", "2028-02-29", true, null, "2027-02-28", "2027-02-28")]
    [InlineData("2027-02-28", "2027-02-28", false, null, "2027-01-28", "2027-01-28")]
    public void Periodo_precedente_di_uno_qualsiasi(string dal, string al, bool anno, string? oggi, string primaDal, string primaAl) =>
        Assert.Equal(new Periodo(G(primaDal), G(primaAl)), Periodo.Precedente(new Periodo(G(dal), G(al)), anno, oggi is null ? null : G(oggi)));

    [Fact] // F-CAL-02, F-HOM-05
    public void Una_proposta_di_evento_si_decide_una_volta()
    {
        var proposta = Evento("2027-01-10") with { Stato = StatoEvento.Proposto, ContenutoId = "C" };
        var confermata = proposta.Decidi(true, "M", Adesso);
        Assert.Equal((StatoEvento.Confermato, "M", Adesso), (confermata.Stato, confermata.DecisoDa, confermata.DecisoIl));
        Assert.Same(confermata, confermata.Decidi(true, "N", Adesso.AddDays(1)));
        Viola("gia_deciso", () => confermata.Decidi(false, "N", Adesso));
        Viola("gia_deciso", () => proposta.Decidi(false, "M", Adesso).Decidi(true, "N", Adesso));
        Viola("stato_non_compatibile", () => proposta.Elimina(Adesso).Decidi(true, "M", Adesso));
        Assert.Equal(proposta with { Toccata = true }, confermata.Riproponi());

        var aMano = confermata with { CreatoDa = "M" };
        Viola("stato_non_compatibile", () => aMano.Riproponi());
        Viola("stato_non_compatibile", () => aMano.Decidi(true, "M", Adesso));
    }

    [Fact] // F-PAG-03, F-PAG-04
    public void Pagamento_dalla_proposta_al_pagato()
    {
        var proposta = Pagamento("P", StatoPagamento.Proposto, "C");
        Assert.False(proposta.InRitardo(G("2026-12-29")));

        var daPagare = proposta.ConfermaDaPagare("M", Adesso);
        Assert.False(daPagare.InRitardo(G("2026-12-28")));
        Assert.True(daPagare.InRitardo(G("2026-12-29")));

        var pagato = daPagare.SegnaPagato("M", G("2027-01-02"));
        Assert.Equal((2027, 1), (pagato.AnnoPagamento, pagato.MesePagamento));
        Assert.False(pagato.InRitardo(G("2027-02-01")));
        Assert.Equal(daPagare, pagato.AnnullaPagato());
        Assert.Equal(daPagare, daPagare.AnnullaPagato());

        // Chi ripete la conferma dopo che qualcuno ha pagato non trova un'altra decisione.
        Assert.True(pagato.GiaDeciso(EsitoProposta.DaPagare));
        Viola("gia_deciso", () => pagato.GiaDeciso(EsitoProposta.Pagato));
        Assert.Equal(proposta with { Toccata = true }, pagato.Riproponi());

        Viola("stato_non_compatibile", () => proposta.SegnaPagato("M", G("2027-01-02")));
        Viola("stato_non_compatibile", () => proposta.Scarta("M", Adesso).SegnaPagato("M", G("2027-01-02")));
        Viola("stato_non_compatibile", () => daPagare.Elimina(Adesso).SegnaPagato("M", G("2027-01-02")));
    }

    [Fact] // F-PAG-05
    public void Una_ricevuta_si_abbina_e_si_scioglie()
    {
        var daPagare = Pagamento("P", StatoPagamento.DaPagare, "C");
        var (ricevuta, pagato) = Ricevuta.Abbina(daPagare, "M", Adesso, "M", G("2026-12-24"));
        Assert.Equal((StatoPagamento.Scartato, "P"), (ricevuta.Stato, ricevuta.AbbinatoA));
        Assert.Equal((StatoPagamento.Pagato, "CR", "R"), (pagato.Stato, pagato.RicevutaContenutoId, pagato.AbbinatoCon));
        Assert.True(ricevuta.GiaDeciso(EsitoProposta.Abbina));
        Viola("gia_deciso", () => ricevuta.GiaDeciso(EsitoProposta.Scarta));

        Assert.Equal(Ricevuta with { Toccata = true }, ricevuta.Riproponi());
        Assert.Equal(daPagare, pagato.SciogliAbbinamento(ricevuta));

        // Corretto a mano: chi e quando, un'altra ricevuta, di nuovo da pagare e di nuovo pagato.
        Assert.Equal(daPagare.SegnaPagato("N", G("2026-12-20")), pagato.SegnaPagato("N", G("2026-12-20")).SciogliAbbinamento(ricevuta));
        Assert.Equal(daPagare, pagato.SegnaPagato("M", G("2026-12-24")).SciogliAbbinamento(ricevuta));
        Assert.Equal(daPagare, pagato.AnnullaPagato().SciogliAbbinamento(ricevuta));
        Assert.Same(pagato, pagato.SciogliAbbinamento(ricevuta with { Id = "ALTRA" }));
        Assert.Equal(daPagare with { RicevutaContenutoId = "ALTRA" }, pagato.ConRicevuta("ALTRA").SciogliAbbinamento(ricevuta));
        var dinuovo = pagato.AnnullaPagato().SegnaPagato("N", G("2026-12-20"));
        Assert.Equal(dinuovo with { RicevutaContenutoId = null, AbbinatoCon = null }, dinuovo.SciogliAbbinamento(ricevuta));
    }

    [Fact] // F-PAG-05
    public void Si_abbina_solo_una_ricevuta_con_stesso_fornitore_e_importo()
    {
        var altro = Pagamento("P", StatoPagamento.DaPagare, "C");
        Assert.True(Ricevuta.SiAbbinaA(altro));
        Assert.All(
            [
                altro with { ImportoCentesimi = 8431 },
                altro with { FornitoreNormalizzato = "acqua" },
                altro with { Valuta = "CHF" },
                altro with { Stato = StatoPagamento.Pagato },
                altro with { RicevutaContenutoId = "X" },
                altro with { ContenutoId = "CR" },
                altro.Elimina(Adesso),
            ],
            p => Assert.False(Ricevuta.SiAbbinaA(p)));
        Assert.False((Ricevuta with { PropostoPagato = false }).SiAbbinaA(altro));
        Assert.False((Ricevuta with { FornitoreNormalizzato = null }).SiAbbinaA(altro with { FornitoreNormalizzato = null }));
    }

    [Fact] // F-PAG-05, SPEC 7.6
    public void Una_ricevuta_si_abbina_anche_a_un_pagamento_gia_segnato_a_mano()
    {
        var ricevuta = Ricevuta with { CreatoIl = new DateTimeOffset(2026, 12, 23, 10, 0, 0, TimeSpan.Zero) };
        var daPagare = Pagamento("P", StatoPagamento.DaPagare, "C");
        var aMano = daPagare.SegnaPagato("N", G("2026-12-20"));
        var (scartata, abbinato) = ricevuta.Abbina(aMano, "M", Adesso, "M", G("2026-12-23"));
        Assert.Equal(aMano with { RicevutaContenutoId = "CR", AbbinatoCon = "R" }, abbinato);
        Assert.Equal((StatoPagamento.Scartato, "P"), (scartata.Stato, scartata.AbbinatoA));
        Assert.Equal(aMano, abbinato.SciogliAbbinamento(scartata));

        // 60 giorni prima dell'arrivo della ricevuta, e anche dopo.
        Assert.True(ricevuta.SiAbbinaA(daPagare.SegnaPagato("N", G("2026-10-24"))));
        Assert.True(ricevuta.SiAbbinaA(daPagare.SegnaPagato("N", G("2027-03-01"))));
        Assert.False(ricevuta.SiAbbinaA(daPagare.SegnaPagato("N", G("2026-10-23"))));

        // Chi è nato da una ricevuta, o è pagato perché ne ha ricevuta una, non è stato segnato a mano.
        Assert.False(ricevuta.SiAbbinaA(aMano with { PropostoPagato = true }));
        Assert.False(ricevuta.SiAbbinaA(ricevuta.Abbina(daPagare, "M", Adesso, "M", G("2026-12-23")).Abbinato with { RicevutaContenutoId = null }));
        Assert.False(ricevuta.SiAbbinaA(aMano with { RicevutaContenutoId = "X" }));
        Assert.False(ricevuta.SiAbbinaA(aMano with { ImportoCentesimi = 8431 }));
        Assert.False(ricevuta.SiAbbinaA(aMano.Elimina(Adesso)));
    }

    [Fact] // F-ELI-01, F-ELI-02, F-ELI-04
    public void Eliminare_da_soli_e_con_il_contenuto_sono_cose_diverse()
    {
        var pagamento = Pagamento("P", StatoPagamento.DaPagare, "C") with { Citazione = "da pagare", RicevutaContenutoId = "CR" };
        Assert.Equal(pagamento, pagamento.Elimina(Adesso, "C").Riporta("C"));
        Assert.NotNull(pagamento.Elimina(Adesso).Riporta("C").EliminatoIl);
        Assert.Null(pagamento.Elimina(Adesso, "C").Ripristina().EliminatoIl);

        Assert.True(pagamento.Elimina(Adesso).DaCancellare(Adesso.AddDays(30)));
        Assert.False(pagamento.Elimina(Adesso).DaCancellare(Adesso.AddDays(30).AddTicks(-1)));
        Assert.False(pagamento.Elimina(Adesso, "C").DaCancellare(Adesso.AddDays(40)));
        Assert.False(pagamento.DaCancellare(Adesso.AddDays(40)));

        Assert.Equal(pagamento with { ContenutoId = null, Citazione = null }, pagamento.Sciogli("C"));
        Assert.Equal(pagamento with { RicevutaContenutoId = null }, pagamento.Sciogli("CR"));
    }
}
