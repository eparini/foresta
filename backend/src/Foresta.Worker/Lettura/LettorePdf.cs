using System.Globalization;
using Foresta.Application;
using Foresta.Domain;
using UglyToad.PdfPig;
using UglyToad.PdfPig.DocumentLayoutAnalysis.TextExtractor;
using UglyToad.PdfPig.Exceptions;

namespace Foresta.Worker.Lettura;

internal static class LettorePdf
{
    /// <summary>Sotto questa soglia una pagina con immagini è una scansione, anche se ha un numero di pagina o un timbro.</summary>
    private const int CaratteriUtili = 20;

    public static TestoLocale Leggi(byte[] dati, LimitiLettura limiti, CancellationToken annulla)
    {
        PdfDocument aperto;
        try
        {
            aperto = PdfDocument.Open(dati, new ParsingOptions { UseLenientParsing = true, SkipMissingFonts = true });
        }
        catch (PdfDocumentEncryptedException)
        {
            throw new FileNonLeggibile(ErroreElaborazione.FileProtetto);
        }

        using var pdf = aperto;
        if (pdf.NumberOfPages < 1)
        {
            throw new FileNonLeggibile(ErroreElaborazione.FileIlleggibile);
        }

        var pagine = new List<PaginaTesto>();
        var daRiconoscere = new List<int>();
        var caratteri = 0;
        var tagliato = false;
        for (var numero = 1; numero <= Math.Min(pdf.NumberOfPages, limiti.Pagine) && caratteri < limiti.Caratteri; numero++)
        {
            annulla.ThrowIfCancellationRequested();
            var (testo, scansione) = Pagina(pdf, numero);
            tagliato |= testo.Length > limiti.Caratteri - caratteri;
            testo = testo[..Math.Min(testo.Length, limiti.Caratteri - caratteri)];
            caratteri += testo.Length;
            pagine.Add(new PaginaTesto(numero, testo));
            if (scansione)
            {
                daRiconoscere.Add(numero);
            }
        }

        // Nemmeno una lettera in tutto il documento: il testo può essere disegnato, senza immagini.
        return new TestoLocale(
            pdf.NumberOfPages,
            pagine,
            pagine.All(p => Riscontri.CaratteriUtili(p.Testo) == 0) ? [.. pagine.Select(p => p.Numero)] : daRiconoscere,
            tagliato || pagine.Count < pdf.NumberOfPages);
    }

    private static (string Testo, bool Scansione) Pagina(PdfDocument pdf, int numero)
    {
        try
        {
            var pagina = pdf.GetPage(numero);
            var testo = ContentOrderTextExtractor.GetText(pagina);
            return Illeggibile(testo) ? ("", true) : (testo, Riscontri.CaratteriUtili(testo) < CaratteriUtili && pagina.NumberOfImages > 0);
        }
        catch (Exception e) when (e is not (OutOfMemoryException or OperationCanceledException))
        {
            // Una pagina rovinata non fa perdere le altre: ci prova l'OCR.
            return ("", true);
        }
    }

    /// <summary>Caratteri senza corrispondenza in Unicode: a schermo si leggono, copiati sono simboli a caso.</summary>
    private static bool Illeggibile(string testo) =>
        testo.Count(c => c == '\uFFFD' || CharUnicodeInfo.GetUnicodeCategory(c) == UnicodeCategory.PrivateUse || (char.IsControl(c) && !char.IsWhiteSpace(c)))
            > testo.Length / 5;
}
