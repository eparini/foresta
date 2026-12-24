using System.Buffers.Binary;
using System.Text;
using SkiaSharp;
using UglyToad.PdfPig.Content;
using UglyToad.PdfPig.Core;
using UglyToad.PdfPig.Fonts.Standard14Fonts;
using UglyToad.PdfPig.Writer;

namespace Foresta.Prove;

/// <summary>Documenti inventati, costruiti al momento.</summary>
internal static class Documenti
{
    public static readonly string[] Bolletta =
    [
        "Bolletta energia elettrica novembre 2026",
        "Fornitore: Luce Inventata S.p.A.",
        "Data di emissione: 10/12/2026",
        "Periodo dal 01/11/2026 al 30/11/2026",
        "Totale da pagare: 84,30 euro",
        "Scadenza: 15 gennaio 2027",
    ];

    /// <summary>Un PDF digitale: una pagina per ogni elenco di righe.</summary>
    public static byte[] Pdf(params string[][] pagine)
    {
        var pdf = new PdfDocumentBuilder();
        var carattere = pdf.AddStandard14Font(Standard14Font.Helvetica);
        foreach (var righe in pagine)
        {
            var pagina = pdf.AddPage(PageSize.A4);
            for (var i = 0; i < righe.Length; i++)
            {
                pagina.AddText(righe[i], 11, new PdfPoint(40, 780 - (i * 20)), carattere);
            }
        }

        return pdf.Build();
    }

    /// <summary>Un JPEG solo di nome, con in fondo ciò che l'OCR simulato "leggerà".</summary>
    public static byte[] Foto(params string[] righe) =>
        [0xFF, 0xD8, 0xFF, 0xE0, .. Guid.NewGuid().ToByteArray(), .. Encoding.UTF8.GetBytes($"TESTO-SIMULATO:{string.Join('\n', righe)}")];

    /// <summary>Un'immagine vera, a quattro quadranti: rosso e verde sopra, blu e nero sotto.</summary>
    public static byte[] Quadranti(int larghezza, int altezza, SKEncodedImageFormat formato = SKEncodedImageFormat.Jpeg, SKColor? ultimo = null)
    {
        using var immagine = new SKBitmap(larghezza, altezza);
        using (var tela = new SKCanvas(immagine))
        {
            tela.Clear(ultimo ?? SKColors.Black);
            Riempi(0, 0, SKColors.Red);
            Riempi(larghezza / 2, 0, SKColors.Lime);
            Riempi(0, altezza / 2, SKColors.Blue);

            void Riempi(int x, int y, SKColor colore)
            {
                using var pennello = new SKPaint { Color = colore };
                tela.DrawRect(x, y, larghezza / 2, altezza / 2, pennello);
            }
        }

        using var dati = immagine.Encode(formato, 95);
        return dati.ToArray();
    }

    public const string PostoSegreto = "POSTO-INVENTATO";

    /// <summary>Aggiunge a un JPEG i metadati di un telefono: orientamento, posizione GPS e una descrizione.</summary>
    public static byte[] ConExif(byte[] jpeg, ushort orientamento)
    {
        var descrizione = Encoding.ASCII.GetBytes($"{PostoSegreto}\0");
        var tiff = new byte[80 + 24 + descrizione.Length];
        "II*\0"u8.CopyTo(tiff);
        BinaryPrimitives.WriteUInt32LittleEndian(tiff.AsSpan(4), 8);
        BinaryPrimitives.WriteUInt16LittleEndian(tiff.AsSpan(8), 3);
        Voce(10, 0x010E, 2, (uint)descrizione.Length, 104);
        Voce(22, 0x0112, 3, 1, orientamento);
        Voce(34, 0x8825, 4, 1, 50);

        // Tabella GPS: emisfero nord, 45 gradi.
        BinaryPrimitives.WriteUInt16LittleEndian(tiff.AsSpan(50), 2);
        Voce(52, 1, 2, 2, 'N');
        Voce(64, 2, 5, 3, 80);
        for (var i = 0; i < 3; i++)
        {
            BinaryPrimitives.WriteUInt32LittleEndian(tiff.AsSpan(80 + (i * 8)), i == 0 ? 45u : 0);
            BinaryPrimitives.WriteUInt32LittleEndian(tiff.AsSpan(84 + (i * 8)), 1);
        }

        descrizione.CopyTo(tiff, 104);
        var lunghezza = (ushort)(2 + 6 + tiff.Length);
        return [0xFF, 0xD8, 0xFF, 0xE1, (byte)(lunghezza >> 8), (byte)lunghezza, .. "Exif\0\0"u8, .. tiff, .. jpeg[2..]];

        void Voce(int dove, ushort nome, ushort tipo, uint quanti, uint valore)
        {
            BinaryPrimitives.WriteUInt16LittleEndian(tiff.AsSpan(dove), nome);
            BinaryPrimitives.WriteUInt16LittleEndian(tiff.AsSpan(dove + 2), tipo);
            BinaryPrimitives.WriteUInt32LittleEndian(tiff.AsSpan(dove + 4), quanti);
            BinaryPrimitives.WriteUInt32LittleEndian(tiff.AsSpan(dove + 8), valore);
        }
    }

    /// <summary>Un PDF scritto a mano, per i casi che nessuna libreria vuole produrre.</summary>
    public static byte[] PdfGrezzo(string trailer, params string[] oggetti)
    {
        var testo = new StringBuilder("%PDF-1.7\n");
        var posizioni = new List<int>();
        for (var i = 0; i < oggetti.Length; i++)
        {
            posizioni.Add(testo.Length);
            testo.Append($"{i + 1} 0 obj\n{oggetti[i]}\nendobj\n");
        }

        var tabella = testo.Length;
        testo.Append($"xref\n0 {oggetti.Length + 1}\n0000000000 65535 f \n");
        posizioni.ForEach(p => testo.Append($"{p:D10} 00000 n \n"));
        testo.Append($"trailer\n<< /Size {oggetti.Length + 1} /Root 1 0 R {trailer} >>\nstartxref\n{tabella}\n%%EOF");
        return Encoding.Latin1.GetBytes(testo.ToString());
    }

    /// <summary>Una pagina con queste righe e una che è solo un'immagine.</summary>
    public static byte[] PdfMisto(params string[] righe)
    {
        var testo = $"BT /F 12 Tf 14 TL 50 700 Td {string.Concat(righe.Select(r => $"({r}) Tj T* "))}ET";
        const string Immagine = "q 200 0 0 200 0 0 cm /I Do Q";
        return PdfGrezzo("", "<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [3 0 R 6 0 R] /Count 2 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Contents 4 0 R /Resources << /Font << /F 5 0 R >> >> >>",
            $"<< /Length {testo.Length} >>\nstream\n{testo}\nendstream",
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Contents 7 0 R /Resources << /XObject << /I 8 0 R >> >> >>",
            $"<< /Length {Immagine.Length} >>\nstream\n{Immagine}\nendstream",
            "<< /Type /XObject /Subtype /Image /Width 1 /Height 1 /ColorSpace /DeviceGray /BitsPerComponent 8 /Length 1 >>\nstream\nA\nendstream");
    }

    /// <summary>Chiede una password che nessuno conosce.</summary>
    public static byte[] PdfProtetto() => PdfGrezzo(
        $"/ID [<{new string('1', 32)}> <{new string('1', 32)}>] /Encrypt << /Filter /Standard /V 2 /R 3 /Length 128 /P -44 /O <{new string('A', 64)}> /U <{new string('B', 64)}> >>",
        "<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [3 0 R] /Count 1 >>", "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] >>");
}
