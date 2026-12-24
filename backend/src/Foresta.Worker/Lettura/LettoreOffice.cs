using System.Globalization;
using System.IO.Compression;
using System.Text;
using DocumentFormat.OpenXml;
using DocumentFormat.OpenXml.Packaging;
using DocumentFormat.OpenXml.Spreadsheet;
using Foresta.Application;
using Foresta.Domain;
using W = DocumentFormat.OpenXml.Wordprocessing;

namespace Foresta.Worker.Lettura;

/// <summary>DOCX e XLSX con Open XML SDK, che non apre collegamenti esterni né esegue macro.</summary>
internal static class LettoreOffice
{
    private static readonly byte[] FirmaOle = [0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1];
    private static readonly CultureInfo Italiano = CultureInfo.GetCultureInfo("it-IT");

    public static TestoLocale Documento(byte[] dati, LimitiLettura limiti)
    {
        Controlla(dati, limiti);
        using var word = WordprocessingDocument.Open(new MemoryStream(dati), false, Opzioni(limiti));
        var parte = word.MainDocumentPart ?? throw new InvalidDataException();
        var testo = new StringBuilder();

        // Il fornitore sta spesso solo nell'intestazione.
        foreach (var radice in parte.HeaderParts.Select(h => (OpenXmlElement?)h.Header).Append(parte.Document?.Body).Concat(parte.FooterParts.Select(f => f.Footer)))
        {
            foreach (var elemento in radice?.Descendants() ?? [])
            {
                var riga = elemento switch
                {
                    W.TableRow r when !r.Ancestors<W.TableRow>().Any() => string.Join('\t', r.Elements<W.TableCell>().Select(c => string.Join(' ', c.Descendants<W.Paragraph>().Select(Riga)))),
                    W.Paragraph p when !p.Ancestors<W.TableRow>().Any() => Riga(p),
                    _ => null,
                };
                if (riga is not null)
                {
                    testo.Append(riga).Append('\n');
                }

                if (testo.Length >= limiti.Caratteri)
                {
                    return Una(testo.ToString(0, limiti.Caratteri), incompleto: true);
                }
            }
        }

        return Una(testo.ToString());

        static TestoLocale Una(string testo, bool incompleto = false) => new(null, [new PaginaTesto(1, testo)], [], incompleto);

        static string Riga(W.Paragraph paragrafo) => string.Concat(paragrafo.Descendants().Select(e => e switch
        {
            W.Text t => t.Text,
            W.TabChar => "\t",
            W.Break or W.CarriageReturn => "\n",
            _ => "",
        }));
    }

    /// <summary>Una pagina per foglio, con il suo nome. Ogni valore porta l'intestazione della sua colonna.</summary>
    public static TestoLocale Fogli(byte[] dati, LimitiLettura limiti, CancellationToken annulla)
    {
        Controlla(dati, limiti);
        using var excel = SpreadsheetDocument.Open(new MemoryStream(dati), false, Opzioni(limiti));
        var libro = excel.WorkbookPart ?? throw new InvalidDataException();
        var comuni = libro.SharedStringTablePart?.SharedStringTable?.Elements<SharedStringItem>().Select(s => s.InnerText).ToList() ?? [];
        var formati = FormatiData(libro);
        var pagine = new List<PaginaTesto>();
        var caratteri = 0;
        var fogli = libro.Workbook?.Descendants<Sheet>().ToList() ?? [];

        // Excel per Mac contava i giorni dal 1904, e i file di allora girano ancora.
        var primoGiorno = libro.Workbook?.WorkbookProperties?.Date1904?.Value == true ? 1462 : 0;
        var incompleto = fogli.Count > limiti.Pagine;
        foreach (var foglio in fogli.Take(limiti.Pagine))
        {
            // I fogli che contengono solo un grafico non hanno celle.
            if (foglio.Id?.Value is not { } id || libro.GetPartById(id) is not WorksheetPart parte)
            {
                continue;
            }

            var testo = new StringBuilder();
            string[]? intestazioni = null;
            using var lettore = OpenXmlReader.Create(parte);
            while (caratteri + testo.Length < limiti.Caratteri && lettore.Read())
            {
                annulla.ThrowIfCancellationRequested();
                if (lettore.ElementType != typeof(Row) || !lettore.IsStartElement)
                {
                    continue;
                }

                var celle = ((Row)lettore.LoadCurrentElement()!).Elements<Cell>()
                    .Select((c, i) => (Colonna: Colonna(c.CellReference?.Value) ?? i, Valore: Valore(c, comuni, formati, primoGiorno).Trim()))
                    .Where(c => c.Valore.Length > 0).ToList();
                if (celle.Count == 0)
                {
                    continue;
                }

                // Un titolo sopra la tabella occupa una sola cella: le intestazioni sono la prima riga con più di una.
                if (intestazioni is null && celle.Count > 1)
                {
                    intestazioni = new string[celle.Max(c => c.Colonna) + 1];
                    celle.ForEach(c => intestazioni[c.Colonna] = c.Valore);
                    testo.AppendJoin('\t', celle.Select(c => c.Valore)).Append('\n');
                    continue;
                }

                testo.AppendJoin('\t', celle.Select(c =>
                    intestazioni?.ElementAtOrDefault(c.Colonna) is { } nome ? $"{nome}: {c.Valore}" : c.Valore)).Append('\n');
            }

            incompleto |= caratteri + testo.Length >= limiti.Caratteri;
            testo.Length = Math.Min(testo.Length, limiti.Caratteri - caratteri);
            caratteri += testo.Length;
            pagine.Add(new PaginaTesto(pagine.Count + 1, testo.ToString(), Nome: foglio.Name?.Value));
        }

        return new TestoLocale(null, pagine, [], incompleto);
    }

