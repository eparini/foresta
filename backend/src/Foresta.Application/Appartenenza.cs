using Foresta.Domain;

namespace Foresta.Application;

/// <summary>
/// L'utente punta al suo membro, ma vale solo se anche il membro punta all'utente. Rimuovere un
/// membro basta quindi a togliergli l'accesso, senza toccare il documento dell'utente.
/// </summary>
internal static class Appartenenza
{
    public static async Task<Membro?> MembroAttivo(this IDeposito deposito, Utente utente, CancellationToken annulla)
    {
        if (utente is not { FamigliaId: { } famigliaId, MembroId: { } membroId })
        {
            return null;
        }

        var membro = (await deposito.Leggi<Membro>(famigliaId, membroId, annulla))?.Valore;
        return membro is { RimossoIl: null } && membro.UtenteId == utente.Id ? membro : null;
    }

    /// <summary>Il posto offerto dall'invito è ancora libero.</summary>
    public static bool PuoEntrare(this Invito invito, Membro? destinazione) =>
        destinazione is null ? invito.MembroId is null : destinazione is { RimossoIl: null, UtenteId: null };

    /// <summary>Invito che si può ancora accettare. Uno accettato ma non ancora segnato come tale non lo è più.</summary>
    public static bool Aperto(this Invito invito, IEnumerable<Membro> membri, DateTimeOffset adesso) =>
        invito.Valido(adesso) && invito.PuoEntrare(membri.SingleOrDefault(m => m.Id == invito.MembroDestinazione));
}
