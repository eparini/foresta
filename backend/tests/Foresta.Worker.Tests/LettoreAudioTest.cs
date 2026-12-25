using System.Buffers.Binary;
using Foresta.Application;
using Foresta.Domain;
using Foresta.Prove;
using Foresta.Worker.Lettura;

namespace Foresta.Worker.Tests;

/// <summary>F-ACQ-02, F-ACQ-03, SPEC 8.2: la durata si misura sul file, prima di spendere.</summary>
public class LettoreAudioTest
{
    private static AudioMisurato Leggi(string mime, byte[] file) => LettoreAudio.Leggi(mime, file);

    private static double Secondi(string mime, byte[] file) => Math.Round(Leggi(mime, file).Durata.TotalSeconds, 3);

    private static void Illeggibile(string mime, byte[] file) =>
        Assert.Equal(ErroreElaborazione.FileIlleggibile, Assert.Throws<FileNonLeggibile>(() => Leggi(mime, file)).Errore);

    private static byte[] Ogg(params byte[][][] pagine)
    {
        using var file = new MemoryStream();
        foreach (var pagina in pagine)
        {
            Audio.Pagina(file, 48_000, pagina);
        }

        return file.ToArray();
    }

    private static byte[] Ripeti(byte[] blocco, int volte) => [.. Enumerable.Repeat(blocco, volte).SelectMany(b => b)];

    [Fact]
    public void Di_un_opus_si_contano_i_pacchetti_e_non_la_posizione_dichiarata()
    {
        Assert.Equal(3600, Secondi("audio/ogg", Audio.Ogg(TimeSpan.FromHours(1), "0|Ciao")));

        using var misto = new MemoryStream();
        Audio.Pagina(misto, 0, [[.. "OpusHead"u8, 1, 1]]);

        // 20 ms, due da 2,5 ms, uno da 60 ms, poi un pacchetto a cavallo di due pagine, che vale una volta sola.
        Audio.Pagina(misto, 1, [[31 << 3, 9], [(16 << 3) | 1, 9], [3 << 3, 9], [31 << 3, .. new byte[254]]]);
        Audio.Pagina(misto, 1, [[31 << 3, 9, 9]], continua: true);
        Assert.Equal(0.105, Secondi("audio/ogg", misto.ToArray()));
    }

    private static byte[] InizioVorbis(byte blocchi = 0xB8) => [1, .. "vorbis"u8, 0, 0, 0, 0, 1, 0x80, 0xBB, 0, 0, .. new byte[12], blocchi, 1];

    [Fact] // La posizione è solo dichiarata: deve stare tra il minimo e il massimo, e si conta il massimo
    public void Di_un_vorbis_si_conta_quanto_puo_durare_al_piu()
    {
        // Blocchi da 256 e 2048 campioni: 100 pacchetti durano da 0,26 a 2,13 secondi.
        var letto = Leggi("audio/ogg", Vorbis(48_000));
        Assert.Equal((1, 2.133), (letto.Durata.TotalSeconds, Math.Round(letto.Massima.TotalSeconds, 3)));
        Illeggibile("audio/ogg", Vorbis(4_800));
        Illeggibile("audio/ogg", Vorbis(480_000));

        // Un blocco solo da 2^15 campioni non esiste, e nemmeno una frequenza così.
        Illeggibile("audio/ogg", Ogg([InizioVorbis(0xF8)], [.. Enumerable.Repeat(new byte[20], 100)]));
        var veloce = InizioVorbis();
        BinaryPrimitives.WriteUInt32LittleEndian(veloce.AsSpan(12), 4_000_000);
        Illeggibile("audio/ogg", Ogg([veloce], [.. Enumerable.Repeat(new byte[20], 100)]));

        static byte[] Vorbis(long posizione)
        {
            using var file = new MemoryStream();
            Audio.Pagina(file, 0, [InizioVorbis()]);

            // Le altre due intestazioni non sono suono.
            Audio.Pagina(file, 0, [[3, .. new byte[30]], [5, .. new byte[30]]]);
            var caso = new Random(7);
            Audio.Pagina(file, posizione, [.. Enumerable.Range(0, 100).Select(_ => (byte[])[(byte)(caso.Next(256) & 0xFE), .. new byte[19]])]);
            return file.ToArray();
        }
    }

    private static byte[] InizioSpeex(uint frequenza = 16_000, uint modo = 1, uint blocchi = 2)
    {
        var inizio = new byte[80];
        "Speex   "u8.CopyTo(inizio);
        BinaryPrimitives.WriteUInt32LittleEndian(inizio.AsSpan(36), frequenza);
        BinaryPrimitives.WriteUInt32LittleEndian(inizio.AsSpan(40), modo);
        BinaryPrimitives.WriteUInt32LittleEndian(inizio.AsSpan(64), blocchi);
        return inizio;
    }

