using Foresta.Domain;

namespace Foresta.Application;

/// <param name="Titolo">Per un pagamento: causale o, se manca, fornitore.</param>
/// <param name="Giorno">Di inizio della ricorrenza: può venire prima del periodo chiesto, se dura più giorni.</param>
public sealed record VoceCalendario(
    TipoVoce Tipo, string Id, string Titolo, DateOnly Giorno, TimeOnly? Ora, DateOnly? GiornoFine, TimeOnly? OraFine, bool SiRipete,
    long? ImportoCentesimi, string? Valuta, StatoPagamento? StatoPagamento, bool InRitardo, IReadOnlyList<string> PersoneIds, IReadOnlyList<string> AreeIds);

/// <summary>Filtri già convalidati.</summary>
public sealed record FiltroCalendario(DateOnly Dal, DateOnly Al, TipoVoce? Tipo = null, string? MembroId = null, string? AreaId = null)
{
    /// <summary>Estremi compresi.</summary>
    public const int MassimoGiorni = 400;
}

/// <param name="Nomi">Di tutti i membri, anche di chi è stato rimosso (F-NUC-08).</param>
/// <param name="Contenuti">Solo quelli che si possono aprire.</param>
/// <param name="Abbinabili">Per ogni proposta che è una ricevuta, il pagamento a cui si può abbinare (F-PAG-05).</param>
/// <param name="Abbinati">Tra i pagamenti a cui quelle proposte sono state abbinate, quelli non cancellati in modo definitivo.</param>
/// <param name="Oggi">A Roma.</param>
public sealed record RiferimentiAgenda(
    IReadOnlyDictionary<string, string> Nomi, IReadOnlyDictionary<string, Contenuto> Contenuti, IReadOnlyDictionary<string, string> Abbinabili,
    IReadOnlySet<string> Abbinati, DateOnly Oggi);

public sealed record VociCollegate(IReadOnlyList<Documento<Evento>> Eventi, IReadOnlyList<Documento<Pagamento>> Pagamenti);

/// <summary>Letture che riguardano insieme eventi e pagamenti (SPEC 4.6).</summary>
public sealed class ServizioAgenda(IDeposito deposito, IRicercaAgenda ricerca, IRicercaContenuti contenuti, TimeProvider orologio)
{
    /// <summary>F-CAL-01. Le voci dei pagamenti si calcolano ogni volta dal pagamento (F-CAL-09).</summary>
    public Task<IReadOnlyList<VoceCalendario>> Calendario(Chiamante chi, FiltroCalendario filtro, CancellationToken annulla) =>
        Calendario(chi.FamigliaId, filtro, annulla);

    /// <inheritdoc cref="Calendario(Chiamante, FiltroCalendario, CancellationToken)"/>
    internal async Task<IReadOnlyList<VoceCalendario>> Calendario(string famigliaId, FiltroCalendario filtro, CancellationToken annulla)
    {
        var (dal, al, tipo, membroId, areaId) = filtro;
        var oggi = Roma.Giorno(orologio.GetUtcNow());
        var eventi = tipo == TipoVoce.Pagamento ? [] : await ricerca.EventiTra(famigliaId, dal, al, membroId, areaId, annulla);
        var pagamenti = tipo == TipoVoce.Evento ? [] : await ricerca.ScadenzeTra(famigliaId, dal, al, membroId, areaId, annulla);
        return
        [
            .. eventi.SelectMany(e => e.Occorrenze(dal, al).Select(giorno => VoceDi(e, giorno)))
                .Concat(pagamenti.Select(p => VoceDi(p, oggi)))
                .OrderBy(v => v.Giorno).ThenBy(v => v.Ora is not null).ThenBy(v => v.Ora).ThenBy(v => v.Id, StringComparer.Ordinal),
        ];
    }

    /// <param name="giorno">Di inizio della ricorrenza.</param>
    internal static VoceCalendario VoceDi(Evento e, DateOnly giorno) => new(
        TipoVoce.Evento, e.Id, e.Titolo, giorno, e.Ora, e.GiornoFine is null ? null : giorno.AddDays(e.Durata), e.OraFine,
        e.Ripetizione is not null, null, null, null, false, e.PersoneIds, e.AreeIds);

    /// <param name="p">Con una scadenza.</param>
    internal static VoceCalendario VoceDi(Pagamento p, DateOnly oggi) => new(
        TipoVoce.Pagamento, p.Id, p.Nome, p.Scadenza!.Value, null, null, null,
        false, p.ImportoCentesimi, p.Valuta, p.Stato, p.InRitardo(oggi), p.PersoneIds, [p.AreaId]);

