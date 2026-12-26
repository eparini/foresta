using System.Collections.Concurrent;
using System.Net;
using System.Text.Json;
using Foresta.Application;
using Foresta.Domain;
using Foresta.Infrastructure.Cosmos;
using Microsoft.Azure.Cosmos;
using Microsoft.Extensions.AI;

namespace Foresta.Api.Tests;

/// <summary>Stesse regole di Cosmos DB: transazioni per partizione, ETag, documenti salvati come JSON.</summary>
internal sealed class DepositoInMemoria : IDeposito, IRicercaContenuti, IRicercaConversazioni, IRicercaAgenda, IRicercaNotifiche, IRicercaListe
{
    private readonly Dictionary<(string Contenitore, string Partizione, string Id), (Type Tipo, byte[] Json, string Etag)> dati = [];
    private int versione;

    public async Task<Documento<T>?> Leggi<T>(string partizione, string id, CancellationToken annulla) where T : class, IDocumento
    {
        await Task.Yield();
        if (id.Trim().Length == 0 || id.Length > 255 || id.IndexOfAny(['/', '\\', '?', '#']) >= 0)
        {
            throw new ArgumentException("Cosmos DB non lo accetta", nameof(id));
        }

        lock (dati)
        {
            return dati.TryGetValue((SchemaDatabase.ContenitoreDi(typeof(T)), partizione, id), out var d) && d.Tipo == typeof(T) ? Converti<T>(d) : null;
        }
    }

    public Task<IReadOnlyList<Documento<T>>> Elenca<T>(string partizione, CancellationToken annulla) where T : class, IDocumento =>
        Cerca<T>(chiave => chiave.Partizione == partizione, _ => true);

    public Task<IReadOnlyList<Documento<Invito>>> InvitiInAttesa(string famigliaId, CancellationToken annulla) =>
        Cerca<Invito>(_ => true, i => i.FamigliaId == famigliaId && i.Stato == StatoInvito.InAttesa);

    public async Task<IReadOnlyList<Membro>> MembriConAccount(CancellationToken annulla) =>
        [.. (await Cerca<Membro>(_ => true, m => m is { RimossoIl: null, UtenteId: not null })).Select(d => d.Valore)];

    public Task<IReadOnlyList<Documento<Utente>>> UtentiConFid(string fid, CancellationToken annulla) =>
        Cerca<Utente>(_ => true, u => u.Dispositivi.Any(d => d.Fid == fid));

    public async Task<IReadOnlyList<RiferimentoLista>> ConEliminateEntro(DateTimeOffset istante, CancellationToken annulla) =>
        [.. (await Cerca<Lista>(_ => true, l => l.EliminatoIl <= istante || l.Voci.Any(v => v.EliminataIl <= istante))).Select(l => new RiferimentoLista(l.Valore.FamigliaId, l.Valore.Id))];

    public async Task<IReadOnlyList<LavoroNotifica>> DaRiaccodare(DateTimeOffset adesso, CancellationToken annulla) =>
        [.. (await Cerca<Notifica>(_ => true, n => n.ConclusaIl is null && n.RiaccodaDal <= adesso)).Select(n => new LavoroNotifica(n.Valore.FamigliaId, n.Valore.Id))];

    public async Task<IReadOnlyList<RiferimentoContenuto>> DaAnnunciare(DateTimeOffset istante, CancellationToken annulla) =>
        [.. (await Cerca<AvvisoContenuto>(_ => true, a => a.CreatoIl <= istante)).Select(a => new RiferimentoContenuto(a.Valore.FamigliaId, a.Valore.ContenutoId))];

    public async Task<IReadOnlyList<string>> Scrivi(string partizione, IReadOnlyList<Scrittura> scritture, CancellationToken annulla)
    {
        await Task.Yield();
        Assert.InRange(scritture.Count, 1, 100);
        var contenitore = SchemaDatabase.ContenitoreDi(scritture);
        lock (dati)
        {
            foreach (var scrittura in scritture)
            {
                var valida = scrittura switch
                {
                    Scrittura.Crea(var d) => !dati.ContainsKey((contenitore, partizione, d.Id)),
                    Scrittura.Sostituisci(var d, var etag) => dati.TryGetValue((contenitore, partizione, d.Id), out var attuale) && attuale.Etag == etag,
                    _ => false,
                };
                if (!valida)
                {
                    throw new ConflittoScrittura();
                }
            }

            var etags = new List<string>();
            foreach (var documento in scritture.Select(s => s is Scrittura.Crea c ? c.Documento : ((Scrittura.Sostituisci)s).Documento))
            {
                etags.Add($"\"v{++versione}\"");
                dati[(contenitore, partizione, documento.Id)] =
                    (documento.GetType(), JsonSerializer.SerializeToUtf8Bytes(documento, documento.GetType(), FormatoJson.Opzioni), etags[^1]);
            }

            return etags;
        }
    }

    public Task Elimina<T>(string partizione, string id, CancellationToken annulla) where T : class, IDocumento
    {
        lock (dati)
        {
            dati.Remove((SchemaDatabase.ContenitoreDi(typeof(T)), partizione, id));
        }

        return Task.CompletedTask;
    }

    public async Task<IReadOnlyList<Evento>> EventiTra(string famigliaId, DateOnly dal, DateOnly al, string? membroId, string? areaId, CancellationToken annulla) =>
        [.. (await Cerca<Evento>(k => k.Partizione == famigliaId, e => e is { EliminatoIl: null, Stato: StatoEvento.Confermato } && e.Occorrenze(dal, al).Any()
            && (membroId is null || e.PersoneIds.Contains(membroId)) && (areaId is null || e.AreeIds.Contains(areaId)))).Select(d => d.Valore)];

    public async Task<IReadOnlyList<Pagamento>> ScadenzeTra(string famigliaId, DateOnly dal, DateOnly al, string? membroId, string? areaId, CancellationToken annulla) =>
        [.. (await Cerca<Pagamento>(k => k.Partizione == famigliaId, p => p is { EliminatoIl: null, Confermata: true } && p.Scadenza >= dal && p.Scadenza <= al
            && (membroId is null || p.PersoneIds.Contains(membroId)) && (areaId is null || p.AreaId == areaId))).Select(d => d.Valore)];

    public async Task<IReadOnlyList<Documento<Pagamento>>> Pagamenti(string famigliaId, FiltroPagamenti filtro, PosizionePagamento? dopo, int massimo, CancellationToken annulla)
    {
        var cresce = filtro.Stato == StatoPagamento.DaPagare;
        var ordinati = (await Cerca<Pagamento>(k => k.Partizione == famigliaId, p => Rientra(p, filtro)))
            .Select(d => (Documento: d, Ordine: $"{PosizionePagamento.ChiaveDi(d.Valore) ?? "~"}|{d.Valore.Id}"))
            .OrderBy(d => d.Ordine, StringComparer.Ordinal).ToList();
        if (!cresce)
        {
            ordinati.Reverse();
        }

        var da = dopo is null ? null : $"{dopo.Chiave ?? "~"}|{dopo.Id}";
        return [.. ordinati.Where(d => da is null || string.CompareOrdinal(d.Ordine, da) * (cresce ? 1 : -1) > 0).Take(massimo).Select(d => d.Documento)];
    }

    public Task<Totale> Totale(string famigliaId, FiltroPagamenti filtro, CancellationToken annulla) => Totale(famigliaId, p => Rientra(p, filtro));

    public Task<Totale> Somma(string famigliaId, IReadOnlyCollection<string> ids, CancellationToken annulla) =>
        Totale(famigliaId, p => p.EliminatoIl is null && ids.Contains(p.Id));

    public async Task<IReadOnlyList<string>> NonEliminate<T>(string famigliaId, IReadOnlyCollection<string> ids, CancellationToken annulla) where T : VoceAgenda =>
        [.. (await Alcune<T>(famigliaId, ids, annulla)).Select(v => v.Id)];

    public async Task<IReadOnlyList<T>> Alcune<T>(string famigliaId, IReadOnlyCollection<string> ids, CancellationToken annulla) where T : VoceAgenda =>
        [.. (await Cerca<T>(k => k.Partizione == famigliaId, v => v.EliminatoIl is null && ids.Contains(v.Id))).Select(d => d.Valore)];

