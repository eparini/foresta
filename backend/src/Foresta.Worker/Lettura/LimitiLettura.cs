namespace Foresta.Worker.Lettura;

/// <summary>
/// Limiti contro file ostili o enormi, tutti [A]. Un file può espandersi a dismisura, contenere
/// milioni di pagine o far girare il lettore all'infinito.
/// </summary>
public sealed record LimitiLettura
{
    /// <summary>Pagine o fogli letti; oltre, il testo è incompleto.</summary>
    public int Pagine { get; init; } = 500;

    /// <summary>Caratteri in tutto; oltre, il testo è incompleto.</summary>
    public int Caratteri { get; init; } = 2_000_000;

    /// <summary>Byte di un DOCX o XLSX una volta espanso: oltre, si rifiuta.</summary>
    public long ByteEspansi { get; init; } = 200 * 1024 * 1024;

    /// <summary>File dentro un DOCX o XLSX: oltre, si rifiuta.</summary>
    public int VociArchivio { get; init; } = 5_000;

    public TimeSpan Tempo { get; init; } = TimeSpan.FromSeconds(60);

    /// <summary>Memoria gestita del processo che legge.</summary>
    public long ByteMemoria { get; init; } = 512 * 1024 * 1024;
}
