using System.Security.Cryptography;
using System.Text.Json;
using Foresta.Domain;

namespace Foresta.Application;

/// <summary>Chiave `Idempotency-Key` con l'impronta del corpo che accompagna.</summary>
public sealed record ChiaveRichiesta(string Chiave, string HashCorpo)
{
    public static ChiaveRichiesta Di<T>(string chiave, T corpo) =>
        new(chiave, Convert.ToHexStringLower(SHA256.HashData(JsonSerializer.SerializeToUtf8Bytes(corpo))));
}

public static class Ripetizioni
{
    private const int Massimo = 5;

    /// <summary>
    /// Fissa l'identificativo della risorsa prima di crearla. Se la richiesta si ripete, anche dopo
    /// un'interruzione a metà, l'identificativo è lo stesso e la creazione riprende da dove era.
    /// </summary>
    public static async Task<string> Riserva(
        this IDeposito deposito, string utenteId, ChiaveRichiesta richiesta, string operazione, DateTimeOffset adesso, CancellationToken annulla)
    {
        var nuova = new RichiestaEseguita
        {
            Id = richiesta.Chiave,
            UtenteId = utenteId,
            Operazione = operazione,
            HashCorpo = richiesta.HashCorpo,
            RisorsaId = Identificativo.Nuovo(adesso),
        };

        return await SuConflitto(async () =>
        {
            if (await deposito.Leggi<RichiestaEseguita>(utenteId, richiesta.Chiave, annulla) is { Valore: var esistente })
            {
                esistente.VerificaStessaRichiesta(operazione, richiesta.HashCorpo);
                return esistente.RisorsaId;
            }

            await deposito.Scrivi(utenteId, [new Scrittura.Crea(nuova)], annulla);
            return nuova.RisorsaId;
        });
    }

    /// <summary>Vero se <see cref="SegnaNata"/> è già riuscita: se la risorsa non c'è, qualcuno l'ha eliminata.</summary>
    public static async Task<bool> RisorsaNata(this IDeposito deposito, string utenteId, ChiaveRichiesta richiesta, CancellationToken annulla) =>
        await deposito.Leggi<RichiestaEseguita>(utenteId, richiesta.Chiave, annulla) is { Valore.Nata: true };

    /// <summary>Il segno scade con la chiave.</summary>
    public static Task SegnaNata(this IDeposito deposito, string utenteId, ChiaveRichiesta richiesta, CancellationToken annulla) => SuConflitto(async () =>
    {
        if (await deposito.Leggi<RichiestaEseguita>(utenteId, richiesta.Chiave, annulla) is { Valore.Nata: false } letta)
        {
            await deposito.Scrivi(utenteId, [new Scrittura.Sostituisci(letta.Valore with { Nata = true }, letta.Etag)], annulla);
        }

        return true;
    });

    /// <summary>Rilegge e riprova quando un'altra scrittura è arrivata prima. L'azione deve ripartire dalle letture.</summary>
    public static async Task<T> SuConflitto<T>(Func<Task<T>> azione, int massimo = Massimo)
    {
        for (var tentativo = 1; ; tentativo++)
        {
            try
            {
                return await azione();
            }
            catch (ConflittoScrittura) when (tentativo < massimo)
            {
                await Task.Delay(Random.Shared.Next(10, 40 * tentativo));
            }
        }
    }
}
