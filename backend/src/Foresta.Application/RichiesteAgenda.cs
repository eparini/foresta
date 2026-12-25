using Foresta.Domain;

namespace Foresta.Application;

// Corpi delle richieste su eventi e pagamenti, con i nomi di contracts/openapi.yaml.

public sealed record NuovoEvento(
    string Titolo,
    DateOnly Giorno,
    TipoEvento Tipo = TipoEvento.Evento,
    TimeOnly? Ora = null,
    DateOnly? GiornoFine = null,
    TimeOnly? OraFine = null,
    Ripetizione? Ripetizione = null,
    IReadOnlyList<string>? PersoneIds = null,
    IReadOnlyList<string>? AreeIds = null)
{
    internal Evento Convalida(string famigliaId, DateTimeOffset adesso)
    {
        var convalida = new Convalida();
        var evento = new Evento
        {
            Id = "",
            FamigliaId = famigliaId,
            Stato = StatoEvento.Confermato,
            Tipo = Tipo,
            Titolo = convalida.Testo("titolo", Titolo, 200),
            Giorno = Giorno,
            Ora = Ora,
            GiornoFine = GiornoFine,
            OraFine = OraFine,
            Ripetizione = Ripetizione,
            PersoneIds = PersoneIds ?? [],
            AreeIds = AreeIds ?? [],
            CreatoIl = adesso,
        };
        convalida.Tempi(evento);
        convalida.Concludi();
        return evento;
    }
}

/// <summary>Un campo nullo non è stato inviato e resta com'è.</summary>
public sealed record ModificaEvento(
    string? Titolo = null,
    TipoEvento? Tipo = null,
    DateOnly? Giorno = null,
    TimeOnly? Ora = null,
    DateOnly? GiornoFine = null,
    TimeOnly? OraFine = null,
    Ripetizione? Ripetizione = null,
    IReadOnlyList<string>? PersoneIds = null,
    IReadOnlyList<string>? AreeIds = null,
    IReadOnlyList<string>? CampiDaAzzerare = null)
{
    /// <summary>Si controlla il risultato: spostare solo il giorno può scavalcare quello di fine.</summary>
    internal Evento Applica(Evento evento)
    {
        var convalida = new Convalida();
        var vuoti = convalida.CampiModificati(CampiDaAzzerare, ["ora", "giornoFine", "oraFine", "ripetizione"],
        [
            ("titolo", Titolo), ("tipo", Tipo), ("giorno", Giorno), ("ora", Ora), ("giornoFine", GiornoFine), ("oraFine", OraFine),
            ("ripetizione", Ripetizione), ("personeIds", PersoneIds), ("areeIds", AreeIds),
        ]);
        var nuovo = evento with
        {
            Titolo = Titolo is null ? evento.Titolo : convalida.Testo("titolo", Titolo, 200),
            Tipo = Tipo ?? evento.Tipo,
            Giorno = Giorno ?? evento.Giorno,
            Ora = vuoti.Contains("ora") ? null : Ora ?? evento.Ora,
            GiornoFine = vuoti.Contains("giornoFine") ? null : GiornoFine ?? evento.GiornoFine,
            OraFine = vuoti.Contains("oraFine") ? null : OraFine ?? evento.OraFine,
            Ripetizione = vuoti.Contains("ripetizione") ? null : Ripetizione ?? evento.Ripetizione,
            PersoneIds = PersoneIds ?? evento.PersoneIds,
            AreeIds = AreeIds ?? evento.AreeIds,

            // Una data scelta da una persona non è più dedotta.
            DataCerta = evento.DataCerta || Giorno is not null,
            Toccata = true,
        };
        convalida.Tempi(nuovo);
        convalida.Concludi();
        return nuovo;
    }
}

public sealed record DatiPagato(string? PagatoDa = null, DateOnly? PagatoIl = null);

