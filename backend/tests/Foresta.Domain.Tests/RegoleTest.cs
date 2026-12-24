using Foresta.Domain;

namespace Foresta.Domain.Tests;

public class RegoleTest
{
    private static readonly DateTimeOffset Adesso = new(2026, 12, 23, 21, 10, 0, TimeSpan.Zero);

    private static Contenuto Contenuto(
        StatoContenuto stato = StatoContenuto.InElaborazione, Categoria categoria = Categoria.Documento) => new()
        {
            Id = Identificativo.Nuovo(Adesso),
            FamigliaId = "F",
            Categoria = categoria,
            Origine = Origine.File,
            Stato = stato,
            Titolo = "Prova",
            DataRiferimento = Adesso,
            CreatoDa = "M",
            CreatoIl = Adesso,
            AggiornatoIl = Adesso,
        };

    private static DomandaVerifica Domanda(string campo) => new(campo, campo, "?", []);

    private static Membro Membro(string id, Ruolo? ruolo) => new()
    {
        Id = id,
        FamigliaId = "F",
        Nome = id,
        Colore = Colore.Sole,
        UtenteId = ruolo is null ? null : $"u-{id}",
        Ruolo = ruolo,
    };

    private static void Viola(string codice, Action azione) =>
        Assert.Equal(codice, Assert.Throws<RegolaViolata>(azione).Codice);

    [Fact]
    public void Ulid_valido_e_ordinato_nel_tempo()
    {
        var primo = Identificativo.Nuovo(Adesso);
        var dopo = Identificativo.Nuovo(Adesso.AddMilliseconds(1));

        Assert.True(Identificativo.Valido(primo));
        Assert.True(string.CompareOrdinal(primo, dopo) < 0);
        Assert.StartsWith("01ARYZ6S41", Identificativo.Nuovo(DateTimeOffset.FromUnixTimeMilliseconds(1469918176385)));
        Assert.Equal(Identificativo.DaChiave("google-1"), Identificativo.DaChiave("google-1"));
        Assert.NotEqual(Identificativo.DaChiave("google-1"), Identificativo.DaChiave("google-2"));
        Assert.True(Identificativo.Valido(Identificativo.DaChiave("google-1")));
        Assert.False(Identificativo.Valido("01JFRX"));
        Assert.False(Identificativo.Valido(new string('U', 26)));
    }

    [Fact] // F-CAT-03
    public void Senza_dubbi_pronto_con_dubbi_da_verificare()
    {
        Assert.Equal(StatoContenuto.Pronto, Contenuto().ConcludiElaborazione([], Adesso).Stato);

        var incerto = Contenuto().ConcludiElaborazione([Domanda("personeIds"), Domanda("scadenza")], Adesso);
        Assert.Equal(StatoContenuto.DaVerificare, incerto.Stato);
        Assert.Equal("personeIds", incerto.DomandaVerifica?.Campo);

        var unaRisposta = incerto.RegistraCorrezione(["personeIds"], Adesso);
        Assert.Equal("scadenza", unaRisposta.DomandaVerifica?.Campo);
        Assert.Equal(StatoContenuto.DaVerificare, unaRisposta.Stato);
        Assert.Equal(StatoContenuto.Pronto, unaRisposta.RegistraCorrezione(["scadenza"], Adesso).Stato);
    }

    [Fact] // SPEC 8.3
    public void Una_nota_non_diventa_mai_da_verificare() =>
        Assert.Equal(
            StatoContenuto.Pronto,
            Contenuto(categoria: Categoria.Nota).ConcludiElaborazione([Domanda("personeIds")], Adesso).Stato);

    [Fact] // F-CAT-05
    public void Un_campo_corretto_non_genera_altre_domande()
    {
        var corretto = Contenuto() with { CampiCorretti = ["personeIds"] };
        Assert.Equal(StatoContenuto.Pronto, corretto.ConcludiElaborazione([Domanda("personeIds")], Adesso).Stato);
    }

    [Fact] // SPEC 8.1
    public void Una_sola_esecuzione_per_volta_ha_il_contenuto()
    {
        var preso = Contenuto().PrendiInCarico("A", Adesso.AddMinutes(10), Adesso);
        Assert.True(preso.PresoDa("A"));
        Viola("stato_non_compatibile", () => preso.PrendiInCarico("B", Adesso.AddMinutes(20), Adesso.AddMinutes(9)));
        var passato = preso.PrendiInCarico("B", Adesso.AddMinutes(20), Adesso.AddMinutes(10));
        Assert.False(passato.PresoDa("A"));
        Assert.Equal((2, 2), (passato.Elaborazione.Tentativi, passato.Elaborazione.TentativiInvio));

        // Un rinvio non è un tentativo; un nuovo invio riparte da zero ma il totale resta.
        Assert.Equal(1, passato.Rilascia(contaTentativo: false, Adesso, Adesso).Elaborazione.TentativiInvio);
        var inviato = passato.SegnaErrore(ErroreElaborazione.Sconosciuto, Adesso).AvviaElaborazione(Adesso);
        Assert.Equal((2, 0, null), (inviato.Elaborazione.Tentativi, inviato.Elaborazione.TentativiInvio, inviato.Elaborazione.Presa));
        Viola("stato_non_compatibile", () => Contenuto().Elimina("M", Adesso).PrendiInCarico("A", Adesso, Adesso));
    }