    private async Task<Totale> Totale(string famigliaId, Func<Pagamento, bool> quali)
    {
        var tutti = (await Cerca<Pagamento>(k => k.Partizione == famigliaId, quali)).Select(d => d.Valore).ToLookup(p => p.Valuta == Pagamento.Euro);
        return new Totale(tutti[true].Sum(p => p.ImportoCentesimi), tutti[true].Count(), tutti[false].Count());
    }

    public async Task<IReadOnlyList<GruppoSpesa>> Raggruppa(string famigliaId, FiltroPagamenti filtro, Raggruppamento per, CancellationToken annulla) =>
        [.. (await Cerca<Pagamento>(k => k.Partizione == famigliaId, p => Rientra(p, filtro) && p.Valuta == Pagamento.Euro)).Select(d => d.Valore)
            .GroupBy(p => per switch
            {
                Raggruppamento.Area => p.AreaId,
                Raggruppamento.Fornitore => p.FornitoreNormalizzato,
                _ => p.MesePagamento.ToString(),
            }).Select(g => new GruppoSpesa(
                g.Key, per == Raggruppamento.Fornitore ? g.Select(p => p.Fornitore).Max(StringComparer.Ordinal) : null, g.Sum(p => p.ImportoCentesimi)))];

    public Task<IReadOnlyList<Documento<Pagamento>>> SenzaRicevuta(string famigliaId, IReadOnlyCollection<string> fornitori, DateOnly pagatiDal, CancellationToken annulla) =>
        Cerca<Pagamento>(k => k.Partizione == famigliaId, p =>
            p is { EliminatoIl: null, RicevutaContenutoId: null, FornitoreNormalizzato: { } f }
            && (p.Stato == StatoPagamento.DaPagare || (p.Stato == StatoPagamento.Pagato && p.PagatoIl >= pagatiDal)) && fornitori.Contains(f));

    public Task<IReadOnlyList<Documento<T>>> Di<T>(string famigliaId, string contenutoId, CancellationToken annulla) where T : VoceAgenda =>
        Cerca<T>(k => k.Partizione == famigliaId, v => v.ContenutoId == contenutoId || (v as Pagamento)?.RicevutaContenutoId == contenutoId);

    public Task<IReadOnlyList<Documento<T>>> DaDecidere<T>(string famigliaId, CancellationToken annulla) where T : VoceAgenda =>
        Cerca<T>(k => k.Partizione == famigliaId, v => v.DaDecidere && v.EliminatoIl is null);

    public async Task<IReadOnlyList<ContenutoAggiunto>> AggiuntiDagliAltri(string famigliaId, string lettore, DateOnly dal, CancellationToken annulla) =>
        [.. (await Cerca<Contenuto>(k => k.Partizione == famigliaId, c => c.EliminatoIl is null && c.Stato != StatoContenuto.InCaricamento && c.CreatoDa != lettore && c.CreatoIl >= Roma.InizioDi(dal)))
            .Select(d => d.Valore).Select(c => new ContenutoAggiunto(c.Id, c.CreatoDa, c.CreatoIl, c.PersoneIds, c.AreeIds))];

    public async Task<IReadOnlyList<string>> ConEtichetta<T>(string famigliaId, string membroId, CancellationToken annulla) where T : VoceAgenda =>
        [.. (await Cerca<T>(k => k.Partizione == famigliaId, v => v.PersoneIds.Contains(membroId))).Select(d => d.Valore.Id)];

    public async Task<IReadOnlyList<RiferimentoVoce>> EliminatiEntro<T>(DateTimeOffset istante, CancellationToken annulla) where T : VoceAgenda =>
        [.. (await Cerca<T>(_ => true, v => v.DaCancellare(istante + VoceAgenda.PermanenzaEliminati))).Select(d => new RiferimentoVoce(d.Valore.FamigliaId, d.Valore.Id))];

    private static bool Rientra(Pagamento p, FiltroPagamenti f) =>
        p.EliminatoIl is null && p.Stato == f.Stato
        && (f.MembroId is null || p.PersoneIds.Contains(f.MembroId))
        && (f.AreaId is null || p.AreaId == f.AreaId)
        && (f.Fornitore is null || p.FornitoreNormalizzato == f.Fornitore)
        && (f.GiaPagateAncheSenzaData is { } senza
            ? p.PropostoPagato && (p.DataDocumento is { } data ? data >= f.Dal && data <= f.Al : senza)
            : (f.Dal is null || Data(p) >= f.Dal) && (f.Al is null || Data(p) <= f.Al));

    private static DateOnly? Data(Pagamento p) => p.Stato == StatoPagamento.Pagato ? p.PagatoIl : p.Scadenza;

    async Task<IReadOnlyList<Documento<Contenuto>>> IRicercaContenuti.Cerca(string famigliaId, FiltroContenuti f, CancellationToken annulla)
    {
        DateTimeOffset Istante(Contenuto c) => f.Cestino ? c.EliminatoIl!.Value : c.CreatoIl;
        DateOnly Giorno(Contenuto c) => c.DataDocumento ?? DateOnly.FromDateTime(Roma.Locale(c.CreatoIl).DateTime);
        var trovati = await Cerca<Contenuto>(k => k.Partizione == famigliaId, c =>
            c.EliminatoIl is not null == f.Cestino
            && Visibile(c, f.Lettore)
            && f.Parole.Index().All(p => new[] { c.Titolo, c.Riassunto, c.DatiEstratti.Fornitore, c.Testo }.Any(t => t?.Replace('\u2019', '\'').Replace('\u2018', '\'').Contains(p.Item, StringComparison.OrdinalIgnoreCase) == true)
                || (c.Categoria != Categoria.Nota && p.Index < f.NeiFile.Count && f.NeiFile[p.Index].Contains(c.Id)))
            && (f.Categoria is null || c.Categoria == f.Categoria)
            && (f.TipoDocumento is null || c.TipoDocumento == f.TipoDocumento)
            && (f.MembroId is null || c.PersoneIds.Contains(f.MembroId))
            && (f.AreaId is null || c.AreeIds.Contains(f.AreaId))
            && (f.Stati.Count == 0 || f.Stati.Contains(c.Stato))
            && (f.LottoId is null || c.LottoId == f.LottoId)
            && (f.Ids is null || f.Ids.Contains(c.Id))
            && (f.AutoreId is null || c.CreatoDa == f.AutoreId)
            && (f.AggiuntiDal is null || Roma.Giorno(c.CreatoIl) >= f.AggiuntiDal)
            && (f.Dal is null || Giorno(c) >= f.Dal)
            && (f.Al is null || Giorno(c) <= f.Al)
            && (f.Dopo is null || Istante(c) < f.Dopo.Istante || (Istante(c) == f.Dopo.Istante && string.CompareOrdinal(c.Id, f.Dopo.Id) < 0)));
        return [.. trovati.OrderByDescending(d => Istante(d.Valore)).ThenByDescending(d => d.Valore.Id, StringComparer.Ordinal).Take(f.Massimo)];
    }

    public async Task<Conteggi> Conta(string famigliaId, CancellationToken annulla)
    {
        var tutti = (await Elenca<Contenuto>(famigliaId, annulla)).Select(d => d.Valore).ToList();
        var attivi = tutti.Where(c => c.EliminatoIl is null).ToList();
        return new Conteggi(
            attivi.SelectMany(c => c.AreeIds).CountBy(a => a).ToDictionary(),
            attivi.SelectMany(c => c.PersoneIds).CountBy(p => p).ToDictionary(),
            attivi.Count(c => c.Categoria == Categoria.Nota),
            attivi.Count(c => c.Stato == StatoContenuto.DaVerificare),
            tutti.Count - attivi.Count);
    }

    public async Task<string?> Doppione(string famigliaId, string lettore, string sha256, string escluso, DateTimeOffset adesso, CancellationToken annulla) =>
        (await Cerca<Contenuto>(k => k.Partizione == famigliaId, c => c.EliminatoIl is null && c.Id != escluso && c.File?.Sha256 == sha256
            && (c.Stato != StatoContenuto.InCaricamento || (c.CreatoDa == lettore && c.CaricamentoScadeIl > adesso))))
            .Select(d => d.Valore.Id).Order(StringComparer.Ordinal).FirstOrDefault();

    public async Task<IReadOnlyList<Contenuto>> Alcuni(string famigliaId, IReadOnlyCollection<string> ids, CancellationToken annulla) =>
        [.. (await Cerca<Contenuto>(k => k.Partizione == famigliaId, c => ids.Contains(c.Id))).Select(d => d.Valore)];

