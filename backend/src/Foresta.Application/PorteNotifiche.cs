using Foresta.Domain;

namespace Foresta.Application;

/// <summary>Tutto ciò che passa da Google: nessun titolo, nome o importo (SPEC 10).</summary>
/// <param name="Durata">Dopo quanto non serve più consegnarlo. Nulla per il massimo del servizio.</param>
public sealed record MessaggioNotifica(TipoNotifica Tipo, string NotificaId, string MembroId, TimeSpan? Durata = null);

public enum EsitoInvio
{
    Inviato,

    /// <summary>L'app è stata tolta da quel telefono, o la registrazione è scaduta: va dimenticato.</summary>
    NonRegistrato,

    /// <summary>Il servizio non accetta il messaggio per quel telefono: ripeterlo darebbe lo stesso esito.</summary>
    Rifiutato,
}

/// <summary>Il servizio che consegna i messaggi ai telefoni.</summary>
public interface IInvioNotifiche
{
    /// <summary>Falso se non è configurato: le notifiche si concludono senza partire, così non si accumulano.</summary>
    bool Attivo { get; }

    /// <exception cref="ServizioNonDisponibile" />
    Task<EsitoInvio> Invia(string fid, MessaggioNotifica messaggio, CancellationToken annulla);
}

/// <summary>In tutti i nuclei, solo per il job.</summary>
public interface IRicercaNotifiche
{
    /// <summary>Non concluse, che in `adesso` andrebbero riaccodate.</summary>
    Task<IReadOnlyList<LavoroNotifica>> DaRiaccodare(DateTimeOffset adesso, CancellationToken annulla);

    /// <summary>Contenuti con un <see cref="AvvisoContenuto"/> nato entro `istante`.</summary>
    Task<IReadOnlyList<RiferimentoContenuto>> DaAnnunciare(DateTimeOffset istante, CancellationToken annulla);
}
