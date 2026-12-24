using System.Buffers.Binary;
using System.Diagnostics;
using System.IO.Compression;
using System.Text;
using Foresta.Application;
using Foresta.Domain;
using Foresta.Prove;
using Foresta.Worker.Lettura;
using SkiaSharp;

namespace Foresta.Worker.Tests;

/// <summary>SPEC 8.1 passo 5, F-SEZ-04: anteprime in un processo isolato. Tutto inventato.</summary>
public class AnteprimaTest
{
    private static readonly LimitiLettura Limiti = new();
    private static readonly LetturaIsolata Isolata = new(Limiti);

    private static Task<byte[]> Crea(string mime, byte[] dati) => Isolata.Crea(mime, new MemoryStream(dati), TestContext.Current.CancellationToken);

    private static Task Rifiutata(string mime, byte[] dati) => Assert.ThrowsAsync<FileNonLeggibile>(() => Crea(mime, dati));

    /// <summary>I colori al centro dei quattro quadranti, nell'ordine in cui si leggono.</summary>
    private static string Colori(SKBitmap b) => string.Concat(
        new[] { (1, 1), (3, 1), (1, 3), (3, 3) }.Select(p => b.GetPixel(b.Width * p.Item1 / 4, b.Height * p.Item2 / 4)).Select(c =>
            (c.Red > 200, c.Green > 200, c.Blue > 200) switch
            {
                (true, false, false) => 'R',
                (false, true, false) => 'V',
                (false, false, true) => 'B',
                (true, true, true) => '_',
                (false, false, false) => 'N',
                _ => '?',
            }));

    [Theory]
    [InlineData(1, "RVBN")]
    [InlineData(2, "VRNB")]
    [InlineData(3, "NBVR")]
    [InlineData(4, "BNRV")]
    [InlineData(5, "RBVN")]
    [InlineData(6, "BRNV")]
    [InlineData(7, "NVBR")]
    [InlineData(8, "VNRB")]
    public async Task Una_foto_si_raddrizza_e_perde_i_metadati(ushort orientamento, string colori)
    {
        var foto = Documenti.ConExif(Documenti.Quadranti(3000, 2000), orientamento);
        using (var codec = SKCodec.Create(new MemoryStream(foto)))
        {
            Assert.Equal(orientamento, (ushort)codec.EncodedOrigin);
        }

        var jpeg = await Crea("image/jpeg", foto);
        using var letta = SKBitmap.Decode(jpeg);
        Assert.Equal(orientamento < 5 ? (1280, 853) : (853, 1280), (letta.Width, letta.Height));
        Assert.Equal(colori, Colori(letta));
        foreach (var traccia in new[] { "Exif", Documenti.PostoSegreto, "http://ns.adobe.com" })
        {
            Assert.Equal(-1, jpeg.AsSpan().IndexOf(Encoding.ASCII.GetBytes(traccia)));
        }
    }

    [Fact]
    public async Task Png_e_webp_piccoli_restano_come_sono_su_fondo_bianco()
    {
        foreach (var (mime, formato) in new[] { ("image/png", SKEncodedImageFormat.Png), ("image/webp", SKEncodedImageFormat.Webp) })
        {
            using var letta = SKBitmap.Decode(await Crea(mime, Documenti.Quadranti(200, 100, formato, SKColors.Transparent)));
            Assert.Equal((200, 100, "RVB_"), (letta.Width, letta.Height, Colori(letta)));
        }
    }

    [Fact] // SPEC 8.2: l'OCR non legge WebP, e le lettere devono restare leggibili
    public async Task Un_webp_per_l_ocr_diventa_jpeg_quasi_senza_perdere_misura()
    {
        var jpeg = await Isolata.InJpeg("image/webp", new MemoryStream(Documenti.Quadranti(3000, 2000, SKEncodedImageFormat.Webp)), TestContext.Current.CancellationToken);
        using var codec = SKCodec.Create(new MemoryStream(jpeg));
        Assert.Equal((SKEncodedImageFormat.Jpeg, 3000, 2000), (codec.EncodedFormat, codec.Info.Width, codec.Info.Height));
        using var letta = SKBitmap.Decode(jpeg);
        Assert.Equal("RVBN", Colori(letta));
        await Assert.ThrowsAsync<FileNonLeggibile>(() => Isolata.InJpeg("image/webp", new MemoryStream([.. "RIFF"u8, .. new byte[50]]), TestContext.Current.CancellationToken));
    }

    [Fact]
    public async Task Di_un_pdf_si_vede_la_prima_pagina()
    {
        using var letta = SKBitmap.Decode(await Crea(FormatoFile.Pdf, Documenti.Pdf(Documenti.Bolletta, [])));
        Assert.Equal((905, 1280), (letta.Width, letta.Height));
        Assert.Contains(letta.Pixels, p => p.Red < 100);
        using var bianca = SKBitmap.Decode(await Crea(FormatoFile.Pdf, Documenti.Pdf([], Documenti.Bolletta)));
        Assert.DoesNotContain(bianca.Pixels, p => p.Red < 200);
    }

    [Fact]
    public async Task Le_bombe_di_pixel_si_fermano_prima_di_decodificare()
    {
        var inizio = Stopwatch.GetTimestamp();
        await Rifiutata("image/png", Png(60_000, 60_000));
        await Rifiutata("image/png", Png(9_000, 9_000));
        Assert.True(Stopwatch.GetElapsedTime(inizio) < TimeSpan.FromSeconds(30));

        // Una foto grande davvero invece passa: un JPEG si riduce mentre si decodifica.
        using var letta = SKBitmap.Decode(await Crea("image/jpeg", Documenti.Quadranti(9_000, 9_000)));
        Assert.Equal((1280, 1280, "RVBN"), (letta.Width, letta.Height, Colori(letta)));
    }

