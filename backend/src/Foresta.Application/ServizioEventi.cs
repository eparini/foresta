using Foresta.Domain;

namespace Foresta.Application;

/// <summary>F-CAL-02, F-CAL-04, F-HOM-05, F-ELI-01.</summary>
public sealed class ServizioEventi(IDeposito deposito, Etichette etichette, Collegati collegati, TimeProvider orologio)
{
    /// <summary>Ripetuta con la stessa chiave restituisce lo stesso evento.</summary>
    public async Task<Documento<Evento>> Crea(Chiamante chi, ChiaveRichiesta richiesta, NuovoEvento nuovo, CancellationToken annulla)
    {
        var adesso = orologio.GetUtcNow();
        var bozza = nuovo.Convalida(chi.FamigliaId, adesso);
        var id = await deposito.Riserva(chi.Utente.Id, richiesta, "creaEvento", adesso, annulla);
        var creato = await Ripetizioni.SuConflitto(async () =>
        {
            if (await deposito.Leggi<Evento>(chi.FamigliaId, id, annulla) is { } esistente)
            {
                return esistente;
            }

            await Convalida(bozza, null, annulla);
            var evento = bozza with { Id = id, CreatoDa = chi.Membro!.Id };
            return new Documento<Evento>(evento, (await deposito.Scrivi(chi.FamigliaId, [new Scrittura.Crea(evento)], annulla))[0]);
        });
        return await etichette.Ricontrolla(creato, CancellationToken.None);
    }

    public Task<Documento<Evento>> Leggi(Chiamante chi, string eventoId, CancellationToken annulla) => deposito.Trova<Evento>(chi, eventoId, annulla);

    public async Task<Documento<Evento>> Modifica(Chiamante chi, string eventoId, string etag, ModificaEvento modifica, CancellationToken annulla)
    {
        var modificato = await Cambia(chi, eventoId, async letto =>
        {
            Versione.Verifica(etag, letto.Etag);
            letto.Valore.RichiediModificabile();
            var nuovo = modifica.Applica(letto.Valore);
            await Convalida(nuovo, letto.Valore, annulla);
            return nuovo;
        }, annulla);
        return await etichette.Ricontrolla(modificato, CancellationToken.None);
    }

    public Task Elimina(Chiamante chi, string eventoId, CancellationToken annulla) =>
        Cambia(chi, eventoId, letto => Task.FromResult(letto.Valore.Elimina(orologio.GetUtcNow())), annulla);

    public Task<Documento<Evento>> Ripristina(Chiamante chi, string eventoId, CancellationToken annulla) =>
        deposito.Ripristina<Evento>(collegati, chi, eventoId, orologio.GetUtcNow(), annulla);

    /// <summary>La decisione di uno vale per tutti. Chi arriva dopo con la stessa trova il risultato, con un'altra un rifiuto.</summary>
    public Task<Documento<Evento>> Decidi(Chiamante chi, string eventoId, bool conferma, string? etag, CancellationToken annulla) =>
        Cambia(chi, eventoId, letto =>
        {
            var deciso = letto.Valore.Decidi(conferma, chi.Membro!.Id, orologio.GetUtcNow());
            if (letto.Valore.DaDecidere)
            {
                Versione.Richiedi(etag, letto.Etag);
            }

            return Task.FromResult(deciso);
        }, annulla);

    public async Task<Documento<Evento>> Riproponi(Chiamante chi, string eventoId, string etag, CancellationToken annulla)
    {
        var riproposto = await Cambia(chi, eventoId, async letto =>
        {
            Versione.Verifica(etag, letto.Etag);
            var nuovo = letto.Valore.Riproponi();
            return await collegati.OrigineAttiva(nuovo, annulla) ? nuovo : throw RegolaViolata.StatoNonCompatibile();
        }, annulla);
        return await collegati.Ricontrolla(riproposto, CancellationToken.None);
    }

    private Task<Documento<Evento>> Cambia(Chiamante chi, string id, Func<Documento<Evento>, Task<Evento>> cambia, CancellationToken annulla) =>
        deposito.Cambia(chi, id, cambia, annulla);

    private async Task Convalida(Evento evento, Evento? attuale, CancellationToken annulla)
    {
        var convalida = new Convalida();
        await etichette.Persone(convalida, evento.FamigliaId, "personeIds", evento.PersoneIds, attuale?.PersoneIds, annulla);
        await etichette.Aree(convalida, evento.FamigliaId, "areeIds", evento.AreeIds, attuale?.AreeIds, annulla);
        convalida.Concludi();
    }
}

internal static class CambiAgenda
{
    /// <summary>Legge, cambia e salva, ripartendo dalla lettura se qualcun altro ha scritto. Senza cambiamenti non scrive.</summary>
    public static Task<Documento<T>> Cambia<T>(
        this IDeposito deposito, Chiamante chi, string id, Func<Documento<T>, Task<T>> cambia, CancellationToken annulla) where T : VoceAgenda =>
        Ripetizioni.SuConflitto(async () =>
        {
            var letto = await deposito.Trova<T>(chi, id, annulla);
            var nuovo = await cambia(letto);
            return ReferenceEquals(nuovo, letto.Valore) ? letto : await deposito.Sostituisci(letto, nuovo, annulla);
        });

    /// <summary>F-ELI-01. Una proposta torna solo insieme al suo contenuto.</summary>
    public static async Task<Documento<T>> Ripristina<T>(
        this IDeposito deposito, Collegati collegati, Chiamante chi, string id, DateTimeOffset adesso, CancellationToken annulla) where T : VoceAgenda
    {
        var ripristinata = await deposito.Cambia<T>(chi, id, async letta =>
        {
            var voce = letta.Valore;
            return voce.EliminatoIl is not null && (voce.DaCancellare(adesso) || (voce.DaDecidere && !await collegati.OrigineAttiva(voce, annulla)))
                ? throw new RegolaViolata("non_trovato")
                : voce.Ripristina();
        }, annulla);
        return await collegati.Ricontrolla(ripristinata, CancellationToken.None);
    }
}
