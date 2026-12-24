using System.Text;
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

    /// <summary>Chiede una password che nessuno conosce.</summary>
    public static byte[] PdfProtetto() => PdfGrezzo(
        $"/ID [<{new string('1', 32)}> <{new string('1', 32)}>] /Encrypt << /Filter /Standard /V 2 /R 3 /Length 128 /P -44 /O <{new string('A', 64)}> /U <{new string('B', 64)}> >>",
        "<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [3 0 R] /Count 1 >>", "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] >>");
}
