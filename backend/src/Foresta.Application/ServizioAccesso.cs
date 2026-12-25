using System.Buffers.Text;
using System.Security.Cryptography;
using Foresta.Domain;

namespace Foresta.Application;

public sealed record SessioneAperta(string UtenteId, string SessioneId, string RefreshToken, DateTimeOffset RefreshScadeIl);

/// <summary>Chi fa la richiesta, riletto dal database ogni volta (F-NUC-08).</summary>
public sealed record Chiamante(Utente Utente, Membro? Membro)
{
    /// <summary>Nucleo di chi chiama. Chi non ne ha uno riceve `non_trovato`.</summary>
    public string FamigliaId => Membro?.FamigliaId ?? throw new RegolaViolata("non_trovato");

    public bool Amministratore => Membro?.Ruolo == Ruolo.Amministratore;

    /// <summary>F-NUC-04.</summary>
    public string RichiediAmministratore() =>
        Amministratore ? FamigliaId : throw new RegolaViolata("solo_amministratore");
}

/// <summary>F-NUC-01, F-NUC-08 e SPEC 11.</summary>
public sealed class ServizioAccesso(IDeposito deposito, IVerificaGoogle google, ServizioDispositivi dispositivi, Impostazioni impostazioni, TimeProvider orologio)
{
    public async Task<SessioneAperta> Accedi(string idToken, CancellationToken annulla)
    {
        var identita = await google.Verifica(idToken, annulla);
        var utente = await RegistraUtente(identita, annulla);

        var adesso = orologio.GetUtcNow();
        var segreto = RandomNumberGenerator.GetBytes(32);
        var sessione = new Sessione
        {
            Id = Identificativo.Nuovo(adesso),
            UtenteId = utente.Id,
            HashToken = Hash(segreto),
            ScadeIl = adesso + Sessione.Durata,
            Ttl = (int)Sessione.Durata.TotalSeconds,
        };
        await deposito.Scrivi(utente.Id, [new Scrittura.Crea(sessione)], annulla);
        return Apri(sessione, segreto);
    }

    public Task<SessioneAperta> Rinnova(string refreshToken, CancellationToken annulla)
    {
        if (!Scomponi(refreshToken, out var utenteId, out var sessioneId, out var segreto))
        {
            throw NonValida();
        }

        // Il token successivo si ricava da quello usato: due rinnovi dello stesso token danno lo
        // stesso risultato, quindi una risposta persa o due richieste insieme non chiudono la sessione.
        var hash = Hash(segreto);
        var successivo = HMACSHA256.HashData(impostazioni.ChiaveRefresh, segreto);

        return Ripetizioni.SuConflitto(async () =>
        {
            var adesso = orologio.GetUtcNow();
            var letta = await deposito.Leggi<Sessione>(utenteId, sessioneId, annulla);
            if (letta is null || !letta.Valore.Valida(adesso))
            {
                throw letta?.Valore.ChiusaPer(hash) == true && adesso < letta.Valore.ScadeIl ? Eliminata() : NonValida();
            }

            var sessione = letta.Valore;
            if ((sessione.HashToken == hash || sessione.RinnovoRipetuto(hash, adesso))
                && await deposito.Leggi<Utente>(utenteId, utenteId, annulla) is { Valore: var utente }
                && await deposito.MembroAttivo(utente, annulla) is null
                && await ChiusaDaEliminazione(utente, sessioneId, annulla))
            {
                throw Eliminata();
            }

            if (sessione.HashToken == hash)
            {
                sessione = sessione.Ruota(Hash(successivo), adesso);
                await deposito.Scrivi(utenteId, [new Scrittura.Sostituisci(sessione, letta.Etag)], annulla);
            }
            else if (!sessione.RinnovoRipetuto(hash, adesso))
            {
                await deposito.Elimina<Sessione>(utenteId, sessioneId, annulla);
                throw NonValida();
            }

            return Apri(sessione, successivo);
        });
    }