public sealed record NuovoPagamento(
    long ImportoCentesimi,
    string AreaId,
    string? Fornitore = null,
    string? Causale = null,
    DateOnly? Scadenza = null,
    DateOnly? PeriodoDa = null,
    DateOnly? PeriodoA = null,
    IReadOnlyList<string>? PersoneIds = null,
    DatiPagato? Pagato = null)
{
    internal Pagamento Convalida(string famigliaId, DateTimeOffset adesso)
    {
        var convalida = new Convalida();
        var fornitore = Fornitore is null ? null : convalida.Testo("fornitore", Fornitore, 200);
        var pagamento = new Pagamento
        {
            Id = "",
            FamigliaId = famigliaId,
            Stato = StatoPagamento.DaPagare,
            Fornitore = fornitore,
            FornitoreNormalizzato = fornitore is null ? null : Riscontri.Normalizza(fornitore),
            Causale = Causale is null ? null : convalida.Testo("causale", Causale, 200),
            ImportoCentesimi = ImportoCentesimi,
            Scadenza = Scadenza,
            PeriodoDa = PeriodoDa,
            PeriodoA = PeriodoA,
            AreaId = AreaId,
            PersoneIds = PersoneIds ?? [],
            CreatoIl = adesso,
        };
        convalida.Dati(pagamento);
        convalida.Concludi();
        return pagamento;
    }
}

/// <summary>Un campo nullo non è stato inviato e resta com'è.</summary>
public sealed record ModificaPagamento(
    string? Fornitore = null,
    string? Causale = null,
    long? ImportoCentesimi = null,
    DateOnly? Scadenza = null,
    DateOnly? PeriodoDa = null,
    DateOnly? PeriodoA = null,
    string? AreaId = null,
    IReadOnlyList<string>? PersoneIds = null,
    string? PagatoDa = null,
    DateOnly? PagatoIl = null,
    IReadOnlyList<string>? CampiDaAzzerare = null)
{
    /// <summary>`pagatoDa` e `pagatoIl` li applica il servizio, che sa che giorno è.</summary>
    internal Pagamento Applica(Pagamento pagamento)
    {
        var convalida = new Convalida();
        var vuoti = convalida.CampiModificati(CampiDaAzzerare, ["fornitore", "causale", "scadenza", "periodoDa", "periodoA"],
        [
            ("fornitore", Fornitore), ("causale", Causale), ("importoCentesimi", ImportoCentesimi), ("scadenza", Scadenza), ("periodoDa", PeriodoDa),
            ("periodoA", PeriodoA), ("areaId", AreaId), ("personeIds", PersoneIds), ("pagatoDa", PagatoDa), ("pagatoIl", PagatoIl),
        ]);
        var fornitore = vuoti.Contains("fornitore") ? null : Fornitore is null ? pagamento.Fornitore : convalida.Testo("fornitore", Fornitore, 200);
        var nuovo = pagamento with
        {
            Fornitore = fornitore,
            FornitoreNormalizzato = fornitore is null ? null : Riscontri.Normalizza(fornitore),
            Causale = vuoti.Contains("causale") ? null : Causale is null ? pagamento.Causale : convalida.Testo("causale", Causale, 200),
            ImportoCentesimi = ImportoCentesimi ?? pagamento.ImportoCentesimi,
            Scadenza = vuoti.Contains("scadenza") ? null : Scadenza ?? pagamento.Scadenza,
            PeriodoDa = vuoti.Contains("periodoDa") ? null : PeriodoDa ?? pagamento.PeriodoDa,
            PeriodoA = vuoti.Contains("periodoA") ? null : PeriodoA ?? pagamento.PeriodoA,
            AreaId = AreaId ?? pagamento.AreaId,
            PersoneIds = PersoneIds ?? pagamento.PersoneIds,
            DataCerta = pagamento.DataCerta || Scadenza is not null,
            Toccata = true,
        };
        convalida.Dati(nuovo);
        convalida.Concludi();
        return nuovo;
    }
}

