using Foresta.Domain;

namespace Foresta.Application;

/// <summary>Ciò che l'elaborazione ha trovato oltre ai dati del contenuto. Vedi <see cref="EstrazioneContenuto"/>.</summary>
public sealed record Estratto(IReadOnlyList<EventoEstratto> Eventi, PagamentoEstratto? Pagamento)
{
    public static readonly Estratto Vuoto = new([], null);

    /// <summary>
    /// Quali proposte nascono dal contenuto com'è adesso (F-CAL-03, F-PAG-01, F-PAG-06). Ciò che una persona ha corretto
    /// nel contenuto vale più di ciò che aveva trovato il modello.
    /// </summary>
    public (IReadOnlyList<PropostaEvento> Eventi, IReadOnlyList<PropostaPagamento> Pagamenti) Proposte(Contenuto contenuto)
    {
        var dati = contenuto.DatiEstratti;
        var ricevuta = contenuto.TipoDocumento == TipoDocumento.Ricevuta;
        var dedotta = dati.Scadenza is null && !contenuto.CampiCorretti.Contains("scadenza") ? Pagamento?.ScadenzaDedotta : null;
        var scadenza = dati.Scadenza ?? dedotta;
        var causale = Pagamento?.Causale ?? contenuto.Titolo;

        // SPEC 7.6: finché l'importo è in dubbio nel contenuto manca, e il pagamento non nasce.
        PropostaPagamento[] pagamenti = dati.ImportoCentesimi is not > 0 ? [] :
        [
            new(
                new NuovoPagamento(
                    dati.ImportoCentesimi.Value, Area(contenuto), dati.Fornitore, causale, scadenza,
                    dati.PeriodoA < dati.PeriodoDa ? null : dati.PeriodoDa, dati.PeriodoA < dati.PeriodoDa ? null : dati.PeriodoA, contenuto.PersoneIds),
                Pagamento?.Citazione,
                DataCerta: dedotta is null,
                dati.Valuta ?? Domain.Pagamento.Euro,
                GiaPagato: ricevuta || Pagamento?.GiaPagato == true,
                DataDocumento: ricevuta ? contenuto.DataDocumento : null),
        ];

        // F-CAL-03: conta il giorno in cui il contenuto è arrivato, non oggi, così rielaborarlo dà lo stesso risultato.
        var aggiunto = Roma.Giorno(contenuto.CreatoIl);
        var eventi = Eventi.Where(e => e.Giorno >= aggiunto && (pagamenti.Length == 0 || !DelPagamento(e, scadenza))).Select(e => new PropostaEvento(
            new NuovoEvento(e.Titolo, e.Giorno, Ora: e.Ora, PersoneIds: contenuto.PersoneIds, AreeIds: contenuto.AreeIds), e.Citazione, e.DataCerta)).ToList();
        if (pagamenti.Length == 0 && Pagamento is not null && contenuto.Categoria == Categoria.Nota && scadenza is { } giorno && giorno >= aggiunto)
        {
            // SPEC 8.3: su una nota non si fanno domande, quindi senza un importo certo la scadenza andrebbe persa.
            eventi.Add(new PropostaEvento(
                new NuovoEvento(causale, giorno, TipoEvento.Scadenza, PersoneIds: contenuto.PersoneIds, AreeIds: contenuto.AreeIds), Pagamento.Citazione, dedotta is null));
        }

        return ([.. eventi.Take(ServizioProposte.Massimo)], pagamenti);
    }

    /// <summary>Una sola, tra quelle del contenuto (SPEC 7.6).</summary>
    private string Area(Contenuto contenuto) =>
        contenuto.AreeIds.Count > 0 ? contenuto.AreeIds.FirstOrDefault(a => a == Pagamento?.AreaId) ?? contenuto.AreeIds[0]
        : contenuto.CampiCorretti.Contains("areeIds") ? Domain.Area.IdAltro
        : Pagamento?.AreaId ?? Domain.Area.IdAltro;

    /// <summary>
    /// La scadenza del pagamento, ripetuta dal modello tra gli eventi: in calendario c'è già (F-PAG-02). Si confronta con
    /// quella che aveva trovato il modello: se qualcuno l'ha corretta o tolta, l'evento direbbe ancora la data sbagliata.
    /// </summary>
    private bool DelPagamento(EventoEstratto evento, DateOnly? scadenza) =>
        (Pagamento is { ScadenzaTrovata: null, ScadenzaDedotta: null } ? evento.Giorno == scadenza
            : evento.Giorno == Pagamento?.ScadenzaTrovata || evento.Giorno == Pagamento?.ScadenzaDedotta)
        && evento is { Ora: null, Citazione: { } sua } && Pagamento?.Citazione is { } citazione
        && Riscontri.Normalizza(citazione).Contains(Riscontri.Normalizza(sua), StringComparison.Ordinal);
}