    /// <summary>Un file protetto da password non è uno ZIP ma un contenitore OLE con dentro `EncryptedPackage`.</summary>
    private static void Controlla(byte[] dati, LimitiLettura limiti)
    {
        if (dati.AsSpan().StartsWith(FirmaOle))
        {
            throw new FileNonLeggibile(dati.AsSpan().IndexOf(Encoding.Unicode.GetBytes("EncryptedPackage")) >= 0
                ? ErroreElaborazione.FileProtetto
                : ErroreElaborazione.FileIlleggibile);
        }

        using var zip = new ZipArchive(new MemoryStream(dati));
        if (zip.Entries.Count > limiti.VociArchivio || zip.Entries.Sum(v => v.Length) > limiti.ByteEspansi)
        {
            throw new FileNonLeggibile(ErroreElaborazione.FileIlleggibile);
        }
    }

    /// <summary>La dimensione dichiarata nello ZIP può essere falsa: questo limite conta i caratteri letti davvero.</summary>
    private static OpenSettings Opzioni(LimitiLettura limiti) => new() { AutoSave = false, MaxCharactersInPart = limiti.ByteEspansi };

    private static string Valore(Cell cella, List<string> comuni, HashSet<uint> formatiData, int primoGiorno)
    {
        var grezzo = cella.CellValue?.Text ?? "";
        var tipo = cella.DataType?.Value;
        if (tipo == CellValues.SharedString)
        {
            return int.TryParse(grezzo, NumberStyles.None, CultureInfo.InvariantCulture, out var indice) && indice < comuni.Count ? comuni[indice] : "";
        }

        if (tipo == CellValues.InlineString)
        {
            return cella.InlineString?.InnerText ?? "";
        }

        if ((tipo is not null && tipo != CellValues.Number) || !double.TryParse(grezzo, NumberStyles.Float, CultureInfo.InvariantCulture, out var numero))
        {
            return grezzo;
        }

        // Una data è un numero di giorni: la distingue solo il formato della cella.
        return formatiData.Contains(cella.StyleIndex?.Value ?? 0) && numero + primoGiorno is >= 1 and < 2_958_466
            ? DateTime.FromOADate(numero + primoGiorno).ToString("dd/MM/yyyy", CultureInfo.InvariantCulture)
            : numero == Math.Truncate(numero) ? grezzo
            : Math.Abs(numero) < 1e15 ? Math.Round((decimal)numero, 6).ToString("0.00####", Italiano)
            : grezzo;
    }

    /// <summary>Stili di cella che mostrano una data: predefiniti da 14 a 17 e 22, o personalizzati con giorno o anno.</summary>
    private static HashSet<uint> FormatiData(WorkbookPart libro)
    {
        var stili = libro.WorkbookStylesPart?.Stylesheet;
        var personali = stili?.NumberingFormats?.Elements<NumberingFormat>()
            .Where(f => f.NumberFormatId is not null && SembraData(f.FormatCode?.Value ?? "")).Select(f => f.NumberFormatId!.Value).ToHashSet() ?? [];
        return stili?.CellFormats?.Elements<CellFormat>()
            .Select((f, i) => (Indice: (uint)i, Formato: f.NumberFormatId?.Value ?? 0))
            .Where(f => f.Formato is (>= 14 and <= 17) or 22 || personali.Contains(f.Formato)).Select(f => f.Indice).ToHashSet() ?? [];

        static bool SembraData(string codice)
        {
            // Fuori da virgolette e parentesi quadre, che contengono testo fisso e colori.
            var (utile, chiusura) = (new StringBuilder(), '\0');
            foreach (var c in codice)
            {
                if (chiusura != '\0')
                {
                    chiusura = c == chiusura ? '\0' : chiusura;
                }
                else if (c is '"' or '[')
                {
                    chiusura = c == '"' ? '"' : ']';
                }
                else
                {
                    utile.Append(char.ToLowerInvariant(c));
                }
            }

            return utile.ToString().IndexOfAny(['d', 'y']) >= 0;
        }
    }

    /// <summary>Da "AB12" a 27. Nullo se manca o è oltre l'ultima colonna di Excel.</summary>
    private static int? Colonna(string? riferimento)
    {
        var numero = 0;
        foreach (var c in riferimento?.TakeWhile(char.IsAsciiLetterUpper) ?? [])
        {
            numero = (numero * 26) + c - 'A' + 1;
            if (numero > 16_384)
            {
                return null;
            }
        }

        return numero == 0 ? null : numero - 1;
    }
}