    [Fact] // F-CAT-06
    public void Riprovare_cancella_l_errore_precedente()
    {
        var fallito = Contenuto().SegnaErrore(ErroreElaborazione.FileIlleggibile, Adesso);
        Assert.Equal(ErroreElaborazione.FileIlleggibile, fallito.Elaborazione.Errore);

        var riprovato = fallito.AvviaElaborazione(Adesso);
        Assert.Equal((PassoElaborazione.InCoda, (ErroreElaborazione?)null), (riprovato.Elaborazione.Passo, riprovato.Elaborazione.Errore));
        Assert.Null(riprovato.ConcludiElaborazione([], Adesso).Elaborazione.Passo);
    }

    [Theory]
    [InlineData(StatoContenuto.Pronto)]
    [InlineData(StatoContenuto.Errore)]
    [InlineData(StatoContenuto.InElaborazione)]
    public void Cambiare_il_testo_rielabora_solo_le_note(StatoContenuto stato)
    {
        var nota = Contenuto(stato, Categoria.Nota).ModificaTestoNota("nuovo", Adesso);
        Assert.Equal((StatoContenuto.InElaborazione, "nuovo"), (nota.Stato, nota.Testo));
        Viola("stato_non_compatibile", () => Contenuto(stato).ModificaTestoNota("nuovo", Adesso));
    }

    [Fact]
    public void Una_chiave_di_idempotenza_vale_per_una_sola_richiesta()
    {
        var fatta = new RichiestaEseguita { Id = "k", UtenteId = "u", Operazione = "creaArea", HashCorpo = "h", RisorsaId = "r" };
        fatta.VerificaStessaRichiesta("creaArea", "h");
        Viola("chiave_riutilizzata", () => fatta.VerificaStessaRichiesta("creaArea", "altro"));
        Viola("chiave_riutilizzata", () => fatta.VerificaStessaRichiesta("creaMembro", "h"));
    }

    [Fact] // F-ELI-02
    public void Il_ripristino_recupera_lo_stato_e_il_cestino_dura_30_giorni()
    {
        var eliminato = Contenuto(StatoContenuto.DaVerificare).Elimina("M", Adesso);

        Assert.False(eliminato.DaCancellare(Adesso.AddDays(30).AddTicks(-1)));
        Assert.True(eliminato.DaCancellare(Adesso.AddDays(30)));
        Assert.False(Contenuto().DaCancellare(Adesso.AddYears(1)));
        var ripristinato = eliminato.Ripristina(Adesso);
        Assert.Equal(StatoContenuto.DaVerificare, ripristinato.Stato);
        Assert.Null(ripristinato.EliminatoIl);
    }

    [Fact]
    public void Nel_cestino_non_si_elabora_e_non_si_corregge()
    {
        foreach (var stato in new[] { StatoContenuto.InCaricamento, StatoContenuto.Errore })
        {
            Viola("stato_non_compatibile", () => Contenuto(stato).Elimina("M", Adesso).AvviaElaborazione(Adesso));
        }

        Viola("stato_non_compatibile", () => Contenuto(StatoContenuto.Pronto).Elimina("M", Adesso).RegistraCorrezione(["titolo"], Adesso));
    }

    [Fact] // F-NUC-09, F-NUC-12
    public void Resta_sempre_un_amministratore()
    {
        Membro[] uno = [Membro("a", Ruolo.Amministratore), Membro("b", Ruolo.Membro), Membro("c", null)];
        Viola("ultimo_amministratore", () => RegoleMembri.Rimuovi(uno, "a", Adesso));
        Viola("ultimo_amministratore", () => RegoleMembri.CambiaRuolo(uno, "a", Ruolo.Membro));
        Viola("stato_non_compatibile", () => RegoleMembri.CambiaRuolo(uno, "c", Ruolo.Amministratore));

        Membro[] due = [uno[0], RegoleMembri.CambiaRuolo(uno, "b", Ruolo.Amministratore), uno[2]];
        var rimosso = RegoleMembri.Rimuovi(due, "a", Adesso);
        Assert.Equal(("a", (string?)null), (rimosso.Nome, rimosso.UtenteId));
        Viola("ultimo_amministratore", () => RegoleMembri.Rimuovi([rimosso, due[1], due[2]], "b", Adesso));
        Assert.Equal(Ruolo.Membro, RegoleMembri.CambiaRuolo(due, "a", Ruolo.Membro).Ruolo);
    }

