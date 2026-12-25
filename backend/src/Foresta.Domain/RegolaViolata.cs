namespace Foresta.Domain;

/// <summary>Regola del dominio non rispettata. <see cref="Codice"/> coincide con `CodiceErrore` del contratto.</summary>
public sealed class RegolaViolata(string codice) : Exception(codice)
{
    public string Codice { get; } = codice;

    public static RegolaViolata StatoNonCompatibile() => new("stato_non_compatibile");

    /// <summary>F-CHA-05: ciò che un'azione della chat doveva cambiare, o aveva cambiato, non è più com'era.</summary>
    public static RegolaViolata AzioneSuperata() => new("azione_superata");
}
