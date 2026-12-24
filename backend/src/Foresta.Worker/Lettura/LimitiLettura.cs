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

    /// <summary>Memoria di tutto il processo che legge, compresa quella delle librerie native: oltre, si ferma da solo.</summary>
    public long ByteProcesso { get; init; } = 768 * 1024 * 1024;

    /// <summary>Lato più lungo dell'anteprima, in pixel.</summary>
    public int LatoAnteprima { get; init; } = 1280;

    /// <summary>Qualità JPEG dell'anteprima, da 0 a 100.</summary>
    public int QualitaAnteprima { get; init; } = 80;

    /// <summary>Lato più lungo di un'immagine convertita per l'OCR: un A4 a più di 300 punti per pollice.</summary>
    public int LatoConversione { get; init; } = 4096;

    /// <summary>Qualità JPEG di un'immagine convertita per l'OCR.</summary>
    public int QualitaConversione { get; init; } = 92;

    /// <summary>Pixel dichiarati da un'immagine: basta per i telefoni da 200 megapixel. Oltre, niente anteprima.</summary>
    public long PixelImmagine { get; init; } = 210_000_000;

    /// <summary>Pixel da tenere in memoria, a 4 byte l'uno, dopo la riduzione che il formato permette mentre si decodifica.</summary>
    public long PixelDecodificati { get; init; } = 50_000_000;
}
