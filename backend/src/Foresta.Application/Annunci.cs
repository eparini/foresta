using Foresta.Domain;

namespace Foresta.Application;

/// <summary>
/// F-NOT-01, F-NOT-02: raccoglie i contenuti di un autore in una sola notifica. La invia <see cref="Consegna"/>, quando
/// il tempo di raccolta è finito.
/// </summary>
public sealed class Annunci(IDeposito deposito, IRicercaNotifiche ricerca, ICodaNotifiche coda, TimeProvider orologio)
{
    /// <summary>[A] Prima, ci sta pensando il worker.</summary>
    private static readonly TimeSpan AvvisiFermi = TimeSpan.FromMinutes(10);

    /// <summary>
    /// Mette il contenuto in una notifica, se è elaborato e non lo è già. Si può ripetere: finché non è riuscita del tutto,
    /// l'avviso resta e ci riprova il job.
    /// </summary>
    public async Task Annuncia(string famigliaId, string contenutoId, CancellationToken annulla)
    {
        var avvisoId = AvvisoContenuto.IdDi(contenutoId);
        if (await deposito.Leggi<AvvisoContenuto>(famigliaId, avvisoId, annulla) is null)
        {
            return;
        }

        var contenuto = (await deposito.Leggi<Contenuto>(famigliaId, contenutoId, annulla))?.Valore;
        if (contenuto is { Stato: not (StatoContenuto.Pronto or StatoContenuto.DaVerificare) })
        {
            // Non ancora, o non ancora riuscito.
            return;
        }

        if (contenuto is { EliminatoIl: null } && await Raccogli(contenuto, annulla) is { } nuova)
        {
            await coda.Accoda(new LavoroNotifica(famigliaId, nuova.Id), Notifica.Raccolta, annulla);
        }

        await deposito.Elimina<AvvisoContenuto>(famigliaId, avvisoId, annulla);
    }

    /// <summary>Per il job: avvisi interrotti, e notifiche il cui messaggio in coda si è perso.</summary>
    public async Task<(int Riprese, IReadOnlyList<(string Id, string Errore)> Falliti)> Recupera(CancellationToken annulla)
    {
        var (riprese, falliti, adesso) = (0, new List<(string, string)>(), orologio.GetUtcNow());
        foreach (var c in await ricerca.DaAnnunciare(adesso - AvvisiFermi, annulla))
        {
            await Prova(c.Id, () => Annuncia(c.FamigliaId, c.Id, annulla));
        }

        foreach (var n in await ricerca.DaRiaccodare(adesso, annulla))
        {
            await Prova(n.NotificaId, () => coda.Accoda(n, TimeSpan.Zero, annulla));
            riprese++;
        }

        return (riprese, falliti);

        async Task Prova(string id, Func<Task> azione)
        {
            try
            {
                await azione();
            }
            catch (Exception e) when (!annulla.IsCancellationRequested)
            {
                falliti.Add((id, e.GetType().Name));
            }
        }
    }

    /// <returns>La notifica, se è nata adesso.</returns>
    private Task<Notifica?> Raccogli(Contenuto contenuto, CancellationToken annulla) => Ripetizioni.SuConflitto(async () =>
    {
        var famigliaId = contenuto.FamigliaId;
        if (await deposito.Leggi<ContenutoNotificato>(famigliaId, ContenutoNotificato.IdDi(contenuto.Id), annulla) is not null)
        {
            return null;
        }

        var gruppo = await deposito.Leggi<GruppoAperto>(famigliaId, GruppoAperto.IdDi(contenuto.CreatoDa), annulla);
        var aperta = gruppo is null ? null : await deposito.Leggi<Notifica>(famigliaId, gruppo.Valore.NotificaId, annulla);
        if (aperta is { Valore.InRaccolta: true })
        {
            var cresciuta = aperta.Valore with { ContenutiIds = [.. aperta.Valore.ContenutiIds, contenuto.Id] };
            await deposito.Scrivi(famigliaId, [new Scrittura.Sostituisci(cresciuta, aperta.Etag), Notificato(cresciuta.Id)], annulla);
            return null;
        }

        var adesso = orologio.GetUtcNow();
        var nuova = new Notifica
        {
            Id = Identificativo.Nuovo(adesso),
            FamigliaId = famigliaId,
            Genere = TipoNotifica.NuoviContenuti,
            CreataIl = adesso,
            AutoreId = contenuto.CreatoDa,
            ContenutiIds = [contenuto.Id],
            PrimoIl = contenuto.CreatoIl,
            ApertaFinoAl = adesso + Notifica.Raccolta,
            RiaccodaDal = adesso + Notifica.Raccolta + Consegna.MessaggioPerso,
        };
        var segno = new GruppoAperto { Id = GruppoAperto.IdDi(contenuto.CreatoDa), FamigliaId = famigliaId, NotificaId = nuova.Id };
        await deposito.Scrivi(
            famigliaId, [new Scrittura.Crea(nuova), gruppo is null ? new Scrittura.Crea(segno) : new Scrittura.Sostituisci(segno, gruppo.Etag), Notificato(nuova.Id)], annulla);
        return nuova;

        Scrittura Notificato(string notificaId) =>
            new Scrittura.Crea(new ContenutoNotificato { Id = ContenutoNotificato.IdDi(contenuto.Id), FamigliaId = famigliaId, NotificaId = notificaId });
    });
}