    [Theory] // Una foto arrivata a metà vale più di niente: la parte mancante non si inventa
    [InlineData("image/jpeg", SKEncodedImageFormat.Jpeg)]
    [InlineData("image/png", SKEncodedImageFormat.Png)]
    public async Task Di_una_immagine_troncata_si_vede_la_parte_arrivata(string mime, SKEncodedImageFormat formato)
    {
        var intera = Documenti.Quadranti(1000, 1000, formato);
        using var letta = SKBitmap.Decode(await Crea(mime, intera[..(intera.Length * 6 / 10)]));
        Assert.Equal((1000, 1000), (letta.Width, letta.Height));
        Assert.StartsWith("RV", Colori(letta));
        Assert.DoesNotContain("BN", Colori(letta));
    }

    [Fact] // Un JPEG si riduce decodificando, quindi lo ferma solo la misura dichiarata
    public async Task Oltre_i_pixel_ammessi_un_jpeg_si_rifiuta_dalla_sola_intestazione()
    {
        Assert.Equal(14_000L * 15_000, Limiti.PixelImmagine);
        using var letta = SKBitmap.Decode(await Crea("image/jpeg", Dichiarata(14_000, 15_000)));
        Assert.Equal((1195, 1280), (letta.Width, letta.Height));
        await Rifiutata("image/jpeg", Dichiarata(14_000, 15_001));

        static byte[] Dichiarata(ushort larghezza, ushort altezza)
        {
            var jpeg = Documenti.Quadranti(64, 64);
            var misure = jpeg.AsSpan(jpeg.AsSpan().IndexOf((ReadOnlySpan<byte>)[0xFF, 0xC0]) + 5);
            BinaryPrimitives.WriteUInt16BigEndian(misure, altezza);
            BinaryPrimitives.WriteUInt16BigEndian(misure[2..], larghezza);
            return jpeg;
        }
    }

    [Fact]
    public async Task Un_pdf_smisurato_o_rovinato_non_fa_danni()
    {
        await Rifiutata(FormatoFile.Pdf, Documenti.PdfProtetto());
        await Rifiutata(FormatoFile.Pdf, "%PDF-1.7 non è un pdf"u8.ToArray());
        await Rifiutata("image/jpeg", Documenti.Foto("testo"));
        await Rifiutata("image/heic", [0, 0, 0, 24, .. "ftypheic"u8, .. new byte[100]]);
        await Rifiutata("image/png", []);

        // Pagina larghissima, e una con un'immagine che da aperta occuperebbe 2,7 GB: basta che finisca, nei limiti.
        foreach (var pdf in new[] { Pagina("0 0 1000000000 1", ""), Pagina("0 0 200 200", "q 200 0 0 200 0 0 cm /I Do Q") })
        {
            try
            {
                using var letta = SKBitmap.Decode(await Crea(FormatoFile.Pdf, pdf));
                Assert.InRange(Math.Max(letta.Width, letta.Height), 1, Limiti.LatoAnteprima);
            }
            catch (FileNonLeggibile)
            {
                // Va bene anche così.
            }
        }

        static byte[] Pagina(string misura, string disegno)
        {
            var riga = Encoding.Latin1.GetString(Compressi(90_000L * 30_000));
            return Documenti.PdfGrezzo("", "<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                $"<< /Type /Page /Parent 2 0 R /MediaBox [{misura}] /Contents 4 0 R /Resources << /XObject << /I 5 0 R >> >> >>",
                $"<< /Length {disegno.Length} >>\nstream\n{disegno}\nendstream",
                $"<< /Type /XObject /Subtype /Image /Width 30000 /Height 30000 /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /FlateDecode /Length {riga.Length} >>\nstream\n{riga}\nendstream");
        }
    }

    private static byte[] Compressi(long zeri)
    {
        using var compresso = new MemoryStream();
        using (var zlib = new ZLibStream(compresso, CompressionLevel.Fastest, leaveOpen: true))
        {
            var blocco = new byte[1024 * 1024];
            for (; zeri > 0; zeri -= blocco.Length)
            {
                zlib.Write(blocco, 0, (int)Math.Min(zeri, blocco.Length));
            }
        }

        return compresso.ToArray();
    }

    /// <summary>Intestazione vera e pochi dati: conta la misura dichiarata.</summary>
    private static byte[] Png(int larghezza, int altezza)
    {
        var misure = new byte[13];
        BinaryPrimitives.WriteInt32BigEndian(misure, larghezza);
        BinaryPrimitives.WriteInt32BigEndian(misure.AsSpan(4), altezza);
        (misure[8], misure[9]) = (8, 2);
        return [0x89, (byte)'P', (byte)'N', (byte)'G', 13, 10, 26, 10, .. Blocco("IHDR", misure), .. Blocco("IDAT", Compressi(((larghezza * 3L) + 1) * 100)), .. Blocco("IEND", [])];

        static byte[] Blocco(string nome, byte[] dati)
        {
            byte[] corpo = [.. Encoding.ASCII.GetBytes(nome), .. dati];
            var blocco = new byte[corpo.Length + 8];
            BinaryPrimitives.WriteInt32BigEndian(blocco, dati.Length);
            corpo.CopyTo(blocco, 4);
            BinaryPrimitives.WriteUInt32BigEndian(blocco.AsSpan(corpo.Length + 4), Crc(corpo));
            return blocco;
        }

        static uint Crc(byte[] dati)
        {
            var crc = uint.MaxValue;
            foreach (var b in dati)
            {
                crc ^= b;
                for (var i = 0; i < 8; i++)
                {
                    crc = (crc & 1) == 0 ? crc >> 1 : (crc >> 1) ^ 0xEDB88320;
                }
            }

            return ~crc;
        }
    }
}
