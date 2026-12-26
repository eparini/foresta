using System.Security.Cryptography;
using System.Text.Json;
using Foresta.Domain;

namespace Foresta.Application;

/// <summary>Una proposta da confermare o un contenuto da verificare: ce n'è sempre uno solo.</summary>
public sealed record DecisioneDaPrendere(Documento<Evento>? Evento = null, Documento<Pagamento>? Pagamento = null, Documento<Contenuto>? Contenuto = null);

/// <param name="ContenutoId">Se è uno solo.</param>
/// <param name="Dal">A Roma, compreso: con lo stesso autore dà lo stesso elenco di <see cref="FiltroContenuti.AggiuntiDal"/>.</param>
public sealed record Novita(string AutoreId, int Quanti, IReadOnlyList<string> AreeIds, string? ContenutoId, DateOnly Dal);

/// <param name="AltreDecisioni">Quante ne restano oltre a quelle elencate.</param>
public sealed record Briefing(
    DateOnly Giorno, DateTimeOffset PreparatoIl, IReadOnlyList<DecisioneDaPrendere> Decisioni, int AltreDecisioni,
    IReadOnlyList<VoceCalendario> Agenda, IReadOnlyList<VoceCalendario> Pagamenti, IReadOnlyList<Novita> Novita);

/// <summary>
/// F-HOM-01…06. Le voci le sceglie il codice, e in ogni sezione quelle taggate con chi legge vengono prima
/// (F-HOM-03). Nessuna chiamata al modello.
/// </summary>
public sealed class ServizioBriefing(IDeposito deposito, IRicercaContenuti contenuti, IRicercaAgenda ricerca, ServizioAgenda agenda, TimeProvider orologio)
{
    public const int MassimoDecisioni = 20;
    private const int GiorniScadenze = 7;

    /// <summary>[A] Ora di Roma da cui il job prepara il briefing del giorno (SPEC 10).</summary>
    private const int OraPreparazione = 6;

    /// <summary>Molti più di quanti ne possa avere una famiglia: serve solo a non leggere senza fine.</summary>
    private const int MassimoLetti = 1000;

    public Task<Briefing> Leggi(Chiamante chi, CancellationToken annulla) =>
        Prepara(chi.Membro ?? throw new RegolaViolata("non_trovato"), annulla);

    /// <summary>Per il job. Dopo le sei prepara quello di chi non l'ha ancora: recupera anche le esecuzioni saltate.</summary>
    public async Task<(int Preparati, IReadOnlyList<(string Id, string Errore)> Falliti)> PreparaTutti(CancellationToken annulla)
    {
        var (preparati, falliti) = (0, new List<(string, string)>());
        var locale = Roma.Locale(orologio.GetUtcNow());
        if (locale.Hour < OraPreparazione)
        {
            return (0, []);
        }

        var id = BriefingPreparato.IdDi(DateOnly.FromDateTime(locale.DateTime));
        foreach (var membro in await deposito.MembriConAccount(annulla))
        {
            try
            {
                if (await deposito.Leggi<BriefingPreparato>(membro.Id, id, annulla) is null)
                {
                    await Prepara(membro, annulla);
                    preparati++;
                }
            }
            catch (Exception e) when (!annulla.IsCancellationRequested)
            {
                falliti.Add((membro.Id, e.GetType().Name));
            }
        }

        return (preparati, falliti);
    }

    private async Task<Briefing> Prepara(Membro membro, CancellationToken annulla)
    {
        var (famigliaId, adesso) = (membro.FamigliaId, orologio.GetUtcNow());
        var oggi = Roma.Giorno(adesso);
        var (ieri, domani) = (oggi.AddDays(-1), oggi.AddDays(1));

        var decisioni = Decisioni(famigliaId, membro.Id, oggi, annulla);
        var eventi = agenda.Calendario(famigliaId, new FiltroCalendario(oggi, domani, TipoVoce.Evento), annulla);
        var scadenze = ricerca.Pagamenti(famigliaId, new FiltroPagamenti { Stato = StatoPagamento.DaPagare, Al = oggi.AddDays(GiorniScadenze) }, null, MassimoLetti, annulla);
        var aggiunti = contenuti.AggiuntiDagliAltri(famigliaId, membro.Id, ieri, annulla);

        var tutte = await decisioni;
        var briefing = new Briefing(
            oggi,
            adesso,
            [.. tutte.Take(MassimoDecisioni)],
            Math.Max(0, tutte.Count - MassimoDecisioni),
            [.. Prima(await eventi, membro.Id)],
            [.. Prima((await scadenze).Select(p => ServizioAgenda.VoceDi(p.Valore, oggi)), membro.Id)],
            [.. (await aggiunti).GroupBy(a => a.AutoreId)
                .OrderByDescending(g => g.Any(a => a.PersoneIds.Contains(membro.Id))).ThenByDescending(g => g.Max(a => a.CreatoIl)).ThenBy(g => g.Key, StringComparer.Ordinal)
                .Select(g => new Novita(g.Key, g.Count(), Aree(g), g.Count() == 1 ? g.Single().Id : null, ieri))]);
        return briefing with { PreparatoIl = await QuandoCambiato(membro, briefing, annulla) };
    }

