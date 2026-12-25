using System.Text.Json;
using Foresta.Domain;

namespace Foresta.Application;

public enum TipoIndice
{
    /// <summary>Già allineato, in attesa di riprovare, o contenuto non ancora elaborato.</summary>
    NonServe,

    /// <summary>I frammenti corrispondono al contenuto. Nel cestino possono mancare dei vettori.</summary>
    Allineato,

    /// <summary>Il contenuto non c'è più, e nemmeno i suoi frammenti.</summary>
    Eliminato,

    /// <summary>Ci sta lavorando qualcun altro.</summary>
    InCarico,

    /// <summary>Mancano vettori: li fa ripartire il job, quando si può.</summary>
    Rinviato,

    /// <summary>Mancano vettori: si riprova presto.</summary>
    DaRiprovare,

    /// <summary>La risposta ad almeno una richiesta non si può usare: quei frammenti si trovano solo per testo.</summary>
    Rifiutato,
}

/// <param name="Fra">Dopo quanto riprovare, se serve.</param>
/// <param name="Causa">Tipo dell'errore, mai il messaggio.</param>
/// <param name="Vettori">Calcolati, e quindi pagati, in questa esecuzione.</param>
public sealed record EsitoIndice(
    TipoIndice Tipo, TimeSpan? Fra = null, string? Causa = null, int Frammenti = 0, int Vettori = 0, long Costo = 0, long CostoPossibile = 0);