    [Fact]
    public void Di_uno_speex_ogni_pacchetto_dura_uguale()
    {
        byte[][] suono = [.. Enumerable.Repeat(new byte[20], 100)];
        Assert.Equal(4.04, Secondi("audio/ogg", Ogg([InizioSpeex()], suono)), 0.05);

        // Una frequenza dichiarata più alta non lo accorcia.
        Assert.Equal(4.04, Secondi("audio/ogg", Ogg([InizioSpeex(48_000)], suono)), 0.05);
        Illeggibile("audio/ogg", Ogg([InizioSpeex(uint.MaxValue)], suono));
        Illeggibile("audio/ogg", Ogg([InizioSpeex(modo: 3)], suono));
        Illeggibile("audio/ogg", Ogg([InizioSpeex(blocchi: 0)], suono));
    }

    [Theory] // SPEC 11: il primo byte di un pacchetto non deve cambiare quanti se ne contano
    [InlineData(0)]
    [InlineData(1)]
    [InlineData(null)]
    public void Di_uno_speex_e_di_un_opus_ogni_pacchetto_conta_qualunque_sia_il_primo_byte(int? ultimoBit)
    {
        var caso = new Random(7);
        var speex = Enumerable.Range(0, 100).Select(_ => Pacchetto()).ToArray();
        Assert.Equal(100 * 100 * 0.04, Secondi("audio/ogg", Ogg([[InizioSpeex()], [new byte[20]], .. Enumerable.Repeat(speex, 100)])), 0.1);

        // In Opus l'ultimo bit dice quanti blocchi ci sono: uno da 20 millisecondi, o due.
        var opus = Enumerable.Range(0, 100).Select(_ => Pacchetto()).Select(p => (byte[])[(byte)(0x18 | (p[0] & 1)), .. p[1..]]).ToArray();
        Assert.Equal(100 * opus.Sum(p => (p[0] & 1) == 0 ? 0.06 : 0.12), Secondi("audio/ogg", Ogg([[[.. "OpusHead"u8, 1, 1]], [[.. "OpusTags"u8, 1]], .. Enumerable.Repeat(opus, 100)])), 0.001);

        // Che cominci come un'intestazione non basta: quelle vere sono solo le prime due.
        byte[][] finti = [.. Enumerable.Repeat<byte[]>([.. "OpusTags"u8, 1], 100)];
        Assert.Equal(12, Secondi("audio/ogg", Ogg([[.. "OpusHead"u8, 1, 1]], [[.. "OpusTags"u8, 1]], finti)));

        byte[] Pacchetto()
        {
            var pacchetto = new byte[20];
            caso.NextBytes(pacchetto);
            pacchetto[0] = (byte)(ultimoBit is { } bit ? (pacchetto[0] & 0xFE) | bit : pacchetto[0]);
            return pacchetto;
        }
    }

    [Fact] // SPEC 11: un flusso resta del codec con cui comincia
    public void Un_ogg_non_si_accorcia_con_dati_estranei()
    {
        var sano = Audio.Ogg(TimeSpan.FromMinutes(90));
        Assert.Equal(5400, Secondi("audio/ogg", sano));
        Assert.Equal(5400, Secondi("audio/ogg", [.. sano, .. Ogg([InizioSpeex(uint.MaxValue)])]), 0.2);
        Assert.Equal(5400, Secondi("audio/ogg", [.. sano, .. Ogg([InizioVorbis()])]), 0.2);

        // Un byte tra due pagine, o una firma falsa che promette di coprire le pagine vere.
        var seconda = sano.AsSpan(1).IndexOf("OggS"u8) + 1;
        var terza = seconda + 1 + sano.AsSpan(seconda + 1).IndexOf("OggS"u8);
        Assert.Equal(5400, Secondi("audio/ogg", [.. sano[..terza], 0, .. sano[terza..]]));
        byte[] falsa = [.. "OggS"u8, .. new byte[22], 255, .. Enumerable.Repeat((byte)255, 255)];
        Assert.Equal(5400, Secondi("audio/ogg", [.. sano[..terza], .. falsa, .. sano[terza..]]));
        Illeggibile("audio/ogg", [.. sano[..terza], .. Ripeti(falsa, 101), .. sano[terza..]]);
        Illeggibile("audio/ogg", [.. sano[..terza], .. new byte[65 * 1024], .. sano[terza..]]);
        Illeggibile("audio/ogg", [0, .. sano]);

        // Un altro flusso: una pagina rovinata è un dato estraneo, una valida non si sa quanto durerebbe.
        var rovinata = Ogg([[1, 2, 3]]);
        rovinata[14] = 1;
        Assert.Equal(5400, Secondi("audio/ogg", [.. sano, .. rovinata]));
        using var altro = new MemoryStream();
        Audio.Pagina(altro, 0, [[1, 2, 3]], flusso: 1);
        Illeggibile("audio/ogg", [.. sano, .. altro.ToArray()]);

        // Pacchetti vuoti o sbagliati: nel dubbio il massimo.
        Assert.Equal(0.36, Secondi("audio/ogg", Ogg([[.. "OpusHead"u8, 1, 1]], [[], [3], [(3 << 3) | 3, 40]])));
    }

