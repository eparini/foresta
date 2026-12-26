using Foresta.Domain;

namespace Foresta.Application;

/// <summary>F-CAL-05…09. Li crea il job, una volta al giorno per nucleo; li invia <see cref="Consegna"/>.</summary>
public sealed class Promemoria(IDeposito deposito, IRicercaAgenda ricerca, ICodaNotifiche coda, TimeProvider orologio)
{
    /// <summary>[A] F-CAL-08. A Roma. Se il job salta quest'ora, la recupera in giornata.</summary>
    private static readonly TimeOnly Orario = new(8, 0);

    private static readonly int[] AnticipiEventi = [0, 1];
    private static readonly int[] AnticipiPagamenti = [0, 1, 5];

    public async Task<(int Creati, IReadOnlyList<(string Id, string Errore)> Falliti)> Prepara(CancellationToken annulla)
    {
        var (creati, falliti, adesso) = (0, new List<(string, string)>(), orologio.GetUtcNow());
        var oggi = Roma.Giorno(adesso);
        var partenza = Roma.Alle(oggi, Orario);
        if (adesso < partenza)
        {
            return (0, []);
        }

        foreach (var nucleo in (await deposito.MembriConAccount(annulla)).GroupBy(m => m.FamigliaId, m => m.Id))
        {
            try
            {
                creati += await Prepara(nucleo.Key, [.. nucleo.Order(StringComparer.Ordinal)], oggi, partenza, annulla);
            }
            catch (Exception e) when (!annulla.IsCancellationRequested)
            {
                falliti.Add((nucleo.Key, e.GetType().Name));
            }
        }

        return (creati, falliti);
    }

    private async Task<int> Prepara(string famigliaId, IReadOnlyList<string> membri, DateOnly oggi, DateTimeOffset partenza, CancellationToken annulla)
    {
        var giornoId = PromemoriaDelGiorno.IdDi(oggi);
        if (await deposito.Leggi<PromemoriaDelGiorno>(famigliaId, giornoId, annulla) is not null)
        {
            return 0;
        }

        var creati = 0;
        foreach (var voce in await Dovuti(famigliaId, oggi, partenza, annulla))
        {
            var adesso = orologio.GetUtcNow();
            var id = Notifica.IdPromemoria(famigliaId, voce);
            if (await Crea(new Notifica
            {
                Id = id,
                FamigliaId = famigliaId,
                Genere = TipoNotifica.Promemoria,
                CreataIl = adesso,
                Voce = voce,
                Destinatari = membri,
                RiaccodaDal = Consegna.RiaccodaDal(adesso, TimeSpan.Zero),
            }))
            {
                await coda.Accoda(new LavoroNotifica(famigliaId, id), TimeSpan.Zero, annulla);
                creati++;
            }
        }

        // Per ultimo: se ci si ferma prima, l'esecuzione successiva crea quelli che mancano.
        await Crea(new PromemoriaDelGiorno { Id = giornoId, FamigliaId = famigliaId });
        return creati;

        async Task<bool> Crea(IDocumento documento)
        {
            try
            {
                await deposito.Scrivi(famigliaId, [new Scrittura.Crea(documento)], annulla);
                return true;
            }
            catch (ConflittoScrittura)
            {
                // C'è già. Se il suo messaggio si è perso, ci pensa Annunci.Recupera.
                return false;
            }
        }
    }

    /// <summary>Mai proposte, eliminati o pagati, né ciò che è nato quando l'ora era già passata.</summary>
    private async Task<IReadOnlyList<VoceNotificata>> Dovuti(string famigliaId, DateOnly oggi, DateTimeOffset partenza, CancellationToken annulla)
    {
        var eventi = ricerca.EventiTra(famigliaId, oggi, oggi.AddDays(AnticipiEventi.Max()), null, null, annulla);
        var pagamenti = ricerca.ScadenzeTra(famigliaId, oggi, oggi.AddDays(AnticipiPagamenti.Max()), null, null, annulla);
        return
        [
            .. (await eventi).Where(InTempo).SelectMany(e => AnticipiEventi
                .Select(a => new VoceNotificata(TipoVoce.Evento, e.Id, oggi.AddDays(a), a)).Where(v => ServizioNotifiche.Vale(e, v.Giorno))),
            .. (await pagamenti).Where(InTempo).SelectMany(p => AnticipiPagamenti
                .Select(a => new VoceNotificata(TipoVoce.Pagamento, p.Id, oggi.AddDays(a), a)).Where(v => ServizioNotifiche.Vale(p, v.Giorno))),
        ];

        // Una voce spostata a oggi dopo le otto conta lo stesso, se il job è in ritardo: l'avviso è ancora utile.
        bool InTempo(VoceAgenda voce) => (voce.DecisoIl ?? voce.CreatoIl) <= partenza;
    }
}