    public Task<IReadOnlyList<string>> Consultabili(string famigliaId, IReadOnlyCollection<string> ids, CancellationToken annulla) =>
        Id(k => k.Partizione == famigliaId, c => c.Consultabile && ids.Contains(c.Id));

    public async Task<IReadOnlyList<Conversazione>> Conversazioni(string membroId, string? dopo, int massimo, CancellationToken annulla) =>
        [.. (await Cerca<Conversazione>(k => k.Partizione == membroId, c => !c.Eliminata && c.Messaggi > 0 && (dopo is null || string.CompareOrdinal(c.Ordine, dopo) < 0)))
            .Select(d => d.Valore).OrderByDescending(c => c.Ordine, StringComparer.Ordinal).Take(massimo)];

    public async Task<IReadOnlyList<MessaggioChat>> Messaggi(string membroId, string conversazioneId, int? prima, int massimo, CancellationToken annulla) =>
        [.. (await Cerca<MessaggioChat>(k => k.Partizione == membroId, m => m.ConversazioneId == conversazioneId && (prima is null || m.Numero < prima)))
            .Select(d => d.Valore).OrderByDescending(m => m.Numero).Take(massimo)];

    public async Task<IReadOnlyList<Provenienza>> Provenienze(string membroId, string conversazioneId, CancellationToken annulla) =>
        [.. (await Cerca<MessaggioChat>(k => k.Partizione == membroId, m => m.ConversazioneId == conversazioneId && m.Autore == AutoreMessaggio.Foresta))
            .Select(d => d.Valore).OrderBy(m => m.Numero).Select(m => new Provenienza(m.Numero, [.. m.Visti.Select(v => v.ContenutoId)], m.VociViste ?? [], m.Escluse ?? []))];

    public async Task<IReadOnlyList<string>> IdMessaggi(string membroId, string conversazioneId, CancellationToken annulla) =>
        [.. (await Cerca<MessaggioChat>(k => k.Partizione == membroId, m => m.ConversazioneId == conversazioneId)).Select(d => d.Valore.Id)];

    public async Task<IReadOnlyList<string>> IdConversazioni(string membroId, CancellationToken annulla) =>
        [.. (await Cerca<Conversazione>(k => k.Partizione == membroId, _ => true)).Select(d => d.Valore.Id)];

    public async Task<IReadOnlyList<string>> IdMessaggi(string membroId, CancellationToken annulla) =>
        [.. (await Cerca<MessaggioChat>(k => k.Partizione == membroId, _ => true)).Select(d => d.Valore.Id)];

    public async Task<IReadOnlyList<AzioneChat>> Azioni(string membroId, IReadOnlyCollection<string> messaggiIds, CancellationToken annulla) =>
        [.. (await Cerca<AzioneChat>(k => k.Partizione == membroId, a => messaggiIds.Contains(a.MessaggioId))).Select(d => d.Valore).OrderBy(a => a.Numero)];

    public async Task<IReadOnlyList<string>> IdAzioni(string membroId, string? conversazioneId, CancellationToken annulla) =>
        [.. (await Cerca<AzioneChat>(k => k.Partizione == membroId, a => conversazioneId is null || a.ConversazioneId == conversazioneId)).Select(d => d.Valore.Id)];

    public async Task<IReadOnlyList<(string MembroId, string Id)>> InEliminazione(CancellationToken annulla) =>
        [.. (await Cerca<Conversazione>(_ => true, c => c.Eliminata)).Select(d => (d.Valore.MembroId, d.Valore.Id))];

    public async Task<IReadOnlyList<(string FamigliaId, string MembroId)>> Proprietari(CancellationToken annulla) =>
        [.. (await Cerca<Conversazione>(_ => true, _ => true)).Select(d => (d.Valore.FamigliaId, d.Valore.MembroId))
            .Union((await Cerca<MessaggioChat>(_ => true, _ => true)).Select(d => (d.Valore.FamigliaId, d.Valore.MembroId)))
            .Union((await Cerca<AzioneChat>(_ => true, _ => true)).Select(d => (d.Valore.FamigliaId, d.Valore.MembroId)))];

    public Task<IReadOnlyList<string>> ConEtichetta(string famigliaId, string membroId, CancellationToken annulla) =>
        Id(k => k.Partizione == famigliaId, c => c.PersoneIds.Contains(membroId));

    public Task<IReadOnlyList<string>> NelCestino(string famigliaId, DateTimeOffset entro, CancellationToken annulla) =>
        Id(k => k.Partizione == famigliaId, c => c.EliminatoIl <= entro);

    public Task<IReadOnlyList<RiferimentoContenuto>> EliminatiEntro(DateTimeOffset istante, CancellationToken annulla) =>
        DiTutti<Contenuto>(c => c.EliminatoIl <= istante, c => c.FamigliaId);

    public Task<IReadOnlyList<RiferimentoContenuto>> InCaricamentoDaPrima(DateTimeOffset istante, CancellationToken annulla) =>
        DiTutti<Contenuto>(c => c.Stato == StatoContenuto.InCaricamento && c.CreatoIl <= istante, c => c.FamigliaId);

    public Task<IReadOnlyList<RiferimentoContenuto>> FermiInCoda(DateTimeOffset istante, DateTimeOffset adesso, CancellationToken annulla) =>
        DiTutti<Contenuto>(
            c => c is { EliminatoIl: null, Stato: StatoContenuto.InElaborazione }
                && (c.AggiornatoIl <= istante || c.Elaborazione.RiprendeDal <= adesso) && !(c.Elaborazione.RinviataAl > adesso),
            c => c.FamigliaId);

    public Task<IReadOnlyList<RiferimentoContenuto>> CancellatiEntro(DateTimeOffset istante, CancellationToken annulla) =>
        DiTutti<CancellazioneContenuto>(c => c.FileCancellatiIl is null && c.CancellatoIl <= istante, c => c.FamigliaId);

    public async Task<IReadOnlyList<RiferimentoContenuto>> DaRiordinare(DateTimeOffset istante, CancellationToken annulla) =>
        [.. (await Cerca<RiordinoFile>(_ => true, r => r.CreatoIl <= istante)).Select(r => new RiferimentoContenuto(r.Valore.FamigliaId, r.Valore.ContenutoId))];

    public async Task<IReadOnlyList<RiferimentoContenuto>> CollegatiInSospeso(DateTimeOffset istante, CancellationToken annulla) =>
        [.. (await Cerca<CollegatiDaAllineare>(_ => true, r => !r.Fatto && r.CreatoIl <= istante)).Select(r => new RiferimentoContenuto(r.Valore.FamigliaId, r.Valore.ContenutoId))];

    public async Task<IReadOnlyList<RiferimentoContenuto>> ProposteInSospeso(DateTimeOffset istante, CancellationToken annulla) =>
        [.. (await Cerca<EstrazioneContenuto>(_ => true, r => r.DaAllineareDal <= istante)).Select(r => new RiferimentoContenuto(r.Valore.FamigliaId, r.Valore.ContenutoId))];

    public async Task<IReadOnlyList<RiferimentoContenuto>> ConEstrazione(CancellationToken annulla) =>
        [.. (await Cerca<EstrazioneContenuto>(_ => true, _ => true)).Select(r => new RiferimentoContenuto(r.Valore.FamigliaId, r.Valore.ContenutoId))];

    public async Task<IReadOnlyList<ContenutoIndicizzabile>> Indicizzabili(CancellationToken annulla) =>
        [.. (await Cerca<Contenuto>(_ => true, c => c.Stato is StatoContenuto.Pronto or StatoContenuto.DaVerificare or StatoContenuto.Errore))
            .Select(d => new ContenutoIndicizzabile(d.Valore.FamigliaId, d.Valore.Id, d.Etag, d.Valore.EliminatoIl is not null, d.Valore.AggiornatoIl))];

    public async Task<IReadOnlyList<IndiceContenuto>> Indici(CancellationToken annulla) =>
        [.. (await Cerca<IndiceContenuto>(_ => true, _ => true)).Select(d => d.Valore)];

    private static bool Visibile(Contenuto c, string lettore) => c.Stato != StatoContenuto.InCaricamento || c.CreatoDa == lettore;

    private async Task<IReadOnlyList<string>> Id(Func<(string Contenitore, string Partizione, string Id), bool> dove, Func<Contenuto, bool> filtro) =>
        [.. (await Cerca(dove, filtro)).Select(d => d.Valore.Id)];

