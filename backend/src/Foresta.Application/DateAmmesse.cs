namespace Foresta.Application;

/// <summary>
/// Anni accettati per qualsiasi data inviata dall'app, letta in un documento o proposta dal modello.
/// Tiene lontani i calcoli dai limiti di `DateOnly`, dove aggiungere un giorno è un errore.
/// </summary>
public static class DateAmmesse
{
    public const int PrimoAnno = 1900;
    public const int UltimoAnno = 2200;

    public static bool Contiene(int anno) => anno is >= PrimoAnno and <= UltimoAnno;

    public static bool Contiene(DateTimeOffset istante) => Contiene(istante.UtcDateTime.Year);
}