    [Theory]
    [InlineData(0x90, 417, 1152.0 / 44_100)] // 128 kbit/s
    [InlineData(0x92, 418, 1152.0 / 44_100)] // con un byte di riempimento
    public void Di_un_mp3_si_contano_i_blocchi_veri(byte terzo, int lungo, double secondi)
    {
        byte[] blocco = [0xFF, 0xFB, terzo, 0, .. new byte[lungo - 4]];
        byte[] conEtichetta = [.. "ID3"u8, 4, 0, 0, 0, 0, 1, 2, .. Enumerable.Repeat((byte)0xFF, 130), .. Ripeti(blocco, 100)];
        Assert.Equal(Math.Round(100 * secondi, 3), Secondi("audio/mpeg", conEtichetta));

        // Una firma isolata prima dei blocchi non è un blocco.
        Assert.Equal(Math.Round(100 * secondi, 3), Secondi("audio/mpeg", [0xFF, 0xFB, 0x90, 0, .. new byte[500], .. Ripeti(blocco, 100)]));

        // Nemmeno se subito dopo ce n'è una con un'altra frequenza.
        Assert.Equal(Math.Round(100 * secondi, 3), Secondi("audio/mpeg", [0xFF, 0xFB, 0x94, 0, .. new byte[380], .. Ripeti(blocco, 100)]));
    }

    [Fact] // SPEC 11
    public void Di_un_mp3_con_dati_estranei_non_si_perde_nulla()
    {
        byte[] blocco = [0xFF, 0xFB, 0x90, 0, .. new byte[413]];
        const double Secondo = 1152.0 / 44_100;
        Assert.InRange(Secondi("audio/mpeg", [.. Ripeti(blocco, 50), 0, .. Ripeti(blocco, 50)]), 100 * Secondo - 0.001, 101 * Secondo);

        // L'etichetta in fondo non si riconosce: si conta per quanto suono potrebbe essere.
        var letto = Leggi("audio/mpeg", [.. Ripeti(blocco, 100), .. "TAG"u8, .. new byte[125]]);
        Assert.InRange(letto.Durata.TotalSeconds, 99 * Secondo, 101 * Secondo);
        Assert.InRange((letto.Massima - letto.Durata).TotalSeconds, 0.1, 1);

        // Un blocco grande finto davanti a blocchi piccoli veri non li nasconde.
        byte[] piccolo = [0xFF, 0xFB, 0x10, 0, .. new byte[100]];
        byte[] grande = [0xFF, 0xFB, 0xE0, 0];
        Assert.True(Secondi("audio/mpeg", [.. Ripeti(piccolo, 5), .. Ripeti([.. grande, .. Ripeti(piccolo, 9)], 20), .. Ripeti(piccolo, 5)]) >= 190 * Secondo);

        Illeggibile("audio/mpeg", [.. Ripeti(blocco, 2), .. Ripeti([0, .. blocco], 206_700)]);
        Illeggibile("audio/mpeg", Ripeti([0xFF, 0xFB, 0x90, 0], 1_000_000));

        // Un'etichetta iniziale enorme nasconderebbe il resto.
        Illeggibile("audio/mpeg", [.. "ID3"u8, 4, 0, 0, 5, 0, 0, 0, .. new byte[5 << 21], .. Ripeti(blocco, 3)]);

        // Un AAC che cambia frequenza dopo l'inizio conta per intero.
        byte[] aac = [0xFF, 0xF1, 0x50, 0x80, 2, 0x5F, 0xFC, .. new byte[11]];
        byte[] altro = [0xFF, 0xF1, 0x60, 0x80, 2, 0x5F, 0xFC, .. new byte[11]];
        Assert.InRange(Secondi("audio/aac", [.. Ripeti(aac, 3), .. Ripeti(altro, 5_000)]), 5_000 * 1024 / 16_000.0, 321);
    }