    private async Task<IReadOnlyList<RiferimentoContenuto>> DiTutti<T>(Func<T, bool> filtro, Func<T, string> famiglia) where T : class, IDocumento =>
        [.. (await Cerca(_ => true, filtro)).Select(d => new RiferimentoContenuto(famiglia(d.Valore), d.Valore.Id))];

    private async Task<IReadOnlyList<Documento<T>>> Cerca<T>(Func<(string Contenitore, string Partizione, string Id), bool> dove, Func<T, bool> filtro)
        where T : class, IDocumento
    {
        await Task.Yield();
        lock (dati)
        {
            return [.. dati.Where(d => d.Value.Tipo == typeof(T) && dove(d.Key)).Select(d => Converti<T>(d.Value)).Where(d => filtro(d.Valore))];
        }
    }

    /// <summary>Di che nucleo è ogni documento, letto dal JSON come fa Cosmos DB.</summary>
    public IReadOnlyList<ChiaveDocumento> DocumentiDi(string famigliaId)
    {
        lock (dati)
        {
            return [.. dati.Where(d => d.Value.Tipo != typeof(EliminazioneNucleo) && d.Key.Contenitore is not ("utenti" or "sessioni" or "richieste")
                    && JsonDocument.Parse(d.Value.Json).RootElement.TryGetProperty("famigliaId", out var f) && f.GetString() == famigliaId)
                .Select(d => new ChiaveDocumento(d.Key.Contenitore, d.Key.Partizione, d.Key.Id))];
        }
    }

    public void Cancella(ChiaveDocumento d)
    {
        lock (dati)
        {
            dati.Remove((d.Contenitore, d.Partizione, d.Id));
        }
    }

    public async Task<IReadOnlyList<T>> Tutti<T>(Func<T, bool> filtro) where T : class, IDocumento => [.. (await Cerca(_ => true, filtro)).Select(d => d.Valore)];

    /// <summary>Tutto ciò che c'è, con quel testo nel JSON o nella chiave.</summary>
    public IReadOnlyList<string> Con(string testo)
    {
        lock (dati)
        {
            return [.. dati.Where(d => $"{d.Key} {System.Text.Encoding.UTF8.GetString(d.Value.Json)}".Contains(testo, StringComparison.Ordinal)).Select(d => $"{d.Value.Tipo.Name} {d.Key}")];
        }
    }

    private static Documento<T> Converti<T>((Type, byte[] Json, string Etag) d) where T : class, IDocumento =>
        new(JsonSerializer.Deserialize<T>(d.Json, FormatoJson.Opzioni)!, d.Etag);
}

/// <summary>Come il contenitore dei frammenti sull'emulatore: vettori e radici delle parole, uniti con <see cref="Fusione"/>.</summary>
internal sealed class FrammentiInMemoria : IArchivioFrammenti
{
    private readonly ConcurrentDictionary<(string FamigliaId, string Id), byte[]> dati = [];

    public Task<IReadOnlyList<Frammento>> Di(string famigliaId, string contenutoId, CancellationToken annulla) =>
        Task.FromResult<IReadOnlyList<Frammento>>([.. Tutti(famigliaId).Where(f => f.ContenutoId == contenutoId)]);

    public Task Salva(string famigliaId, IReadOnlyList<Frammento> frammenti, CancellationToken annulla)
    {
        annulla.ThrowIfCancellationRequested();
        foreach (var f in frammenti)
        {
            Assert.Equal(famigliaId, f.FamigliaId);
            dati[(famigliaId, f.Id)] = JsonSerializer.SerializeToUtf8Bytes(f, FormatoJson.Opzioni);
        }

        return Task.CompletedTask;
    }

    public Task Elimina(string famigliaId, IReadOnlyList<string> ids, CancellationToken annulla)
    {
        foreach (var id in ids)
        {
            dati.TryRemove((famigliaId, id), out _);
        }

        return Task.CompletedTask;
    }

    public Task<IReadOnlyList<Frammento>> Cerca(string famigliaId, FiltroFrammenti f, CancellationToken annulla)
    {
        var ammessi = Tutti(famigliaId).Where(x => x.Attivo
            && (f.MembroId is null || x.PersoneIds.Count == 0 || x.PersoneIds.Contains(f.MembroId))
            && (f.AreaId is null || x.AreeIds.Contains(f.AreaId))
            && (f.TipoDocumento is null || x.TipoDocumento == f.TipoDocumento)
            && (f.Dal is null || x.Giorno >= f.Dal)
            && (f.Al is null || x.Giorno <= f.Al)).ToDictionary(x => x.Id);
        IReadOnlyList<string> perVettore = f.Vettore is null ? [] :
            [.. ammessi.Values.Where(x => x.Vettore is not null && x.ModelloVettore == f.ModelloVettore).OrderByDescending(x => x.Vettore!.Zip(f.Vettore, (a, b) => (double)a * b).Sum()).Take(f.Massimo).Select(x => x.Id)];
        var radici = f.Termini.Select(TerminiRicerca.Radice).ToList();
        var perTesto = Fusione.PerTermini([.. ammessi.Values
            .Select(x => new TerminiTrovati(x.Id, Presenti(x.Testo), Presenti(x.Titolo)))
            .Where(x => x.NelTesto.Concat(x.NelTitolo).Any(p => p))]).Take(f.Massimo);
        return Task.FromResult<IReadOnlyList<Frammento>>(
            [.. Fusione.Unisci(perVettore, [.. perTesto]).Take(f.Massimo).Select(id => ammessi[id] with { Vettore = null, Impronta = null, ModelloVettore = null })]);

        bool[] Presenti(string? testo) => [.. radici.Select(r => testo?.Contains(r, StringComparison.OrdinalIgnoreCase) == true)];
    }

    public Task<IReadOnlyList<string>> ConParola(string famigliaId, string parola, CancellationToken annulla) =>
        Task.FromResult<IReadOnlyList<string>>(
            [.. Tutti(famigliaId).Where(f => !f.Scheda && f.Testo.Contains(parola, StringComparison.OrdinalIgnoreCase)).Select(f => f.ContenutoId).Distinct()]);

    public IReadOnlyList<string> Ids(string famigliaId) => [.. dati.Keys.Where(k => k.FamigliaId == famigliaId).Select(k => k.Id)];

    private IEnumerable<Frammento> Tutti(string famigliaId) =>
        dati.Where(d => d.Key.FamigliaId == famigliaId).Select(d => JsonSerializer.Deserialize<Frammento>(d.Value, FormatoJson.Opzioni)!);
}

/// <summary>Le sue scritture si contano con quelle del deposito: un processo che muore le perde tutte.</summary>
internal sealed class FrammentiFragile(IArchivioFrammenti vero, DepositoFragile deposito) : IArchivioFrammenti
{
    public int Scritti { get; private set; }

    /// <summary>
    /// Scritture che l'emulatore di Cosmos DB, quando il computer è carico, ha interrotto da solo per il tempo: nei suoi
    /// log è l'errore 57014 di PostgreSQL, qui arriva 500 con sottostato 0. In memoria non succede mai.
    /// </summary>
    public int Annullate { get; private set; }

    /// <summary>Contenuti inventati che hanno ogni parola cercata.</summary>
    public IReadOnlyList<string> InPiu { get; set; } = [];

    public Task<IReadOnlyList<Frammento>> Di(string famigliaId, string contenutoId, CancellationToken annulla) => vero.Di(famigliaId, contenutoId, annulla);

    public async Task Salva(string famigliaId, IReadOnlyList<Frammento> frammenti, CancellationToken annulla)
    {
        // Muore a metà di un gruppo: una parte è già salvata.
        if (frammenti.Count > 0 && deposito.Interrotta)
        {
            await vero.Salva(famigliaId, [.. frammenti.Take(frammenti.Count / 2)], CancellationToken.None);
            throw new IOException(deposito.Messaggio);
        }

        try
        {
            await vero.Salva(famigliaId, frammenti, annulla);
        }
        catch (CosmosException e) when (e is { StatusCode: HttpStatusCode.InternalServerError, SubStatusCode: 0 })
        {
            Annullate++;
            throw;
        }

        Scritti += frammenti.Count;
    }

    public Task Elimina(string famigliaId, IReadOnlyList<string> ids, CancellationToken annulla) =>
        ids.Count > 0 && deposito.Interrotta ? throw new IOException(deposito.Messaggio) : vero.Elimina(famigliaId, ids, annulla);

    public Task<IReadOnlyList<Frammento>> Cerca(string famigliaId, FiltroFrammenti filtro, CancellationToken annulla) =>
        vero.Cerca(famigliaId, filtro, annulla);

