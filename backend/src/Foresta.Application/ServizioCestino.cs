using Foresta.Domain;

namespace Foresta.Application;

/// <summary>Eliminazione, ripristino e cancellazione definitiva (SPEC 4.11).</summary>
public sealed class ServizioCestino(
    IDeposito deposito, IRicercaContenuti ricerca, ICodaElaborazione coda, Collegati collegati, ServizioProposte proposte, TimeProvider orologio)
{
    /// <summary>F-ELI-01, F-ELI-02. Eliminare un file che si sta ancora caricando annulla l'invio.</summary>
    /// <param name="eliminaCollegati">F-ELI-04: anche gli eventi e i pagamenti confermati. Vale quando il contenuto viene eliminato, non se lo è già.</param>
    /// <param name="controlla">Riceve la versione che si sta per eliminare, e lancia se non va eliminata.</param>
    public async Task Elimina(Chiamante chi, string contenutoId, bool eliminaCollegati, CancellationToken annulla, Action<Contenuto>? controlla = null)
    {
        var eliminato = await Ripetizioni.SuConflitto(async () =>
        {
            if (await deposito.Leggi<CancellazioneContenuto>(chi.FamigliaId, contenutoId, annulla) is not null)
            {
                return null;
            }

            var letto = await deposito.Trova(chi, contenutoId, annulla);
            var adesso = orologio.GetUtcNow();
            if (letto.Valore.Stato == StatoContenuto.InCaricamento)
            {
                await Sostituisci(letto, Cancellazione(letto.Valore, adesso), annulla);
            }
            else if (letto.Valore.EliminatoIl is null)
            {
                controlla?.Invoke(letto.Valore);
                await Sostituisci(letto, letto.Valore.Elimina(chi.Membro!.Id, adesso), annulla, await collegati.Segna(chi.FamigliaId, contenutoId, eliminaCollegati, annulla));
            }

            return letto.Valore;
        });
        if (eliminato is not null)
        {
            await coda.ChiediAllineamento(eliminato);
        }

        // Anche quando si ripete: la volta prima può essersi interrotta qui.
        await DopoEffetto(() => collegati.Completa(chi.FamigliaId, contenutoId, annulla));
    }

    /// <summary>Recupera lo stato precedente. Un'elaborazione che si era fermata nel cestino riparte.</summary>
    public async Task<Documento<Contenuto>> Ripristina(Chiamante chi, string contenutoId, CancellationToken annulla)
    {
        var ripristinato = await Ripetizioni.SuConflitto(async () =>
        {
            var letto = await deposito.Trova(chi, contenutoId, annulla);
            if (letto.Valore.EliminatoIl is null)
            {
                return letto;
            }

            var attivo = letto.Valore.Ripristina(orologio.GetUtcNow());
            return new Documento<Contenuto>(attivo, await Sostituisci(letto, attivo, annulla, await collegati.Segna(chi.FamigliaId, contenutoId, null, annulla)));
        });
        if (ripristinato.Valore.Stato == StatoContenuto.InElaborazione)
        {
            await coda.Accoda(new LavoroContenuto(ripristinato.Valore.FamigliaId, contenutoId), CancellationToken.None);
        }

        await coda.ChiediAllineamento(ripristinato.Valore);
        await DopoEffetto(async () =>
        {
            await collegati.Completa(chi.FamigliaId, contenutoId, annulla);

            // Se l'elaborazione era finita quando era già nel cestino, le proposte nascono adesso.
            await proposte.Allinea(chi.FamigliaId, contenutoId, annulla);
        });
        return ripristinato;
    }

    /// <summary>F-ELI-05. Riguarda ciò che è nel cestino adesso; i file li cancella <see cref="Pulizia"/>.</summary>
    public async Task Svuota(Chiamante chi, CancellationToken annulla)
    {
        var famigliaId = chi.FamigliaId;
        var adesso = orologio.GetUtcNow();
        var opzioni = new ParallelOptions { MaxDegreeOfParallelism = 8, CancellationToken = annulla };
        await Parallel.ForEachAsync(await ricerca.NelCestino(famigliaId, adesso, annulla), opzioni, async (id, fermo) =>
            await Cancella(famigliaId, id, c => c.EliminatoIl <= adesso, fermo));
    }

    /// <summary>Cancella un contenuto solo se, riletto, soddisfa ancora la condizione: può essere stato ripristinato.</summary>
    internal async Task<bool> Cancella(string famigliaId, string contenutoId, Func<Contenuto, bool> ancora, CancellationToken annulla)
    {
        var cancellato = await Ripetizioni.SuConflitto(async () =>
        {
            var letto = await deposito.Leggi<Contenuto>(famigliaId, contenutoId, annulla);
            if (letto is null || !ancora(letto.Valore))
            {
                return false;
            }

            await Sostituisci(letto, Cancellazione(letto.Valore, orologio.GetUtcNow()), annulla, await collegati.Segna(famigliaId, contenutoId, null, annulla));
            return true;
        });
        if (cancellato)
        {
            // I frammenti sono testo del documento: il worker li toglie subito, il job ricontrolla insieme ai file.
            await coda.ChiediAllineamento(famigliaId, contenutoId);
            await collegati.Completa(famigliaId, contenutoId, annulla);
        }

        return cancellato;
    }

    private static async Task DopoEffetto(Func<Task> passo)
    {
        try
        {
            await passo();
        }
        catch (ConflittoScrittura)
        {
            throw new ConflittoDopoEffetto();
        }
    }

    private static CancellazioneContenuto Cancellazione(Contenuto contenuto, DateTimeOffset adesso) =>
        new() { Id = contenuto.Id, FamigliaId = contenuto.FamigliaId, CancellatoIl = adesso };

    private async Task<string> Sostituisci(Documento<Contenuto> letto, IDocumento nuovo, CancellationToken annulla, params Scrittura[] insieme) =>
        (await deposito.Scrivi(letto.Valore.FamigliaId, [new Scrittura.Sostituisci(nuovo, letto.Etag), .. insieme], annulla))[0];
}
