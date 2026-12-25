using System.Buffers.Binary;
using Foresta.Application;
using Foresta.Domain;

namespace Foresta.Worker.Lettura;

/// <param name="Dati">Solo se l'audio è stato spostato in un altro formato, sempre AAC.</param>
/// <param name="Massima">Quanto può durare al più: è la durata, dove si misura.</param>
internal sealed record AudioMisurato(byte[]? Dati, TimeSpan Durata, TimeSpan Massima);

/// <summary>
/// Durata di un audio e, per gli M4A, il cambio di contenitore. Conta i pacchetti e non si fida di ciò che il file
/// dichiara, perché la durata decide se inviarlo e quanto prenotare. Dove non può contare stima di più, mai di meno, e
/// ciò che non sa misurare è illeggibile. Gira nel processo figlio di <see cref="LetturaIsolata"/>, come ogni lettura.
/// </summary>
internal static class LettoreAudio
{
    /// <summary>[A] Byte estranei in tutto il file, per esempio un'etichetta in fondo: oltre, si rifiuta.</summary>
    private const int MassimoEstranei = 64 * 1024;

    /// <summary>[A] Un'etichetta iniziale può avere dentro una copertina.</summary>
    private const int MassimaEtichetta = 10 * 1024 * 1024;

    /// <summary>[A] Riquadri di un M4A o di un WAV allo stesso livello.</summary>
    private const int MassimoRiquadri = 4096;

    /// <summary>[A] Pacchetti di un M4A: oltre dieci ore. Spostandoli, ognuno prende 7 byte in più.</summary>
    private const int MassimoPacchetti = 2_000_000;

    /// <summary>Di quanto un M4A può crescere diventando AAC.</summary>
    public const int MassimaCrescita = MassimoPacchetti * Intestazione;

    private const int Intestazione = 7;

    private static readonly int[] FrequenzeAac = [96_000, 88_200, 64_000, 48_000, 44_100, 32_000, 24_000, 22_050, 16_000, 12_000, 11_025, 8_000, 7_350];

    /// <summary>Byte di ogni blocco di 20 millisecondi, compreso il primo. 0: il blocco non esiste.</summary>
    private static readonly int[] BlocchiAmr = [13, 14, 16, 18, 20, 21, 27, 32, 6, 0, 0, 0, 0, 0, 1, 1];
    private static readonly int[] BlocchiAmrLarga = [18, 24, 33, 37, 41, 47, 51, 59, 61, 6, 0, 0, 0, 0, 1, 1];

    private static readonly int[] KbitMp3Primo = [0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320];
    private static readonly int[] KbitMp3Secondo = [0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160];

