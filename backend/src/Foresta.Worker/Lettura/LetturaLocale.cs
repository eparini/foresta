using System.Text;
using Foresta.Application;
using Foresta.Domain;

namespace Foresta.Worker.Lettura;

/// <summary>
/// SPEC 8.2, senza servizi esterni. Gira nel processo figlio di <see cref="LetturaIsolata"/>: qui dentro
/// un file ostile può ancora esaurire tempo, memoria o stack.
/// </summary>
public sealed class LetturaLocale(LimitiLettura limiti) : ILetturaLocale
{
    static LetturaLocale() => Encoding.RegisterProvider(CodePagesEncodingProvider.Instance);

    public async Task<TestoLocale> Leggi(string mime, Stream file, CancellationToken annulla)
    {
        using var memoria = new MemoryStream();
        await file.CopyToAsync(memoria, annulla);
        var dati = memoria.ToArray();
        try
        {
            return mime switch
            {
                FormatoFile.Pdf => LettorePdf.Leggi(dati, limiti, annulla),
                FormatoFile.Docx => LettoreOffice.Documento(dati, limiti),
                FormatoFile.Xlsx => LettoreOffice.Fogli(dati, limiti, annulla),
                FormatoFile.Testo => Semplice(TestoSemplice(dati)),
                _ => throw new FileNonLeggibile(ErroreElaborazione.FileIlleggibile),
            };
        }
        catch (Exception e) when (e is not (FileNonLeggibile or OperationCanceledException))
        {
            // Ogni libreria ha le sue eccezioni per un file rovinato; il file è già in memoria, quindi la colpa è sua.
            throw new FileNonLeggibile(ErroreElaborazione.FileIlleggibile);
        }
    }

    private TestoLocale Semplice(string testo) =>
        new(null, [new PaginaTesto(1, testo[..Math.Min(testo.Length, limiti.Caratteri)])], [], testo.Length > limiti.Caratteri);

    /// <summary>Unicode se lo è, altrimenti la codifica dei vecchi programmi Windows.</summary>
    private static string TestoSemplice(byte[] dati)
    {
        var testo = dati switch
        {
            [0xFF, 0xFE, ..] => Encoding.Unicode.GetString(dati, 2, dati.Length - 2),
            [0xFE, 0xFF, ..] => Encoding.BigEndianUnicode.GetString(dati, 2, dati.Length - 2),
            _ => Utf8(dati) ?? Encoding.GetEncoding(1252).GetString(dati),
        };
        return testo.Contains('\0') ? throw new FileNonLeggibile(ErroreElaborazione.FileIlleggibile) : testo;

        static string? Utf8(byte[] dati)
        {
            try
            {
                return new UTF8Encoding(false, throwOnInvalidBytes: true).GetString(dati).TrimStart('\uFEFF');
            }
            catch (DecoderFallbackException)
            {
                return null;
            }
        }
    }
}