    [Fact]
    public void Aac_wav_e_amr_si_misurano()
    {
        byte[] aac = [0xFF, 0xF1, 0x50, 0x80, 2, 0x5F, 0xFC, .. new byte[11]];
        Assert.Equal(Math.Round(1024.0 * 200 / 44_100, 3), Secondi("audio/aac", Ripeti(aac, 200)));

        Assert.Equal(2, Secondi("audio/amr", [.. "#!AMR\n"u8, .. Ripeti([0x3C, .. new byte[31]], 100)]));
        Assert.Equal(2, Secondi("audio/amr", [.. "#!AMR-WB\n"u8, .. Ripeti([0x04, .. new byte[17]], 100)]));

        var wav = Wav(16_000 * 2 * 3);
        Assert.Equal(3, Secondi("audio/wav", wav));

        // Lunghezza e byte al secondo dichiarati non contano: si guarda ciò che c'è.
        BinaryPrimitives.WriteUInt32LittleEndian(wav.AsSpan(28), uint.MaxValue);
        BinaryPrimitives.WriteUInt32LittleEndian(wav.AsSpan(40), 10);
        Assert.Equal(3, Secondi("audio/wav", wav));

        // Dopo un blocco sbagliato non si sa che cosa segua.
        Illeggibile("audio/amr", [.. "#!AMR\n"u8, .. Ripeti([0x3C, .. new byte[31]], 50), 0x64, .. Ripeti([0x3C, .. new byte[31]], 50)]);
        Illeggibile("audio/amr", [.. "#!AMR\n"u8, .. Ripeti([0x3C, .. new byte[31]], 50), 0x4C, .. Ripeti([0x3C, .. new byte[31]], 50)]);
    }

    [Theory] // codice, canali, frequenza, blocco, bit, secondi di 65.000 byte
    [InlineData(1, 2, 48_000, 4, 16, 0.339)]
    [InlineData(3, 1, 44_100, 4, 32, 0.368)]
    [InlineData(7, 1, 8_000, 1, 8, 8.125)]
    [InlineData(2, 1, 8_000, 256, 4, 15.869)]
    [InlineData(17, 1, 8_000, 256, 4, 16.028)]
    [InlineData(49, 1, 8_000, 65, 0, 40)]
    [InlineData(85, 1, 8_000, 1, 0, 0)] // MP3: non si sa
    [InlineData(1, 1, 4_000_000_000, 2, 16, 0)]
    [InlineData(1, 1, 8_000, 200, 16, 0)]
    [InlineData(17, 1, 8_000, 4, 4, 0)]
    [InlineData(1, 0, 8_000, 2, 16, 0)]
    public void Di_un_wav_la_durata_si_ricava_dal_formato(int codice, int canali, uint frequenza, int blocco, int bit, double secondi)
    {
        var wav = Wav(65_000);
        BinaryPrimitives.WriteUInt32LittleEndian(wav.AsSpan(20), (uint)(canali << 16 | codice));
        BinaryPrimitives.WriteUInt32LittleEndian(wav.AsSpan(24), frequenza);
        BinaryPrimitives.WriteUInt32LittleEndian(wav.AsSpan(28), uint.MaxValue);
        BinaryPrimitives.WriteUInt32LittleEndian(wav.AsSpan(32), (uint)(bit << 16 | blocco));
        if (secondi == 0)
        {
            Illeggibile("audio/wav", wav);
            return;
        }

        Assert.Equal(secondi, Secondi("audio/wav", wav));

        // Due formati: ognuno potrebbe leggerne uno diverso.
        Illeggibile("audio/wav", [.. wav[..36], .. wav[12..36], .. wav[36..]]);
    }

    private static byte[] Wav(int campioni)
    {
        var file = new byte[44 + campioni];
        "RIFF"u8.CopyTo(file);
        "WAVEfmt "u8.CopyTo(file.AsSpan(8));
        BinaryPrimitives.WriteUInt32LittleEndian(file.AsSpan(16), 16);
        BinaryPrimitives.WriteUInt32LittleEndian(file.AsSpan(20), 0x0001_0001);
        BinaryPrimitives.WriteUInt32LittleEndian(file.AsSpan(24), 16_000);
        BinaryPrimitives.WriteUInt32LittleEndian(file.AsSpan(28), 32_000);
        BinaryPrimitives.WriteUInt32LittleEndian(file.AsSpan(32), 0x0010_0002);
        "data"u8.CopyTo(file.AsSpan(36));
        BinaryPrimitives.WriteUInt32LittleEndian(file.AsSpan(40), (uint)campioni);
        return file;
    }

