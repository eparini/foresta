using Foresta.Domain;

namespace Foresta.Application;

/// <summary>Eliminazione, ripristino e cancellazione definitiva (SPEC 4.11).</summary>
public sealed class ServizioCestino(IDeposito deposito, IRicercaContenuti ricerca, ICodaElaborazione coda, TimeProvider orologio)
{
    /// <summary>F-ELI-01, F-ELI-02. Eliminare un file che si sta ancora caricando annulla l'invio.</summary>
    public Task Elimina(Chiamante chi, string contenutoId, CancellationToken annulla) =>
        Ripetizioni.SuConflitto(async () =>
        {
            if (await deposito.Leggi<CancellazioneContenuto>(chi.FamigliaId, contenutoId, annulla) is not null)
            {
                return true;
            }

            var letto = await deposito.Trova(chi, contenutoId, annulla);
            var adesso = orologio.GetUtcNow();
            if (letto.Valore.Stato == StatoContenuto.InCaricamento)
            {
                await Sostituisci(letto, Cancellazione(letto.Valore, adesso), annulla);
            }
            else if (letto.Valore.EliminatoIl is null)
            {
                await Sostituisci(letto, letto.Valore.Elimina(chi.Membro!.Id, adesso), annulla);
            }

            return true;
        });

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
            return new Documento<Contenuto>(attivo, await Sostituisci(letto, attivo, annulla));
        });
        if (ripristinato.Valore.Stato == StatoContenuto.InElaborazione)
        {
            await coda.Accoda(new LavoroContenuto(ripristinato.Valore.FamigliaId, contenutoId), CancellationToken.None);
        }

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
    internal Task<bool> Cancella(string famigliaId, string contenutoId, Func<Contenuto, bool> ancora, CancellationToken annulla) =>
        Ripetizioni.SuConflitto(async () =>
        {
            var letto = await deposito.Leggi<Contenuto>(famigliaId, contenutoId, annulla);
            if (letto is null || !ancora(letto.Valore))
            {
                return false;
            }

            await Sostituisci(letto, Cancellazione(letto.Valore, orologio.GetUtcNow()), annulla);
            return true;
        });

    private static CancellazioneContenuto Cancellazione(Contenuto contenuto, DateTimeOffset adesso) =>
        new() { Id = contenuto.Id, FamigliaId = contenuto.FamigliaId, CancellatoIl = adesso };

    private async Task<string> Sostituisci(Documento<Contenuto> letto, IDocumento nuovo, CancellationToken annulla) =>
        (await deposito.Scrivi(letto.Valore.FamigliaId, [new Scrittura.Sostituisci(nuovo, letto.Etag)], annulla))[0];
}
