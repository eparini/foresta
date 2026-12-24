namespace Foresta.Domain;

/// <summary>Formati di F-ACQ-02 e limiti di F-ACQ-03.</summary>
public static class FormatoFile
{
    public const string Pdf = "application/pdf";
    public const string Docx = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    public const string Xlsx = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    public const string Testo = "text/plain";

    /// <summary>Quanti byte iniziali servono a <see cref="Riconosci"/>.</summary>
    public const int ByteIniziali = 4096;

    private const long Mega = 1024 * 1024;

    private static readonly Dictionary<string, string> Estensioni = new()
    {
        [Pdf] = "pdf",
        [Docx] = "docx",
        [Xlsx] = "xlsx",
        [Testo] = "txt",
        ["image/jpeg"] = "jpg",
        ["image/png"] = "png",
        ["image/webp"] = "webp",
        ["image/heic"] = "heic",
        ["audio/ogg"] = "ogg",
        ["audio/mp4"] = "m4a",
        ["audio/mpeg"] = "mp3",
        ["audio/aac"] = "aac",
        ["audio/wav"] = "wav",
        ["audio/amr"] = "amr",
    };

    private static readonly Dictionary<string, string> Sinonimi = new()
    {
        ["image/jpg"] = "image/jpeg",
        ["image/heif"] = "image/heic",
        ["audio/opus"] = "audio/ogg",
        ["application/ogg"] = "audio/ogg",
        ["audio/m4a"] = "audio/mp4",
        ["audio/x-m4a"] = "audio/mp4",
        ["audio/mp3"] = "audio/mpeg",
        ["audio/x-aac"] = "audio/aac",
        ["audio/aacp"] = "audio/aac",
        ["audio/aac-adts"] = "audio/aac",
        ["audio/x-wav"] = "audio/wav",
        ["audio/wave"] = "audio/wav",
        ["audio/vnd.wave"] = "audio/wav",
        ["audio/amr-wb"] = "audio/amr",
        ["audio/3gpp"] = "audio/amr",
    };

    /// <summary>Senza parametri come `charset`, e con un solo nome per formato.</summary>
    public static string Normalizza(string mime)
    {
        var pulito = mime.Split(';')[0].Trim().ToLowerInvariant();
        return Sinonimi.GetValueOrDefault(pulito, pulito);
    }

    public static Categoria CategoriaDi(string mime) =>
        mime.StartsWith("image/", StringComparison.Ordinal) ? Categoria.Immagine
        : mime.StartsWith("audio/", StringComparison.Ordinal) ? Categoria.Audio
        : Categoria.Documento;

    /// <summary>[A] F-ACQ-03. La durata di un audio la controlla chi lo trascrive.</summary>
    public static long ByteMassimi(Categoria categoria) => categoria == Categoria.Audio ? 100 * Mega : 50 * Mega;

    /// <summary>F-ACQ-02. Nella fase 1 gli audio si archiviano senza testo: dalla fase 4 basta `Supportato`.</summary>
    public static bool TestoRicercabile(string mime) => Supportato(mime) && CategoriaDi(mime) != Categoria.Audio;

    /// <summary>F-SEZ-04. HEIC no: la libreria usata non lo legge.</summary>
    public static bool ConAnteprima(string mime) => mime is Pdf or "image/jpeg" or "image/png" or "image/webp";

    public static bool Supportato(string mime) => Estensioni.ContainsKey(mime);

    /// <summary>Solo lettere e cifre: finisce nel percorso del file.</summary>
    public static string EstensioneDi(string mime, string nome)
    {
        if (Estensioni.TryGetValue(mime, out var nota))
        {
            return nota;
        }

        var dopoIlPunto = EstensioneNome(nome);
        return dopoIlPunto.Length is >= 1 and <= 10 && dopoIlPunto.All(char.IsAsciiLetterOrDigit) ? dopoIlPunto : "bin";
    }

