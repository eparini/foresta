using System.Net.Mail;

namespace Foresta.Application;

/// <summary>Richiesta non valida, con i messaggi per campo.</summary>
public sealed class DatiNonValidi(IReadOnlyDictionary<string, string[]> errori) : Exception("dati_non_validi")
{
    public DatiNonValidi(string campo, string messaggio)
        : this(new Dictionary<string, string[]> { [campo] = [messaggio] })
    {
    }

    public IReadOnlyDictionary<string, string[]> Errori { get; } = errori;
}

/// <summary>Raccoglie gli errori di tutti i campi prima di rifiutare la richiesta.</summary>
public sealed class Convalida
{
    private readonly Dictionary<string, string[]> errori = [];

    public string Nome(string campo, string valore) => Testo(campo, valore, 60);

    public string? NomeFacoltativo(string campo, string? valore) => valore is null ? null : Nome(campo, valore);

    public IReadOnlyList<string>? Soprannomi(string campo, IReadOnlyList<string>? valori)
    {
        if (valori is null)
        {
            return null;
        }

        Richiedi(campo, valori.Count <= 10, "Al massimo 10");
        return [.. valori.Select(v => Testo(campo, v ?? "", 40)).Distinct(StringComparer.OrdinalIgnoreCase)];
    }

    public string Email(string campo, string valore)
    {
        var email = Domain.Invito.NormalizzaEmail(valore);
        Richiedi(campo, email.Length <= 254 && MailAddress.TryCreate(email, out var letta) && letta.Address == email, "Email non valida");
        return email;
    }

    public void Richiedi(string campo, bool condizione, string messaggio)
    {
        if (!condizione)
        {
            errori[campo] = [messaggio];
        }
    }

    public void Concludi()
    {
        if (errori.Count > 0)
        {
            throw new DatiNonValidi(errori);
        }
    }

    public string Testo(string campo, string valore, int massimo, int minimo = 1)
    {
        var pulito = Riscontri.Composto(valore.Trim());
        Richiedi(campo, pulito.Length >= minimo && pulito.Length <= massimo, $"Da {minimo} a {massimo} caratteri");
        return pulito;
    }
}