    /// <summary>
    /// Prima quelle di chi legge, poi per la data di cui parlano, dalla più vicina; in fondo ciò che non ha una data e,
    /// ultimi, gli eventi già passati: restano da decidere, ma non devono coprire il resto.
    /// </summary>
    private async Task<IReadOnlyList<DecisioneDaPrendere>> Decisioni(string famigliaId, string membroId, DateOnly oggi, CancellationToken annulla)
    {
        var eventi = ricerca.DaDecidere<Evento>(famigliaId, annulla);
        var pagamenti = ricerca.DaDecidere<Pagamento>(famigliaId, annulla);
        var daVerificare = contenuti.Cerca(famigliaId, new FiltroContenuti { Lettore = membroId, Stati = [StatoContenuto.DaVerificare], Massimo = MassimoLetti }, annulla);
        return
        [
            .. (await eventi).Select(e => (Decisione: new DecisioneDaPrendere(Evento: e), Persone: e.Valore.PersoneIds, Data: (DateOnly?)e.Valore.Prossima(oggi), Passato: Finisce(e.Valore) < oggi, e.Valore.Id))
                .Concat((await pagamenti).Select(p => (Decisione: new DecisioneDaPrendere(Pagamento: p), Persone: p.Valore.PersoneIds, Data: p.Valore.Scadenza, Passato: false, p.Valore.Id)))
                .Concat((await daVerificare).Select(c => (Decisione: new DecisioneDaPrendere(Contenuto: c), Persone: c.Valore.PersoneIds, Data: c.Valore.DatiEstratti.Scadenza, Passato: false, c.Valore.Id)))
                .OrderByDescending(d => d.Persone.Contains(membroId)).ThenBy(d => d.Passato).ThenBy(d => d.Data ?? DateOnly.MaxValue).ThenBy(d => d.Id, StringComparer.Ordinal)
                .Select(d => d.Decisione),
        ];

        static DateOnly Finisce(Evento evento) =>
            evento.Ripetizione is null ? evento.Giorno.AddDays(evento.Durata) : evento.Ripetizione.FinoAl ?? DateOnly.MaxValue;
    }

    /// <summary>L'ordine di partenza resta, in ognuno dei due gruppi.</summary>
    private static IEnumerable<VoceCalendario> Prima(IEnumerable<VoceCalendario> voci, string membroId) =>
        voci.OrderByDescending(v => v.PersoneIds.Contains(membroId));

    /// <summary>Le più frequenti prima.</summary>
    private static IReadOnlyList<string> Aree(IEnumerable<ContenutoAggiunto> aggiunti) =>
        [.. aggiunti.SelectMany(a => a.AreeIds).CountBy(a => a).OrderByDescending(a => a.Value).ThenBy(a => a.Key, StringComparer.Ordinal).Select(a => a.Key)];

    /// <summary>Se le voci sono le stesse dell'ultima volta il briefing è ancora quello.</summary>
    private async Task<DateTimeOffset> QuandoCambiato(Membro membro, Briefing briefing, CancellationToken annulla)
    {
        var id = BriefingPreparato.IdDi(briefing.Giorno);
        var impronta = Convert.ToHexStringLower(SHA256.HashData(JsonSerializer.SerializeToUtf8Bytes(new
        {
            Decisioni = briefing.Decisioni.Select(d => d.Evento?.Etag ?? d.Pagamento?.Etag ?? d.Contenuto?.Etag),
            briefing.AltreDecisioni,
            briefing.Agenda,
            briefing.Pagamenti,
            briefing.Novita,
        })));
        var letto = await deposito.Leggi<BriefingPreparato>(membro.Id, id, annulla);
        if (letto?.Valore.Impronta == impronta)
        {
            return letto.Valore.PreparatoIl;
        }

        var preparato = new BriefingPreparato { Id = id, MembroId = membro.Id, FamigliaId = membro.FamigliaId, PreparatoIl = briefing.PreparatoIl, Impronta = impronta };
        try
        {
            await deposito.Scrivi(membro.Id, [letto is null ? new Scrittura.Crea(preparato) : new Scrittura.Sostituisci(preparato, letto.Etag)], annulla);
        }
        catch (ConflittoScrittura)
        {
            // Lo ha appena preparato un'altra richiesta: questo vale comunque, ed è di adesso.
        }

        return briefing.PreparatoIl;
    }
}