/// <summary>
/// Passo 9 di SPEC 8.1: porta i frammenti di un contenuto a corrispondere al contenuto com'è adesso, qualunque
/// cosa sia cambiata. Si può interrompere e ripetere in qualsiasi punto. Lavora a contenuto già concluso e non lo
/// tocca mai: un guasto qui non nasconde un documento. Prima si salvano testo ed etichette, che non costano, poi
/// si pagano i vettori che mancano, a gruppi, salvando ogni gruppo prima di chiedere il successivo.
/// </summary>
public sealed class Indicizzatore(
    IDeposito deposito,
    IArchivioFrammenti archivio,
    ArchivioTesti testi,
    ServizioVettori vettori,
    BudgetAi budget,
    ImpostazioniElaborazione impostazioni,
    TimeProvider orologio)
{
    /// <summary>[A] Circa 50.000 token: il servizio ne accetta 300.000 per richiesta e 2048 testi.</summary>
    public const int PerRichiesta = 64;

    /// <summary>Chi trova l'indice occupato ripassa: nel frattempo il contenuto può essere cambiato.</summary>
    private static readonly TimeSpan AttesaPresa = TimeSpan.FromSeconds(30);
    private static readonly TimeSpan PrimaPausa = TimeSpan.FromHours(1);
    private static readonly TimeSpan MassimaPausa = TimeSpan.FromHours(24);

    /// <summary>
    /// Una risposta inutilizzabile è già pagata e non si ripete da sola, ma può dipendere da un guasto passeggero, come
    /// una pagina di errore al posto dei vettori: si concede una seconda prova, molto dopo, e poi basta.
    /// </summary>
    private static readonly TimeSpan AttesaRifiuto = TimeSpan.FromDays(1);
    private const int MassimoRifiuti = 2;

    /// <summary>L'indice non è più di questa esecuzione, o il contenuto è cambiato: non si paga altro.</summary>
    private sealed class Superato : Exception;

    private sealed class Conto(BudgetAi budget) : ContoAi(budget)
    {
        public int Frammenti { get; set; }

        public int Vettori { get; set; }
    }

    /// <summary>Fallisce solo se non riesce a salvare nemmeno l'esito.</summary>
    public async Task<EsitoIndice> Allinea(LavoroContenuto lavoro, CancellationToken annulla)
    {
        var presa = Identificativo.Nuovo(orologio.GetUtcNow());
        var (letto, fermo) = await Prendi(lavoro, presa, annulla);
        if (letto is null)
        {
            return fermo!;
        }

        var conto = new Conto(budget);
        var esito = await Tenta(lavoro, letto, presa, conto, annulla);
        return esito with { Frammenti = conto.Frammenti, Vettori = conto.Vettori, Costo = conto.Totale, CostoPossibile = conto.Possibile };
    }

    /// <summary>F-ELI-02. Vale anche per ciò che un'esecuzione interrotta ha lasciato indietro.</summary>
    public static async Task Elimina(IDeposito deposito, IArchivioFrammenti archivio, LavoroContenuto lavoro, CancellationToken annulla)
    {
        // L'indice per primo: chi ci sta lavorando si accorge di non averlo più.
        await deposito.Elimina<IndiceContenuto>(lavoro.FamigliaId, IndiceContenuto.IdDi(lavoro.ContenutoId), annulla);
        var rimasti = await archivio.Di(lavoro.FamigliaId, lavoro.ContenutoId, annulla);
        await archivio.Elimina(lavoro.FamigliaId, [.. rimasti.Select(f => f.Id)], annulla);
    }

    private Task<(Documento<Contenuto>?, EsitoIndice?)> Prendi(LavoroContenuto lavoro, string presa, CancellationToken annulla) =>
        Ripetizioni.SuConflitto<(Documento<Contenuto>?, EsitoIndice?)>(async () =>
        {
            var letto = await deposito.Leggi<Contenuto>(lavoro.FamigliaId, lavoro.ContenutoId, annulla);
            if (letto is null)
            {
                await Elimina(deposito, archivio, lavoro, annulla);
                return (null, new EsitoIndice(TipoIndice.Eliminato));
            }

            var adesso = orologio.GetUtcNow();
            var id = IndiceContenuto.IdDi(lavoro.ContenutoId);
            var indice = await deposito.Leggi<IndiceContenuto>(lavoro.FamigliaId, id, annulla);
            if (letto.Valore.Stato is StatoContenuto.InCaricamento or StatoContenuto.InElaborazione
                || indice?.Valore.DaAllineare(Frammentazione.Versione, vettori.Modello, letto.Etag, letto.Valore.EliminatoIl is not null, adesso) == false)
            {
                return (null, new EsitoIndice(TipoIndice.NonServe));
            }

            // Se la presa è già la propria, la scrittura precedente era riuscita e si è persa la risposta.
            if (indice?.Valore.InCarico(adesso) == true && indice.Valore.Presa != presa)
            {
                return (null, new EsitoIndice(TipoIndice.InCarico, AttesaPresa));
            }

            var attuale = indice?.Valore ?? new IndiceContenuto { Id = id, FamigliaId = lavoro.FamigliaId, ContenutoId = lavoro.ContenutoId };
            var preso = attuale with { Presa = presa, PresaFinoAl = adesso + impostazioni.DurataPresa, AccodatoIl = null };
            await deposito.Scrivi(lavoro.FamigliaId, [indice is null ? new Scrittura.Crea(preso) : new Scrittura.Sostituisci(preso, indice.Etag)], annulla);
            return (letto, null);
        });

    private async Task<EsitoIndice> Tenta(LavoroContenuto lavoro, Documento<Contenuto> letto, string presa, Conto conto, CancellationToken annulla)
    {
        using var tempo = CancellationTokenSource.CreateLinkedTokenSource(annulla);
        tempo.CancelAfter(impostazioni.TempoIndice);
        try
        {
            var esito = await Esegui(lavoro, letto, presa, conto, tempo.Token, annulla);
            await Rilascia(lavoro, presa, i => esito.Tipo == TipoIndice.Rinviato ? i : i with { Falliti = 0, RiprovaDopo = null });
            return esito;
        }
        catch (Superato)
        {
            // Chi ha cambiato il contenuto ha già chiesto un nuovo allineamento, e comunque c'è il job.
            await Rilascia(lavoro, presa, i => i);
            return new EsitoIndice(TipoIndice.Rinviato, Causa: nameof(Superato));
        }
        catch (TettoSuperato e)
        {
            await Rilascia(lavoro, presa, i => i with { RiprovaDopo = e.Riprende });
            return new EsitoIndice(TipoIndice.Rinviato, Causa: nameof(TettoSuperato));
        }
        catch (VettoriInPausa e)
        {
            // Non è colpa di questo contenuto. Il messaggio non resta in coda: il testo si trova già, il resto lo riprende il job.
            await Rilascia(lavoro, presa, i => i with { RiprovaDopo = e.Riprende });
            return new EsitoIndice(TipoIndice.Rinviato, Causa: nameof(VettoriInPausa));
        }
        catch (Exception) when (annulla.IsCancellationRequested)
        {
            await Rilascia(lavoro, presa, InAttesa);
            return new EsitoIndice(TipoIndice.DaRiprovare, TimeSpan.Zero, "Spegnimento");
        }
        catch (OperationCanceledException) when (conto.Vettori > 0)
        {
            // Un documento lungo: non è un guasto, si continua da qui.
            await Rilascia(lavoro, presa, i => InAttesa(i) with { Falliti = 0 });
            return new EsitoIndice(TipoIndice.DaRiprovare, TimeSpan.Zero, "TempoScaduto");
        }
        catch (Exception e)
        {
            var servizio = e as ServizioNonDisponibile;
            TimeSpan? presto = null;
            await Rilascia(lavoro, presa, i =>
            {
                var falliti = i.Falliti + 1;
                var attesa = Math.Min(Math.Max(impostazioni.Attesa(falliti).Ticks, servizio?.Attesa?.Ticks ?? 0), PrimaPausa.Ticks);
                presto = falliti < impostazioni.Tentativi ? TimeSpan.FromTicks(attesa) : null;

                // Finiti i tentativi ravvicinati si continua con il job, sempre più di rado ma senza arrendersi.
                var pausa = Math.Min(PrimaPausa.Ticks << Math.Clamp(falliti - impostazioni.Tentativi, 0, 10), MassimaPausa.Ticks);
                return (presto is { } fra && Rinvii.InCoda(fra) ? InAttesa(i) : i) with { Falliti = falliti, RiprovaDopo = orologio.GetUtcNow() + (presto ?? TimeSpan.FromTicks(pausa)) };
            });
            return new EsitoIndice(presto is null ? TipoIndice.Rinviato : TipoIndice.DaRiprovare, presto, Causa(e, servizio?.Motivo));
        }
    }

    /// <summary>Il messaggio torna in coda: il job non deve aggiungerne un altro.</summary>
    private IndiceContenuto InAttesa(IndiceContenuto indice) => indice with { AccodatoIl = orologio.GetUtcNow() };

    private static string Causa(Exception errore, string? motivo) => motivo is null ? errore.GetType().Name : $"{errore.GetType().Name} {motivo}";

    /// <param name="annulla">Scade con <see cref="ImpostazioniElaborazione.TempoIndice"/>.</param>
    /// <param name="spegnimento">L'unico, oltre alla sua scadenza, che interrompe una chiamata già partita.</param>
    private async Task<EsitoIndice> Esegui(
        LavoroContenuto lavoro, Documento<Contenuto> letto, string presa, Conto conto, CancellationToken annulla, CancellationToken spegnimento)
    {
        var contenuto = letto.Valore;
        var pezzi = await testi.Leggi(contenuto, annulla) is { } testo ? Frammentazione.Dividi(testo) : [];
        var scheda = pezzi.Count == 0;
        if (scheda)
        {
            pezzi = [Frammentazione.Scheda(contenuto)];
        }

        var presenti = await archivio.Di(lavoro.FamigliaId, lavoro.ContenutoId, annulla);
        var (nuovi, attesi) = Componi(contenuto, pezzi, scheda, presenti);
        conto.Frammenti = nuovi.Count;

        var perId = presenti.ToDictionary(f => f.Id);
        await archivio.Salva(lavoro.FamigliaId, [.. nuovi.Where(n => !perId.TryGetValue(n.Id, out var prima) || !Uguali(prima, n))], annulla);
        await archivio.Elimina(lavoro.FamigliaId, [.. perId.Keys.Except(nuovi.Select(n => n.Id))], annulla);

        var mancanti = nuovi.Where(n => n.Impronta != Frammentazione.Impronta(vettori.Modello, attesi[n.Ordine])).ToList();
        var indice = await Aggiorna(lavoro, presa, i => i with
        {
            Versione = Frammentazione.Versione,
            ModelloVettori = vettori.Modello,
            EtagContenuto = letto.Etag,
            Frammenti = nuovi.Count,
            VettoriMancanti = mancanti.Count,
            DaRifare = mancanti.Count(f => f.Rifiuti == 1),
            Rifiutati = mancanti.Count(f => f.Rifiuti >= MassimoRifiuti),
        }) ?? throw new Superato();
        if (mancanti.Count == 0 || contenuto.EliminatoIl is not null)
        {
            return new EsitoIndice(TipoIndice.Allineato);
        }

        var adesso = orologio.GetUtcNow();
        if (indice.RiprovaDopo > adesso)
        {
            return new EsitoIndice(TipoIndice.Rinviato);
        }

        // Chi è già stato rifiutato va a parte: non deve far rifiutare gli altri.
        string? rifiuto = null;
        foreach (var gruppo in mancanti.Where(f => f.Rifiuti == 0 || (f.Rifiuti < MassimoRifiuti && !(indice.RifareDopo > adesso)))
            .GroupBy(f => f.Rifiuti).OrderBy(g => g.Key).SelectMany(g => g.Chunk(PerRichiesta)))
        {
            // Ultimo controllo prima di pagare.
            if ((await deposito.Leggi<Contenuto>(lavoro.FamigliaId, lavoro.ContenutoId, annulla))?.Etag != letto.Etag
                || (await deposito.Leggi<IndiceContenuto>(lavoro.FamigliaId, IndiceContenuto.IdDi(lavoro.ContenutoId), annulla))?.Valore.Presa != presa)
            {
                throw new Superato();
            }

            string[] ingressi = [.. gruppo.Select(f => attesi[f.Ordine])];
            VettoriCalcolati calcolati;
            try
            {
                calcolati = await vettori.Calcola(lavoro.FamigliaId, ingressi, conto, spegnimento);
            }
            catch (RichiestaRifiutata e)
            {
                rifiuto = Causa(e, e.Motivo);
                await SegnaRifiuto(lavoro, presa, gruppo, ingressi);
                continue;
            }

            conto.Vettori += gruppo.Length;

            // Pagati: si salvano anche se nel frattempo il tempo è scaduto.
            await archivio.Salva(lavoro.FamigliaId, [.. gruppo.Select((f, i) => f with
            {
                Vettore = calcolati.Vettori[i],
                ModelloVettore = vettori.Modello,
                Impronta = Frammentazione.Impronta(vettori.Modello, ingressi[i]),
                Rifiuti = 0,
            })], CancellationToken.None);
            if (await Aggiorna(lavoro, presa, i => i with
            {
                VettoriMancanti = i.VettoriMancanti - gruppo.Length,
                DaRifare = i.DaRifare - gruppo.Count(f => f.Rifiuti > 0),
            }) is null)
            {
                throw new Superato();
            }
        }

        return new EsitoIndice(rifiuto is null ? TipoIndice.Allineato : TipoIndice.Rifiutato, Causa: rifiuto);
    }

    /// <summary>Si segna sui frammenti: così gli altri gruppi vanno avanti, e un testo cambiato riparte da capo.</summary>
    private async Task SegnaRifiuto(LavoroContenuto lavoro, string presa, Frammento[] gruppo, string[] ingressi)
    {
        await archivio.Salva(lavoro.FamigliaId, [.. gruppo.Select((f, i) => f with
        {
            ImprontaRifiutata = Frammentazione.Impronta(vettori.Modello, ingressi[i]),
            Rifiuti = f.Rifiuti + 1,
        })], CancellationToken.None);
        var ultimi = gruppo.Count(f => f.Rifiuti + 1 >= MassimoRifiuti);
        if (await Aggiorna(lavoro, presa, i => i with
        {
            DaRifare = i.DaRifare + gruppo.Length - (2 * ultimi),
            RifareDopo = ultimi == gruppo.Length ? i.RifareDopo : orologio.GetUtcNow() + AttesaRifiuto,
            Rifiutati = i.Rifiutati + ultimi,
        }) is null)
        {
            throw new Superato();
        }
    }

    /// <summary>
    /// I frammenti come devono essere, con i vettori già pagati. Se è cambiato solo il titolo resta per ora il
    /// vettore vecchio: è quasi giusto, e senza il documento si troverebbe solo per testo.
    /// </summary>
    /// <returns>Anche i testi di cui servono i vettori, per ordine.</returns>
    private (List<Frammento> Nuovi, List<string> Attesi) Componi(
        Contenuto contenuto, IReadOnlyList<Frammentazione.Pezzo> pezzi, bool scheda, IReadOnlyList<Frammento> presenti)
    {
        var conVettore = presenti.Where(f => f.Vettore is { Count: > 0 } && f.Impronta is not null && f.ModelloVettore == vettori.Modello).ToList();
        var perImpronta = conVettore.DistinctBy(f => f.Impronta).ToDictionary(f => f.Impronta!);
        var perTesto = conVettore.DistinctBy(f => f.Testo).ToDictionary(f => f.Testo);
        var attesi = pezzi.Select(p => Frammentazione.PerVettore(contenuto, p)).ToList();
        var rifiuti = presenti.Where(f => f.ImprontaRifiutata is not null).DistinctBy(f => f.ImprontaRifiutata).ToDictionary(f => f.ImprontaRifiutata!, f => f.Rifiuti);
        var titolo = Frammentazione.Cercabile(Riscontri.Riga(contenuto.Titolo, 255));
        var nuovi = pezzi.Select((p, i) =>
        {
            var impronta = Frammentazione.Impronta(vettori.Modello, attesi[i]);
            var rifiutato = rifiuti.TryGetValue(impronta, out var volte);
            var usabile = perImpronta.GetValueOrDefault(impronta) ?? perTesto.GetValueOrDefault(p.Testo);
            return new Frammento
            {
                Id = Frammento.IdDi(contenuto.Id, p.Ordine),
                FamigliaId = contenuto.FamigliaId,
                ContenutoId = contenuto.Id,
                Ordine = p.Ordine,
                Pagina = p.Pagina,
                InizioSecondi = p.Secondi is [var primo, ..] ? primo : null,
                Secondi = p.Secondi,
                Testo = p.Testo,
                Titolo = titolo,
                Scheda = scheda,
                Vettore = usabile?.Vettore,
                ModelloVettore = usabile?.ModelloVettore,
                Impronta = usabile?.Impronta,
                ImprontaRifiutata = rifiutato ? impronta : null,
                Rifiuti = volte,
                PersoneIds = contenuto.PersoneIds,
                AreeIds = contenuto.AreeIds,
                TipoDocumento = contenuto.TipoDocumento,
                DataDocumento = contenuto.DataDocumento,
                Giorno = contenuto.DataDocumento ?? Roma.Giorno(contenuto.CreatoIl),
                Attivo = contenuto.EliminatoIl is null,
            };
        }).ToList();
        return (nuovi, attesi);
    }

    /// <summary>I vettori si confrontano con l'impronta.</summary>
    private static bool Uguali(Frammento a, Frammento b) =>
        JsonSerializer.Serialize(a with { Vettore = null }) == JsonSerializer.Serialize(b with { Vettore = null });

    private Task Rilascia(LavoroContenuto lavoro, string presa, Func<IndiceContenuto, IndiceContenuto> cambia) =>
        Aggiorna(lavoro, presa, i => cambia(i) with { Presa = null, PresaFinoAl = null });

    /// <summary>Nullo se l'indice non è più di questa esecuzione.</summary>
    private Task<IndiceContenuto?> Aggiorna(LavoroContenuto lavoro, string presa, Func<IndiceContenuto, IndiceContenuto> cambia) =>
        Ripetizioni.SuConflitto(async () =>
        {
            var letto = await deposito.Leggi<IndiceContenuto>(lavoro.FamigliaId, IndiceContenuto.IdDi(lavoro.ContenutoId), CancellationToken.None);
            if (letto is null || letto.Valore.Presa != presa)
            {
                return null;
            }

            var nuovo = cambia(letto.Valore);
            await deposito.Scrivi(lavoro.FamigliaId, [new Scrittura.Sostituisci(nuovo, letto.Etag)], CancellationToken.None);
            return nuovo;
        });
}

internal static class RichiestaAllineamento
{
    /// <summary>
    /// Dopo aver salvato una modifica che riguarda la ricerca. Se la coda non risponde la modifica vale lo
    /// stesso: ci pensa il job, e intanto chi cerca rilegge comunque il contenuto.
    /// </summary>
    public static async Task ChiediAllineamento(this ICodaElaborazione coda, string famigliaId, string contenutoId)
    {
        try
        {
            await coda.Accoda(new LavoroContenuto(famigliaId, contenutoId), CancellationToken.None);
        }
        catch (Exception)
        {
            // Vedi Pulizia.
        }
    }

    /// <summary>Un contenuto non ancora elaborato si allinea da solo quando lo sarà.</summary>
    public static Task ChiediAllineamento(this ICodaElaborazione coda, Contenuto contenuto) =>
        contenuto.Stato is StatoContenuto.InCaricamento or StatoContenuto.InElaborazione
            ? Task.CompletedTask
            : coda.ChiediAllineamento(contenuto.FamigliaId, contenuto.Id);
}