    /// <exception cref="FileNonLeggibile" />
    public static AudioMisurato Leggi(string mime, ReadOnlySpan<byte> dati)
    {
        try
        {
            var letto = mime switch
            {
                "audio/ogg" => Ogg(dati),
                "audio/mp4" => M4a(dati),
                "audio/mpeg" => Blocchi(dati, BloccoMp3, 1000),
                "audio/aac" => Blocchi(dati, BloccoAac, 57),
                "audio/wav" => Misurato(Wav(dati)),
                "audio/amr" => Misurato(Amr(dati)),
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

    private static AudioMisurato Misurato(double secondi) => new(null, TimeSpan.FromSeconds(secondi), TimeSpan.FromSeconds(secondi));

    private static FileNonLeggibile Illeggibile() => new(ErroreElaborazione.FileIlleggibile);

    private static uint Grande(ReadOnlySpan<byte> dati, int da) => BinaryPrimitives.ReadUInt32BigEndian(dati[da..]);

    private static uint Piccolo(ReadOnlySpan<byte> dati, int da) => BinaryPrimitives.ReadUInt32LittleEndian(dati[da..]);

    /// <summary>
    /// Il codec è quello del primo pacchetto. In Opus ogni pacchetto dice quanto dura (RFC 6716, 3.1) e in Speex durano
    /// tutti uguale. In Vorbis si sa solo tra quanto e quanto: la posizione dichiarata deve starci, e si conta il massimo.
    /// </summary>
    private static AudioMisurato Ogg(ReadOnlySpan<byte> dati)
    {
        var (contati, posizione, pacchetti, suonati, estranei, firme) = (TimeSpan.Zero, 0L, 0L, 0L, 0, 0);
        var primo = ReadOnlySpan<byte>.Empty;
        var nuovo = true;
        for (var pagina = 0; pagina < dati.Length;)
        {
            if (PaginaOgg(dati[pagina..], ref firme) is not { } lunga)
            {
                // Senza una pagina intera e con il controllo giusto nessuno può suonare ciò che c'è qui.
                var prossima = dati[(pagina + 1)..].IndexOf("OggS"u8);
                var saltati = prossima < 0 ? dati.Length - pagina : prossima + 1;
                (pagina, estranei) = (pagina + saltati, estranei + saltati);
                if (estranei > MassimoEstranei || primo.IsEmpty)
                {
                    throw Illeggibile();
                }

                nuovo = true;
                continue;
            }

            var segmenti = dati[pagina + 26];
            var da = pagina + 27 + segmenti;
            if (primo.IsEmpty)
            {
                primo = dati[da..(pagina + lunga)];
            }
            else if (Piccolo(dati, pagina + 14) != Piccolo(dati, 14))
            {
                // Più flussi insieme, o uno dopo l'altro: una registrazione non li ha.
                throw Illeggibile();
            }

            posizione = Math.Max(posizione, BinaryPrimitives.ReadInt64LittleEndian(dati[(pagina + 6)..]));
            nuovo |= (dati[pagina + 5] & 1) == 0;
            foreach (var lungo in dati[(pagina + 27)..(pagina + 27 + segmenti)])
            {
                if (nuovo)
                {
                    var pacchetto = dati.Slice(da, lungo);
                    contati += pacchetti < 2 && pacchetto.StartsWith("Opus"u8) ? TimeSpan.Zero : Opus(pacchetto);
                    pacchetti++;

                    // Solo in Vorbis un primo byte dispari dice che non è suono (Vorbis I, 4.3.1).
                    suonati += lungo == 0 || (pacchetto[0] & 1) == 0 ? 1 : 0;
                }

                nuovo = lungo < 255;
                da += lungo;
            }

            pagina += lunga;
        }

        return primo.StartsWith("OpusHead"u8) ? Misurato(contati.TotalSeconds)
            : primo.StartsWith("Speex   "u8) ? Misurato(pacchetti * Speex(primo))
            : primo.StartsWith("\u0001vorbis"u8) ? Vorbis(primo, suonati, posizione)
            : throw Illeggibile();
    }

    /// <summary>Byte della pagina, nullo se non è intera e giusta (RFC 3533, 6).</summary>
    private static int? PaginaOgg(ReadOnlySpan<byte> dati, ref int firme)
    {
        if (dati.Length < 27 || !dati.StartsWith("OggS"u8) || dati[4] != 0 || dati.Length < 27 + dati[26])
        {
            return null;
        }

        var lunga = 27 + dati[26];
        foreach (var lungo in dati[27..lunga])
        {
            lunga += lungo;
        }

        if (lunga > dati.Length)
        {
            return null;
        }

        var controllo = 0u;
        for (var i = 0; i < lunga; i++)
        {
            controllo = (controllo << 8) ^ ControlloOgg[(controllo >> 24) ^ (i is >= 22 and < 26 ? 0u : dati[i])];
        }

        // Ogni firma falsa fa rileggere fino a 64 KB.
        return controllo == Piccolo(dati, 22) ? lunga : ++firme > 100 ? throw Illeggibile() : null;
    }

    private static readonly uint[] ControlloOgg =
        [.. Enumerable.Range(0, 256).Select(i => Enumerable.Range(0, 8).Aggregate((uint)i << 24, (r, _) => (r << 1) ^ ((r >> 31) * 0x04C1_1DB7)))];

    /// <summary>Secondi di un pacchetto: blocchi da 20 millisecondi, o di più se la frequenza dichiarata è più bassa di quella del suo modo.</summary>
    private static double Speex(ReadOnlySpan<byte> primo)
    {
        var (frequenza, modo, blocchi) = (Piccolo(primo, 36), Piccolo(primo, 40), Piccolo(primo, 64));
        return modo <= 2 && frequenza is >= 6_000 and <= 48_000 && blocchi is >= 1 and <= 100
            ? blocchi * Math.Max(0.02, (160 << (int)modo) / (double)frequenza)
            : throw Illeggibile();
    }

    /// <summary>Un pacchetto dà mezzo blocco, e i blocchi hanno due misure scritte all'inizio (Vorbis I, 4.2.2 e 4.3.8).</summary>
    private static AudioMisurato Vorbis(ReadOnlySpan<byte> primo, long pacchetti, long posizione)
    {
        var (frequenza, corto, largo) = (Piccolo(primo, 12), primo[28] & 15, primo[28] >> 4);
        if (frequenza is < 6_000 or > 192_000 || corto < 6 || largo > 13 || corto > largo)
        {
            throw Illeggibile();
        }

        // Il primo pacchetto non dà suono, e in fondo se ne può tagliare un pezzo.
        var (minimo, massimo) = ((pacchetti - 1) * (1L << (corto - 1)), pacchetti * (1L << (largo - 1)));
        return pacchetti > 1 && posizione >= minimo - (1L << largo) && posizione <= massimo
            ? new AudioMisurato(null, TimeSpan.FromSeconds((double)posizione / frequenza), TimeSpan.FromSeconds((double)massimo / frequenza))
            : throw Illeggibile();
    }

    private static TimeSpan Opus(ReadOnlySpan<byte> pacchetto)
    {
        var massimo = TimeSpan.FromMilliseconds(120);
        if (pacchetto.IsEmpty)
        {
            return massimo;
        }

        var tipo = pacchetto[0] >> 3;
        var millisecondi = tipo switch
        {
            < 12 => new[] { 10, 20, 40, 60 }[tipo & 3],
            < 16 => new[] { 10, 20 }[tipo & 1],
            _ => new[] { 2.5, 5, 10, 20 }[tipo & 3],
        };
        var quanti = (pacchetto[0] & 3) switch { 0 => 1, 3 => pacchetto.Length > 1 ? pacchetto[1] & 0x3F : 0, _ => 2 };

        // Un pacchetto non può superare 120 millisecondi. Se è sbagliato, nel dubbio vale il massimo.
        return quanti == 0 || quanti * millisecondi > 120 ? massimo : TimeSpan.FromMilliseconds(quanti * millisecondi);
    }

    /// <summary>I byte al secondo dichiarati non contano: si ricavano dal formato, e di un formato non previsto non si sa la durata.</summary>
    private static double Wav(ReadOnlySpan<byte> dati)
    {
        if (!dati.StartsWith("RIFF"u8) || !dati[8..].StartsWith("WAVE"u8))
        {
            throw Illeggibile();
        }

        var alByte = 0.0;
        var da = 12;
        for (var riquadri = 0; da + 8 <= dati.Length && riquadri < MassimoRiquadri; riquadri++)
        {
            var lungo = Piccolo(dati, da + 4);
            var corpo = da + 8;
            if (dati[da..].StartsWith("fmt "u8))
            {
                alByte = alByte == 0 ? SecondiPerByte(dati.Slice(corpo, checked((int)lungo))) : throw Illeggibile();
            }
            else if (dati[da..].StartsWith("data"u8))
            {
                // Chi registra senza tornare indietro lascia una lunghezza finta: conta ciò che c'è.
                return (dati.Length - corpo) * alByte;
            }

            da = checked((int)(corpo + lungo + (lungo & 1)));
        }

        throw Illeggibile();
    }

    private static double SecondiPerByte(ReadOnlySpan<byte> formato)
    {
        var (codice, canali, frequenza) = ((int)(Piccolo(formato, 0) & 0xFFFF), (int)(Piccolo(formato, 0) >> 16), Piccolo(formato, 4));
        var (blocco, bit) = ((int)(Piccolo(formato, 12) & 0xFFFF), (int)(Piccolo(formato, 12) >> 16));
        if (canali is < 1 or > 8 || frequenza is < 6_000 or > 192_000 || blocco == 0)
        {
            throw Illeggibile();
        }

        // Esteso: il codice vero è più avanti.
        codice = codice == 0xFFFE ? (int)(Piccolo(formato, 24) & 0xFFFF) : codice;
        var campioni = codice switch
        {
            // PCM, virgola mobile, A-law e mu-law.
            1 or 3 when bit is 8 or 16 or 24 or 32 or 64 && blocco == canali * bit / 8 => 1,
            6 or 7 when bit == 8 && blocco == canali => 1,

            // ADPCM di Microsoft e IMA, GSM 6.10: in ogni blocco un numero fisso di campioni.
            2 when blocco > 7 * canali => (((blocco / canali) - 7) * 2) + 2,
            17 when blocco > 4 * canali => (((blocco / canali) - 4) * 2) + 1,
            49 when blocco == 65 && canali == 1 => 320,
            _ => throw Illeggibile(),
        };
        return (double)campioni / blocco / frequenza;
    }

    private static double Amr(ReadOnlySpan<byte> dati)
    {
        var larga = dati.StartsWith("#!AMR-WB\n"u8);
        if (!larga && !dati.StartsWith("#!AMR\n"u8))
        {
            throw Illeggibile();
        }

        // I blocchi non hanno una firma: dopo uno sbagliato non si sa più che cosa segua.
        var (blocchi, da) = (0L, larga ? 9 : 6);
        while (da < dati.Length)
        {
            blocchi++;
            da += (larga ? BlocchiAmrLarga : BlocchiAmr)[(dati[da] >> 3) & 15] is > 0 and var lungo ? lungo : throw Illeggibile();
        }

        return blocchi * 0.02;
    }

    private delegate (int Tipo, int Byte, double Secondi)? Blocco(ReadOnlySpan<byte> dati);

    /// <summary>MP3 e AAC: blocchi uno dopo l'altro, ognuno con la sua firma e la sua lunghezza.</summary>
    /// <param name="alSecondo">I meno byte che un secondo può occupare: così si contano quelli che non si riconoscono.</param>
    private static AudioMisurato Blocchi(ReadOnlySpan<byte> dati, Blocco leggi, double alSecondo)
    {
        const int Firma = 7;
        var (secondi, estranei) = (0.0, 0);
        int? tipo = null;
        for (var da = DopoId3(dati); da < dati.Length;)
        {
            // Una firma di pochi bit può capitare ovunque: vale se subito dopo ce n'è un'altra uguale, o se è come quella di prima.
            var blocco = da + Firma <= dati.Length ? leggi(dati[da..]) : null;
            var dopo = da + (blocco?.Byte ?? 0);
            var seguito = blocco is not null && (dopo + Firma > dati.Length || leggi(dati[dopo..])?.Tipo == blocco.Value.Tipo);
            if (blocco is { } vero && (seguito || vero.Tipo == tipo))
            {
                (secondi, tipo) = (secondi + vero.Secondi, vero.Tipo);
                if (seguito)
                {
                    da = dopo;
                    continue;
                }
            }

            // Se dopo un blocco non ne segue uno, può essere falso e averne altri dentro: si cerca anche lì.
            da++;
            if (++estranei > MassimoEstranei)
            {
                throw Illeggibile();
            }
        }

        return new AudioMisurato(null, TimeSpan.FromSeconds(secondi), TimeSpan.FromSeconds(secondi + (secondi > 0 ? estranei / alSecondo : 0)));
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
            da = checked(da + 10 + ((dati[da + 6] & 127) << 21 | (dati[da + 7] & 127) << 14 | (dati[da + 8] & 127) << 7 | (dati[da + 9] & 127)));
            if (da > MassimaEtichetta)
            {
                throw Illeggibile();
            }
        }

        return da;
    }

    /// <summary>
    /// L'M4A non è tra i formati del servizio, l'AAC sì: sono gli stessi pacchetti in un altro contenitore, quindi si
    /// spostano senza decodificarli. L'ALAC, senza perdita, si invia com'è, e giudica il servizio.
    /// </summary>
    private static AudioMisurato M4a(ReadOnlySpan<byte> dati)
    {
        var (film, tracce) = (Riquadri(dati, 0..dati.Length).FirstOrDefault(r => r.Tipo == "moov").Dentro, new List<(Range Tabella, List<(int Da, int Byte)> Pacchetti)>());
        foreach (var (_, traccia) in Riquadri(dati, film).Where(r => r.Tipo == "trak"))
        {
            var media = Dentro(dati, traccia, "mdia");
            var chi = Dentro(dati, media, "hdlr");
            if (!chi.Equals(default) && dati[chi][8..].StartsWith("soun"u8))
            {
                var tabella = Dentro(dati, Dentro(dati, media, "minf"), "stbl");
                tracce.Add((tabella, Pacchetti(dati, tabella)));
            }
        }

        // Con più tracce non si sa quale suonerebbe.
        if (tracce is not [(var sola, { Count: > 0 } pacchetti)])
        {
            throw Illeggibile();
        }

        var descrizioni = Dentro(dati, sola, "stsd");
        if (Configurazione(dati, descrizioni) is { } aac)
        {
            return Misurato(1024.0 * pacchetti.Count / FrequenzeAac[aac.Frequenza]) with { Dati = InAdts(dati, pacchetti, aac) };
        }

        // Campioni di un pacchetto intero e frequenza stanno nella configurazione.
        var alac = Dentro(dati, Dentro(dati, Voce(dati, descrizioni, "alac"), 28), "alac");
        if (alac.Equals(default))
        {
            throw Illeggibile();
        }

        var (campioni, frequenza) = (Grande(dati, alac.Start.Value + 4), Grande(dati, alac.Start.Value + 24));
        return campioni is >= 1024 and <= 16_384 && frequenza is >= 6_000 and <= 192_000 ? Misurato((double)campioni * pacchetti.Count / frequenza) : throw Illeggibile();
    }

    private static Range Voce(ReadOnlySpan<byte> dati, Range descrizioni, string tipo) => Dentro(dati, Dentro(dati, descrizioni, 8), tipo);

    /// <summary>Ciò che resta dopo i primi byte.</summary>
    private static Range Dentro(ReadOnlySpan<byte> dati, Range padre, int dopo) =>
        padre.Equals(default) || padre.Start.Value + dopo > Math.Min(padre.End.Value, dati.Length) ? default : (padre.Start.Value + dopo)..padre.End.Value;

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

            if (trovati.Count == MassimoRiquadri)
            {
                throw Illeggibile();
            }

            trovati.Add((System.Text.Encoding.Latin1.GetString(dati.Slice((int)da + 4, 4)), inizio..(int)termine));
            da = termine;
        }

        return trovati;
    }

    /// <summary>Dove sta ogni pacchetto. Devono starci tutti nel file: ripetendoli diventerebbe enorme.</summary>
    private static List<(int Da, int Byte)> Pacchetti(ReadOnlySpan<byte> dati, Range tabella)
    {
        var (misure, gruppi, larghi) = (Dentro(dati, tabella, "stsz"), Dentro(dati, tabella, "stsc"), Dentro(dati, tabella, "co64"));
        var posizioni = larghi.Equals(default) ? Dentro(dati, tabella, "stco") : larghi;
        if (misure.Equals(default) || gruppi.Equals(default) || posizioni.Equals(default))
        {
            throw Illeggibile();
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
                if (totale > dati.Length || da + lungo > dati.Length || trovati.Count == MassimoPacchetti)
                {
                    throw Illeggibile();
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
        var esds = Dentro(dati, Dentro(dati, Voce(dati, descrizioni, "mp4a"), 28), "esds");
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