    [Fact] // SPEC 8.2
    public void Un_m4a_diventa_aac_con_gli_stessi_pacchetti()
    {
        byte[][] pacchetti = [[1, 2, 3], [4, 5], [6, 7, 8, 9], [10], [11, 12, .. new byte[300]]];
        var letto = Leggi("audio/mp4", Audio.M4a(pacchetti));
        Assert.Equal(Math.Round(5 * 1024.0 / 44_100, 3), Math.Round(letto.Durata.TotalSeconds, 3));

        var resto = letto.Dati!;
        foreach (var pacchetto in pacchetti)
        {
            // AAC-LC, indice 4 (44,1 kHz), un canale.
            Assert.Equal([0xFF, 0xF1, 0x50, 0x40], resto[..4]);
            var lungo = ((resto[3] & 3) << 11) | (resto[4] << 3) | (resto[5] >> 5);
            Assert.Equal(pacchetto, resto[7..lungo]);
            resto = resto[lungo..];
        }

        Assert.Empty(resto);

        // HE-AAC: la base è AAC-LC a 22,05 kHz, e la durata si conta su quella.
        letto = Leggi("audio/mp4", Audio.M4a(pacchetti, configurazione: [0x2B, 0x8A, 0x08, 0]));
        Assert.Equal((0x5C, Math.Round(5 * 1024.0 / 22_050, 3)), (letto.Dati![2], Math.Round(letto.Durata.TotalSeconds, 3)));
    }

    [Fact]
    public void Un_m4a_senza_perdita_si_invia_com_e_e_gli_altri_no()
    {
        var letto = Leggi("audio/mp4", Audio.M4a([[1, 2, 3], [4, 5]], "alac"));
        Assert.Equal((null, Math.Round(8192.0 / 44_100, 3)), (letto.Dati, Math.Round(letto.Durata.TotalSeconds, 3)));
        Illeggibile("audio/mp4", Audio.M4a([[1, 2, 3], [4, 5]], "samr"));

        // Con due tracce non si sa quale si sentirebbe.
        Illeggibile("audio/mp4", Audio.M4a([[1, 2, 3], [4, 5]], "alac", dueTracce: true));
    }

    private static readonly LetturaIsolata Isolata = new(new LimitiLettura());

    private static Task<AudioLetto> Isolato(string mime, byte[] file, CancellationToken annulla) => ((ILetturaAudio)Isolata).Leggi(mime, new MemoryStream(file), annulla);

