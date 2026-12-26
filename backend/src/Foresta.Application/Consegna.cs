using Foresta.Domain;

namespace Foresta.Application;

public enum TipoConsegna
{
    /// <summary>Inviata a chi ha un telefono registrato, o non più da inviare.</summary>
    Conclusa,

    /// <summary>Niente da fare: non esiste, è già conclusa o se ne occupa un altro.</summary>
    Superata,

    /// <summary>Si raccolgono ancora contenuti, o la sta inviando un altro.</summary>
    InAttesa,
    DaRiprovare,

    /// <summary>Almeno un telefono non è stato avvisato, e non si riprova più.</summary>
    Fallita,
}

/// <param name="Fra">Dopo quanto riprovare, se serve.</param>
/// <param name="Causa">Codice per i log.</param>
/// <param name="Resta">Il job arriverebbe tardi: il messaggio aspetta in coda anche oltre <see cref="Rinvii.Massimo"/>.</param>
public sealed record EsitoConsegna(TipoConsegna Tipo, TimeSpan? Fra = null, string? Causa = null, int Inviati = 0, bool Resta = false);

/// <summary>
/// Invia una notifica (SPEC 10), a pochi telefoni per volta e per poco tempo: chi non si raggiunge si riprova. Dopo ogni
/// telefono si salva che è stato avvisato: chi riprende non ripete. Solo se il processo muore tra l'invio e il
/// salvataggio quel telefono riceve lo stesso messaggio due volte, con lo stesso `notificaId`: l'app ne mostra una.
/// </summary>
public sealed class Consegna(
    IDeposito deposito, IRicercaContenuti contenuti, IInvioNotifiche invio, ServizioDispositivi dispositivi, TimeProvider orologio, TimeSpan? tempoMassimo = null)
{
    /// <summary>[A] Dopo tanto un messaggio che nessuno ha trattato si considera perso.</summary>
    internal static readonly TimeSpan MessaggioPerso = TimeSpan.FromMinutes(15);

    /// <summary>Quando deve pensarci il job: a un'attesa breve pensa il messaggio, finché non si perde.</summary>
    internal static DateTimeOffset RiaccodaDal(DateTimeOffset adesso, TimeSpan fra) => adesso + fra + (Rinvii.InCoda(fra) ? MessaggioPerso : TimeSpan.Zero);

    /// <summary>[A] Telefoni avvisati insieme.</summary>
    private const int InParallelo = 5;

    /// <summary>Chi registra un identificativo nuovo mentre si invia al vecchio si cerca ancora, ma non all'infinito.</summary>
    private const int Giri = 3;

    /// <summary>
    /// [A] Quanto si aspetta dopo ogni guasto, prima di arrendersi. Per un limite superato Firebase chiede almeno un minuto.
    /// Solo l'ultima supera <see cref="Rinvii.Massimo"/> e aspetta il job.
    /// </summary>
    private static readonly TimeSpan[] Attese = [TimeSpan.FromMinutes(1), TimeSpan.FromMinutes(4), TimeSpan.FromMinutes(15), TimeSpan.FromHours(1)];

    /// <summary>
    /// [A] Occupa un posto del worker. È meno di <see cref="DurataPresa"/>, che è meno di quanto il messaggio resta nascosto.
    /// </summary>
    private readonly TimeSpan tempoMassimo = tempoMassimo ?? TimeSpan.FromMinutes(1);
    private static readonly TimeSpan DurataPresa = TimeSpan.FromMinutes(10);

    /// <summary>Molti più di quanti se ne aggiungano insieme: serve solo a non leggere senza fine.</summary>
    private const int MassimoLetti = 1000;

    private DateTimeOffset Adesso => orologio.GetUtcNow();

    public async Task<EsitoConsegna> Invia(LavoroNotifica lavoro, CancellationToken annulla)
    {
        var (presa, fermo) = await Prendi(lavoro, Identificativo.Nuovo(Adesso), annulla);
        if (presa is null)
        {
            return fermo!;
        }

        var corrente = presa;
        var (inviati, causa, rifiuto, attesa) = (0, (string?)null, (string?)null, TimeSpan.Zero);
        using var tempo = CancellationTokenSource.CreateLinkedTokenSource(annulla);
        tempo.CancelAfter(tempoMassimo);
        using var unoPerVolta = new SemaphoreSlim(1);
        try
        {
            if (!invio.Attivo || !await DaInviare(corrente.Valore, tempo.Token))
            {
                await Salva(n => n with { ConclusaIl = Adesso });
                return new EsitoConsegna(TipoConsegna.Conclusa, Causa: invio.Attivo ? "NonServePiu" : "SenzaFornitore");
            }

            // Chi intanto ha registrato un altro identificativo al posto di uno non più valido riceve la notifica lì.
            var provati = new HashSet<(string, string)>();
            for (var giro = 0; giro < Giri; giro++)
            {
                var telefoni = (await Telefoni(lavoro.FamigliaId, corrente.Valore.Destinatari!, tempo.Token))
                    .Where(t => !corrente.Valore.Avvisati.Contains(t.Chiave) && provati.Add((t.Chiave, t.Dispositivo.Fid))).ToList();

                // Ogni tentativo comincia da altri: pochi telefoni lenti non devono escludere sempre gli stessi.
                var primo = telefoni.Count == 0 ? 0 : corrente.Valore.Tentativi * InParallelo % telefoni.Count;
                var dimenticati = false;
                await Parallel.ForEachAsync(
                    telefoni.Skip(primo).Concat(telefoni.Take(primo)),
                    new ParallelOptions { MaxDegreeOfParallelism = InParallelo, CancellationToken = tempo.Token },
                    async (telefono, ferma) =>
                    {
                        if (await Avvisa(telefono, ferma) == EsitoInvio.NonRegistrato)
                        {
                            dimenticati = true;
                        }
                    });
                if (!dimenticati)
                {
                    break;
                }
            }
        }
        catch (ConflittoScrittura)
        {
            // La presa è scaduta e l'ha ripresa un altro.
            return new EsitoConsegna(TipoConsegna.Superata, Inviati: inviati);
        }
        catch (OperationCanceledException) when (annulla.IsCancellationRequested)
        {
            // Il worker si sta spegnendo: un altro può riprendere subito.
            await Salva(n => n with { Presa = null, PresaFinoAl = null });
            return new EsitoConsegna(TipoConsegna.DaRiprovare, TimeSpan.Zero, "Spegnimento", inviati);
        }
        catch (OperationCanceledException)
        {
            causa = "tempo_scaduto";
        }

        var finiti = corrente.Valore.Tentativi >= Attese.Length;
        attesa = finiti || attesa > Attese[corrente.Valore.Tentativi] ? attesa : Attese[corrente.Valore.Tentativi];
        if (causa is null || finiti || attesa >= FineValidita(corrente.Valore) - Adesso)
        {
            await Salva(n => n with { ConclusaIl = Adesso, Presa = null, PresaFinoAl = null, Tentativi = n.Tentativi + 1 });
            return new EsitoConsegna(causa is null && rifiuto is null ? TipoConsegna.Conclusa : TipoConsegna.Fallita, Causa: causa ?? rifiuto, Inviati: inviati);
        }

        // Di un promemoria che il job riprenderebbe a giorno finito il messaggio torna in coda un giro prima, e lì aspetta.
        var adesso = Adesso;
        var anticipata = JobInRitardo(corrente.Valore, adesso + attesa) && attesa > Rinvii.GiroDelJob;
        await Salva(n => n with
        {
            Presa = null,
            PresaFinoAl = null,
            Tentativi = n.Tentativi + 1,
            NonPrimaDi = adesso + attesa,
            RiaccodaDal = anticipata ? adesso + attesa - Rinvii.GiroDelJob : RiaccodaDal(adesso, attesa),
        });
        return new EsitoConsegna(TipoConsegna.DaRiprovare, attesa, causa, inviati, Resta(corrente.Valore, adesso));

        async Task<EsitoInvio?> Avvisa(Telefono telefono, CancellationToken ferma)
        {
            EsitoInvio esito;
            try
            {
                esito = await invio.Invia(telefono.Dispositivo.Fid, Messaggio(corrente.Valore, telefono.MembroId), ferma);
            }
            catch (ServizioNonDisponibile e)
            {
                await unoPerVolta.WaitAsync(CancellationToken.None);
                causa = e.Motivo ?? e.GetType().Name;
                attesa = e.Attesa is { } chiesta && chiesta > attesa ? chiesta : attesa;
                unoPerVolta.Release();
                return null;
            }

            if (esito == EsitoInvio.NonRegistrato)
            {
                // Solo se è ancora quello: intanto l'app può averne registrato uno nuovo, che non risulta avvisato.
                await dispositivi.Togli(telefono.UtenteId, d => d == telefono.Dispositivo, CancellationToken.None);
                return esito;
            }

            // È partito: si salva anche se intanto il tempo è finito.
            await unoPerVolta.WaitAsync(CancellationToken.None);
            try
            {
                inviati += esito == EsitoInvio.Inviato ? 1 : 0;
                rifiuto = esito == EsitoInvio.Inviato ? rifiuto : "Rifiutato";
                await Salva(n => n with { Avvisati = [.. n.Avvisati, telefono.Chiave] });
            }
            finally
            {
                unoPerVolta.Release();
            }

            return esito;
        }

        async Task Salva(Func<Notifica, Notifica> cambia)
        {
            var nuova = cambia(corrente.Valore);
            corrente = new Documento<Notifica>(nuova, (await deposito.Scrivi(lavoro.FamigliaId, [new Scrittura.Sostituisci(nuova, corrente.Etag)], CancellationToken.None))[0]);
        }
    }

    private Task<(Documento<Notifica>?, EsitoConsegna?)> Prendi(LavoroNotifica lavoro, string presa, CancellationToken annulla) =>
        Ripetizioni.SuConflitto<(Documento<Notifica>?, EsitoConsegna?)>(async () =>
        {
            var letta = await deposito.Leggi<Notifica>(lavoro.FamigliaId, lavoro.NotificaId, annulla);
            var adesso = Adesso;
            if (letta is not { Valore: { ConclusaIl: null } notifica })
            {
                return (null, new EsitoConsegna(TipoConsegna.Superata));
            }

            if (notifica.PresaFinoAl > adesso && notifica.Presa != presa)
            {
                return (null, new EsitoConsegna(TipoConsegna.InAttesa, notifica.PresaFinoAl - adesso));
            }

            // Un doppione del messaggio non accorcia l'attesa chiesta dal servizio.
            if (notifica.NonPrimaDi > adesso)
            {
                return (null, new EsitoConsegna(TipoConsegna.InAttesa, notifica.NonPrimaDi - adesso, Resta: Resta(notifica, adesso)));
            }

            if (notifica.InRaccolta)
            {
                if (notifica.ApertaFinoAl > adesso)
                {
                    return (null, new EsitoConsegna(TipoConsegna.InAttesa, notifica.ApertaFinoAl - adesso));
                }

                if (await NeArrivanoAltri(notifica, adesso, annulla))
                {
                    var prorogata = notifica with { ApertaFinoAl = adesso + Notifica.Proroga, RiaccodaDal = RiaccodaDal(adesso, Notifica.Proroga) };
                    await deposito.Scrivi(lavoro.FamigliaId, [new Scrittura.Sostituisci(prorogata, letta.Etag)], annulla);
                    return (null, new EsitoConsegna(TipoConsegna.InAttesa, Notifica.Proroga));
                }

                // F-NOT-01: tutti quelli con un account, tranne l'autore.
                notifica = notifica with
                {
                    Destinatari = [.. (await deposito.Elenca<Membro>(lavoro.FamigliaId, annulla)).Select(m => m.Valore)
                        .Where(m => m is { RimossoIl: null, UtenteId: not null } && m.Id != notifica.AutoreId).Select(m => m.Id).Order(StringComparer.Ordinal)],
                };
            }

            var presaInCarico = notifica with { Presa = presa, PresaFinoAl = adesso + DurataPresa, RiaccodaDal = RiaccodaDal(adesso, DurataPresa) };
            var etag = await deposito.Scrivi(lavoro.FamigliaId, [new Scrittura.Sostituisci(presaInCarico, letta.Etag)], annulla);
            return (new Documento<Notifica>(presaInCarico, etag[0]), null);
        });

    /// <summary>L'autore ha aggiunto altro insieme, e il worker ci sta ancora lavorando.</summary>
    private async Task<bool> NeArrivanoAltri(Notifica notifica, DateTimeOffset adesso, CancellationToken annulla)
    {
        if (adesso >= notifica.CreataIl + Notifica.RaccoltaMassima)
        {
            return false;
        }

        var (primo, autore) = (notifica.PrimoIl!.Value, notifica.AutoreId!);
        return (await contenuti.Cerca(notifica.FamigliaId, new FiltroContenuti
        {
            Lettore = autore,
            AutoreId = autore,
            Stati = [StatoContenuto.InCaricamento, StatoContenuto.InElaborazione],
            AggiuntiDal = Roma.Giorno(primo - Notifica.Raccolta),
            Massimo = MassimoLetti,
        }, annulla)).Any(c => (c.Valore.CreatoIl - primo).Duration() <= Notifica.Raccolta && !(c.Valore.Elaborazione.RinviataAl > adesso));
    }

    /// <summary>
    /// Un promemoria vale solo nel suo giorno e finché la voce è com'era; di contenuti ne deve restare almeno uno.
    /// </summary>
    private async Task<bool> DaInviare(Notifica notifica, CancellationToken annulla)
    {
        if (notifica.Voce is not { } voce)
        {
            return (await contenuti.Consultabili(notifica.FamigliaId, notifica.ContenutiIds, annulla)).Count > 0;
        }

        var oggi = Roma.Giorno(Adesso);
        return oggi == voce.Giorno.AddDays(-voce.Anticipo) && await ServizioNotifiche.Attuale(deposito, notifica.FamigliaId, voce, oggi, annulla) is not null;
    }

    /// <summary>Un promemoria non serve più quando il suo giorno è finito; di nuovi contenuti, quando la notifica si cancella.</summary>
    private static DateTimeOffset FineValidita(Notifica notifica) =>
        notifica.Voce is { } voce ? Roma.InizioDi(voce.Giorno.AddDays(1 - voce.Anticipo)) : notifica.CreataIl + Notifica.Permanenza;

    private static bool JobInRitardo(Notifica notifica, DateTimeOffset riprende) =>
        notifica.Voce is not null && riprende + Rinvii.GiroDelJob >= FineValidita(notifica);

    /// <summary>Al massimo un giro del job: per attese più lunghe il worker si spegne.</summary>
    private static bool Resta(Notifica notifica, DateTimeOffset adesso) =>
        notifica.NonPrimaDi is { } riprende && JobInRitardo(notifica, riprende) && riprende - adesso <= Rinvii.GiroDelJob;

    private MessaggioNotifica Messaggio(Notifica notifica, string membroId) =>
        new(notifica.Genere, notifica.Id, membroId, notifica.Voce is null ? null : FineValidita(notifica) - Adesso);

    private sealed record Telefono(string MembroId, string UtenteId, Dispositivo Dispositivo)
    {
        public string Chiave => $"{MembroId}:{Dispositivo.Id}";
    }

    private async Task<IReadOnlyList<Telefono>> Telefoni(string famigliaId, IReadOnlyList<string> membri, CancellationToken annulla)
    {
        var telefoni = new List<Telefono>();
        foreach (var membroId in membri)
        {
            telefoni.AddRange(await Telefoni(famigliaId, membroId, annulla));
        }

        return telefoni;
    }

    /// <summary>Vuoto se nel frattempo il membro è stato rimosso. Un telefono la cui sessione è finita non conta più (F-NUC-08).</summary>
    private async Task<IReadOnlyList<Telefono>> Telefoni(string famigliaId, string membroId, CancellationToken annulla)
    {
        if (await deposito.Leggi<Membro>(famigliaId, membroId, annulla) is not { Valore: { RimossoIl: null, UtenteId: { } utenteId } }
            || await deposito.Leggi<Utente>(utenteId, utenteId, annulla) is not { Valore: var utente }
            || (await deposito.MembroAttivo(utente, annulla))?.Id != membroId)
        {
            return [];
        }

        var telefoni = new List<Telefono>();
        foreach (var dispositivo in utente.Dispositivi)
        {
            if (await deposito.Leggi<Sessione>(utenteId, dispositivo.SessioneId, annulla) is { Valore: var sessione } && sessione.Valida(Adesso))
            {
                telefoni.Add(new Telefono(membroId, utenteId, dispositivo));
            }
        }

        return telefoni;
    }
}
