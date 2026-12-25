using System.Buffers.Binary;
using Foresta.Application;
using Foresta.Domain;

namespace Foresta.Worker.Lettura;

/// <summary>
/// Durata di un audio e, per gli M4A, il cambio di contenitore. Conta i pacchetti e non si fida di ciò che il file
/// dichiara, perché la durata decide se inviarlo e quanto prenotare. Non decodifica nulla: è solo codice gestito, che
/// scorre il file una volta, quindi non serve il processo separato di <see cref="LetturaIsolata"/>.
/// </summary>
public sealed class LettoreAudio : ILetturaAudio
{
    private static readonly int[] FrequenzeAac = [96_000, 88_200, 64_000, 48_000, 44_100, 32_000, 24_000, 22_050, 16_000, 12_000, 11_025, 8_000, 7_350];

    /// <summary>Byte di ogni blocco di 20 millisecondi, compreso il primo. 0: il blocco non esiste.</summary>
    private static readonly int[] BlocchiAmr = [13, 14, 16, 18, 20, 21, 27, 32, 6, 0, 0, 0, 0, 0, 1, 1];
    private static readonly int[] BlocchiAmrLarga = [18, 24, 33, 37, 41, 47, 51, 59, 61, 6, 0, 0, 0, 0, 1, 1];

    private static readonly int[] KbitMp3Primo = [0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320];
    private static readonly int[] KbitMp3Secondo = [0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160];

    public async Task<AudioLetto> Leggi(string mime, Stream file, CancellationToken annulla)
    {
        using var memoria = new MemoryStream();
        await file.CopyToAsync(memoria, annulla);
        var dati = memoria.GetBuffer().AsMemory(0, (int)memoria.Length);
        try
        {
            var letto = mime switch
            {
                "audio/ogg" => new AudioLetto(mime, dati, Ogg(dati.Span)),
                "audio/mp4" => M4a(dati),
                "audio/mpeg" => new AudioLetto(mime, dati, Mp3(dati.Span)),
                "audio/aac" => new AudioLetto(mime, dati, Aac(dati.Span)),
                "audio/wav" => new AudioLetto(mime, dati, Wav(dati.Span)),
                "audio/amr" => new AudioLetto(mime, dati, Amr(dati.Span)),
                _ => throw Illeggibile(),
            };
            return letto.Durata > TimeSpan.Zero ? letto : throw Illeggibile();
        }
        catch (Exception e) when (e is ArgumentException or IndexOutOfRangeException or OverflowException)
        {
            // Una misura scritta nel file porta fuori dal file.
            throw Illeggibile();
        }
    }

    private static FileNonLeggibile Illeggibile() => new(ErroreElaborazione.FileIlleggibile);

    private static uint Grande(ReadOnlySpan<byte> dati, int da) => BinaryPrimitives.ReadUInt32BigEndian(dati[da..]);

    private static uint Piccolo(ReadOnlySpan<byte> dati, int da) => BinaryPrimitives.ReadUInt32LittleEndian(dati[da..]);

    /// <summary>In Opus ogni pacchetto dice quanto dura (RFC 6716, 3.1). Per Vorbis e Speex c'è solo la posizione dell'ultima pagina.</summary>
    private static TimeSpan Ogg(ReadOnlySpan<byte> dati)
    {
        var (opus, posizione, frequenza) = (TimeSpan.Zero, 0L, 0u);
        for (var pagina = 0; pagina + 27 <= dati.Length && dati[pagina..].StartsWith("OggS"u8);)
        {
            var segmenti = dati[pagina + 26];
            var inizio = pagina + 27 + segmenti;
            if (inizio > dati.Length)
            {
                break;
            }

            posizione = Math.Max(posizione, BinaryPrimitives.ReadInt64LittleEndian(dati[(pagina + 6)..]));
            var nuovo = (dati[pagina + 5] & 1) == 0;
            var da = inizio;
            foreach (var lungo in dati[(pagina + 27)..inizio])
            {
                if (nuovo && lungo > 0 && da < dati.Length)
                {
                    var pacchetto = dati[da..Math.Min(da + lungo, dati.Length)];
                    if (pacchetto.StartsWith("\u0001vorbis"u8))
                    {
                        frequenza = Piccolo(pacchetto, 12);
                    }
                    else if (pacchetto.StartsWith("Speex   "u8))
                    {
                        frequenza = Piccolo(pacchetto, 36);
                    }
                    else if (frequenza == 0 && !pacchetto.StartsWith("Opus"u8))
                    {
                        opus += Opus(pacchetto);
                    }
                }

                nuovo = lungo < 255;
                da += lungo;
            }

            pagina = da;
        }

        // Senza intestazione non si sa che cosa siano i pacchetti.
        return frequenza > 0 ? TimeSpan.FromSeconds((double)posizione / frequenza) : dati.IndexOf("OpusHead"u8) is >= 0 and < 1024 ? opus : throw Illeggibile();
    }

