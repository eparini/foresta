using Foresta.Domain;

namespace Foresta.Application;

/// <param name="Autore">Nome di chi ha aggiunto i contenuti, anche se nel frattempo è stato rimosso.</param>
/// <param name="Quanti">Per i nuovi contenuti, quelli che si possono ancora aprire. Per un promemoria, uno finché vale.</param>
/// <param name="ContenutoId">Se è uno solo.</param>
public sealed record DettagliNotifica(Notifica Notifica, string? Autore, int Quanti, string? ContenutoId, VoceCalendario? Voce);

/// <summary>Ciò che l'app legge quando le arriva una notifica (SPEC 10).</summary>
public sealed class ServizioNotifiche(IDeposito deposito, IRicercaContenuti contenuti, TimeProvider orologio)
{
    public async Task<DettagliNotifica> Leggi(Chiamante chi, string notificaId, CancellationToken annulla)
    {
        var notifica = await Trova(chi, notificaId, annulla) ?? throw new RegolaViolata("non_trovato");
        if (notifica.Voce is { } voce)
        {
            var attuale = await Attuale(deposito, chi.FamigliaId, voce, Roma.Giorno(orologio.GetUtcNow()), annulla);
            return new DettagliNotifica(notifica, null, attuale is null ? 0 : 1, null, attuale);
        }

        var autore = await deposito.Leggi<Membro>(chi.FamigliaId, notifica.AutoreId!, annulla);
        var rimasti = await contenuti.Consultabili(chi.FamigliaId, notifica.ContenutiIds, annulla);
        return new DettagliNotifica(notifica, autore?.Valore.Nome, rimasti.Count, rimasti.Count == 1 ? rimasti[0] : null, null);
    }

    /// <summary>Per l'elenco `GET /contenuti?notificaId=`. Vuoto se la notifica non c'è o non era per chi chiama.</summary>
    public async Task<IReadOnlyCollection<string>> Contenuti(Chiamante chi, string notificaId, CancellationToken annulla) =>
        (await Trova(chi, notificaId, annulla))?.ContenutiIds ?? [];

    private async Task<Notifica?> Trova(Chiamante chi, string notificaId, CancellationToken annulla) =>
        await deposito.Leggi<Notifica>(chi.FamigliaId, notificaId, annulla) is { Valore: { Destinatari: { } destinatari } notifica }
        && destinatari.Contains(chi.Membro!.Id) && orologio.GetUtcNow() < notifica.CreataIl + Notifica.Permanenza ? notifica : null;

    /// <summary>Nulla se nel frattempo è stata eliminata, pagata o spostata: quel promemoria non vale più.</summary>
    internal static async Task<VoceCalendario?> Attuale(IDeposito deposito, string famigliaId, VoceNotificata voce, DateOnly oggi, CancellationToken annulla) => voce.Tipo switch
    {
        TipoVoce.Evento => await deposito.Leggi<Evento>(famigliaId, voce.Id, annulla) is { Valore: var e } && Vale(e, voce.Giorno) ? ServizioAgenda.VoceDi(e, voce.Giorno) : null,
        _ => await deposito.Leggi<Pagamento>(famigliaId, voce.Id, annulla) is { Valore: var p } && Vale(p, voce.Giorno) ? ServizioAgenda.VoceDi(p, oggi) : null,
    };

    /// <summary>Confermato, e comincia quel giorno.</summary>
    internal static bool Vale(Evento evento, DateOnly giorno) => evento is { EliminatoIl: null, Confermata: true } && evento.Occorrenze(giorno, giorno).Contains(giorno);

    /// <summary>Da pagare, e scade quel giorno.</summary>
    internal static bool Vale(Pagamento pagamento, DateOnly giorno) =>
        pagamento is { EliminatoIl: null, Stato: StatoPagamento.DaPagare } && pagamento.Scadenza == giorno;
}