    [Fact] // F-NUC-10
    public void Altro_esiste_sempre_e_non_si_archivia()
    {
        Assert.Equal(7, Area.Iniziali("F").Count);
        var scelte = Area.Iniziali("F", ["area-auto"]);
        Assert.Equal(["area-auto", "area-altro"], scelte.Select(a => a.Id));
        Assert.True(scelte[0].Archivia().Archiviata);
        Viola("area_protetta", () => scelte[1].Archivia());
    }

    [Fact] // F-PAG-03, F-PAG-04
    public void Pagamento_dalla_proposta_al_pagato()
    {
        var proposta = new Pagamento
        {
            Id = "P",
            FamigliaId = "F",
            Stato = StatoPagamento.Proposto,
            Fornitore = "Energia",
            FornitoreNormalizzato = "energia",
            ImportoCentesimi = 8430,
            AreaId = "area-bollette",
            Scadenza = new DateOnly(2026, 12, 28),
        };
        Assert.False(proposta.InRitardo(new DateOnly(2026, 12, 29)));

        var daPagare = proposta.Conferma();
        Assert.False(daPagare.InRitardo(new DateOnly(2026, 12, 28)));
        Assert.True(daPagare.InRitardo(new DateOnly(2026, 12, 29)));

        var pagato = daPagare.SegnaPagato("M", new DateOnly(2027, 1, 2));
        Assert.Equal((2027, 1), (pagato.AnnoPagamento, pagato.MesePagamento));
        Assert.False(pagato.InRitardo(new DateOnly(2027, 2, 1)));
        Assert.Equal(daPagare, pagato.AnnullaPagato());
        Viola("stato_non_compatibile", () => proposta.Scarta().SegnaPagato("M", new DateOnly(2027, 1, 2)));
    }

    [Fact] // F-CAL-04
    public void Ripetizioni_a_fine_mese_e_negli_anni_bisestili()
    {
        var evento = new Evento
        {
            Id = "E",
            FamigliaId = "F",
            Stato = StatoEvento.Confermato,
            Tipo = TipoEvento.Evento,
            Titolo = "Prova",
            Inizio = new DateTime(2027, 1, 31, 9, 0, 0),
            Ripetizione = Ripetizione.Mensile,
        };
        Assert.Equal(
            [new DateOnly(2027, 2, 28), new DateOnly(2027, 3, 31), new DateOnly(2027, 4, 30)],
            evento.Occorrenze(new DateOnly(2027, 2, 1), new DateOnly(2027, 4, 30)));

        var bisestile = evento with { Inizio = new DateTime(2028, 2, 29), Ripetizione = Ripetizione.Annuale };
        Assert.Equal(
            [new DateOnly(2031, 2, 28), new DateOnly(2032, 2, 29)],
            bisestile.Occorrenze(new DateOnly(2031, 1, 1), new DateOnly(2032, 12, 31)));

        var settimanale = evento with { Ripetizione = Ripetizione.Settimanale };
        Assert.Equal([new DateOnly(2027, 2, 14)], settimanale.Occorrenze(new DateOnly(2027, 2, 8), new DateOnly(2027, 2, 14)));

        var gita = evento with { Inizio = new DateTime(2027, 1, 10), Fine = new DateTime(2027, 1, 15), Ripetizione = null };
        Assert.Equal([new DateOnly(2027, 1, 10)], gita.Occorrenze(new DateOnly(2027, 1, 12), new DateOnly(2027, 1, 20)));
        Assert.Single(gita.Occorrenze(new DateOnly(2027, 1, 15), new DateOnly(2027, 1, 20)));
        Assert.Empty(gita.Occorrenze(new DateOnly(2027, 1, 16), new DateOnly(2027, 1, 20)));
        var gitaMensile = gita with { Ripetizione = Ripetizione.Mensile };
        Assert.Equal([new DateOnly(2027, 3, 10)], gitaMensile.Occorrenze(new DateOnly(2027, 3, 14), new DateOnly(2027, 3, 20)));

        var unico = evento with { Ripetizione = null };
        Assert.Single(unico.Occorrenze(new DateOnly(2027, 1, 1), new DateOnly(2027, 12, 31)));
        Assert.Empty(unico.Occorrenze(new DateOnly(2027, 2, 1), new DateOnly(2027, 12, 31)));
    }

    [Fact] // F-NUC-05
    public void Invito_vale_fino_alla_scadenza()
    {
        var invito = new Invito
        {
            Id = "I",
            Email = Invito.NormalizzaEmail(" Paola@Example.com "),
            FamigliaId = "F",
            Nome = "Paola",
            Colore = Colore.Cielo,
            InvitatoDa = "M",
            ScadeIl = Adesso + Invito.Durata,
            Ttl = 1,
        };
        Assert.Equal("paola@example.com", invito.Email);
        Assert.True(invito.Valido(Adesso.AddDays(6)));
        Assert.False(invito.Valido(Adesso.AddDays(7)));
        Assert.False((invito with { Stato = StatoInvito.Revocato }).Valido(Adesso));
    }
}
