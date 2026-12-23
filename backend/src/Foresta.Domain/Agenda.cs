namespace Foresta.Domain;

public enum StatoEvento { Proposto, Confermato, Scartato }

public enum TipoEvento { Evento, Scadenza, Pagamento, Promemoria }

public enum Ripetizione { Settimanale, Mensile, Annuale }

public sealed record Evento
{
    public required string Id { get; init; }
    public required string FamigliaId { get; init; }
    public int SchemaVersione { get; init; } = 1;
    public required StatoEvento Stato { get; init; }
    public required TipoEvento Tipo { get; init; }
    public required string Titolo { get; init; }

    /// <summary>Ora locale: il fuso è in <see cref="FusoOrario"/> (SPEC 7.5).</summary>
    public required DateTime Inizio { get; init; }
    public DateTime? Fine { get; init; }
    public bool InteraGiornata { get; init; }
    public string FusoOrario { get; init; } = "Europe/Rome";
    public Ripetizione? Ripetizione { get; init; }
    public IReadOnlyList<string> PersoneIds { get; init; } = [];
    public IReadOnlyList<string> AreeIds { get; init; } = [];
    public string? ContenutoId { get; init; }
    public string? PagamentoId { get; init; }
    public string? Citazione { get; init; }
    public string? DecisoDa { get; init; }
    public DateTimeOffset? DecisoIl { get; init; }
    public DateTimeOffset? EliminatoIl { get; init; }

    public Evento Decidi(bool conferma, string membroId, DateTimeOffset adesso)
    {
        var stato = conferma ? StatoEvento.Confermato : StatoEvento.Scartato;
        if (Stato == stato)
        {
            return this;
        }

        return Stato == StatoEvento.Proposto
            ? this with { Stato = stato, DecisoDa = membroId, DecisoIl = adesso }
            : throw RegolaViolata.StatoNonCompatibile();
    }

    /// <summary>
    /// Giorni di inizio delle occorrenze che toccano il periodo, estremi compresi: un evento di più
    /// giorni già cominciato è incluso, con il suo giorno di inizio. Si calcola sempre dalla data iniziale:
    /// il 31 gennaio mensile diventa 28 febbraio e poi torna 31 marzo.
    /// </summary>
    public IEnumerable<DateOnly> Occorrenze(DateOnly dal, DateOnly al)
    {
        var primo = DateOnly.FromDateTime(Inizio);
        var durata = Fine is null ? 0 : Math.Max(0, DateOnly.FromDateTime(Fine.Value).DayNumber - primo.DayNumber);
        for (var n = PrimoIndice(primo, dal.AddDays(-durata)); ; n++)
        {
            var giorno = Ripetizione switch
            {
                Domain.Ripetizione.Settimanale => primo.AddDays(7 * n),
                Domain.Ripetizione.Mensile => primo.AddMonths(n),
                Domain.Ripetizione.Annuale => primo.AddYears(n),
                _ => primo,
            };
            if (giorno > al)
            {
                yield break;
            }

            if (giorno.AddDays(durata) >= dal)
            {
                yield return giorno;
            }

            if (Ripetizione is null)
            {
                yield break;
            }
        }
    }

    private int PrimoIndice(DateOnly primo, DateOnly dal) => dal <= primo
        ? 0
        : Ripetizione switch
        {
            Domain.Ripetizione.Settimanale => (dal.DayNumber - primo.DayNumber) / 7,
            Domain.Ripetizione.Mensile => Math.Max(0, ((dal.Year - primo.Year) * 12) + dal.Month - primo.Month - 1),
            Domain.Ripetizione.Annuale => Math.Max(0, dal.Year - primo.Year - 1),
            _ => 0,
        };
}

public enum StatoPagamento { Proposto, DaPagare, Pagato, Scartato }

public sealed record Pagamento
{
    public required string Id { get; init; }
    public required string FamigliaId { get; init; }
    public int SchemaVersione { get; init; } = 1;
    public required StatoPagamento Stato { get; init; }
    public required string Fornitore { get; init; }
    public required string FornitoreNormalizzato { get; init; }
    public string? Causale { get; init; }
    public required long ImportoCentesimi { get; init; }
    public string Valuta { get; init; } = "EUR";
    public DateOnly? Scadenza { get; init; }
    public DateOnly? PeriodoDa { get; init; }
    public DateOnly? PeriodoA { get; init; }
    public required string AreaId { get; init; }
    public IReadOnlyList<string> PersoneIds { get; init; } = [];
    public string? ContenutoId { get; init; }
    public string? RicevutaContenutoId { get; init; }
    public string? PagatoDa { get; init; }

    /// <summary>Giorno del pagamento a Roma.</summary>
    public DateOnly? PagatoIl { get; init; }
    public int? AnnoPagamento { get; init; }
    public int? MesePagamento { get; init; }
    public DateTimeOffset? EliminatoIl { get; init; }

    /// <summary>F-PAG-03: calcolato, mai salvato.</summary>
    public bool InRitardo(DateOnly oggi) => Stato == StatoPagamento.DaPagare && Scadenza < oggi;

    public Pagamento Conferma() => Stato switch
    {
        StatoPagamento.Proposto => this with { Stato = StatoPagamento.DaPagare },
        StatoPagamento.DaPagare => this,
        _ => throw RegolaViolata.StatoNonCompatibile(),
    };

    /// <summary>F-PAG-04. Vale anche per una proposta (F-PAG-10) e per correggere chi e quando.</summary>
    public Pagamento SegnaPagato(string membroId, DateOnly giorno) => Stato == StatoPagamento.Scartato
        ? throw RegolaViolata.StatoNonCompatibile()
        : this with
        {
            Stato = StatoPagamento.Pagato,
            PagatoDa = membroId,
            PagatoIl = giorno,
            AnnoPagamento = giorno.Year,
            MesePagamento = giorno.Month,
        };

    public Pagamento AnnullaPagato() => Stato != StatoPagamento.Pagato
        ? throw RegolaViolata.StatoNonCompatibile()
        : this with
        {
            Stato = StatoPagamento.DaPagare,
            PagatoDa = null,
            PagatoIl = null,
            AnnoPagamento = null,
            MesePagamento = null,
        };

    public Pagamento Scarta() => Stato switch
    {
        StatoPagamento.Proposto => this with { Stato = StatoPagamento.Scartato },
        StatoPagamento.Scartato => this,
        _ => throw RegolaViolata.StatoNonCompatibile(),
    };
}
