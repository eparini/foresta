using Foresta.Domain;

namespace Foresta.Application;

/// <param name="Download">Solo se è pronta.</param>
public sealed record EsportazioneLetta(Esportazione Esportazione, StatoEsportazione Stato, UrlLettura? Download);

/// <param name="Falliti">Esportazioni saltate per un errore: le riprende l'esecuzione successiva.</param>
public sealed record EsitoCuraEsportazioni(int Riaccodate, int Scadute, IReadOnlyList<(string Id, string Errore)> Falliti);

/// <summary>F-ESP-01, dalla parte di chi la chiede. Lo ZIP lo prepara <see cref="Esportatore"/>.</summary>
public sealed class ServizioEsportazioni(
    IDeposito deposito, IArchivioNuclei nuclei, IArchivioEsportazioni archivio, ICodaNuclei coda, TimeProvider orologio)
{
    /// <summary>[A] Più lunga di quella di un contenuto: il file è grande e chi lo scarica può dover aspettare la rete.</summary>
    public static readonly TimeSpan DurataLettura = TimeSpan.FromMinutes(15);

    /// <summary>[A] Dopo tanto il messaggio in coda si considera perso.</summary>
    private static readonly TimeSpan Ferma = TimeSpan.FromHours(1);

    /// <summary>Una sola in preparazione per nucleo: se c'è già, è quella.</summary>
    public async Task<EsportazioneLetta> Crea(Chiamante chi, ChiaveRichiesta richiesta, CancellationToken annulla)
    {
        var famigliaId = chi.RichiediAmministratore();
        var id = await deposito.Riserva(chi.Utente.Id, richiesta, "creaEsportazione", orologio.GetUtcNow(), annulla);
        var esportazione = await Ripetizioni.SuConflitto(async () =>
        {
            if (await deposito.Leggi<Esportazione>(famigliaId, id, annulla) is { Valore: var esistente })
            {
                return esistente;
            }

            var ultima = await deposito.Leggi<UltimaEsportazione>(famigliaId, UltimaEsportazione.IdFisso, annulla);
            if (ultima is not null
                && await deposito.Leggi<Esportazione>(famigliaId, ultima.Valore.EsportazioneId, annulla) is { Valore: { Stato: StatoEsportazione.InPreparazione } inCorso })
            {
                return inCorso;
            }

            var adesso = orologio.GetUtcNow();
            var nuova = new Esportazione
            {
                Id = id,
                FamigliaId = famigliaId,
                Stato = StatoEsportazione.InPreparazione,
                CreatoDa = chi.Membro!.Id,
                CreataIl = adesso,
                AggiornataIl = adesso,
            };
            var questa = new UltimaEsportazione { FamigliaId = famigliaId, EsportazioneId = id };
            await deposito.Scrivi(famigliaId,
                [new Scrittura.Crea(nuova), ultima is null ? new Scrittura.Crea(questa) : new Scrittura.Sostituisci(questa, ultima.Etag)], annulla);
            return nuova;
        });

        if (esportazione.Id != id)
        {
            await Lega(chi.Utente.Id, richiesta.Chiave, esportazione.Id, annulla);
        }

        // Anche quando la richiesta si ripete: la volta prima può essersi interrotta qui.
        if (esportazione.Id == id && esportazione.Stato == StatoEsportazione.InPreparazione)
        {
            await coda.Accoda(new LavoroEsportazione(famigliaId, id), CancellationToken.None);
        }

        return await Mostra(esportazione, annulla);
    }

    /// <summary>Ripetere la richiesta quando quella è finita deve dare ancora quella, non cominciarne un'altra.</summary>
    private Task Lega(string utenteId, string chiave, string esportazioneId, CancellationToken annulla) => Ripetizioni.SuConflitto(async () =>
    {
        if (await deposito.Leggi<RichiestaEseguita>(utenteId, chiave, annulla) is { } letta && letta.Valore.RisorsaId != esportazioneId)
        {
            await deposito.Scrivi(utenteId, [new Scrittura.Sostituisci(letta.Valore with { RisorsaId = esportazioneId }, letta.Etag)], annulla);
        }

        return true;
    });

    public async Task<EsportazioneLetta> Leggi(Chiamante chi, string esportazioneId, CancellationToken annulla)
    {
        var letta = await deposito.Leggi<Esportazione>(chi.RichiediAmministratore(), esportazioneId, annulla) ?? throw new RegolaViolata("non_trovato");
        return await Mostra(letta.Valore, annulla);
    }

    /// <summary>Per il job: riaccoda quelle ferme e cancella i file dopo 2 giorni. In Azure c'è anche una regola del contenitore (SPEC 7.1).</summary>
    public async Task<EsitoCuraEsportazioni> Cura(CancellationToken annulla)
    {
        var adesso = orologio.GetUtcNow();
        var (riaccodate, scadute, falliti) = (0, 0, new List<(string, string)>());
        foreach (var esportazione in await nuclei.EsportazioniInSospeso(adesso - Ferma, adesso, annulla))
        {
            try
            {
                if (esportazione.Stato == StatoEsportazione.InPreparazione)
                {
                    await coda.Accoda(new LavoroEsportazione(esportazione.FamigliaId, esportazione.Id), annulla);
                    riaccodate++;
                    continue;
                }

                // Prima il file, con i resti di tentativi interrotti: finché c'è, il job ci ripassa.
                await archivio.EliminaCartella(PercorsiFile.CartellaEsportazione(esportazione.FamigliaId, esportazione.Id), annulla);
                var letta = await deposito.Leggi<Esportazione>(esportazione.FamigliaId, esportazione.Id, annulla);
                if (letta?.Valore.Stato == StatoEsportazione.Errore)
                {
                    await deposito.Scrivi(esportazione.FamigliaId, [new Scrittura.Sostituisci(letta.Valore with { Pulita = true }, letta.Etag)], annulla);
                }
                else if (letta?.Valore.Stato == StatoEsportazione.Pronta)
                {
                    await deposito.Scrivi(esportazione.FamigliaId, [new Scrittura.Sostituisci(letta.Valore.Scadi(adesso), letta.Etag)], annulla);
                    scadute++;
                }
            }
            catch (Exception e) when (!annulla.IsCancellationRequested)
            {
                falliti.Add((esportazione.Id, e.GetType().Name));
            }
        }

        return new EsitoCuraEsportazioni(riaccodate, scadute, falliti);
    }

    private async Task<EsportazioneLetta> Mostra(Esportazione esportazione, CancellationToken annulla)
    {
        var adesso = orologio.GetUtcNow();
        var stato = esportazione.StatoAl(adesso);
        if (stato != StatoEsportazione.Pronta)
        {
            return new EsportazioneLetta(esportazione, stato, null);
        }

        // L'indirizzo non vale mai più a lungo del file.
        var finoA = adesso + DurataLettura < esportazione.ScadeIl!.Value ? adesso + DurataLettura : esportazione.ScadeIl.Value;
        var url = await archivio.FirmaLettura(
            PercorsiFile.FileEsportazione(esportazione, esportazione.Versione!), $"Foresta-{Roma.Giorno(esportazione.CreataIl):yyyy-MM-dd}.zip", finoA, annulla);
        return new EsportazioneLetta(esportazione, stato, url);
    }
}
