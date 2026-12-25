using System.Text.Json.Serialization;
using Foresta.Application;
using Foresta.Domain;

namespace Foresta.Api;

// Risposte su eventi, calendario e pagamenti, con gli schemi di contracts/openapi.yaml.

internal sealed record VistaCalendario(IReadOnlyList<VoceCalendario> Voci);

internal sealed record VistaDecisione(VistaAutore Membro, DateTimeOffset Il);

/// <summary>La citazione è testo del contenuto: se non si può aprire, non si mostra (F-ELI-03).</summary>
internal sealed record VistaProvenienza(VistaFonte Fonte, string? Citazione, bool DataCerta);

/// <summary>Ciò che eventi e pagamenti mostrano allo stesso modo.</summary>
internal abstract record VistaVoce
{
    protected VistaVoce(VoceAgenda voce, string etag, RiferimentiAgenda riferimenti)
    {
        Id = voce.Id;
        PersoneIds = voce.PersoneIds;
        Provenienza = voce.ContenutoId is { } contenutoId && riferimenti.Contenuti.GetValueOrDefault(contenutoId) is var contenuto
            ? new VistaProvenienza(VistaFonte.Di(contenutoId, contenuto), contenuto is null ? null : voce.Citazione, voce.DataCerta)
            : null;
        CreatoDa = voce.CreatoDa is { } autore ? VistaAutore.Di(autore, riferimenti.Nomi) : null;
        Decisione = voce is { DecisoDa: { } membro, DecisoIl: { } il } ? new VistaDecisione(VistaAutore.Di(membro, riferimenti.Nomi), il) : null;
        EliminatoIl = voce.EliminatoIl;
        Etag = etag;
    }

    public string Id { get; }
    public IReadOnlyList<string> PersoneIds { get; }
    public VistaProvenienza? Provenienza { get; }
    public VistaAutore? CreatoDa { get; }
    public VistaDecisione? Decisione { get; }
    public DateTimeOffset? EliminatoIl { get; }
    public string Etag { get; }
}

/// <summary>`Evento` nel contratto.</summary>
internal sealed record VistaEventoAgenda : VistaVoce
{
    private VistaEventoAgenda(Evento e, string etag, RiferimentiAgenda riferimenti) : base(e, etag, riferimenti)
    {
        Stato = e.Stato;
        Tipo = e.Tipo;
        Titolo = e.Titolo;
        Giorno = e.Giorno;
        Ora = e.Ora;
        GiornoFine = e.GiornoFine;
        OraFine = e.OraFine;
        FusoOrario = e.FusoOrario;
        Ripetizione = e.Ripetizione;
        AreeIds = e.AreeIds;
    }

    public static VistaEventoAgenda Di(Documento<Evento> evento, RiferimentiAgenda riferimenti) => new(evento.Valore, evento.Etag, riferimenti);

    public StatoEvento Stato { get; }
    public TipoEvento Tipo { get; }
    public string Titolo { get; }
    public DateOnly Giorno { get; }
    public TimeOnly? Ora { get; }
    public DateOnly? GiornoFine { get; }
    public TimeOnly? OraFine { get; }
    public string FusoOrario { get; }
    public Ripetizione? Ripetizione { get; }
    public IReadOnlyList<string> AreeIds { get; }
}

/// <summary>`Pagamento` nel contratto.</summary>
internal sealed record VistaPagamento : VistaVoce
{
    private VistaPagamento(Pagamento p, string etag, RiferimentiAgenda riferimenti) : base(p, etag, riferimenti)
    {
        Stato = p.Stato;
        Fornitore = p.Fornitore;
        Causale = p.Causale;
        ImportoCentesimi = p.ImportoCentesimi;
        Valuta = p.Valuta;
        Scadenza = p.Scadenza;
        InRitardo = p.InRitardo(riferimenti.Oggi);
        PeriodoDa = p.PeriodoDa;
        PeriodoA = p.PeriodoA;
        AreaId = p.AreaId;
        Ricevuta = p.RicevutaContenutoId is { } ricevuta ? VistaFonte.Di(ricevuta, riferimenti.Contenuti.GetValueOrDefault(ricevuta)) : null;
        AbbinabileA = riferimenti.Abbinabili.GetValueOrDefault(p.Id);
        AbbinatoA = p.AbbinatoA is { } abbinato && riferimenti.Abbinati.Contains(abbinato) ? abbinato : null;
        PagatoDa = p.PagatoDa is { } membro ? VistaAutore.Di(membro, riferimenti.Nomi) : null;
        PagatoIl = p.PagatoIl;
        PropostoPagato = p.DaDecidere ? p.PropostoPagato : null;
    }

    public static VistaPagamento Di(Documento<Pagamento> pagamento, RiferimentiAgenda riferimenti) => new(pagamento.Valore, pagamento.Etag, riferimenti);

    public StatoPagamento Stato { get; }
    public string? Fornitore { get; }
    public string? Causale { get; }
    public long ImportoCentesimi { get; }
    public string Valuta { get; }
    public DateOnly? Scadenza { get; }
    public bool InRitardo { get; }
    public DateOnly? PeriodoDa { get; }
    public DateOnly? PeriodoA { get; }
    public string AreaId { get; }
    public VistaFonte? Ricevuta { get; }
    public string? AbbinabileA { get; }
    public string? AbbinatoA { get; }
    public VistaAutore? PagatoDa { get; }
    public DateOnly? PagatoIl { get; }

    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public bool? PropostoPagato { get; }
}

internal sealed record VistaPaginaPagamenti(
    IEnumerable<VistaPagamento> Voci, string? CursoreSuccessivo, long TotaleCentesimi, int Numero, int AltreValute)
{
    public static VistaPaginaPagamenti Di(PaginaPagamenti pagina, RiferimentiAgenda riferimenti) => new(
        pagina.Voci.Select(v => VistaPagamento.Di(v, riferimenti)), pagina.CursoreSuccessivo,
        pagina.Totale.Centesimi, pagina.Totale.Numero + pagina.Totale.AltreValute, pagina.Totale.AltreValute);
}

internal sealed record VistaCollegati(IEnumerable<VistaEventoAgenda> Eventi, IEnumerable<VistaPagamento> Pagamenti)
{
    public static VistaCollegati Di(VociCollegate voci, RiferimentiAgenda riferimenti) => new(
        voci.Eventi.Select(e => VistaEventoAgenda.Di(e, riferimenti)), voci.Pagamenti.Select(p => VistaPagamento.Di(p, riferimenti)));
}
