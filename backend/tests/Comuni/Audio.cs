using System.Buffers.Binary;
using System.Text;

namespace Foresta.Prove;

/// <summary>Registrazioni inventate: contenitori veri con pacchetti finti, costruiti al momento.</summary>
internal static class Audio
{
    /// <summary>
    /// Opus in Ogg, a pacchetti da 120 millisecondi. In fondo ciò che la trascrizione simulata "sentirà", una battuta
    /// per riga, per esempio "75|Poi il pane".
    /// </summary>
    public static byte[] Ogg(TimeSpan durata, params string[] battute)
    {
        using var file = new MemoryStream();
        Pagina(file, 0, [[.. "OpusHead"u8, 1, 1, 0, 0, .. new byte[7]]]);
        Pagina(file, 0, [[.. "OpusTags"u8, .. Guid.NewGuid().ToByteArray()]]);
        for (var restano = (int)(durata.TotalMilliseconds / 120); restano > 0; restano -= 255)
        {
            Pagina(file, long.MaxValue, [.. Enumerable.Repeat<byte[]>([0b00011_011, 2, 7], Math.Min(restano, 255))]);
        }

        file.Write(Testo(battute));
        return file.ToArray();
    }

    public static void Pagina(MemoryStream file, long posizione, byte[][] pacchetti, bool continua = false, int flusso = 0)
    {
        var intestazione = new byte[27];
        "OggS"u8.CopyTo(intestazione);
        intestazione[5] = (byte)(continua ? 1 : 0);
        BinaryPrimitives.WriteInt64LittleEndian(intestazione.AsSpan(6), posizione);
        BinaryPrimitives.WriteInt32LittleEndian(intestazione.AsSpan(14), flusso);
        intestazione[26] = (byte)pacchetti.Length;
        byte[] pagina = [.. intestazione, .. pacchetti.Select(p => (byte)p.Length), .. pacchetti.SelectMany(p => p)];
        BinaryPrimitives.WriteUInt32LittleEndian(pagina.AsSpan(22), Controllo(pagina));
        file.Write(pagina);
    }

    /// <summary>Bit per bit, come lo descrive RFC 3533: è lento, ma non è lo stesso codice di chi legge.</summary>
    private static uint Controllo(byte[] pagina)
    {
        var resto = 0u;
        foreach (var valore in pagina)
        {
            resto ^= (uint)valore << 24;
            for (var bit = 0; bit < 8; bit++)
            {
                resto = (resto & 0x8000_0000) != 0 ? (resto << 1) ^ 0x04C1_1DB7 : resto << 1;
            }
        }

        return resto;
    }

    public static byte[] Testo(params string[] battute) => battute.Length == 0 ? [] : Encoding.UTF8.GetBytes($"TESTO-SIMULATO:{string.Join('\n', battute)}");

    /// <summary>AAC a 44,1 kHz, un canale, in un M4A: i pacchetti stanno a due a due, l'ultimo gruppo può averne uno.</summary>
    /// <param name="descrizione">Al posto di `mp4a`, per un altro codec. `alac` ha 4096 campioni a pacchetto.</param>
    public static byte[] M4a(byte[][] pacchetti, string descrizione = "mp4a", byte[]? configurazione = null, uint? misuraFinta = null, bool stessoPosto = false, bool dueTracce = false)
    {
        const int Testa = 24;
        byte[] dati = [.. pacchetti.Take(stessoPosto ? 2 : int.MaxValue).SelectMany(p => p)];
        var gruppi = pacchetti.Chunk(2).ToList();
        var posizione = (uint)(Testa + 8);
        List<uint> posizioni = [];
        foreach (var gruppo in gruppi)
        {
            posizioni.Add(posizione);
            posizione += stessoPosto ? 0 : (uint)gruppo.Sum(p => p.Length);
        }

        var esds = Riquadro("esds", [0, 0, 0, 0, 3, 0x80, 0x80, 25, 0, 1, 0, 4, 17, 0x40, .. new byte[12], 5, 2, .. configurazione ?? [0x12, 0x08]]);
        var voce = Riquadro(descrizione, [.. new byte[28], .. descrizione == "alac" ? Riquadro("alac", Numeri(0, 4096, 0x0010_280A, 0x0E01_00FF, 0, 0, 44_100)) : esds]);
        var pieno = pacchetti.Length / 2;
        var tabella = Riquadro("stbl",
        [
            .. Riquadro("stsd", [.. Numeri(0, 1), .. voce]),
            .. Riquadro("stts", Numeri(0, 1, (uint)pacchetti.Length, 1024)),
            .. Riquadro("stsc", pacchetti.Length % 2 == 0 ? Numeri(0, 1, 1, 2, 1) : Numeri(0, 2, 1, 2, 1, (uint)pieno + 1, 1, 1)),
            .. Riquadro("stsz", misuraFinta is { } misura ? Numeri(0, misura, 4_000_000_000) : [.. Numeri(0, 0, (uint)pacchetti.Length), .. Numeri([.. pacchetti.Select(p => (uint)p.Length)])]),
            .. Riquadro("stco", [.. Numeri(0, (uint)posizioni.Count), .. Numeri([.. posizioni])]),
        ]);
        var media = Riquadro("mdia",
        [
            .. Riquadro("mdhd", Numeri(0, 0, 0, 44_100, 999, 0)),
            .. Riquadro("hdlr", [.. Numeri(0, 0), .. "soun"u8, .. new byte[12]]),
            .. Riquadro("minf", tabella),
        ]);
        var traccia = Riquadro("trak", media);
        return [.. Riquadro("ftyp", [.. "M4A "u8, .. new byte[12]]), .. Riquadro("mdat", dati), .. Riquadro("moov", [.. Riquadro("mvhd", new byte[100]), .. traccia, .. dueTracce ? traccia : []])];
    }

    public static byte[] Riquadro(string tipo, byte[] dentro) => [.. Numeri((uint)dentro.Length + 8), .. Encoding.ASCII.GetBytes(tipo), .. dentro];

    private static byte[] Numeri(params uint[] numeri)
    {
        var byteGrandi = new byte[numeri.Length * 4];
        for (var i = 0; i < numeri.Length; i++)
        {
            BinaryPrimitives.WriteUInt32BigEndian(byteGrandi.AsSpan(i * 4), numeri[i]);
        }

        return byteGrandi;
    }
}