    /// <summary>
    /// Tipo reale, dai primi byte. Le app di origine sbagliano spesso il tipo tra formati simili:
    /// in quel caso vale quello reale. Nullo solo se la firma dimostra un'altra categoria: ciò che
    /// non si riconosce si accetta com'è stato dichiarato e lo giudica il worker.
    /// </summary>
    public static string? Riconosci(ReadOnlySpan<byte> inizio, string dichiarato, string nome)
    {
        if (dichiarato.StartsWith("video/", StringComparison.Ordinal))
        {
            return dichiarato;
        }

        // ZIP e OLE sono contenitori. Un file di Office protetto da password è OLE anche se si chiama docx.
        if (inizio.StartsWith("PK\u0003\u0004"u8) || inizio.StartsWith((ReadOnlySpan<byte>)[0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1]))
        {
            return dichiarato is Docx or Xlsx ? dichiarato
                : Supportato(dichiarato) && CategoriaDi(dichiarato) != Categoria.Documento ? null
                : EstensioneNome(nome) switch { "docx" => Docx, "xlsx" => Xlsx, _ => dichiarato };
        }

        var reale = DaFirma(inizio, dichiarato);
        if (reale is not null)
        {
            return !Supportato(dichiarato) || CategoriaDi(reale) == CategoriaDi(dichiarato) ? reale : null;
        }

        return !Supportato(dichiarato) && EstensioneNome(nome) == "txt" && SembraTesto(inizio) ? Testo : dichiarato;
    }

    private static string? DaFirma(ReadOnlySpan<byte> inizio, string dichiarato)
    {
        var audio = CategoriaDi(dichiarato) == Categoria.Audio;

        // Alcuni programmi scrivono qualcosa prima dell'intestazione del PDF, che va cercata nel primo KB.
        var posizionePdf = inizio[..Math.Min(inizio.Length, 1024)].IndexOf("%PDF-"u8);
        if (posizionePdf == 0 || (posizionePdf > 0 && dichiarato == Pdf))
        {
            return Pdf;
        }

        if (inizio.StartsWith((ReadOnlySpan<byte>)[0xFF, 0xD8, 0xFF]))
        {
            return "image/jpeg";
        }

        if (inizio.StartsWith((ReadOnlySpan<byte>)[0x89, (byte)'P', (byte)'N', (byte)'G', 0x0D, 0x0A, 0x1A, 0x0A]))
        {
            return "image/png";
        }

        if (inizio.StartsWith("OggS"u8))
        {
            return "audio/ogg";
        }

        if (inizio.StartsWith("#!AMR"u8))
        {
            return "audio/amr";
        }

        if (inizio.Length >= 12 && inizio.StartsWith("RIFF"u8))
        {
            var forma = inizio[8..12];
            return forma.SequenceEqual("WEBP"u8) ? "image/webp" : forma.SequenceEqual("WAVE"u8) ? "audio/wav" : null;
        }

        if (inizio.Length >= 12 && inizio[4..8].SequenceEqual("ftyp"u8))
        {
            var marca = System.Text.Encoding.ASCII.GetString(inizio[8..12]);
            return marca is "heic" or "heix" or "heim" or "heis" or "hevc" or "hevx" or "mif1" or "msf1" ? "image/heic"
                : audio || marca is "M4A " or "M4B " ? "audio/mp4"
                : null;
        }

        // Firme di due o tre byte: troppo deboli se nessuno ha detto che è un audio.
        return !audio || inizio.Length < 3 ? null
            : inizio.StartsWith("ID3"u8) ? "audio/mpeg"
            : inizio[0] != 0xFF ? null
            : (inizio[1] & 0xF6) == 0xF0 ? "audio/aac"
            : (inizio[1] & 0xE6) == 0xE2 ? "audio/mpeg"
            : null;
    }

    /// <summary>Un testo non contiene byte nulli, tranne in UTF-16, che si riconosce dai primi due.</summary>
    private static bool SembraTesto(ReadOnlySpan<byte> inizio) =>
        !inizio.Contains((byte)0) || inizio is [0xFF, 0xFE, ..] or [0xFE, 0xFF, ..];

    private static string EstensioneNome(string nome) =>
        nome.LastIndexOf('.') is >= 0 and var punto ? nome[(punto + 1)..].ToLowerInvariant() : "";
}