    public async Task<IReadOnlyList<string>> ConParola(string famigliaId, string parola, CancellationToken annulla) =>
        [.. InPiu, .. await vero.ConParola(famigliaId, parola, annulla)];
}

/// <summary>Il modello simulato della chat, a cui si può far dire e fare altro.</summary>
internal sealed class ChatFragile(IModelloChat vero) : IModelloChat
{
    private int chiamate;

    /// <summary>Quante volte si è pagato.</summary>
    public int Chiamate => chiamate;

    public ConcurrentQueue<RichiestaChat> Richieste { get; } = [];

    public bool Spenta { get; set; }

    /// <summary>Prima di rispondere. Riceve il numero della chiamata, da uno.</summary>
    public Func<int, CancellationToken, Task>? Durante { get; set; }

    /// <summary>Al posto del simulatore: il JSON della risposta oppure le chiamate a strumenti. Nullo per lasciar fare a lui.</summary>
    public Func<int, (string Json, ChiamataStrumento[] Chiamate)?>? Copione { get; set; }

    public bool Disponibile => !Spenta;

    public string Modello => vero.Modello;

    public string VersionePrompt => vero.VersionePrompt;

    public long Token(RichiestaChat richiesta) => vero.Token(richiesta);

    public long Stima(RichiestaChat richiesta) => vero.Stima(richiesta);

    public async Task<EsitoModelloChat> Rispondi(RichiestaChat richiesta, Action<string> pezzo, CancellationToken annulla)
    {
        // I turni sono un elenco che cresce: qui serve com'è adesso.
        Richieste.Enqueue(richiesta with { Turni = [.. richiesta.Turni] });
        var numero = Interlocked.Increment(ref chiamate);
        await (Durante?.Invoke(numero, annulla) ?? Task.CompletedTask);
        if (Copione?.Invoke(numero) is not { } scritta)
        {
            return await vero.Rispondi(richiesta, pezzo, annulla);
        }

        foreach (var parte in scritta.Json.Chunk(5))
        {
            pezzo(new string(parte));
        }

        return new EsitoModelloChat(scritta.Json, scritta.Chiamate, 1000, 1000);
    }
}

internal sealed class RegistroLog : Microsoft.Extensions.Logging.ILoggerProvider, Microsoft.Extensions.Logging.ILogger
{
    public ConcurrentQueue<string> Righe { get; } = [];

    public Microsoft.Extensions.Logging.ILogger CreateLogger(string categoryName) => this;

    public IDisposable? BeginScope<TState>(TState state) where TState : notnull => null;

    public bool IsEnabled(Microsoft.Extensions.Logging.LogLevel logLevel) => true;

    public void Log<TState>(
        Microsoft.Extensions.Logging.LogLevel logLevel, Microsoft.Extensions.Logging.EventId eventId, TState state, Exception? exception, Func<TState, Exception?, string> formatter) =>
        Righe.Enqueue($"{formatter(state, exception)} {exception}");

    public void Dispose()
    {
        // Niente da liberare.
    }
}

internal sealed class VettoriFragili(IVettori veri) : IVettori
{
    private int testi;
    private int chiamate;

    /// <summary>Testi di cui si è pagato il vettore.</summary>
    public int Testi => testi;

    public Exception? Guasto { get; set; }

    /// <summary>Mentre il servizio lavora: riceve la scadenza della chiamata.</summary>
    public Func<CancellationToken, Task>? Durante { get; set; }

    /// <summary>La risposta è arrivata, e quindi pagata.</summary>
    public Action? Arrivata { get; set; }

    /// <summary>Anche quelle non riuscite.</summary>
    public int Chiamate => chiamate;

    /// <summary>Guasto solo per le richieste con questo testo.</summary>
    public string? SoloCon { get; set; }

    public string Modello { get; set; } = veri.Modello;

    public long Stima(IReadOnlyList<string> daCalcolare) => veri.Stima(daCalcolare);

    public async Task<VettoriCalcolati> Calcola(IReadOnlyList<string> daCalcolare, CancellationToken annulla)
    {
        Interlocked.Increment(ref chiamate);
        await (Durante?.Invoke(annulla) ?? Task.CompletedTask);
        var calcolati = Guasto is null || (SoloCon is { } parte && !daCalcolare.Any(t => t.Contains(parte, StringComparison.Ordinal))) ? await veri.Calcola(daCalcolare, annulla) : throw Guasto;
        Interlocked.Add(ref testi, daCalcolare.Count);
        Arrivata?.Invoke();
        return calcolati;
    }
}

internal sealed class ArchivioInMemoria : IArchivioFile
{
    public ConcurrentDictionary<string, byte[]> File { get; } = [];

    public Task Salva(string percorso, byte[] dati, string mime, CancellationToken annulla)
    {
        File[percorso] = dati;
        return Task.CompletedTask;
    }

    public Task<Stream?> Leggi(string percorso, CancellationToken annulla) =>
        Task.FromResult<Stream?>(File.TryGetValue(percorso, out var dati) ? new MemoryStream(dati) : null);

    public Task<T> Esamina<T>(string percorso, Func<FileAperto, Task<T>> esame, CancellationToken annulla) =>
        File.TryGetValue(percorso, out var dati)
            ? esame(new FileAperto(new MemoryStream(dati), dati.Length, Versione(dati)))
            : throw new FileCambiato(mancante: true);

    public Task<long> Copia(string origine, string versione, string destinazione, CancellationToken annulla) =>
        !File.TryGetValue(origine, out var dati) ? throw new FileCambiato(mancante: true)
        : Versione(dati) != versione || !File.TryAdd(destinazione, dati) ? throw new FileCambiato(mancante: false)
        : Task.FromResult((long)dati.Length);

    public Task<Caricamento> FirmaScrittura(string percorso, string mime, DateTimeOffset scadeIl, CancellationToken annulla) =>
        Task.FromResult(new Caricamento($"memoria:{percorso}", new Dictionary<string, string> { ["Content-Type"] = mime }, scadeIl));

    public Task<UrlLettura> FirmaLettura(string percorso, string mime, DateTimeOffset scadeIl, CancellationToken annulla) =>
        Task.FromResult(new UrlLettura($"memoria:{percorso}", scadeIl));

    private static string Versione(byte[] dati) => Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(dati));

    public Task Elimina(string percorso, CancellationToken annulla)
    {
        File.TryRemove(percorso, out _);
        return Task.CompletedTask;
    }

    public Task EliminaCartella(string cartella, CancellationToken annulla) =>
        Task.WhenAll(File.Keys.Where(p => p.StartsWith(cartella, StringComparison.Ordinal)).Select(p => Elimina(p, annulla)));

    public Task<IReadOnlyList<string>> Elenca(string inizio, CancellationToken annulla) =>
        Task.FromResult<IReadOnlyList<string>>([.. File.Keys.Where(p => p.StartsWith(inizio, StringComparison.Ordinal))]);
}

/// <summary>Permette di fermare una lettura e di cambiare l'esito di una copia, per simularle lente o fallite.</summary>
internal sealed class ArchivioFragile(IArchivioFile vero) : IArchivioFile
{
    private Func<Func<Task<long>>, Task<long>>? prossimaCopia;
    private Func<Task>? prossimoEsame;

    public IArchivioFile Vero => vero;

    /// <summary>Vale per una sola copia. Riceve la copia vera, da eseguire quando e se serve.</summary>
    public Func<Func<Task<long>>, Task<long>> ProssimaCopia { set => prossimaCopia = value; }

    /// <summary>Vale per un solo esame, tra l'apertura del file e la sua lettura.</summary>
    public Func<Task> ProssimoEsame { set => prossimoEsame = value; }

    public Task<long> Copia(string origine, string versione, string destinazione, CancellationToken annulla)
    {
        Task<long> Vera() => vero.Copia(origine, versione, destinazione, annulla);
        return Interlocked.Exchange(ref prossimaCopia, null) is { } finta ? finta(Vera) : Vera();
    }

    public Task Salva(string percorso, byte[] dati, string mime, CancellationToken annulla) => vero.Salva(percorso, dati, mime, annulla);

    public Task<Stream?> Leggi(string percorso, CancellationToken annulla) => vero.Leggi(percorso, annulla);

    public Task<T> Esamina<T>(string percorso, Func<FileAperto, Task<T>> esame, CancellationToken annulla) =>
        vero.Esamina(percorso, async aperto =>
        {
            await (Interlocked.Exchange(ref prossimoEsame, null)?.Invoke() ?? Task.CompletedTask);
            return await esame(aperto);
        }, annulla);