    /// <summary>Senza sessione il telefono non riceve più nulla; toglierlo è pulizia, e si può ripetere.</summary>
    public async Task Esci(string utenteId, string sessioneId, CancellationToken annulla)
    {
        if (await deposito.Leggi<Sessione>(utenteId, sessioneId, annulla) is { Valore.FamigliaEliminata: true })
        {
            throw Eliminata();
        }

        await deposito.Elimina<Sessione>(utenteId, sessioneId, annulla);
        await dispositivi.Togli(utenteId, d => d.SessioneId == sessioneId, annulla);
    }

    public async Task<Chiamante> Riconosci(string utenteId, string sessioneId, CancellationToken annulla)
    {
        var sessione = deposito.Leggi<Sessione>(utenteId, sessioneId, annulla);
        var utente = deposito.Leggi<Utente>(utenteId, utenteId, annulla);
        await Task.WhenAll(sessione, utente);
        var (letta, adesso) = ((await sessione)?.Valore, orologio.GetUtcNow());
        if (letta?.Valida(adesso) != true || await utente is not { Valore: var trovato })
        {
            throw letta is { FamigliaEliminata: true } && adesso < letta.ScadeIl ? Eliminata() : NonValida();
        }

        var membro = await deposito.MembroAttivo(trovato, annulla);
        return membro is null && await ChiusaDaEliminazione(trovato, sessioneId, annulla) ? throw Eliminata() : new Chiamante(trovato, membro);
    }

    /// <summary>F-ESP-02: il nucleo non c'è già più, ma le sessioni non sono ancora state segnate.</summary>
    private async Task<bool> ChiusaDaEliminazione(Utente utente, string sessioneId, CancellationToken annulla) =>
        utente.FamigliaId is { } famigliaId
        && await deposito.Leggi<EliminazioneNucleo>(famigliaId, famigliaId, annulla) is { Valore: var eliminazione }
        && eliminazione.Chiude(utente.Id, sessioneId);

    private Task<Utente> RegistraUtente(IdentitaGoogle identita, CancellationToken annulla)
    {
        var id = Identificativo.DaChiave(identita.GoogleId);
        var email = Invito.NormalizzaEmail(identita.Email);
        return Ripetizioni.SuConflitto(async () =>
        {
            var letto = await deposito.Leggi<Utente>(id, id, annulla);
            if (letto?.Valore.Email == email)
            {
                return letto.Valore;
            }

            var utente = letto is null
                ? new Utente { Id = id, GoogleId = identita.GoogleId, Email = email }
                : letto.Valore with { Email = email };
            await deposito.Scrivi(id, [letto is null ? new Scrittura.Crea(utente) : new Scrittura.Sostituisci(utente, letto.Etag)], annulla);
            return utente;
        });
    }

    private static SessioneAperta Apri(Sessione sessione, byte[] segreto) => new(
        sessione.UtenteId, sessione.Id, $"{sessione.UtenteId}.{sessione.Id}.{Base64Url.EncodeToString(segreto)}", sessione.ScadeIl);

    private static bool Scomponi(string token, out string utenteId, out string sessioneId, out byte[] segreto)
    {
        var parti = token.Split('.');
        (utenteId, sessioneId, segreto) = ("", "", []);
        if (parti.Length != 3 || !Identificativo.Valido(parti[0]) || !Identificativo.Valido(parti[1])
            || parti[2].Length != 43 || !Base64Url.IsValid(parti[2]))
        {
            return false;
        }

        (utenteId, sessioneId, segreto) = (parti[0], parti[1], Base64Url.DecodeFromChars(parti[2]));
        return true;
    }

    private static string Hash(byte[] segreto) => Convert.ToHexStringLower(SHA256.HashData(segreto));

    private static RegolaViolata NonValida() => new("sessione_non_valida");

    private static RegolaViolata Eliminata() => new("famiglia_eliminata");
}
