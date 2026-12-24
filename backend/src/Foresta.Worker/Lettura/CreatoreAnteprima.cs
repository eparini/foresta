using Foresta.Application;
using Foresta.Domain;
using PDFtoImage;
using SkiaSharp;

namespace Foresta.Worker.Lettura;

/// <summary>
/// Un JPEG piccolo e dritto da un'immagine o dalla prima pagina di un PDF. Si ridisegna da capo, quindi
/// posizione GPS e altri metadati non passano. Gira nel processo figlio di <see cref="LetturaIsolata"/>.
/// </summary>
internal static class CreatoreAnteprima
{
    /// <exception cref="FileNonLeggibile" />
    public static byte[] Crea(string mime, byte[] dati, LimitiLettura limiti)
    {
        using var immagine = mime == FormatoFile.Pdf ? PrimaPagina(dati, limiti) : Immagine(dati, limiti);
        using var jpeg = immagine.Encode(SKEncodedImageFormat.Jpeg, limiti.QualitaAnteprima);
        return jpeg?.ToArray() ?? throw Illeggibile();
    }

#pragma warning disable CA1416 // Il worker gira solo in Linux, Windows e macOS, tutti supportati.
    private static SKBitmap PrimaPagina(byte[] dati, LimitiLettura limiti)
    {
        // Una pagina può dichiararsi grande chilometri: si disegna direttamente nella misura finale.
        var pagina = Conversion.GetPageSize(dati, 0);
        var (larghezza, altezza) = Misura(pagina.Width, pagina.Height, limiti.LatoAnteprima, ingrandisci: true);
        return Conversion.ToImage(dati, 0, options: new RenderOptions
        {
            Width = larghezza,
            Height = altezza,
            WithAnnotations = true,
            WithFormFill = true,
            BackgroundColor = SKColors.White,
        });
    }
#pragma warning restore CA1416

    private static SKBitmap Immagine(byte[] dati, LimitiLettura limiti)
    {
        // Fin qui si legge solo l'intestazione: una bomba di pixel si ferma prima di occupare memoria.
        using var copia = SKData.CreateCopy(dati);
        using var codec = SKCodec.Create(copia) ?? throw Illeggibile();
        var intera = codec.Info;
        if (intera.Width < 1 || intera.Height < 1 || (long)intera.Width * intera.Height > limiti.PixelImmagine)
        {
            throw Illeggibile();
        }

        // Un JPEG si può decodificare già ridotto; il doppio del necessario, perché resti nitido.
        var ridotta = codec.GetScaledDimensions(Math.Min(1f, 2f * limiti.LatoAnteprima / Math.Max(intera.Width, intera.Height)));
        if ((long)ridotta.Width * ridotta.Height > limiti.PixelDecodificati)
        {
            throw Illeggibile();
        }

        using var letta = new SKBitmap(new SKImageInfo(ridotta.Width, ridotta.Height, SKImageInfo.PlatformColorType, SKAlphaType.Premul, SKColorSpace.CreateSrgb()));
        letta.Erase(SKColors.White);
        if (codec.GetPixels(letta.Info, letta.GetPixels()) is not (SKCodecResult.Success or SKCodecResult.IncompleteInput))
        {
            throw Illeggibile();
        }

        var girata = codec.EncodedOrigin >= SKEncodedOrigin.LeftTop;
        var (larghezza, altezza) = girata ? (ridotta.Height, ridotta.Width) : (ridotta.Width, ridotta.Height);
        var finale = Misura(larghezza, altezza, limiti.LatoAnteprima, ingrandisci: false);
        var anteprima = new SKBitmap(new SKImageInfo(finale.Larghezza, finale.Altezza, SKImageInfo.PlatformColorType, SKAlphaType.Opaque, SKColorSpace.CreateSrgb()));
        using var tela = new SKCanvas(anteprima);
        tela.Clear(SKColors.White);
        tela.Scale((float)finale.Larghezza / larghezza, (float)finale.Altezza / altezza);
        tela.Concat(Raddrizza(codec.EncodedOrigin, ridotta.Width, ridotta.Height));
        using var sorgente = SKImage.FromBitmap(letta);
        tela.DrawImage(sorgente, 0, 0, new SKSamplingOptions(SKFilterMode.Linear, SKMipmapMode.Linear));
        return anteprima;
    }

    /// <summary>Dall'orientamento EXIF: `l` e `a` sono larghezza e altezza prima di girare.</summary>
    private static SKMatrix Raddrizza(SKEncodedOrigin orientamento, int l, int a) => orientamento switch
    {
        SKEncodedOrigin.TopRight => new(-1, 0, l, 0, 1, 0, 0, 0, 1),
        SKEncodedOrigin.BottomRight => new(-1, 0, l, 0, -1, a, 0, 0, 1),
        SKEncodedOrigin.BottomLeft => new(1, 0, 0, 0, -1, a, 0, 0, 1),
        SKEncodedOrigin.LeftTop => new(0, 1, 0, 1, 0, 0, 0, 0, 1),
        SKEncodedOrigin.RightTop => new(0, -1, a, 1, 0, 0, 0, 0, 1),
        SKEncodedOrigin.RightBottom => new(0, -1, a, -1, 0, l, 0, 0, 1),
        SKEncodedOrigin.LeftBottom => new(0, 1, 0, -1, 0, l, 0, 0, 1),
        _ => SKMatrix.Identity,
    };

    private static (int Larghezza, int Altezza) Misura(float larghezza, float altezza, int lato, bool ingrandisci)
    {
        var scala = lato / Math.Max(larghezza, altezza);
        scala = ingrandisci ? scala : Math.Min(1, scala);
        return larghezza > 0 && altezza > 0 && float.IsFinite(scala)
            ? (Math.Clamp((int)Math.Round(larghezza * scala), 1, lato), Math.Clamp((int)Math.Round(altezza * scala), 1, lato))
            : throw Illeggibile();
    }

    private static FileNonLeggibile Illeggibile() => new(ErroreElaborazione.FileIlleggibile);
}