    public Task<Caricamento> FirmaScrittura(string percorso, string mime, DateTimeOffset scadeIl, CancellationToken annulla) =>
        vero.FirmaScrittura(percorso, mime, scadeIl, annulla);

    public Task<UrlLettura> FirmaLettura(string percorso, string mime, DateTimeOffset scadeIl, CancellationToken annulla) =>
        vero.FirmaLettura(percorso, mime, scadeIl, annulla);

    public Task Elimina(string percorso, CancellationToken annulla) => vero.Elimina(percorso, annulla);

    public Task EliminaCartella(string cartella, CancellationToken annulla) => vero.EliminaCartella(cartella, annulla);

    public Task<IReadOnlyList<string>> Elenca(string inizio, CancellationToken annulla) => vero.Elenca(inizio, annulla);
}

internal sealed class NucleiInMemoria(DepositoInMemoria deposito, FrammentiInMemoria frammenti) : IArchivioNuclei
{
    public DepositoInMemoria Deposito => deposito;

    public Task<IReadOnlyList<ChiaveDocumento>> Documenti(string famigliaId, CancellationToken annulla) =>
        Task.FromResult<IReadOnlyList<ChiaveDocumento>>(
            [.. deposito.DocumentiDi(famigliaId), .. frammenti.Ids(famigliaId).Select(id => new ChiaveDocumento(SchemaDatabase.Frammenti, famigliaId, id))]);

    public async Task<IReadOnlyList<string>> Utenti(string famigliaId, CancellationToken annulla) =>
        [.. (await deposito.Tutti<Utente>(u => u.FamigliaId == famigliaId)).Select(u => u.Id)];

    public Task Cancella(ChiaveDocumento documento, CancellationToken annulla)
    {
        deposito.Cancella(documento);
        return documento.Contenitore == SchemaDatabase.Frammenti ? frammenti.Elimina(documento.Partizione, [documento.Id], annulla) : Task.CompletedTask;
    }

    public Task<IReadOnlyList<EliminazioneNucleo>> Eliminati(CancellationToken annulla) => deposito.Tutti<EliminazioneNucleo>(_ => true);

    public Task<IReadOnlyList<Esportazione>> EsportazioniInSospeso(DateTimeOffset istante, DateTimeOffset adesso, CancellationToken annulla) =>
        deposito.Tutti<Esportazione>(e => (e.Stato == StatoEsportazione.InPreparazione && e.AggiornataIl <= istante) || (e.Stato == StatoEsportazione.Pronta && e.ScadeIl <= adesso)
            || (e.Stato == StatoEsportazione.Errore && !e.Pulita));

    public IAsyncEnumerable<Contenuto> Contenuti(string famigliaId, CancellationToken annulla) => InOrdine<Contenuto>(famigliaId, c => c.Consultabile);

    public IAsyncEnumerable<T> Voci<T>(string famigliaId, CancellationToken annulla) where T : VoceAgenda => InOrdine<T>(famigliaId, v => v.EliminatoIl is null && v.Confermata);

    public IAsyncEnumerable<Lista> Liste(string famigliaId, CancellationToken annulla) => InOrdine<Lista>(famigliaId, l => l.EliminatoIl is null);

    private async IAsyncEnumerable<T> InOrdine<T>(string famigliaId, Func<T, bool> filtro) where T : class, IDocumento
    {
        foreach (var documento in (await deposito.Elenca<T>(famigliaId, CancellationToken.None)).Select(d => d.Valore).Where(filtro).OrderBy(d => d.Id, StringComparer.Ordinal))
        {
            yield return documento;
        }
    }
}

/// <summary>Ogni cancellazione conta come una scrittura del deposito: un processo che muore si ferma a una qualsiasi.</summary>
internal sealed class NucleiFragile(IArchivioNuclei vero, DepositoFragile deposito) : IArchivioNuclei
{
    public IArchivioNuclei Vero => vero;

    public Task<IReadOnlyList<ChiaveDocumento>> Documenti(string famigliaId, CancellationToken annulla) => vero.Documenti(famigliaId, annulla);

    public Task<IReadOnlyList<string>> Utenti(string famigliaId, CancellationToken annulla) => vero.Utenti(famigliaId, annulla);

    /// <summary>Come una rete: chi la annulla mentre è in corso la perde.</summary>
    public async Task Cancella(ChiaveDocumento documento, CancellationToken annulla)
    {
        if (deposito.Interrotta)
        {
            throw new IOException(deposito.Messaggio);
        }

        await Task.Delay(1, annulla);
        await vero.Cancella(documento, annulla);
    }

    public Task<IReadOnlyList<EliminazioneNucleo>> Eliminati(CancellationToken annulla) => vero.Eliminati(annulla);

    public Task<IReadOnlyList<Esportazione>> EsportazioniInSospeso(DateTimeOffset istante, DateTimeOffset adesso, CancellationToken annulla) =>
        vero.EsportazioniInSospeso(istante, adesso, annulla);

    public IAsyncEnumerable<Contenuto> Contenuti(string famigliaId, CancellationToken annulla) => vero.Contenuti(famigliaId, annulla);

    public IAsyncEnumerable<T> Voci<T>(string famigliaId, CancellationToken annulla) where T : VoceAgenda => vero.Voci<T>(famigliaId, annulla);

    public IAsyncEnumerable<Lista> Liste(string famigliaId, CancellationToken annulla) => vero.Liste(famigliaId, annulla);
}

internal sealed class EsportazioniInMemoria : IArchivioEsportazioni
{
    public const string Schema = "memoria-zip:";

    public ConcurrentDictionary<string, byte[]> File { get; } = [];

    public async Task<long> Scrivi(string percorso, Func<Stream, Task> scrivi, CancellationToken annulla)
    {
        using var dati = new MemoryStream();
        await using (var flusso = new SoloScrittura(dati))
        {
            await scrivi(flusso);
        }

        File[percorso] = dati.ToArray();
        return dati.Length;
    }

    public Task<UrlLettura> FirmaLettura(string percorso, string nome, DateTimeOffset scadeIl, CancellationToken annulla) =>
        Task.FromResult(new UrlLettura($"{Schema}{percorso}", scadeIl));

    public Task EliminaCartella(string cartella, CancellationToken annulla)
    {
        foreach (var percorso in File.Keys.Where(p => p.StartsWith(cartella, StringComparison.Ordinal)))
        {
            File.TryRemove(percorso, out _);
        }

        return Task.CompletedTask;
    }

    /// <summary>Come il flusso verso Azure: non si torna indietro.</summary>
    private sealed class SoloScrittura(Stream sotto) : Stream
    {
        public override bool CanRead => false;

        public override bool CanSeek => false;

        public override bool CanWrite => true;

        public override long Length => throw new NotSupportedException();

        public override long Position { get => throw new NotSupportedException(); set => throw new NotSupportedException(); }

        public override void Flush() => sotto.Flush();

        public override int Read(byte[] buffer, int offset, int count) => throw new NotSupportedException();

        public override long Seek(long offset, SeekOrigin origin) => throw new NotSupportedException();

        public override void SetLength(long value) => throw new NotSupportedException();

        public override void Write(byte[] buffer, int offset, int count) => sotto.Write(buffer, offset, count);
    }
}

internal sealed class EsportazioniFragile(IArchivioEsportazioni vero) : IArchivioEsportazioni
{
    public IArchivioEsportazioni Vero => vero;

    /// <summary>Prima di cominciare a scrivere. Può fallire.</summary>
    public Func<Task>? PrimaDiScrivere { get; set; }

    /// <summary>Con il file completo, prima di salvarne l'esito.</summary>
    public Func<Task>? DopoAverScritto { get; set; }

    public bool EliminazioneGuasta { get; set; }

    public async Task<long> Scrivi(string percorso, Func<Stream, Task> scrivi, CancellationToken annulla)
    {
        await (PrimaDiScrivere?.Invoke() ?? Task.CompletedTask);
        var byteScritti = await vero.Scrivi(percorso, scrivi, annulla);
        await (DopoAverScritto?.Invoke() ?? Task.CompletedTask);
        return byteScritti;
    }

    public Task<UrlLettura> FirmaLettura(string percorso, string nome, DateTimeOffset scadeIl, CancellationToken annulla) => vero.FirmaLettura(percorso, nome, scadeIl, annulla);