/// <param name="AbbinaA">Il pagamento mostrato alla persona: se non si può più abbinare, non se ne sceglie un altro.</param>
public sealed record ConfermaPagamento(EsitoProposta Esito, DatiPagato? Pagato = null, string? AbbinaA = null)
{
    internal void Convalida()
    {
        var convalida = new Convalida();
        convalida.Richiedi("esito", Esito != EsitoProposta.Scarta, "da_pagare, pagato o abbina");
        convalida.Richiedi("pagato", Pagato is null || Esito != EsitoProposta.DaPagare, "Non si usa con da_pagare");
        convalida.Richiedi(
            "abbinaA", Esito == EsitoProposta.Abbina ? AbbinaA is not null && Identificativo.Valido(AbbinaA) : AbbinaA is null, "Obbligatorio con abbina, e solo con abbina");
        convalida.Concludi();
    }
}

public sealed record CollegaRicevuta(string ContenutoId);

internal static class RegoleAgenda
{
    public const long MassimoImporto = 100_000_000_000;

    /// <summary>Giorni e ore di un evento, dopo la creazione o la modifica.</summary>
    public static void Tempi(this Convalida convalida, Evento evento)
    {
        convalida.Anno("giorno", evento.Giorno);
        convalida.Anno("giornoFine", evento.GiornoFine);
        convalida.Anno("ripetizione.finoAl", evento.Ripetizione?.FinoAl);
        convalida.Richiedi("giornoFine", !(evento.GiornoFine < evento.Giorno), "Non prima del giorno di inizio");
        convalida.Richiedi("oraFine", evento.OraFine is null || evento.Ora is not null, "Serve anche l'ora di inizio");
        convalida.Richiedi("oraFine", evento.Durata > 0 || !(evento.OraFine < evento.Ora), "Non prima dell'ora di inizio");
        if (evento.Ripetizione is { } ripetizione)
        {
            convalida.Richiedi("ripetizione.finoAl", !(ripetizione.FinoAl < evento.Giorno), "Non prima del giorno di inizio");

            // Altrimenti le ricorrenze si sovrappongono a sé stesse, e una sola può riempire il calendario.
            var intervallo = ripetizione.Ogni switch { Frequenza.Settimana => 7, Frequenza.Mese => 28, _ => 365 };
            convalida.Richiedi("giornoFine", evento.Durata < intervallo, "Un evento che si ripete finisce prima della ricorrenza successiva");
        }
    }

    public static void Dati(this Convalida convalida, Pagamento pagamento)
    {
        convalida.Richiedi("fornitore", pagamento.Fornitore is not null || pagamento.Causale is not null, "Serve almeno uno tra fornitore e causale");
        convalida.Richiedi("importoCentesimi", pagamento.ImportoCentesimi is >= 1 and <= MassimoImporto, $"Da 1 a {MassimoImporto}");
        convalida.Anno("scadenza", pagamento.Scadenza);
        convalida.Anno("periodoDa", pagamento.PeriodoDa);
        convalida.Anno("periodoA", pagamento.PeriodoA);
        convalida.Richiedi("periodoA", !(pagamento.PeriodoA < pagamento.PeriodoDa), "Non prima dell'inizio del periodo");
    }

    public static void Anno(this Convalida convalida, string campo, DateOnly? giorno) =>
        convalida.Richiedi(campo, giorno is not { } g || DateAmmesse.Contiene(g.Year), $"Dal {DateAmmesse.PrimoAnno} al {DateAmmesse.UltimoAnno}");

    /// <returns>I campi da azzerare.</returns>
    public static IReadOnlyList<string> CampiModificati(
        this Convalida convalida, IReadOnlyList<string>? daAzzerare, IReadOnlyCollection<string> azzerabili, IEnumerable<(string Nome, object? Valore)> campi)
    {
        var vuoti = daAzzerare ?? [];
        var toccati = campi.Where(c => c.Valore is not null).Select(c => c.Nome).Concat(vuoti).ToList();
        convalida.Richiedi("", toccati.Count > 0, "Nessun campo da modificare");
        convalida.Richiedi("campiDaAzzerare", toccati.Distinct().Count() == toccati.Count, "Un campo compare due volte");
        convalida.Richiedi("campiDaAzzerare", vuoti.All(c => c is not null && azzerabili.Contains(c)), "Campi sconosciuti");
        return vuoti;
    }
}
