using System.Text;
using Foresta.Domain;

namespace Foresta.Domain.Tests;

/// <summary>F-ACQ-02, F-ACQ-03.</summary>
public class FormatoFileTest
{
    private const string Ole = "\u00D0\u00CF\u0011\u00E0\u00A1\u00B1\u001A\u00E1";

    private static byte[] Byte(string testo) => Encoding.Latin1.GetBytes(testo);

    [Theory]
    [InlineData("%PDF-1.7", "application/pdf", "a.pdf", "application/pdf")]
    [InlineData("rumore\n%PDF-1.7", "application/pdf", "a.pdf", "application/pdf")]
    [InlineData("%PDF-1.7", "application/octet-stream", "a", "application/pdf")]
    [InlineData("%PDF-1.7", "image/jpeg", "a.jpg", null)]
    [InlineData("MZ programma", "application/pdf", "a.pdf", "application/pdf")]
    [InlineData("\u00FF\u00D8\u00FF\u00E0", "image/png", "a.png", "image/jpeg")]
    [InlineData("\u0089PNG\r\n\u001A\n", "image/jpeg", "a.jpg", "image/png")]
    [InlineData("RIFF\0\0\0\0WEBPVP8 ", "image/webp", "a.webp", "image/webp")]
    [InlineData("RIFF\0\0\0\0WAVEfmt ", "audio/wav", "a.wav", "audio/wav")]
    [InlineData("RIFF\0\0\0\0AVI LIST", "audio/wav", "a.wav", "audio/wav")]
    [InlineData("\0\0\0\u0018ftypheic", "image/heic", "a.heic", "image/heic")]
    [InlineData("\0\0\0\u0018ftypM4A ", "audio/mp4", "a.m4a", "audio/mp4")]
    [InlineData("\0\0\0\u0018ftyp3gp4", "audio/amr", "a.3gp", "audio/mp4")]
    [InlineData("\0\0\0\u0018ftypisom", "video/mp4", "a.mp4", "video/mp4")]
    [InlineData("\0\0\0\u0018ftypisom", "application/pdf", "a.pdf", "application/pdf")]
    [InlineData("OggS", "audio/ogg", "a.opus", "audio/ogg")]
    [InlineData("#!AMR\n", "audio/amr", "a.amr", "audio/amr")]
    [InlineData("ID3\u0004", "audio/mpeg", "a.mp3", "audio/mpeg")]
    [InlineData("\u00FF\u00FB\u0090", "audio/mpeg", "a.mp3", "audio/mpeg")]
    [InlineData("\u00FF\u00F1\u0050", "audio/mpeg", "a.aac", "audio/aac")]
    [InlineData("\u00FF\u00FB\u0090", "application/x-dati", "a", "application/x-dati")]
    [InlineData("PK\u0003\u0004", FormatoFile.Docx, "a.docx", FormatoFile.Docx)]
    [InlineData("PK\u0003\u0004", "application/zip", "a.XLSX", FormatoFile.Xlsx)]
    [InlineData("PK\u0003\u0004", "application/zip", "a.zip", "application/zip")]
    [InlineData("PK\u0003\u0004", "application/pdf", "a.pdf", "application/pdf")]
    [InlineData("PK\u0003\u0004", "image/jpeg", "a.jpg", null)]
    [InlineData(Ole, FormatoFile.Docx, "a.docx", FormatoFile.Docx)]
    [InlineData(Ole, FormatoFile.Xlsx, "a.xlsx", FormatoFile.Xlsx)]
    [InlineData(Ole, "application/octet-stream", "a.xlsx", FormatoFile.Xlsx)]
    [InlineData(Ole, "application/msword", "a.doc", "application/msword")]
    [InlineData(Ole, "audio/mpeg", "a.mp3", null)]
    [InlineData("%PDF-1.7", FormatoFile.Docx, "a.docx", "application/pdf")]
    [InlineData("OggS", "application/pdf", "a.pdf", null)]
    [InlineData("\0\0\0\u0018ftypavif", "image/heic", "a.heic", "image/heic")]
    [InlineData("ciao, vedi %PDF-1.7", "text/plain", "a.txt", "text/plain")]
    [InlineData("\u00FF\u00FEc\0", "text/plain", "a.txt", "text/plain")]
    [InlineData("a\0b", "text/plain", "a.txt", "text/plain")]
    [InlineData("ciao", "application/octet-stream", "a.txt", "text/plain")]
    [InlineData("", "text/plain", "a.txt", "text/plain")]
    public void Il_tipo_reale_si_legge_dai_primi_byte(string inizio, string dichiarato, string nome, string? atteso) =>
        Assert.Equal(atteso, FormatoFile.Riconosci(Byte(inizio), dichiarato, nome));

    [Theory]
    [InlineData("application/pdf", "a.exe", "pdf")]
    [InlineData("application/x-dati", "disegno.DWG", "dwg")]
    [InlineData("application/x-dati", "a./../../b", "bin")]
    [InlineData("application/x-dati", "senza", "bin")]
    [InlineData("application/x-dati", "a.perché", "bin")]
    public void L_estensione_non_porta_altro_nel_percorso(string mime, string nome, string attesa) =>
        Assert.Equal(attesa, FormatoFile.EstensioneDi(mime, nome));

    [Fact]
    public void Lo_stesso_formato_ha_un_nome_solo()
    {
        Assert.Equal("text/plain", FormatoFile.Normalizza("Text/Plain; charset=utf-8"));
        Assert.Equal("audio/ogg", FormatoFile.Normalizza("audio/opus"));
        Assert.True(FormatoFile.TestoRicercabile("application/pdf"));
        Assert.False(FormatoFile.TestoRicercabile("audio/ogg"));
        Assert.False(FormatoFile.TestoRicercabile("application/zip"));
    }
}