    private static TimeSpan Opus(ReadOnlySpan<byte> pacchetto)
    {
        var tipo = pacchetto[0] >> 3;
        var millisecondi = tipo switch
        {
            < 12 => new[] { 10, 20, 40, 60 }[tipo & 3],
            < 16 => new[] { 10, 20 }[tipo & 1],
            _ => new[] { 2.5, 5, 10, 20 }[tipo & 3],
        };
        var quanti = (pacchetto[0] & 3) switch { 0 => 1, 3 => pacchetto.Length > 1 ? pacchetto[1] & 0x3F : 0, _ => 2 };

        // Un pacchetto non può superare 120 millisecondi.
        return TimeSpan.FromMilliseconds(Math.Min(quanti * millisecondi, 120));
    }

    private static TimeSpan Wav(ReadOnlySpan<byte> dati)
    {
        var alSecondo = 0L;
        for (var da = 12; da + 8 <= dati.Length;)
        {
            var lungo = Piccolo(dati, da + 4);
            var corpo = da + 8;
            if (dati[da..].StartsWith("fmt "u8))
            {
                var (formato, canali, frequenza, dichiarati, bit) = (Piccolo(dati, corpo) & 0xFFFF, Piccolo(dati, corpo) >> 16, Piccolo(dati, corpo + 4), Piccolo(dati, corpo + 8), Piccolo(dati, corpo + 12) >> 16);

                // PCM, virgola mobile, A-law e mu-law: si calcola. Per i formati compressi vale ciò che c'è scritto.
                alSecondo = formato is 1 or 3 or 6 or 7 or 0xFFFE ? canali * (long)frequenza * bit / 8 : dichiarati;
            }
            else if (dati[da..].StartsWith("data"u8))
            {
                // Chi registra senza tornare indietro lascia una lunghezza finta: conta ciò che c'è.
                return alSecondo > 0 ? TimeSpan.FromSeconds((double)(dati.Length - corpo) / alSecondo) : throw Illeggibile();
            }

            da = checked((int)(corpo + lungo + (lungo & 1)));
        }

        throw Illeggibile();
    }

    private static TimeSpan Amr(ReadOnlySpan<byte> dati)
    {
        var larga = dati.StartsWith("#!AMR-WB\n"u8);
        if (!larga && !dati.StartsWith("#!AMR\n"u8))
        {
            throw Illeggibile();
        }

        var (blocchi, da) = (0L, larga ? 9 : 6);
        while (da < dati.Length && (larga ? BlocchiAmrLarga : BlocchiAmr)[(dati[da] >> 3) & 15] is > 0 and var lungo)
        {
            blocchi++;
            da += lungo;
        }

        return TimeSpan.FromMilliseconds(blocchi * 20);
    }

    private static TimeSpan Mp3(ReadOnlySpan<byte> dati)
    {
        var secondi = 0.0;
        for (var da = DopoId3(dati); da + 4 <= dati.Length;)
        {
            // Una firma di pochi bit può capitare ovunque: vale se subito dopo ce n'è un'altra uguale.
            if (BloccoMp3(dati[da..]) is not { } blocco
                || (da + blocco.Byte + 4 <= dati.Length && (BloccoMp3(dati[(da + blocco.Byte)..]) is not { } dopo || dopo.Tipo != blocco.Tipo)))
            {
                da++;
                continue;
            }

            secondi += blocco.Secondi;
            da += blocco.Byte;
        }

        return TimeSpan.FromSeconds(secondi);
    }

