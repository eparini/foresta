using Foresta.Domain;

namespace Foresta.Application;

/// <param name="Documenti">Quanti ne ha trovati questo passaggio.</param>
/// <param name="Dimenticato">Era l'ultimo passaggio.</param>
public sealed record EsitoEliminazione(int Documenti, bool Dimenticato);

/// <param name="Falliti">Nuclei saltati per un errore: li riprende l'esecuzione successiva.</param>
public sealed record EsitoEliminazioni(int Nuclei, int Documenti, int Dimenticati, IReadOnlyList<(string Id, string Errore)> Falliti);

/// <summary>
/// F-ESP-02. L'accesso finisce con una sola transazione, che toglie la famiglia e scollega i membri. Il resto si cancella
/// dopo, un documento per volta e ripartendo da ciò che c'è: si può interrompere e ripetere in qualsiasi punto.
/// </summary>
public sealed class ServizioEliminazione(
    IDeposito deposito, IArchivioNuclei nuclei, IArchivioFile file, IArchivioEsportazioni esportazioni, ICodaNuclei coda, TimeProvider orologio)
{
    /// <summary>[A] Documenti cancellati insieme.</summary>
    private const int InParallelo = 8;

    /// <param name="nomeConferma">Il nome attuale del nucleo. Spazi ai bordi e maiuscole non contano.</param>
    /// <returns>I tipi degli errori dopo che il nucleo era già eliminato, per i log.</returns>
    public async Task<IReadOnlyList<string>> Elimina(Chiamante chi, string nomeConferma, CancellationToken annulla)
    {
        var famigliaId = chi.RichiediAmministratore();
        var eliminazione = await Ripetizioni.SuConflitto(async () =>
        {
            var famiglia = await deposito.Leggi<Famiglia>(famigliaId, famigliaId, annulla) ?? throw new RegolaViolata("non_trovato");
            var membri = await deposito.Elenca<Membro>(famigliaId, annulla);

            // Il ruolo può essere cambiato mentre questa richiesta aspettava. Chi cambia un ruolo riscrive anche la famiglia.
            if (membri.SingleOrDefault(m => m.Valore.Id == chi.Membro!.Id)?.Valore.Ruolo != Ruolo.Amministratore)
            {
                throw new RegolaViolata("solo_amministratore");
            }

            if (!string.Equals(Riscontri.Composto(nomeConferma.Trim()), famiglia.Valore.Nome, StringComparison.OrdinalIgnoreCase))
            {
                throw new DatiNonValidi("nomeConferma", "Non è il nome della famiglia");
            }

            var adesso = orologio.GetUtcNow();
            var conAccount = membri.Where(m => m.Valore.UtenteId is not null).ToList();
            var nuova = new EliminazioneNucleo { Id = famigliaId, FamigliaId = famigliaId, EliminatoIl = adesso, UtentiIds = [.. conAccount.Select(m => m.Valore.UtenteId!)] };

            // Chi sta entrando con un invito riscrive la famiglia: o è già tra questi membri, o non entra.
            await deposito.Scrivi(famigliaId,
            [
                new Scrittura.Sostituisci(nuova, famiglia.Etag),
                .. conAccount.Select(m => new Scrittura.Sostituisci(m.Valore.Scollega(adesso), m.Etag)),
            ], annulla);
            return nuova;
        });

        // Il nucleo non c'è più: da qui un guasto non cambia la risposta, e ciò che manca lo fanno il worker o il job.
        var errori = new List<string>();
        await SePossibile(() => RevocaAccessi(eliminazione, CancellationToken.None));
        await SePossibile(() => esportazioni.EliminaCartella(PercorsiFile.Nucleo(famigliaId), CancellationToken.None));
        await SePossibile(() => coda.Accoda(new LavoroEliminazione(famigliaId), CancellationToken.None));

        return errori;

        async Task SePossibile(Func<Task> azione)
        {
            try
            {
                await azione();
            }
            catch (Exception e)
            {
                errori.Add(e.GetType().Name);
            }
        }
    }

    /// <summary>Chi elabora un messaggio lo chiede prima di cominciare: per un nucleo eliminato non si spende e non si scrive.</summary>
    public async Task<bool> Eliminato(string famigliaId, CancellationToken annulla) =>
        await deposito.Leggi<EliminazioneNucleo>(famigliaId, famigliaId, annulla) is not null;

    /// <summary>Un passaggio completo. Nullo se il nucleo non è stato eliminato, o se è già tutto finito.</summary>
    public async Task<EsitoEliminazione?> Completa(string famigliaId, CancellationToken annulla)
    {
        if (await deposito.Leggi<EliminazioneNucleo>(famigliaId, famigliaId, annulla) is not { Valore: var eliminazione })
        {
            return null;
        }

        // Prima di cominciare: ciò che arriva durante il passaggio lo trova il prossimo.
        var ultimo = eliminazione.DaDimenticare(orologio.GetUtcNow());
        await RevocaAccessi(eliminazione, annulla);

        // Prima i file: senza, gli URL di lettura già dati non servono più a nulla.
        await esportazioni.EliminaCartella(PercorsiFile.Nucleo(famigliaId), annulla);
        await file.EliminaCartella(PercorsiFile.Nucleo(famigliaId), annulla);
        var documenti = await nuclei.Documenti(famigliaId, annulla);

        // Se una fallisce, quelle già cominciate finiscono: altrimenti un errore che si ripete fermerebbe ogni passaggio.
        await Parallel.ForEachAsync(
            documenti, new ParallelOptions { MaxDegreeOfParallelism = InParallelo, CancellationToken = annulla }, async (d, _) => await nuclei.Cancella(d, annulla));
        foreach (var utenteId in await nuclei.Utenti(famigliaId, annulla))
        {
            await Lascia(utenteId, eliminazione, _ => false, annulla);
        }

        if (ultimo)
        {
            await deposito.Elimina<EliminazioneNucleo>(famigliaId, famigliaId, annulla);
        }

        return new EsitoEliminazione(documenti.Count, ultimo);
    }

    /// <summary>Per il job, prima di ogni altro lavoro.</summary>
    public async Task<EsitoEliminazioni> CompletaTutte(CancellationToken annulla)
    {
        var (documenti, dimenticati, falliti) = (0, 0, new List<(string, string)>());
        var eliminati = await nuclei.Eliminati(annulla);
        foreach (var eliminazione in eliminati)
        {
            try
            {
                if (await Completa(eliminazione.FamigliaId, annulla) is { } esito)
                {
                    documenti += esito.Documenti;
                    dimenticati += esito.Dimenticato ? 1 : 0;
                }
            }
            catch (Exception e) when (!annulla.IsCancellationRequested)
            {
                falliti.Add((eliminazione.FamigliaId, e.GetType().Name));
            }
        }

        return new EsitoEliminazioni(eliminati.Count, documenti, dimenticati, falliti);
    }

    /// <summary>Le sessioni si segnano, il resto si toglie. Solo ciò che c'era quando il nucleo è stato eliminato: chi è rientrato dopo, magari in un altro nucleo, resta.</summary>
    private async Task RevocaAccessi(EliminazioneNucleo eliminazione, CancellationToken annulla)
    {
        bool Precede(string id) => Identificativo.NatoEntro(id, eliminazione.EliminatoIl);
        foreach (var utenteId in eliminazione.UtentiIds)
        {
            foreach (var sessione in await deposito.Elenca<Sessione>(utenteId, annulla))
            {
                if (eliminazione.Chiude(utenteId, sessione.Valore.Id))
                {
                    await Chiudi(utenteId, sessione.Valore.Id, eliminazione.EliminatoIl, annulla);
                }
            }

            foreach (var richiesta in await deposito.Elenca<RichiestaEseguita>(utenteId, annulla))
            {
                if (Precede(richiesta.Valore.RisorsaId))
                {
                    await deposito.Elimina<RichiestaEseguita>(utenteId, richiesta.Valore.Id, annulla);
                }
            }

            await Lascia(utenteId, eliminazione, d => Precede(d.SessioneId), annulla);
        }
    }

    /// <summary>Chi l'aveva deve sapere perché non vale più. Già chiusa o scaduta, resta com'è.</summary>
    private Task Chiudi(string utenteId, string sessioneId, DateTimeOffset eliminatoIl, CancellationToken annulla) => Ripetizioni.SuConflitto(async () =>
    {
        var adesso = orologio.GetUtcNow();
        if (await deposito.Leggi<Sessione>(utenteId, sessioneId, annulla) is { } letta && letta.Valore.Valida(adesso))
        {
            await deposito.Scrivi(utenteId, [new Scrittura.Sostituisci(letta.Valore.Chiudi(eliminatoIl, adesso), letta.Etag)], annulla);
        }

        return true;
    });

    private Task Lascia(string utenteId, EliminazioneNucleo eliminazione, Func<Dispositivo, bool> daTogliere, CancellationToken annulla) => Ripetizioni.SuConflitto(async () =>
    {
        if (await deposito.Leggi<Utente>(utenteId, utenteId, annulla) is { } letto
            && letto.Valore.Lascia(eliminazione.FamigliaId, daTogliere) is var lasciato && lasciato != letto.Valore)
        {
            await deposito.Scrivi(utenteId, [new Scrittura.Sostituisci(lasciato, letto.Etag)], annulla);
        }

        return true;
    });
}