    [Fact] // SPEC 8.6
    public async Task Si_legge_in_un_altro_processo()
    {
        var annulla = TestContext.Current.CancellationToken;
        var ogg = Audio.Ogg(TimeSpan.FromSeconds(30), "0|Ciao");
        var letto = await Isolato("audio/ogg", ogg, annulla);
        Assert.Equal(("audio/ogg", TimeSpan.FromSeconds(30), TimeSpan.FromSeconds(30)), (letto.Mime, letto.Durata, letto.Massima));
        Assert.Equal(ogg, letto.Dati.ToArray());

        byte[][] pacchetti = [.. Enumerable.Range(1, 200).Select(i => new byte[i])];
        var aac = await Isolato("audio/mp4", Audio.M4a(pacchetti), annulla);
        Assert.Equal(("audio/aac", pacchetti.Sum(p => p.Length + 7)), (aac.Mime, aac.Dati.Length));

        // Milioni di riquadri vuoti: né memoria né tempo, e il worker non se ne accorge.
        byte[] tracce = Audio.Riquadro("moov", Ripeti([0, 0, 0, 8, .. "trak"u8], 5_000_000));
        Assert.Equal(ErroreElaborazione.FileIlleggibile, (await Assert.ThrowsAsync<FileNonLeggibile>(() => Isolato("audio/mp4", tracce, annulla))).Errore);
        await Assert.ThrowsAsync<FileNonLeggibile>(() => Isolato("audio/mpeg", [], annulla));

        using var spento = new CancellationTokenSource();
        await spento.CancelAsync();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => Isolato("audio/ogg", ogg, spento.Token));
    }

    [Fact] // F-ACQ-02
    public void Un_file_rovinato_o_ostile_e_illeggibile_e_basta()
    {
        // Quattro miliardi di pacchetti in pochi byte: non si moltiplicano.
        var bomba = Audio.M4a([[1, 2, 3], [4, 5]], misuraFinta: 1);
        Assert.True(Leggi("audio/mp4", bomba).Dati!.Length <= bomba.Length);

        // Tanti gruppi che puntano allo stesso posto: gli stessi byte non si copiano più volte.
        var ripetuti = Audio.M4a([.. Enumerable.Range(0, 400).Select(_ => new byte[200])], stessoPosto: true);
        Illeggibile("audio/mp4", ripetuti);

        // Un passo oltre il limite dei riquadri, tutti giusti.
        Illeggibile("audio/mp4", [.. Ripeti([0, 0, 0, 8, .. "free"u8], 4096), .. Audio.M4a([[1, 2, 3], [4, 5]])]);

        foreach (var mime in new[] { "audio/ogg", "audio/mp4", "audio/mpeg", "audio/aac", "audio/wav", "audio/amr" })
        {
            Illeggibile(mime, []);
            Illeggibile(mime, new byte[5000]);
            Illeggibile(mime, [.. Enumerable.Repeat((byte)0xFF, 5000)]);
        }

        // Ogni taglio e ogni byte cambiato: si legge o è illeggibile, mai un altro errore e mai un ciclo senza fine.
        var caso = new Random(20261225);
        var sani = new[]
        {
            ("audio/mp4", Audio.M4a([[1, 2, 3], [4, 5], [6]])), ("audio/ogg", Audio.Ogg(TimeSpan.FromSeconds(1))), ("audio/wav", Wav(100)),
            ("audio/mpeg", [.. "ID3"u8, 4, 0, 0, 0, 0, 0, 2, 0, 0, .. Ripeti([0xFF, 0xFB, 0x90, 0, .. new byte[413]], 3)]),
        };
        foreach (var (mime, sano) in sani)
        {
            for (var i = 0; i < 1500; i++)
            {
                var rotto = sano[..caso.Next(1, sano.Length + 1)];
                for (var j = 0; j < 3; j++)
                {
                    rotto[caso.Next(rotto.Length)] = (byte)(caso.Next(3) == 0 ? 0xFF : caso.Next(256));
                }

                try
                {
                    Leggi(mime, rotto);
                }
                catch (FileNonLeggibile)
                {
                    // Atteso.
                }
            }
        }
    }

    [Theory] // SPEC 8.3
    [InlineData(1, "uno")]
    [InlineData(21, "ventuno")]
    [InlineData(28, "ventotto")]
    [InlineData(84, "ottantaquattro")]
    [InlineData(100, "cento")]
    [InlineData(1000, "mille")]
    [InlineData(1284, "milleduecentottantaquattro")]
    [InlineData(35_016, "trentacinquemilasedici")]
    public void I_numeri_si_scrivono_come_si_dicono(int numero, string lettere) => Assert.Equal(lettere, DettoAVoce.Numero(numero));

    private static string Importi(string testo) => string.Join(' ', new DettoAVoce(testo).Importi.Order());

    [Fact] // SPEC 8.3
    public void Ogni_numero_detto_riconosce_solo_se_stesso()
    {
        for (var n = 0; n < 10_000; n++)
        {
            var lettere = n == 0 ? "zero" : DettoAVoce.Numero(n);
            var attesi = new[] { lettere, lettere.EndsWith("uno", StringComparison.Ordinal) ? lettere[..^1] : lettere, lettere.Replace("mila", "mila ", StringComparison.Ordinal).Replace("mille", "mille e ", StringComparison.Ordinal) };
            foreach (var modo in attesi.Select(a => a.EndsWith(" e ", StringComparison.Ordinal) ? a[..^3] : a.Trim()).Distinct())
            {
                Assert.Equal($"{modo}: {n * 100L}", $"{modo}: {Importi($"in tutto {modo} euro")}");
            }
        }
    }

    /// <summary>La stessa frase come può scriverla il servizio: in lettere e in cifre.</summary>
    [Theory] // SPEC 8.3: un numero vale solo per intero
    [InlineData("duecento euro", "200 euro", "20000")]
    [InlineData("due cento ottanta quattro euro", "", "28400")]
    [InlineData("centocinquanta euro", "150 euro", "15000")]
    [InlineData("cento e venti euro", "", "12000")]
    [InlineData("mille e duecento euro", "1.200 euro", "120000")]
    [InlineData("trentun euro", "31 €", "3100")]
    [InlineData("centouno euro e poi centuno euro", "", "10100")]
    [InlineData("un euro e cinquanta", "1 euro e 50", "150")]
    [InlineData("ottanta euro e trenta", "80 euro e 30", "8030")]
    [InlineData("Ottanta euro e trenta centesimi.", "80 euro e 30 centesimi.", "8030")]
    [InlineData("ottanta euro e trenta, grazie", "80 € e 30, grazie", "8030")]
    [InlineData("ottanta euro e trenta centesimi da pagare", "80 euro e 30 centesimi da pagare", "8030")]
    [InlineData("ottanta euro trenta", "80 euro 30", "8030")]
    [InlineData("ottanta euro trenta centesimi da pagare", "80 euro 30 centesimi da pagare", "8030")]
    [InlineData("ottanta euro trenta da pagare", "80 euro 30 da pagare", "8000")]
    [InlineData("ottanta euro e trenta da pagare", "80 euro e 30 da pagare", "8000", "8030")]
    [InlineData("quarantadue euro e cinquanta al supermercato", "42 euro e 50 al supermercato", "4200", "4250")]
    [InlineData("nove euro e novantanove al mese", "9 euro e 99 al mese", "900", "999")]
    [InlineData("cinquanta euro e venti di mancia", "50 euro e 20 di mancia", "5000")]
    [InlineData("cinquanta euro e venti per il pane", "50 euro e 20 per il pane", "5000")]
    [InlineData("sono cento euro sei in ritardo", "sono 100 euro 6 in ritardo", "10000")]
    [InlineData("ottanta euro e trenta giorni di tempo", "80 euro e 30 giorni di tempo", "8000")]
    [InlineData("ottanta euro e trenta per cento di sconto", "80 euro e 30% di sconto", "8000")]
    [InlineData("", "80 euro e 20:30 è tardi", "8000")]
    [InlineData("ottanta euro venti gennaio", "80 euro 20/01/2027", "8000")]
    [InlineData("ottanta euro e venti gennaio", "80 euro 20.01.2027", "8000")]
    [InlineData("cento euro e sei in ritardo", "100 euro e 6 in ritardo", "10000")]
    [InlineData("la fattura dodici e ottanta euro di mora", "la fattura 12 e 80 euro di mora", "1280 8000")]
    [InlineData("è ottanta e venti euro", "è 80 e 20 euro", "2000 8020")]
    [InlineData("costa dalle ottanta alle cento euro", "costa dalle 80 alle 100 euro", "8000 10000")]
    [InlineData("parte dalle ottanta euro", "parte dalle 80 euro", "8000")]
    [InlineData("Totale euro ottanta e trenta", "Totale euro 80 e 30", "8030")]
    [InlineData("Totale euro ottanta virgola trenta", "Totale euro 80,30", "8030")]
    [InlineData("Totale euro ottanta, euro venti di mora", "Totale € 80, € 20 di mora", "2000 8000")]
    [InlineData("devi pagare ottantaquattro e trenta euro", "devi pagare 84 e 30 euro", "3000 8430")]
    [InlineData("ho pagato venti e trenta euro", "ho pagato 20 e 30 euro", "3000")]
    [InlineData("Sono ottanta euro. Ci vediamo tra trenta giorni", "Sono 80 euro. Ci vediamo tra 30 giorni", "8000")]
    [InlineData("ottanta euro\ntrenta", "80 euro\n30", "8000")]
    [InlineData("ottanta euro, novanta euro", "80 euro, 90 euro", "8000 9000")]
    [InlineData("ottanta euro novanta euro", "80 euro 90 euro", "8000 9000")]
    [InlineData("ottanta euro e novanta euro", "€80 e €90", "8000 9000")]
    [InlineData("ottantaquattro virgola trenta euro", "84,30 euro", "8430")]
    [InlineData("ottantaquattro virgola trenta euro", "84 virgola 30 euro", "8430")]
    [InlineData("ottantaquattro virgola zero cinque euro", "84 virgola 05 euro", "8405")]
    [InlineData("ottantaquattro virgola cinque euro", "84,5 euro", "8450")]
    [InlineData("costa tra venti e trenta euro", "costa tra 20 e 30 euro", "2000 3000")]
    [InlineData("fra i venti e i trenta euro", "fra i 20 e i 30 euro", "2000 3000")]
    [InlineData("fra cento e venti euro", "fra 100 e 20 euro", "2000 10000")]
    [InlineData("tra cento e venti e duecento euro", "tra 120 e 200 euro", "12000 20000")]
    [InlineData("tra dieci e cento e venti euro", "tra 10 e 120 euro", "1000 12000")]
    [InlineData("tra venti virgola cinque e trenta euro", "tra 20,50 e 30 euro", "2050 3000")]
    [InlineData("tra venti euro e trenta", "tra 20 euro e 30", "2000 3000")]
    [InlineData("tra venti euro e trenta euro", "tra € 20 e € 30", "2000 3000")]
    [InlineData("tra due e tre e quattro euro", "tra 2 e 3 e 4 euro", "")]
    [InlineData("da venti a trenta euro", "da 20 a 30 euro", "2000 3000")]
    [InlineData("da venti euro a trenta euro", "dai 20 ai 30 euro", "2000 3000")]
    [InlineData("da ottantaquattro e trenta euro", "da 84 e 30 euro", "3000 8400")]
    [InlineData("una bolletta da cento e venti euro", "una bolletta da 120 euro", "12000")]
    [InlineData("una bolletta da ottanta euro e trenta", "una bolletta da 80 euro e 30", "8030")]
    [InlineData("ottantaquattro e trenta euro", "84 e 30 euro", "3000")]
    [InlineData("venti e trenta euro", "20 e 30 euro", "3000")]
    [InlineData("sono venti e trenta euro", "sono 20 e 30 euro", "3000")]
    [InlineData("costa ottantaquattro e trenta euro", "costa 84 e 30 euro", "8430")]
    [InlineData("è ottantaquattro e trenta euro", "È 84 e 30 euro", "3000 8430")]
    [InlineData("in tutto cento e ottantaquattro e trenta euro", "in tutto 184 e 30 euro", "18430")]
    [InlineData("ne prendo due e dieci euro di resto", "ne prendo 2 e 10 euro di resto", "1000")]
    [InlineData("ne prendo due e cento e venti euro di resto", "ne prendo 2 e 120 euro di resto", "12000")]
    [InlineData("ottanta e cinque euro", "80 e 5 euro", "500")]
    [InlineData("alle otto e venti euro", "alle 8 e 20 euro", "2000")]
    [InlineData("alle venti euro trenta", "alle 20 euro 30", "")]
    [InlineData("siamo in quattro e trenta euro a testa", "siamo in 4 e 30 euro a testa", "3000")]
    [InlineData("siamo in cento euro", "siamo in 100 euro", "")]
    [InlineData("due euro e mezzo", "2 euro e mezzo", "250")]
    [InlineData("cinquanta centesimi", "50 centesimi", "50")]
    [InlineData("due e cinquanta centesimi", "2 e 50 centesimi", "50")]
    [InlineData("ventitré €", "23 €", "2300")]
    [InlineData("due milioni di euro", "2 milioni di euro", "")]
    [InlineData("un milione e duecento euro", "1 milione e 200 euro", "")]
    [InlineData("due tre euro", "2 3 euro", "")]
    [InlineData("", "3 cento euro", "")]
    [InlineData("", "12:30 euro", "")]
    [InlineData("ottanta euro e duecento", "80 euro e 200", "8000")]
    [InlineData("ottanta virgola duecento euro", "80 virgola 200 euro", "")]
    [InlineData("il venti per cento euro trenta", "", "")]
    [InlineData("il venti per cento venti euro", "", "")]
    [InlineData("mila euro", "", "")]
    [InlineData("euro ottanta", "euro 80", "8000")]
    public void Gli_importi_detti_si_riconoscono_per_intero(string lettere, string cifre, string importi, string possibili = "")
    {
        foreach (var testo in new[] { lettere, cifre }.Where(t => t.Length > 0))
        {
            var detto = new DettoAVoce(testo);
            Assert.Equal($"{testo}: {importi} | {possibili}", $"{testo}: {string.Join(' ', detto.Importi.Order())} | {string.Join(' ', detto.Possibili.Order())}");
        }
    }

    [Theory] // SPEC 8.3
    [InlineData("il ventidue marzo", "22/3")]
    [InlineData("il venti due marzo", "22/3")]
    [InlineData("il ventitré marzo", "23/3")]
    [InlineData("il trentuno marzo", "31/3")]
    [InlineData("il diciassette di marzo", "17/3")]
    [InlineData("primo marzo", "1/3")]
    [InlineData("il primo di aprile e il due maggio", "1/4 2/5")]
    [InlineData("il 12 marzo", "12/3")]
    [InlineData("3.12 marzo", "")]
    [InlineData("il 2022 marzo", "")]
    [InlineData("il trentadue marzo", "")]
    [InlineData("due, marzo", "")]
    [InlineData("il venti e due marzo", "")]
    [InlineData("un marzo freddo", "")]
    public void I_giorni_detti_si_riconoscono_per_intero(string testo, string giorni)
    {
        var detto = new DettoAVoce(testo);
        Assert.Equal(giorni, string.Join(' ', Enumerable.Range(0, 366).Select(i => new DateOnly(2028, 1, 1).AddDays(i)).Where(detto.Giorno).Select(d => $"{d.Day}/{d.Month}")));
    }
}
