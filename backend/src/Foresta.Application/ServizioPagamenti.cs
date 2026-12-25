using System.Buffers.Text;
using System.Globalization;
using System.Text;
using Foresta.Domain;

namespace Foresta.Application;

public sealed record PaginaPagamenti(IReadOnlyList<Documento<Pagamento>> Voci, string? CursoreSuccessivo, Totale Totale);

public sealed record TotalePeriodo(DateOnly Dal, DateOnly Al, long TotaleCentesimi, int Numero);

public sealed record SpesaArea(string AreaId, long TotaleCentesimi, long PrecedenteCentesimi);

public sealed record SpesaFornitore(string? Fornitore, long TotaleCentesimi, long PrecedenteCentesimi);

public sealed record SpesaMese(int Mese, long TotaleCentesimi);

public sealed record ProposteInSospeso(int Numero, long TotaleCentesimi);

public sealed record Riepilogo(
    TotalePeriodo Periodo, TotalePeriodo Precedente, IReadOnlyList<SpesaArea> PerArea, IReadOnlyList<SpesaFornitore> PerFornitore,
    IReadOnlyList<SpesaMese> PerMese, ProposteInSospeso Proposte, int AltreValute);

/// <summary>F-PAG-02…05, F-PAG-07…10. Foresta registra i pagamenti, non li fa (F-PAG-09).</summary>
public sealed class ServizioPagamenti(
    IDeposito deposito, IRicercaAgenda ricerca, Etichette etichette, Collegati collegati, TimeProvider orologio)
{
    private const int MassimoFornitori = 50;

    /// <summary>Ripetuta con la stessa chiave restituisce lo stesso pagamento.</summary>
    public async Task<Documento<Pagamento>> Crea(Chiamante chi, ChiaveRichiesta richiesta, NuovoPagamento nuovo, CancellationToken annulla)
    {
        var adesso = orologio.GetUtcNow();
        var bozza = nuovo.Convalida(chi.FamigliaId, adesso);
        var id = await deposito.Riserva(chi.Utente.Id, richiesta, "creaPagamento", adesso, annulla);
        var creato = await Ripetizioni.SuConflitto(async () =>
        {
            if (await deposito.Leggi<Pagamento>(chi.FamigliaId, id, annulla) is { } esistente)
            {
                return esistente;
            }

            await Convalida(bozza, null, annulla);
            var pagamento = bozza with { Id = id, CreatoDa = chi.Membro!.Id };
            if (nuovo.Pagato is not null)
            {
                var (membroId, giorno) = await Pagato(chi, nuovo.Pagato, "pagato.", null, null, annulla);
                pagamento = pagamento.SegnaPagato(membroId, giorno);
            }

            return new Documento<Pagamento>(pagamento, (await deposito.Scrivi(chi.FamigliaId, [new Scrittura.Crea(pagamento)], annulla))[0]);
        });
        return await etichette.Ricontrolla(creato, CancellationToken.None);
    }

    public Task<Documento<Pagamento>> Leggi(Chiamante chi, string pagamentoId, CancellationToken annulla) => deposito.Trova<Pagamento>(chi, pagamentoId, annulla);

    /// <summary>F-PAG-10. I totali sono di tutto il filtro.</summary>
    public async Task<PaginaPagamenti> Elenca(Chiamante chi, FiltroPagamenti filtro, string? cursore, int limite, CancellationToken annulla)
    {
        var dopo = Cursore.Leggi(cursore, filtro.Stato);
        var totale = ricerca.Totale(chi.FamigliaId, filtro, annulla);
        var voci = await ricerca.Pagamenti(chi.FamigliaId, filtro, dopo, limite + 1, annulla);
        return voci.Count <= limite
            ? new PaginaPagamenti(voci, null, await totale)
            : new PaginaPagamenti([.. voci.Take(limite)], Cursore.Scrivi(voci[limite - 1].Valore, filtro.Stato), await totale);
    }

    /// <summary>
    /// F-PAG-07, F-PAG-08. Ogni cifra è una query. Se qualcuno registra un pagamento tra l'una e l'altra, le parti
    /// non corrispondono più al totale: allora si rileggono tutte.
    /// </summary>
    public async Task<Riepilogo> Riepiloga(Chiamante chi, int anno, int? mese, string? membroId, string? areaId, string? fornitore, CancellationToken annulla)
    {
        var oggi = Roma.Giorno(orologio.GetUtcNow());
        var (attuale, prima) = (Periodo.Di(anno, mese), Periodo.Precedente(anno, mese, oggi));
        var filtro = new FiltroPagamenti { Stato = StatoPagamento.Pagato, Dal = attuale.Dal, Al = attuale.Al, MembroId = membroId, AreaId = areaId, Fornitore = fornitore };
        var diPrima = filtro with { Dal = prima.Dal, Al = prima.Al };
        var proposte = filtro with { Stato = StatoPagamento.Proposto, GiaPagateAncheSenzaData = oggi >= attuale.Dal && oggi <= attuale.Al };

        for (var tentativo = 1; ; tentativo++)
        {
            var totali = await Task.WhenAll(new[] { filtro, diPrima, proposte }.Select(f => ricerca.Totale(chi.FamigliaId, f, annulla)));
            var gruppi = await Task.WhenAll(new[]
            {
                (filtro, Raggruppamento.Area), (diPrima, Raggruppamento.Area),
                (filtro, Raggruppamento.Fornitore), (diPrima, Raggruppamento.Fornitore),
                (filtro, Raggruppamento.Mese),
            }.Select(g => ricerca.Raggruppa(chi.FamigliaId, g.Item1, g.Item2, annulla)));
            var tornano = new[] { 0, 2, 4 }.All(i => gruppi[i].Sum(g => g.Centesimi) == totali[0].Centesimi)
                && new[] { 1, 3 }.All(i => gruppi[i].Sum(g => g.Centesimi) == totali[1].Centesimi);
            if (tornano || tentativo == 5)
            {
                return new Riepilogo(
                    new TotalePeriodo(attuale.Dal, attuale.Al, totali[0].Centesimi, totali[0].Numero),
                    new TotalePeriodo(prima.Dal, prima.Al, totali[1].Centesimi, totali[1].Numero),
                    [.. Confronta(gruppi[0], gruppi[1]).Select(g => new SpesaArea(g.Chiave!, g.Adesso, g.Prima))],
                    [.. Confronta(gruppi[2], gruppi[3]).Take(MassimoFornitori).Select(g => new SpesaFornitore(g.Nome, g.Adesso, g.Prima))],
                    [.. gruppi[4].Select(g => new SpesaMese(int.Parse(g.Chiave!, CultureInfo.InvariantCulture), g.Centesimi)).OrderBy(g => g.Mese)],
                    new ProposteInSospeso(totali[2].Numero, totali[2].Centesimi),
                    totali[0].AltreValute);
            }
        }

        // Anche chi c'era solo nel periodo precedente: una spesa scesa a zero è un confronto che interessa.
        static IEnumerable<(string? Chiave, string? Nome, long Adesso, long Prima)> Confronta(IReadOnlyList<GruppoSpesa> adesso, IReadOnlyList<GruppoSpesa> prima)
        {
            // Una ricerca per chiave che ammette anche quella nulla.
            var (ora, allora) = (adesso.ToLookup(g => g.Chiave), prima.ToLookup(g => g.Chiave));
            return adesso.Concat(prima).DistinctBy(g => g.Chiave)
                .Select(g => (g.Chiave, g.Nome, Adesso: ora[g.Chiave].Sum(v => v.Centesimi), Prima: allora[g.Chiave].Sum(v => v.Centesimi)))
                .OrderByDescending(g => g.Adesso).ThenByDescending(g => g.Prima).ThenBy(g => g.Chiave, StringComparer.Ordinal);
        }
    }

    /// <summary>F-PAG-04.</summary>
    public async Task<Documento<Pagamento>> Modifica(Chiamante chi, string pagamentoId, string etag, ModificaPagamento modifica, CancellationToken annulla)
    {
        var modificato = await deposito.Cambia<Pagamento>(chi, pagamentoId, async letto =>
        {
            Versione.Verifica(etag, letto.Etag);
            var attuale = letto.Valore;
            attuale.RichiediModificabile();
            var nuovo = modifica.Applica(attuale);
            await Convalida(nuovo, attuale, annulla);
            if (modifica.PagatoDa is null && modifica.PagatoIl is null)
            {
                return nuovo;
            }

            if (attuale.Stato != StatoPagamento.Pagato)
            {
                throw RegolaViolata.StatoNonCompatibile();
            }

            var (membroId, giorno) = await Pagato(chi, new DatiPagato(modifica.PagatoDa ?? attuale.PagatoDa, modifica.PagatoIl ?? attuale.PagatoIl), "", attuale.PagatoDa, null, annulla);
            return nuovo.SegnaPagato(membroId, giorno);
        }, annulla);
        return await etichette.Ricontrolla(modificato, CancellationToken.None);
    }

    public Task Elimina(Chiamante chi, string pagamentoId, CancellationToken annulla) =>
        deposito.Cambia<Pagamento>(chi, pagamentoId, letto => Task.FromResult(letto.Valore.Elimina(orologio.GetUtcNow())), annulla);

    public Task<Documento<Pagamento>> Ripristina(Chiamante chi, string pagamentoId, CancellationToken annulla) =>
        deposito.Ripristina<Pagamento>(collegati, chi, pagamentoId, orologio.GetUtcNow(), annulla);

    /// <summary>
    /// F-PAG-02, F-PAG-05, F-PAG-10. Con `abbina` proposta e pagamento cambiano nella stessa transazione, e la
    /// risposta è il pagamento.
    /// </summary>
    public Task<Documento<Pagamento>> Conferma(Chiamante chi, string pagamentoId, string? etag, ConfermaPagamento conferma, CancellationToken annulla)
    {
        conferma.Convalida();
        return Ripetizioni.SuConflitto(async () =>
        {
            var letta = await deposito.Trova<Pagamento>(chi, pagamentoId, annulla);
            var (proposta, adesso, io) = (letta.Valore, orologio.GetUtcNow(), chi.Membro!.Id);
            if (proposta.GiaDeciso(conferma.Esito))
            {
                if (proposta.AbbinatoA != conferma.AbbinaA)
                {
                    throw new RegolaViolata("gia_deciso");
                }

                return proposta.AbbinatoA is { } abbinato ? await deposito.Leggi<Pagamento>(chi.FamigliaId, abbinato, annulla) ?? letta : letta;
            }

            Versione.Richiedi(etag, letta.Etag);
            if (conferma.Esito == EsitoProposta.DaPagare)
            {
                return await deposito.Sostituisci(letta, proposta.ConfermaDaPagare(io, adesso), annulla);
            }

            var (membroId, giorno) = await Pagato(chi, conferma.Pagato, "pagato.", null, proposta.DataDocumento, annulla);
            if (conferma.Esito == EsitoProposta.Pagato)
            {
                return await deposito.Sostituisci(letta, proposta.ConfermaPagato(io, adesso, membroId, giorno), annulla);
            }

            var altro = await deposito.Leggi<Pagamento>(chi.FamigliaId, conferma.AbbinaA!, annulla) ?? throw RegolaViolata.StatoNonCompatibile();
            var (decisa, pagato) = proposta.Abbina(altro.Valore, io, adesso, membroId, giorno);
            var etags = await deposito.Scrivi(chi.FamigliaId, [new Scrittura.Sostituisci(decisa, letta.Etag), new Scrittura.Sostituisci(pagato, altro.Etag)], annulla);
            return new Documento<Pagamento>(pagato, etags[1]);
        });
    }

    public Task<Documento<Pagamento>> Scarta(Chiamante chi, string pagamentoId, string? etag, CancellationToken annulla) =>
        deposito.Cambia<Pagamento>(chi, pagamentoId, letta =>
        {
            if (letta.Valore.GiaDeciso(EsitoProposta.Scarta))
            {
                return Task.FromResult(letta.Valore);
            }

            Versione.Richiedi(etag, letta.Etag);
            return Task.FromResult(letta.Valore.Scarta(chi.Membro!.Id, orologio.GetUtcNow()));
        }, annulla);

    /// <summary>
    /// Annulla la decisione e, nella stessa transazione, l'abbinamento che ne era nato. Se è il pagamento abbinato a
    /// tornare una proposta, torna da decidere anche la ricevuta, a meno che qualcuno non l'abbia eliminata.
    /// </summary>
    public async Task<Documento<Pagamento>> Riproponi(Chiamante chi, string pagamentoId, string etag, CancellationToken annulla)
    {
        var riproposte = await Ripetizioni.SuConflitto(async () =>
        {
            var letto = await deposito.Trova<Pagamento>(chi, pagamentoId, annulla);
            Versione.Verifica(etag, letto.Etag);
            var attuale = letto.Valore;
            var nuovo = attuale.Riproponi();
            if (!await collegati.OrigineAttiva(nuovo, annulla))
            {
                throw RegolaViolata.StatoNonCompatibile();
            }

            if (nuovo == attuale)
            {
                return [letto];
            }

            var cambiati = new List<(Pagamento Nuovo, string Etag)> { (nuovo, letto.Etag) };
            if (attuale.AbbinatoA is { } abbinato && await deposito.Leggi<Pagamento>(chi.FamigliaId, abbinato, annulla) is { } pagato
                && pagato.Valore.SciogliAbbinamento(attuale) is var sciolto && sciolto != pagato.Valore)
            {
                cambiati.Add((sciolto, pagato.Etag));
            }

            if (attuale.AbbinatoCon is { } conRicevuta && await deposito.Leggi<Pagamento>(chi.FamigliaId, conRicevuta, annulla) is { } ricevuta)
            {
                cambiati[0] = (attuale.SciogliAbbinamento(ricevuta.Valore).Riproponi(), letto.Etag);
                if (ricevuta.Valore.EliminatoIl is null)
                {
                    cambiati.Add((ricevuta.Valore.Riproponi(), ricevuta.Etag));
                }
            }

            var etags = await deposito.Scrivi(chi.FamigliaId, [.. cambiati.Select(c => new Scrittura.Sostituisci(c.Nuovo, c.Etag))], annulla);
            return cambiati.Zip(etags, (c, e) => new Documento<Pagamento>(c.Nuovo, e)).ToList();
        });

        foreach (var altra in riproposte.Skip(1))
        {
            await collegati.Ricontrolla(altra, CancellationToken.None);
        }

        return await collegati.Ricontrolla(riproposte[0], CancellationToken.None);
    }

    /// <summary>F-PAG-04, F-CAL-09.</summary>
    public Task<Documento<Pagamento>> SegnaPagato(Chiamante chi, string pagamentoId, string etag, DatiPagato dati, CancellationToken annulla) =>
        deposito.Cambia<Pagamento>(chi, pagamentoId, async letto =>
        {
            Versione.Verifica(etag, letto.Etag);
            var (membroId, giorno) = await Pagato(chi, dati, "", letto.Valore.PagatoDa, null, annulla);
            return letto.Valore.SegnaPagato(membroId, giorno);
        }, annulla);

    public Task<Documento<Pagamento>> SegnaDaPagare(Chiamante chi, string pagamentoId, string etag, CancellationToken annulla) =>
        deposito.Cambia<Pagamento>(chi, pagamentoId, letto =>
        {
            Versione.Verifica(etag, letto.Etag);
            return Task.FromResult(letto.Valore.AnnullaPagato());
        }, annulla);

    /// <summary>F-PAG-05. Con `contenutoId` nullo la scollega.</summary>
    public async Task<Documento<Pagamento>> CambiaRicevuta(Chiamante chi, string pagamentoId, string etag, string? contenutoId, CancellationToken annulla)
    {
        if (contenutoId is not null && !Identificativo.Valido(contenutoId))
        {
            throw new DatiNonValidi("contenutoId", "ULID non valido");
        }

        var cambiato = await deposito.Cambia<Pagamento>(chi, pagamentoId, async letto =>
        {
            Versione.Verifica(etag, letto.Etag);
            var nuovo = letto.Valore.ConRicevuta(contenutoId);
            return contenutoId is null || (await AccessoContenuti.Trova(deposito, chi, contenutoId, annulla)).Valore.Consultabile
                ? nuovo
                : throw new RegolaViolata("non_trovato");
        }, annulla);
        if (contenutoId is null || await deposito.Leggi<Contenuto>(chi.FamigliaId, contenutoId, CancellationToken.None) is not null)
        {
            return cambiato;
        }

        // Cancellato in modo definitivo mentre lo si collegava.
        await collegati.Allinea(chi.FamigliaId, contenutoId, CancellationToken.None);
        throw new RegolaViolata("non_trovato");
    }

    private async Task Convalida(Pagamento pagamento, Pagamento? attuale, CancellationToken annulla)
    {
        var convalida = new Convalida();
        await etichette.Persone(convalida, pagamento.FamigliaId, "personeIds", pagamento.PersoneIds, attuale?.PersoneIds, annulla);
        await etichette.Aree(convalida, pagamento.FamigliaId, "areaId", [pagamento.AreaId], attuale is null ? null : [attuale.AreaId], annulla);
        convalida.Concludi();
    }

    /// <param name="predefinito">Al posto di oggi, se manca `pagatoIl`.</param>
    private async Task<(string MembroId, DateOnly Giorno)> Pagato(
        Chiamante chi, DatiPagato? dati, string prefisso, string? attuale, DateOnly? predefinito, CancellationToken annulla)
    {
        var oggi = Roma.Giorno(orologio.GetUtcNow());
        var membroId = dati?.PagatoDa ?? chi.Membro!.Id;
        var giorno = dati?.PagatoIl ?? (predefinito <= oggi ? predefinito.Value : oggi);
        var convalida = new Convalida();
        await etichette.Persone(convalida, chi.FamigliaId, $"{prefisso}pagatoDa", [membroId], attuale is null ? null : [attuale], annulla);
        convalida.Anno($"{prefisso}pagatoIl", giorno);
        convalida.Richiedi($"{prefisso}pagatoIl", giorno <= oggi && DateAmmesse.Contiene(giorno.Year), "Non nel futuro");
        convalida.Concludi();
        return (membroId, giorno);
    }

    /// <summary>Come quello dell'archivio: non contiene il nucleo, e cambiarlo sposta solo il punto di partenza.</summary>
    private static class Cursore
    {
        public static string Scrivi(Pagamento ultimo, StatoPagamento stato) =>
            Base64Url.EncodeToString(Encoding.ASCII.GetBytes($"{stato}|{PosizionePagamento.ChiaveDi(ultimo)}|{ultimo.Id}"));

        public static PosizionePagamento? Leggi(string? cursore, StatoPagamento stato)
        {
            if (cursore is null)
            {
                return null;
            }

            var parti = cursore.Length <= 200 && Base64Url.IsValid(cursore) ? Encoding.ASCII.GetString(Base64Url.DecodeFromChars(cursore)).Split('|') : [];
            return parti.Length == 3 && parti[0] == stato.ToString() && Identificativo.Valido(parti[2]) && (parti[1].Length > 0
                    ? DateTimeOffset.TryParse(parti[1], CultureInfo.InvariantCulture, DateTimeStyles.AssumeUniversal, out _)
                    : stato == StatoPagamento.DaPagare)
                ? new PosizionePagamento(parti[1].Length == 0 ? null : parti[1], parti[2])
                : throw new DatiNonValidi("cursore", "Non valido per questo elenco");
        }
    }
}
