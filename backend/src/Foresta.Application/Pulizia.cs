using Foresta.Domain;

namespace Foresta.Application;

/// <param name="Falliti">Contenuti saltati per un errore: li riprende l'esecuzione successiva.</param>
public sealed record EsitoPulizia(
    int Scaduti, int Incompleti, int Riaccodati, int CartelleCancellate, int Riordinati, int DaIndicizzare, IReadOnlyList<(string ContenutoId, string Errore)> Falliti);

/// <summary>
/// Lavori di SPEC 10 sui contenuti, da eseguire ogni ora. Ogni passo è idempotente e riparte da ciò
/// che trova nel database: non serve ricordare che cosa è già stato fatto.
/// </summary>
public sealed class Pulizia(
    IDeposito deposito, IRicercaContenuti ricerca, IArchivioFrammenti frammenti, IArchivioFile file, ICodaElaborazione coda, ServizioCestino cestino, TimeProvider orologio)
{
    /// <summary>Ora di Roma. Dopo quest'ora ogni esecuzione ripete il controllo e recupera quelle saltate.</summary>
    private const int OraPulizia = 3;

    private static readonly TimeSpan DurataCaricamento = TimeSpan.FromHours(24);
    private static readonly TimeSpan MassimoInCoda = TimeSpan.FromHours(1);

    /// <summary>
    /// [A] Contenuti da riallineare a ogni esecuzione. Dopo un aggiornamento possono essere tutti quelli
    /// dell'archivio: un po' per volta non tolgono il tetto di spesa e il worker ai documenti nuovi.
    /// </summary>
    private const int IndiciPerVolta = 200;

    public async Task<EsitoPulizia> Esegui(CancellationToken annulla)
    {
        var adesso = orologio.GetUtcNow();
        var falliti = new List<(string, string)>();
        var (scaduti, incompleti) = (0, 0);
        if (Roma.Locale(adesso).Hour >= OraPulizia)
        {
            // F-ELI-02.
            scaduti = await PerOgni(await ricerca.EliminatiEntro(adesso - Contenuto.PermanenzaCestino, annulla), c =>
                cestino.Cancella(c.FamigliaId, c.Id, contenuto => contenuto.DaCancellare(adesso), annulla));

            // SPEC 8.1.
            incompleti = await PerOgni(await ricerca.InCaricamentoDaPrima(adesso - DurataCaricamento, annulla), c =>
                cestino.Cancella(c.FamigliaId, c.Id, contenuto => contenuto.Stato == StatoContenuto.InCaricamento, annulla));
        }

        // Accodamenti falliti dopo il salvataggio, ed elaborazioni rinviate per il tetto di spesa (SPEC 11).
        var riaccodati = await PerOgni(await ricerca.FermiInCoda(adesso - MassimoInCoda, adesso, annulla), async c =>
        {
            await coda.Accoda(new LavoroContenuto(c.FamigliaId, c.Id), annulla);
            return true;
        });

        var cartelle = await PerOgni(await ricerca.CancellatiEntro(adesso - CancellazioneContenuto.Attesa, annulla), async c =>
        {
            await file.EliminaCartella(PercorsiFile.Cartella(c.FamigliaId, c.Id), annulla);
            await Indicizzatore.Elimina(deposito, frammenti, new LavoroContenuto(c.FamigliaId, c.Id), annulla);
            return await Ripetizioni.SuConflitto(async () =>
            {
                if (await deposito.Leggi<CancellazioneContenuto>(c.FamigliaId, c.Id, annulla) is not { Valore.FileCancellatiIl: null } letta)
                {
                    return false;
                }

                await deposito.Scrivi(c.FamigliaId, [new Scrittura.Sostituisci(letta.Valore.SenzaFile(adesso), letta.Etag)], annulla);
                return true;
            });
        });

        var riordinati = await PerOgni(await ricerca.DaRiordinare(adesso - RiordinoFile.Attesa, annulla), async c =>
        {
            // Se il contenuto è stato cancellato nel frattempo, ai file pensa il passo precedente.
            if (await deposito.Leggi<Contenuto>(c.FamigliaId, c.Id, annulla) is { Valore: var contenuto })
            {
                var accettato = PercorsiFile.Originale(contenuto);
                var copie = await file.Elenca(PercorsiFile.Originali(contenuto), annulla);
                if (!copie.Contains(accettato))
                {
                    // Una delle altre copie potrebbe essere l'unica rimasta: meglio segnalare che eliminare.
                    throw new FileNotFoundException("Originale accettato assente");
                }

                foreach (var percorso in copie)
                {
                    if (percorso != accettato)
                    {
                        await file.Elimina(percorso, annulla);
                    }
                }

                await file.Elimina(PercorsiFile.Caricamento(contenuto), annulla);
            }

            await deposito.Elimina<RiordinoFile>(c.FamigliaId, RiordinoFile.IdDi(c.Id), annulla);
            return true;
        });

        // SPEC 7.4: contenuti elaborati prima che ci fosse la ricerca, vettori rinviati o non riusciti, modifiche il
        // cui messaggio si è perso. Il testo è già estratto: non si rifanno né lettura né catalogazione.
        var indici = (await ricerca.Indici(annulla)).ToDictionary(i => (i.FamigliaId, i.ContenutoId));
        var daIndicizzare = (await ricerca.Indicizzabili(annulla))
            .Where(c => !indici.TryGetValue((c.FamigliaId, c.Id), out var i)
                || (!i.InCarico(adesso) && i.DaAllineare(Frammentazione.Versione, c.Etag, c.NelCestino, adesso)))
            .OrderByDescending(c => c.Id, StringComparer.Ordinal)
            .Take(IndiciPerVolta)
            .Select(c => new RiferimentoContenuto(c.FamigliaId, c.Id)).ToList();
        var indicizzati = await PerOgni(daIndicizzare, async c =>
        {
            await coda.Accoda(new LavoroContenuto(c.FamigliaId, c.Id), annulla);
            return true;
        });

        return new EsitoPulizia(scaduti, incompleti, riaccodati, cartelle, riordinati, indicizzati, falliti);

        async Task<int> PerOgni(IReadOnlyList<RiferimentoContenuto> contenuti, Func<RiferimentoContenuto, Task<bool>> azione)
        {
            var fatti = 0;
            foreach (var contenuto in contenuti)
            {
                try
                {
                    fatti += await azione(contenuto) ? 1 : 0;
                }
                catch (Exception e) when (!annulla.IsCancellationRequested)
                {
                    // Un contenuto che non si riesce a trattare non deve fermare gli altri.
                    falliti.Add((contenuto.Id, e.GetType().Name));
                }
            }

            return fatti;
        }
    }
}