    private static (int Tipo, int Byte, double Secondi)? BloccoMp3(ReadOnlySpan<byte> dati)
    {
        var (versione, strato, kbit, passo) = ((dati[1] >> 3) & 3, (dati[1] >> 1) & 3, dati[2] >> 4, (dati[2] >> 2) & 3);
        if (dati[0] != 0xFF || dati[1] < 0xE0 || versione == 1 || kbit is 0 or 15 || passo == 3)
        {
            return null;
        }

        // Solo lo strato III: è ciò che si chiama MP3.
        if (strato != 1)
        {
            return null;
        }

        var prima = versione == 3;
        var frequenza = new[] { 44_100, 48_000, 32_000 }[passo] / (prima ? 1 : versione == 2 ? 2 : 4);
        var campioni = prima ? 1152 : 576;
        var lungo = (campioni / 8 * (prima ? KbitMp3Primo : KbitMp3Secondo)[kbit] * 1000 / frequenza) + ((dati[2] >> 1) & 1);
        return ((versione * 4) + passo, lungo, (double)campioni / frequenza);
    }

    private static TimeSpan Aac(ReadOnlySpan<byte> dati)
    {
        var secondi = 0.0;
        for (var da = DopoId3(dati); da + 7 <= dati.Length;)
        {
            if (BloccoAac(dati[da..]) is not { } blocco
                || (da + blocco.Byte + 7 <= dati.Length && (BloccoAac(dati[(da + blocco.Byte)..]) is not { } dopo || dopo.Tipo != blocco.Tipo)))
            {
                da++;
                continue;
            }

            secondi += blocco.Secondi;
            da += blocco.Byte;
        }

        return TimeSpan.FromSeconds(secondi);
    }

    private static (int Tipo, int Byte, double Secondi)? BloccoAac(ReadOnlySpan<byte> dati)
    {
        var frequenza = (dati[2] >> 2) & 15;
        var lungo = ((dati[3] & 3) << 11) | (dati[4] << 3) | (dati[5] >> 5);
        return dati[0] == 0xFF && (dati[1] & 0xF6) == 0xF0 && frequenza < FrequenzeAac.Length && lungo > 7
            ? (frequenza, lungo, 1024.0 * ((dati[6] & 3) + 1) / FrequenzeAac[frequenza])
            : null;
    }

    private static int DopoId3(ReadOnlySpan<byte> dati)
    {
        var da = 0;
        while (da + 10 <= dati.Length && dati[da..].StartsWith("ID3"u8))
        {
            da += 10 + ((dati[da + 6] & 127) << 21 | (dati[da + 7] & 127) << 14 | (dati[da + 8] & 127) << 7 | (dati[da + 9] & 127));
        }

        return da;
    }