    /// <summary>F-SEZ-04, F-ELI-04: senza scartati ed eliminati.</summary>
    public async Task<VociCollegate> Collegati(Chiamante chi, string contenutoId, CancellationToken annulla)
    {
        var eventi = ricerca.Di<Evento>(chi.FamigliaId, contenutoId, annulla);
        var pagamenti = ricerca.Di<Pagamento>(chi.FamigliaId, contenutoId, annulla);
        var oggi = Roma.Giorno(orologio.GetUtcNow());
        return new VociCollegate(
            [.. (await eventi).Where(e => Visibile(e.Valore)).OrderBy(e => e.Valore.Prossima(oggi)).ThenBy(e => e.Valore.Ora).ThenBy(e => e.Valore.Id, StringComparer.Ordinal)],
            [.. (await pagamenti).Where(p => Visibile(p.Valore)).OrderBy(p => p.Valore.CreatoIl).ThenBy(p => p.Valore.Id, StringComparer.Ordinal)]);

        static bool Visibile(VoceAgenda voce) => !voce.Scartata && voce.EliminatoIl is null;
    }

    /// <summary>Ciò che serve per mostrare quelle voci.</summary>
    public async Task<RiferimentiAgenda> Riferimenti(Chiamante chi, IReadOnlyCollection<VoceAgenda> voci, CancellationToken annulla)
    {
        var fonti = voci.SelectMany(v => new[] { v.ContenutoId, (v as Pagamento)?.RicevutaContenutoId }).OfType<string>().Distinct().ToList();
        var membri = deposito.Elenca<Membro>(chi.FamigliaId, annulla);
        var trovati = fonti.Count == 0 ? [] : await contenuti.Alcuni(chi.FamigliaId, fonti, annulla);
        return new RiferimentiAgenda(
            (await membri).ToDictionary(m => m.Valore.Id, m => m.Valore.Nome),
            trovati.Where(c => c.Consultabile).ToDictionary(c => c.Id),
            await Abbinabili(chi.FamigliaId, voci.OfType<Pagamento>(), annulla),
            await Abbinati(chi.FamigliaId, voci.OfType<Pagamento>(), annulla),
            Roma.Giorno(orologio.GetUtcNow()));
    }

    /// <summary>Una lettura per identificativo: in una pagina di scartati gli abbinati sono pochi.</summary>
    private async Task<IReadOnlySet<string>> Abbinati(string famigliaId, IEnumerable<Pagamento> pagamenti, CancellationToken annulla)
    {
        var letti = await Task.WhenAll(pagamenti.Select(p => p.AbbinatoA).OfType<string>().Distinct().Select(id => deposito.Leggi<Pagamento>(famigliaId, id, annulla)));
        return letti.OfType<Documento<Pagamento>>().Where(p => p.Valore.CancellatoIl is null).Select(p => p.Valore.Id).ToHashSet();
    }

    private async Task<IReadOnlyDictionary<string, string>> Abbinabili(string famigliaId, IEnumerable<Pagamento> pagamenti, CancellationToken annulla)
    {
        var proposte = pagamenti.Where(p => p is { DaDecidere: true, PropostoPagato: true, FornitoreNormalizzato: not null }).ToList();
        if (proposte.Count == 0)
        {
            return new Dictionary<string, string>();
        }

        var pagatiDal = DateOnly.FromDateTime(proposte.Min(p => p.CreatoIl).UtcDateTime).AddDays(-Pagamento.GiorniPagatoAMano);
        var candidati = await ricerca.SenzaRicevuta(famigliaId, [.. proposte.Select(p => p.FornitoreNormalizzato!).Distinct()], pagatiDal, annulla);
        return proposte.Select(p => (p.Id, Altro: Scegli(p, candidati)?.Valore.Id)).Where(c => c.Altro is not null).ToDictionary(c => c.Id, c => c.Altro!);
    }

    /// <summary>
    /// Se sono più di uno, il più vicino alla data della ricevuta (SPEC 7.6): per i pagati a mano conta il giorno del
    /// pagamento, per gli altri la scadenza, e senza vengono per ultimi. A parità prima quello pagato a mano.
    /// </summary>
    private static Documento<Pagamento>? Scegli(Pagamento proposta, IEnumerable<Documento<Pagamento>> candidati)
    {
        var ricevuta = proposta.DataDocumento ?? Roma.Giorno(proposta.CreatoIl);
        return candidati.Where(c => proposta.SiAbbinaA(c.Valore))
            .OrderBy(c => (c.Valore.PagatoIl ?? c.Valore.Scadenza) is { } giorno ? Math.Abs(giorno.DayNumber - ricevuta.DayNumber) : int.MaxValue)
            .ThenBy(c => c.Valore.PagatoIl is null)
            .ThenBy(c => c.Valore.Scadenza ?? DateOnly.MaxValue).ThenBy(c => c.Valore.Id, StringComparer.Ordinal).FirstOrDefault();
    }
}
