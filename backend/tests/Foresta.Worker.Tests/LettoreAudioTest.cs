using System.Buffers.Binary;
using Foresta.Application;
using Foresta.Domain;
using Foresta.Prove;
using Foresta.Worker.Lettura;

namespace Foresta.Worker.Tests;

/// <summary>F-ACQ-02, F-ACQ-03, SPEC 8.2: la durata si misura sul file, prima di spendere.</summary>
public class LettoreAudioTest
{
    private static Task<AudioLetto> Leggi(string mime, byte[] file) => new LettoreAudio().Leggi(mime, new MemoryStream(file), TestContext.Current.CancellationToken);

    private static async Task<double> Secondi(string mime, byte[] file) => Math.Round((await Leggi(mime, file)).Durata.TotalSeconds, 3);

    private static async Task Illeggibile(string mime, byte[] file) =>
        Assert.Equal(ErroreElaborazione.FileIlleggibile, (await Assert.ThrowsAsync<FileNonLeggibile>(() => Leggi(mime, file))).Errore);

    private static byte[] Ripeti(byte[] blocco, int volte) => [.. Enumerable.Repeat(blocco, volte).SelectMany(b => b)];

    [Fact]
    public async Task Di_un_opus_si_contano_i_pacchetti_e_non_la_posizione_dichiarata()
    {
        Assert.Equal(3600, await Secondi("audio/ogg", Audio.Ogg(TimeSpan.FromHours(1), "0|Ciao")));

        using var misto = new MemoryStream();
        Audio.Pagina(misto, 0, [[.. "OpusHead"u8, 1, 1]]);

        // 20 ms, due da 2,5 ms, uno da 60 ms, poi un pacchetto a cavallo di due pagine, che vale una volta sola.
        Audio.Pagina(misto, 1, [[31 << 3, 9], [(16 << 3) | 1, 9], [3 << 3, 9], [31 << 3, .. new byte[254]]]);
        Audio.Pagina(misto, 1, [[31 << 3, 9, 9]], continua: true);
        Assert.Equal(0.105, await Secondi("audio/ogg", misto.ToArray()));
    }

    [Fact]
    public async Task Di_un_vorbis_vale_l_ultima_posizione()
    {
        using var file = new MemoryStream();
        byte[] intestazione = [1, .. "vorbis"u8, 0, 0, 0, 0, 1, 0x80, 0xBB, 0, 0, .. new byte[14]];
        Audio.Pagina(file, 0, [intestazione]);
        Audio.Pagina(file, 48_000 * 90, [[1, 2, 3]]);
        Assert.Equal(90, await Secondi("audio/ogg", file.ToArray()));
    }

    [Theory]
    [InlineData(0x90, 417, 1152.0 / 44_100)] // 128 kbit/s
    [InlineData(0x92, 418, 1152.0 / 44_100)] // con un byte di riempimento
    public async Task Di_un_mp3_si_contano_i_blocchi_veri(byte terzo, int lungo, double secondi)
    {
        byte[] blocco = [0xFF, 0xFB, terzo, 0, .. new byte[lungo - 4]];
        byte[] conEtichetta = [.. "ID3"u8, 4, 0, 0, 0, 0, 1, 2, .. Enumerable.Repeat((byte)0xFF, 130), .. Ripeti(blocco, 100)];
        Assert.Equal(Math.Round(100 * secondi, 3), await Secondi("audio/mpeg", conEtichetta));

        // Una firma isolata in mezzo ai dati non è un blocco.
        Assert.Equal(Math.Round(100 * secondi, 3), await Secondi("audio/mpeg", [0xFF, 0xFB, 0x90, 0, .. new byte[500], .. Ripeti(blocco, 100)]));

        // Nemmeno se subito dopo ce n'è una con un'altra frequenza.
        Assert.Equal(Math.Round(100 * secondi, 3), await Secondi("audio/mpeg", [0xFF, 0xFB, 0x94, 0, .. new byte[380], .. Ripeti(blocco, 100)]));
    }