    public Task EliminaCartella(string cartella, CancellationToken annulla) =>
        EliminazioneGuasta ? Task.FromException(new IOException("segreto")) : vero.EliminaCartella(cartella, annulla);
}

/// <summary>Il token di prova è l'email: chi la scrive è quella persona.</summary>
internal sealed class GoogleFinto : IVerificaGoogle
{
    public Task<IdentitaGoogle> Verifica(string idToken, CancellationToken annulla) =>
        idToken.Contains('@') ? Task.FromResult(new IdentitaGoogle($"google-{idToken}", idToken)) : throw new RegolaViolata("token_google_non_valido");
}

/// <summary>Lascia passare un numero fisso di scritture, poi si interrompe come farebbe un processo che muore.</summary>
internal sealed class DepositoFragile(IDeposito vero) : IDeposito
{
    private readonly ConcurrentDictionary<string, ConcurrentQueue<string>> seguite = [];
    private int rimaste = int.MaxValue;

    public int ScrittureRimaste { set => rimaste = value; }

    /// <summary>Messaggio dell'errore quando le scritture sono finite.</summary>
    public string Messaggio { get; set; } = "Interrotto";

    /// <summary>Conta una scrittura e dice se è una di troppo.</summary>
    public bool Interrotta => Interlocked.Decrement(ref rimaste) < 0;

    /// <summary>Eseguita una volta sola, subito dopo la scrittura di un documento di quel tipo.</summary>
    public (Type Tipo, Func<Task> Azione)? DopoScrittura { get; set; }

    /// <summary>Come `DopoScrittura`, subito prima.</summary>
    public (Type Tipo, Func<Task> Azione)? PrimaDiScrivere { get; set; }

    /// <summary>Le prossime scritture di un documento di quel tipo falliscono, senza lasciare nulla.</summary>
    public (Type Tipo, int Volte)? Guasto { get; set; }

    /// <summary>Ogni scrittura di un documento di quel tipo trova che un'altra è arrivata prima.</summary>
    public Type? Conteso { get; set; }

    /// <summary>Quante volte `Conteso` vale ancora.</summary>
    public int Contese { get; set; } = int.MaxValue;

    /// <summary>Eseguita a ogni scrittura contesa, prima del conflitto: riceve quante ne restano.</summary>
    public Func<int, Task>? Contesa { get; set; }

    public Task<Documento<T>?> Leggi<T>(string partizione, string id, CancellationToken annulla) where T : class, IDocumento
    {
        // Come un database vero.
        annulla.ThrowIfCancellationRequested();
        Segna<T>(partizione);
        return vero.Leggi<T>(partizione, id, annulla);
    }

    public Task<IReadOnlyList<Documento<T>>> Elenca<T>(string partizione, CancellationToken annulla) where T : class, IDocumento
    {
        Segna<T>(partizione);
        return vero.Elenca<T>(partizione, annulla);
    }

    /// <summary>Da adesso ricorda le letture di quella partizione: le altre prove usano lo stesso deposito.</summary>
    public void Segui(string partizione) => seguite[partizione] = [];

    /// <summary>I tipi letti, in ordine.</summary>
    public IReadOnlyList<string> Seguite(string partizione) => [.. seguite[partizione]];

    private void Segna<T>(string partizione)
    {
        if (seguite.TryGetValue(partizione, out var lette))
        {
            lette.Enqueue(typeof(T).Name);
        }
    }

    public Task<IReadOnlyList<Documento<Invito>>> InvitiInAttesa(string famigliaId, CancellationToken annulla) =>
        vero.InvitiInAttesa(famigliaId, annulla);

    public Task<IReadOnlyList<Membro>> MembriConAccount(CancellationToken annulla) => vero.MembriConAccount(annulla);

    public Task<IReadOnlyList<Documento<Utente>>> UtentiConFid(string fid, CancellationToken annulla) => vero.UtentiConFid(fid, annulla);

    public async Task<IReadOnlyList<string>> Scrivi(string partizione, IReadOnlyList<Scrittura> scritture, CancellationToken annulla)
    {
        if (Interrotta)
        {
            throw new IOException(Messaggio);
        }

        if (Guasto is var (guasto, volte) && volte > 0 && scritture.Any(s => (s is Scrittura.Crea c ? c.Documento : ((Scrittura.Sostituisci)s).Documento).GetType() == guasto))
        {
            Guasto = (guasto, volte - 1);
            throw new IOException(Messaggio);
        }

        if (scritture.Any(s => (s is Scrittura.Crea c ? c.Documento : ((Scrittura.Sostituisci)s).Documento).GetType() == Conteso) && Contese > 0)
        {
            Contese--;
            await (Contesa?.Invoke(Contese) ?? Task.CompletedTask);
            throw new ConflittoScrittura();
        }

        if (PrimaDiScrivere is var (atteso, prima)
            && scritture.Any(s => (s is Scrittura.Crea c ? c.Documento : ((Scrittura.Sostituisci)s).Documento).GetType() == atteso))
        {
            PrimaDiScrivere = null;
            await prima();
        }

        var etags = await vero.Scrivi(partizione, scritture, annulla);
        if (DopoScrittura is var (tipo, azione)
            && scritture.Any(s => (s is Scrittura.Crea c ? c.Documento : ((Scrittura.Sostituisci)s).Documento).GetType() == tipo))
        {
            DopoScrittura = null;
            await azione();
        }

        return etags;
    }

    public Task Elimina<T>(string partizione, string id, CancellationToken annulla) where T : class, IDocumento =>
        Interrotta ? throw new IOException(Messaggio) : vero.Elimina<T>(partizione, id, annulla);
}

/// <summary>Ricorda che cosa è stato accodato e può smettere di funzionare.</summary>
internal sealed class CodaFragile(ICodaElaborazione vera) : ICodaElaborazione, ICodaNotifiche, ICodaNuclei
{
    public ConcurrentQueue<string> Nuclei { get; } = [];

    public Task Accoda(LavoroEsportazione lavoro, CancellationToken annulla) => AccodaNucleo(lavoro.EsportazioneId, () => ((ICodaNuclei)vera).Accoda(lavoro, annulla));

    public Task Accoda(LavoroEliminazione lavoro, CancellationToken annulla) => AccodaNucleo(lavoro.NucleoEliminatoId, () => ((ICodaNuclei)vera).Accoda(lavoro, annulla));

    private async Task AccodaNucleo(string id, Func<Task> accoda)
    {
        if (Guasta)
        {
            throw new IOException("Coda non disponibile");
        }

        await accoda();
        Nuclei.Enqueue(id);
    }

    private readonly ConcurrentQueue<LavoroContenuto> accodati = [];

    public bool Guasta { get; set; }

    public ConcurrentQueue<(LavoroNotifica Lavoro, TimeSpan Fra)> Notifiche { get; } = [];

    public int Volte(string contenutoId) => accodati.Count(l => l.ContenutoId == contenutoId);

    public async Task Accoda(LavoroContenuto lavoro, CancellationToken annulla)
    {
        if (Guasta)
        {
            throw new IOException("Coda non disponibile");
        }

        await vera.Accoda(lavoro, annulla);
        accodati.Enqueue(lavoro);
    }

    public async Task Accoda(LavoroNotifica lavoro, TimeSpan fra, CancellationToken annulla)
    {
        if (Guasta)
        {
            throw new IOException("Coda non disponibile");
        }

        await ((ICodaNotifiche)vera).Accoda(lavoro, fra, annulla);
        Notifiche.Enqueue((lavoro, fra));
    }
}

/// <summary>Come Azure Storage Queue: chi riceve ha il messaggio per un po', poi torna visibile.</summary>
internal sealed class CodaInMemoria(TimeProvider orologio) : ICodaElaborazione, ICodaNotifiche, ICodaNuclei, ICodaLavori
{
    private readonly List<(MessaggioLavoro Messaggio, DateTimeOffset Visibile)> messaggi = [];

    public ConcurrentQueue<MessaggioLavoro> Errori { get; } = [];

    /// <summary>Anche quelli nascosti.</summary>
    public int Messaggi
    {
        get
        {
            lock (messaggi)
            {
                return messaggi.Count;
            }
        }
    }

    /// <summary>Come <see cref="Foresta.Infrastructure.CodaAzure"/>.</summary>
    private static TimeSpan Breve(TimeSpan fra) => Rinvii.InCoda(fra) ? fra : throw new ArgumentOutOfRangeException(nameof(fra));