    /// <summary>
    /// L'M4A non è tra i formati del servizio, l'AAC sì: sono gli stessi pacchetti in un altro contenitore, quindi si
    /// spostano senza decodificarli. Se dentro c'è altro si invia com'è, e giudica il servizio.
    /// </summary>
    private static AudioLetto M4a(ReadOnlyMemory<byte> memoria)
    {
        var dati = memoria.Span;
        var film = Riquadri(dati, 0..dati.Length).FirstOrDefault(r => r.Tipo == "moov").Dentro;
        foreach (var (_, traccia) in Riquadri(dati, film).Where(r => r.Tipo == "trak"))
        {
            var media = Dentro(dati, traccia, "mdia");
            var chi = Dentro(dati, media, "hdlr");
            if (chi.Equals(default) || !dati[chi][8..].StartsWith("soun"u8))
            {
                continue;
            }

            var tabella = Dentro(dati, Dentro(dati, media, "minf"), "stbl");
            if (Pacchetti(dati, tabella) is { Count: > 0 } pacchetti && Configurazione(dati, Dentro(dati, tabella, "stsd")) is { } aac)
            {
                var durata = TimeSpan.FromSeconds(1024.0 * pacchetti.Count / FrequenzeAac[aac.Frequenza]);
                return new AudioLetto("audio/aac", InAdts(dati, pacchetti, aac), durata);
            }

            // Altri codec: la durata è quella scritta accanto a ogni pacchetto.
            var (tempi, scala) = (Dentro(dati, tabella, "stts"), Dentro(dati, media, "mdhd"));
            if (tempi.Equals(default) || scala.Equals(default))
            {
                break;
            }

            var alSecondo = Grande(dati, scala.Start.Value + (dati[scala.Start] == 0 ? 12 : 20));
            var totale = 0.0;
            for (var i = 0; i < Grande(dati, tempi.Start.Value + 4) && tempi.Start.Value + 16 + (i * 8) <= tempi.End.Value; i++)
            {
                totale += (double)Grande(dati, tempi.Start.Value + 8 + (i * 8)) * Grande(dati, tempi.Start.Value + 12 + (i * 8));
            }

            return new AudioLetto("audio/mp4", memoria, alSecondo > 0 ? TimeSpan.FromSeconds(totale / alSecondo) : TimeSpan.Zero);
        }

        throw Illeggibile();
    }

    private static Range Dentro(ReadOnlySpan<byte> dati, Range padre, string tipo) => Riquadri(dati, padre).FirstOrDefault(r => r.Tipo == tipo).Dentro;

    private static List<(string Tipo, Range Dentro)> Riquadri(ReadOnlySpan<byte> dati, Range padre)
    {
        var trovati = new List<(string, Range)>();
        var fine = padre.End.Value;
        for (long da = padre.Start.Value; da + 8 <= fine;)
        {
            var (inizio, lungo) = ((int)da + 8, (long)Grande(dati, (int)da));
            if (lungo == 1)
            {
                lungo = checked((long)BinaryPrimitives.ReadUInt64BigEndian(dati[inizio..]));
                inizio += 8;
            }

            // Zero: fino alla fine. Un file tagliato può dichiarare più di ciò che ha.
            var termine = lungo == 0 ? fine : Math.Min(da + lungo, fine);
            if (termine < inizio)
            {
                break;
            }

            trovati.Add((System.Text.Encoding.Latin1.GetString(dati.Slice((int)da + 4, 4)), inizio..(int)termine));
            da = termine;
        }

        return trovati;
    }

    /// <summary>Dove sta ogni pacchetto. Nullo se non ci stanno tutti nel file: ripetendoli diventerebbe enorme.</summary>
    private static List<(int Da, int Byte)>? Pacchetti(ReadOnlySpan<byte> dati, Range tabella)
    {
        var (misure, gruppi, larghi) = (Dentro(dati, tabella, "stsz"), Dentro(dati, tabella, "stsc"), Dentro(dati, tabella, "co64"));
        var posizioni = larghi.Equals(default) ? Dentro(dati, tabella, "stco") : larghi;
        if (misure.Equals(default) || gruppi.Equals(default) || posizioni.Equals(default))
        {
            return null;
        }

        var (uguali, quanti) = (Grande(dati, misure.Start.Value + 4), Grande(dati, misure.Start.Value + 8));
        var (righe, blocchi) = (Grande(dati, gruppi.Start.Value + 4), Grande(dati, posizioni.Start.Value + 4));
        var trovati = new List<(int, int)>();
        var (riga, totale) = (0, 0L);
        for (var blocco = 0; blocco < blocchi && trovati.Count < quanti; blocco++)
        {
            while (riga + 1 < righe && Grande(dati, gruppi.Start.Value + 8 + ((riga + 1) * 12)) <= blocco + 1)
            {
                riga++;
            }

            var da = larghi.Equals(default)
                ? Grande(dati, posizioni.Start.Value + 8 + (blocco * 4))
                : checked((long)BinaryPrimitives.ReadUInt64BigEndian(dati[(posizioni.Start.Value + 8 + (blocco * 8))..]));
            var nelBlocco = Grande(dati, gruppi.Start.Value + 12 + (riga * 12));
            for (var i = 0; i < nelBlocco && trovati.Count < quanti; i++)
            {
                var lungo = uguali > 0 ? uguali : Grande(dati, misure.Start.Value + 12 + (trovati.Count * 4));
                totale += Math.Max(lungo, 1);
                if (totale > dati.Length || da + lungo > dati.Length)
                {
                    return null;
                }

                trovati.Add(((int)da, (int)lungo));
                da += lungo;
            }
        }

        return trovati;
    }