    [Fact]
    public async Task Aac_wav_e_amr_si_misurano()
    {
        byte[] aac = [0xFF, 0xF1, 0x50, 0x80, 2, 0x5F, 0xFC, .. new byte[11]];
        Assert.Equal(Math.Round(1024.0 * 200 / 44_100, 3), await Secondi("audio/aac", Ripeti(aac, 200)));

        Assert.Equal(2, await Secondi("audio/amr", [.. "#!AMR\n"u8, .. Ripeti([0x3C, .. new byte[31]], 100)]));
        Assert.Equal(2, await Secondi("audio/amr", [.. "#!AMR-WB\n"u8, .. Ripeti([0x04, .. new byte[17]], 100)]));

        var wav = Wav(16_000 * 2 * 3);
        Assert.Equal(3, await Secondi("audio/wav", wav));

        // Lunghezza e byte al secondo dichiarati non contano: si guarda ciò che c'è.
        BinaryPrimitives.WriteUInt32LittleEndian(wav.AsSpan(28), uint.MaxValue);
        BinaryPrimitives.WriteUInt32LittleEndian(wav.AsSpan(40), 10);
        Assert.Equal(3, await Secondi("audio/wav", wav));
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
    public async Task Un_m4a_diventa_aac_con_gli_stessi_pacchetti()
    {
        byte[][] pacchetti = [[1, 2, 3], [4, 5], [6, 7, 8, 9], [10], [11, 12, .. new byte[300]]];
        var letto = await Leggi("audio/mp4", Audio.M4a(pacchetti));
        Assert.Equal(("audio/aac", Math.Round(5 * 1024.0 / 44_100, 3)), (letto.Mime, Math.Round(letto.Durata.TotalSeconds, 3)));

        var resto = letto.Dati.ToArray();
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
        letto = await Leggi("audio/mp4", Audio.M4a(pacchetti, configurazione: [0x2B, 0x8A, 0x08, 0]));
        Assert.Equal((0x5C, Math.Round(5 * 1024.0 / 22_050, 3)), (letto.Dati.Span[2], Math.Round(letto.Durata.TotalSeconds, 3)));
    }

    [Fact]
    public async Task Un_m4a_con_un_altro_codec_si_invia_com_e()
    {
        var file = Audio.M4a([[1, 2, 3], [4, 5]], "alac");
        var letto = await Leggi("audio/mp4", file);
        Assert.Equal(("audio/mp4", Math.Round(2048.0 / 44_100, 3)), (letto.Mime, Math.Round(letto.Durata.TotalSeconds, 3)));
        Assert.Equal(file, letto.Dati.ToArray());
    }

    [Fact] // F-ACQ-02
    public async Task Un_file_rovinato_o_ostile_e_illeggibile_e_basta()
    {
        // Quattro miliardi di pacchetti in pochi byte: non si moltiplicano.
        var bomba = Audio.M4a([[1, 2, 3], [4, 5]], misuraFinta: 1);
        Assert.True((await Leggi("audio/mp4", bomba)).Dati.Length <= bomba.Length);

        // Tanti gruppi che puntano allo stesso posto: gli stessi byte non si copiano più volte.
        var ripetuti = Audio.M4a([.. Enumerable.Range(0, 400).Select(_ => new byte[200])], stessoPosto: true);
        Assert.Equal("audio/mp4", (await Leggi("audio/mp4", ripetuti)).Mime);

        foreach (var mime in new[] { "audio/ogg", "audio/mp4", "audio/mpeg", "audio/aac", "audio/wav", "audio/amr" })
        {
            await Illeggibile(mime, []);
            await Illeggibile(mime, new byte[5000]);
            await Illeggibile(mime, [.. Enumerable.Repeat((byte)0xFF, 5000)]);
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
                    await Leggi(mime, rotto);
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
}