    public Task Accoda(LavoroContenuto lavoro, CancellationToken annulla) => Aggiungi(JsonSerializer.Serialize(lavoro), lavoro, null, TimeSpan.Zero);

    public Task Accoda(LavoroNotifica lavoro, TimeSpan fra, CancellationToken annulla) => Aggiungi(JsonSerializer.Serialize(lavoro), null, lavoro, Breve(fra));

    public Task Accoda(LavoroEsportazione lavoro, CancellationToken annulla) => Aggiungi(JsonSerializer.Serialize(lavoro), null, null, TimeSpan.Zero, lavoro);

    public Task Accoda(LavoroEliminazione lavoro, CancellationToken annulla) => Aggiungi(JsonSerializer.Serialize(lavoro), null, null, TimeSpan.Zero, null, lavoro);

    private Task Aggiungi(string testo, LavoroContenuto? contenuto, LavoroNotifica? notifica, TimeSpan fra, LavoroEsportazione? esportazione = null, LavoroEliminazione? eliminazione = null)
    {
        lock (messaggi)
        {
            messaggi.Add((new MessaggioLavoro(Guid.NewGuid().ToString(), "", 0, testo, contenuto, notifica, esportazione, eliminazione), orologio.GetUtcNow() + fra));
        }

        return Task.CompletedTask;
    }

    public Task<MessaggioLavoro?> Ricevi(TimeSpan nascosto, CancellationToken annulla)
    {
        lock (messaggi)
        {
            var indice = messaggi.FindIndex(m => m.Visibile <= orologio.GetUtcNow());
            if (indice < 0)
            {
                return Task.FromResult<MessaggioLavoro?>(null);
            }

            var ricevuto = messaggi[indice].Messaggio;
            ricevuto = ricevuto with { Ricevuta = Guid.NewGuid().ToString(), Consegne = ricevuto.Consegne + 1 };
            messaggi.RemoveAt(indice);
            messaggi.Add((ricevuto, orologio.GetUtcNow() + nascosto));
            return Task.FromResult<MessaggioLavoro?>(ricevuto);
        }
    }

    public Task Elimina(MessaggioLavoro messaggio, CancellationToken annulla)
    {
        lock (messaggi)
        {
            messaggi.RemoveAll(m => m.Messaggio.Ricevuta == messaggio.Ricevuta);
        }

        return Task.CompletedTask;
    }

    public Task Rimanda(MessaggioLavoro messaggio, TimeSpan fra, CancellationToken annulla)
    {
        lock (messaggi)
        {
            if (messaggi.RemoveAll(m => m.Messaggio.Ricevuta == messaggio.Ricevuta) > 0)
            {
                messaggi.Add((messaggio, orologio.GetUtcNow() + Breve(fra)));
            }
        }

        return Task.CompletedTask;
    }

    public async Task Rimetti(MessaggioLavoro messaggio, TimeSpan fra, CancellationToken annulla)
    {
        await Aggiungi(messaggio.Testo, messaggio.Lavoro, messaggio.Notifica, fra, messaggio.Esportazione, messaggio.Eliminazione);
        await Elimina(messaggio, annulla);
    }

    public Task MettiTraGliErrori(MessaggioLavoro messaggio, CancellationToken annulla)
    {
        Errori.Enqueue(messaggio);
        return Elimina(messaggio, annulla);
    }
}

/// <summary>Il modello simulato, con la possibilità di cambiarne la risposta e di fare qualcosa mentre "pensa".</summary>
internal sealed class ModelloFragile(IChatClient vero) : IChatClient
{
    private int chiamate;

    public int Chiamate => chiamate;

    public ChatOptions? UltimeOpzioni { get; private set; }

    public string? UltimiDati { get; private set; }

    public Func<Task>? Durante { get; set; }

    /// <summary>Riceve la risposta simulata e restituisce quella da usare.</summary>
    public Func<string, string>? Cambia { get; set; }

    public async Task<ChatResponse> GetResponseAsync(IEnumerable<ChatMessage> messages, ChatOptions? options = null, CancellationToken cancellationToken = default)
    {
        Interlocked.Increment(ref chiamate);
        (UltimeOpzioni, UltimiDati) = (options, messages.Last().Text);
        await (Durante?.Invoke() ?? Task.CompletedTask);
        var risposta = await vero.GetResponseAsync(messages, options, cancellationToken);
        return Cambia is null ? risposta : new ChatResponse(new ChatMessage(ChatRole.Assistant, Cambia(risposta.Text))) { Usage = risposta.Usage };
    }

    public IAsyncEnumerable<ChatResponseUpdate> GetStreamingResponseAsync(
        IEnumerable<ChatMessage> messages, ChatOptions? options = null, CancellationToken cancellationToken = default) => throw new NotSupportedException();

    public object? GetService(Type serviceType, object? serviceKey = null) => null;

    public void Dispose()
    {
        // Lo libera chi lo ha creato.
    }
}

internal sealed class OcrFragile(IRiconoscimentoTesto vero) : IRiconoscimentoTesto
{
    public int Chiamate { get; private set; }

    public Exception? Guasto { get; set; }

    public Func<Task>? Durante { get; set; }

    public Func<TestoRiconosciuto, TestoRiconosciuto>? Cambia { get; set; }

    public long Stima(int pagine) => vero.Stima(pagine);

    public async Task<TestoRiconosciuto> Riconosci(string mime, Stream file, IReadOnlyList<int>? pagine, CancellationToken annulla)
    {
        Chiamate++;
        await (Durante?.Invoke() ?? Task.CompletedTask);
        var letto = Guasto is null ? await vero.Riconosci(mime, file, pagine, annulla) : throw Guasto;
        return Cambia?.Invoke(letto) ?? letto;
    }
}

internal sealed class TrascrizioneFragile(ITrascrizione vera) : ITrascrizione
{
    public int Chiamate { get; private set; }

    public string? Mime { get; private set; }

    public Exception? Guasto { get; set; }

    public Func<Task>? Durante { get; set; }

    public long Stima(TimeSpan durata) => vera.Stima(durata);

    public async Task<Trascrizione> Trascrivi(string mime, ReadOnlyMemory<byte> audio, CancellationToken annulla)
    {
        Chiamate++;
        Mime = mime;
        await (Durante?.Invoke() ?? Task.CompletedTask);
        return Guasto is null ? await vera.Trascrivi(mime, audio, annulla) : throw Guasto;
    }
}

internal sealed class DescrizioneFragile(IDescrizioneImmagini vera) : IDescrizioneImmagini
{
    public int Chiamate { get; private set; }

    public Exception? Guasto { get; set; }

    public string? Testo { get; set; }

    public long Stima() => vera.Stima();

    public async Task<Descrizione> Descrivi(string mime, Stream file, CancellationToken annulla)
    {
        Chiamate++;
        var vista = Guasto is null ? await vera.Descrivi(mime, file, annulla) : throw Guasto;
        return Testo is null ? vista : vista with { Testo = Testo };
    }
}

/// <summary>Al posto di Firebase: ricorda che cosa è partito e può rispondere altro.</summary>
internal sealed class InvioFinto : IInvioNotifiche
{
    public ConcurrentQueue<(string Fid, MessaggioNotifica Messaggio)> Partiti { get; } = [];

    public bool Attivo { get; set; } = true;

    /// <summary>Al posto di un invio riuscito, per quel telefono. Riceve quante volte si è già provato, da uno.</summary>
    public Func<string, int, EsitoInvio>? Cambia { get; set; }

    /// <summary>Mentre il servizio lavora.</summary>
    public Func<Task>? Durante { get; set; }

    /// <summary>Quel telefono non risponde finché non si smette di aspettare.</summary>
    public Func<string, bool>? Bloccato { get; set; }

    private readonly ConcurrentDictionary<string, int> prove = [];

    public async Task<EsitoInvio> Invia(string fid, MessaggioNotifica messaggio, CancellationToken annulla)
    {
        await (Durante?.Invoke() ?? Task.CompletedTask).WaitAsync(annulla);
        if (Bloccato?.Invoke(fid) == true)
        {
            await Task.Delay(Timeout.Infinite, annulla);
        }

        var esito = Cambia?.Invoke(fid, prove.AddOrUpdate(fid, 1, (_, n) => n + 1)) ?? EsitoInvio.Inviato;
        if (esito == EsitoInvio.Inviato)
        {
            Partiti.Enqueue((fid, messaggio));
        }

        return esito;
    }
}