    /// <summary>Da `esds` (ISO 14496-1): i primi bit della configurazione dicono profilo, frequenza e canali.</summary>
    private static (int Profilo, int Frequenza, int Canali)? Configurazione(ReadOnlySpan<byte> dati, Range descrizioni)
    {
        var (_, voce) = Riquadri(dati, (descrizioni.Start.Value + 8)..Math.Max(descrizioni.End.Value, descrizioni.Start.Value + 8)).FirstOrDefault(r => r.Tipo == "mp4a");
        if (voce.Equals(default))
        {
            return null;
        }

        var esds = Dentro(dati, (voce.Start.Value + 28)..Math.Max(voce.End.Value, voce.Start.Value + 28), "esds");
        if (esds.Equals(default))
        {
            return null;
        }

        var da = esds.Start.Value + 4;
        if (!Descrittore(dati, ref da, 3))
        {
            return null;
        }

        var opzioni = dati[da + 2];
        da += 3 + ((opzioni & 0x80) != 0 ? 2 : 0) + ((opzioni & 0x40) != 0 ? 1 + dati[da + 3] : 0) + ((opzioni & 0x20) != 0 ? 2 : 0);
        if (!Descrittore(dati, ref da, 4) || dati[da] is not (0x40 or 0x67))
        {
            return null;
        }

        da += 13;
        if (!Descrittore(dati, ref da, 5))
        {
            return null;
        }

        var bit = Grande(dati, da);
        int Bit(int inizio, int quanti) => (int)(bit << inizio >> (32 - quanti));
        var (profilo, frequenza, canali) = (Bit(0, 5), Bit(5, 4), Bit(9, 4));

        // HE-AAC: la parte di base è AAC normale, e i pacchetti portano con sé il resto.
        profilo = profilo is 5 or 29 ? Bit(17, 5) : profilo;
        return profilo is >= 1 and <= 4 && frequenza < FrequenzeAac.Length && canali is >= 1 and <= 7 ? (profilo, frequenza, canali) : null;
    }

    private static bool Descrittore(ReadOnlySpan<byte> dati, ref int da, byte tipo)
    {
        if (dati[da++] != tipo)
        {
            return false;
        }

        // La lunghezza occupa da uno a quattro byte.
        while ((dati[da++] & 0x80) != 0)
        {
        }

        return true;
    }

    private static byte[] InAdts(ReadOnlySpan<byte> dati, List<(int Da, int Byte)> pacchetti, (int Profilo, int Frequenza, int Canali) aac)
    {
        const int Intestazione = 7;
        var uscita = new byte[pacchetti.Sum(p => (long)p.Byte + Intestazione)];
        var a = 0;
        foreach (var (da, quanti) in pacchetti)
        {
            var lungo = quanti + Intestazione;
            if (lungo > 0x1FFF)
            {
                throw Illeggibile();
            }

            uscita[a] = 0xFF;
            uscita[a + 1] = 0xF1;
            uscita[a + 2] = (byte)(((aac.Profilo - 1) << 6) | (aac.Frequenza << 2) | (aac.Canali >> 2));
            uscita[a + 3] = (byte)(((aac.Canali & 3) << 6) | (lungo >> 11));
            uscita[a + 4] = (byte)(lungo >> 3);
            uscita[a + 5] = (byte)(((lungo & 7) << 5) | 0x1F);
            uscita[a + 6] = 0xFC;
            dati.Slice(da, quanti).CopyTo(uscita.AsSpan(a + Intestazione));
            a += lungo;
        }

        return uscita;
    }
}
