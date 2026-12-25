using Foresta.Domain;

namespace Foresta.Application;

/// <summary>I telefoni da avvisare (SPEC 9, 10). Stanno nel documento dell'utente.</summary>
public sealed class ServizioDispositivi(IDeposito deposito, TimeProvider orologio)
{
    public const int MassimoFid = 255;

    /// <summary>[A] Oltre, si dimenticano quelli che non si aprono da più tempo.</summary>
    private const int MassimoDispositivi = 20;

    public async Task Registra(Chiamante chi, string sessioneId, string dispositivoId, string fid, CancellationToken annulla)
    {
        var convalida = new Convalida();
        var pulito = convalida.Testo("fid", fid, MassimoFid);
        convalida.Concludi();

        // Com'è salvato, al millisecondo: altrimenti due registrazioni nello stesso millisecondo si crederebbero tutte e due l'ultima.
        var nuovo = new Dispositivo(dispositivoId, pulito, sessioneId, DateTimeOffset.FromUnixTimeMilliseconds(orologio.GetUtcNow().ToUnixTimeMilliseconds()));
        await Cambia(chi.Utente.Id, attuali =>
            [.. attuali.Where(d => d.Id != dispositivoId && d.Fid != pulito).OrderByDescending(d => d.AggiornatoIl).Take(MassimoDispositivi - 1), nuovo], annulla);

        // Un telefono è di un solo account. Se due si registrano insieme, chi cerca dopo vede tutti e due e toglie il
        // meno recente, che può essere anche il suo: l'istante si legge prima di scrivere.
        foreach (var altro in await deposito.UtentiConFid(pulito, annulla))
        {
            if (altro.Valore.Id != chi.Utente.Id)
            {
                await Togli(altro.Valore.Id, d => d.Fid == pulito && PrimaDi(d.AggiornatoIl, altro.Valore.Id), annulla);
                if (altro.Valore.Dispositivi.Any(d => d.Fid == pulito && !PrimaDi(d.AggiornatoIl, altro.Valore.Id)))
                {
                    await Togli(chi.Utente.Id, d => d == nuovo, annulla);
                }
            }
        }

        bool PrimaDi(DateTimeOffset quando, string utenteId) =>
            quando < nuovo.AggiornatoIl || (quando == nuovo.AggiornatoIl && string.CompareOrdinal(utenteId, chi.Utente.Id) < 0);
    }

    public Task Elimina(Chiamante chi, string dispositivoId, CancellationToken annulla) => Togli(chi.Utente.Id, d => d.Id == dispositivoId, annulla);

    internal Task Togli(string utenteId, Func<Dispositivo, bool> quali, CancellationToken annulla) =>
        Cambia(utenteId, attuali => attuali.Any(quali) ? [.. attuali.Where(d => !quali(d))] : attuali, annulla);

    private Task<bool> Cambia(string utenteId, Func<IReadOnlyList<Dispositivo>, IReadOnlyList<Dispositivo>> cambia, CancellationToken annulla) => Ripetizioni.SuConflitto(async () =>
    {
        if (await deposito.Leggi<Utente>(utenteId, utenteId, annulla) is { } letto && cambia(letto.Valore.Dispositivi) is var nuovi && !ReferenceEquals(nuovi, letto.Valore.Dispositivi))
        {
            await deposito.Scrivi(utenteId, [new Scrittura.Sostituisci(letto.Valore with { Dispositivi = nuovi }, letto.Etag)], annulla);
            return true;
        }

        return false;
    });
}
