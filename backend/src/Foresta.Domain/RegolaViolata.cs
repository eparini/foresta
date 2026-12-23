namespace Foresta.Domain;

/// <summary>Regola del dominio non rispettata. <see cref="Codice"/> coincide con `CodiceErrore` del contratto.</summary>
public sealed class RegolaViolata(string codice) : Exception(codice)
{
    public string Codice { get; } = codice;

    public static RegolaViolata StatoNonCompatibile() => new("stato_non_compatibile");
}
