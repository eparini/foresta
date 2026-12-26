using System.Buffers.Binary;
using System.Diagnostics;
using System.Globalization;
using System.Text.Json;
using Foresta.Application;
using Foresta.Domain;

namespace Foresta.Worker.Lettura;

/// <summary>
/// Legge ogni file in un processo figlio, con memoria e tempo limitati. Le librerie che aprono i file
/// possono esaurire lo stack o la memoria, e in .NET questo termina il processo senza rimedio: qui
/// termina solo il figlio e il file risulta illeggibile. Il figlio non eredita la configurazione del worker.
/// </summary>
public sealed class LetturaIsolata(LimitiLettura limiti) : ILetturaLocale, ILetturaAudio, IAnteprime, IConversioneImmagini
{
    internal const string LeggiTesto = "leggi-testo";
    internal const string CreaAnteprima = "crea-anteprima";
    internal const string ConvertiImmagine = "converti-immagine";
    internal const string LeggiAudio = "leggi-audio";

    /// <summary>
    /// Primo byte scritto dal figlio, prima di aprire il file. Se non arriva il problema è di questo
    /// computer e non del file: dare la colpa al file lo segnerebbe illeggibile per sempre.
    /// </summary>
    private const byte Partito = (byte)'>';
    private const int UscitaProtetto = 3;
    private const int UscitaIlleggibile = 4;

    /// <summary>Un carattere occupa al massimo 6 byte in JSON.</summary>
    private const int BytePerCarattere = 6;

    /// <summary>Quello che serve a .NET per partire, e nient'altro.</summary>
    private static readonly string[] VariabiliUtili = ["PATH", "SystemRoot", "TEMP", "TMP", "HOME", "DOTNET_ROOT", "LANG", "LD_LIBRARY_PATH"];

    /// <summary>Quanto il figlio aspetta il padre oltre il limite: di norma è il padre a fermarlo.</summary>
    private static readonly TimeSpan Margine = TimeSpan.FromSeconds(10);

    /// <summary>Un'anteprima vera sta sotto il megabyte.</summary>
    private const int MassimaAnteprima = 8 * 1024 * 1024;

    private const int BytePerDurate = 16;

    private const int MassimaConversione = 32 * 1024 * 1024;

    private static readonly TimeSpan MassimaPartenza = TimeSpan.FromSeconds(30);

    private static readonly JsonSerializerOptions Formato = JsonSerializerOptions.Web;

    public async Task<TestoLocale> Leggi(string mime, Stream file, CancellationToken annulla)
    {
        var letto = await Esegui(LeggiTesto, mime, file, ((long)limiti.Caratteri * BytePerCarattere) + (1024 * 1024), annulla);
        return JsonSerializer.Deserialize<TestoLocale>(letto.Span, Formato) ?? throw new FileNonLeggibile(ErroreElaborazione.FileIlleggibile);
    }

    /// <summary>Il figlio risponde con le due durate e, solo se l'ha cambiato, con il nuovo audio.</summary>
    async Task<AudioLetto> ILetturaAudio.Leggi(string mime, Stream file, CancellationToken annulla)
    {
        // Fino a 100 MB: crescendo un po' per volta ne occuperebbero più del doppio, e un M4A diventa AAC grande quasi uguale.
        using var memoria = new MemoryStream(file.CanSeek ? (int)file.Length : 0);
        await file.CopyToAsync(memoria, annulla);
        memoria.Position = 0;
        var previsti = mime == "audio/mp4" ? (int)(memoria.Length + (memoria.Length / 8)) : 0;
        var letto = await Esegui(LeggiAudio, mime, memoria, BytePerDurate + memoria.Length + LettoreAudio.MassimaCrescita, annulla, previsti);
        if (letto.Length < BytePerDurate)
        {
            throw new FileNonLeggibile(ErroreElaborazione.FileIlleggibile);
        }

        var (durata, massima) = (BinaryPrimitives.ReadInt64LittleEndian(letto.Span), BinaryPrimitives.ReadInt64LittleEndian(letto.Span[8..]));
        return letto.Length == BytePerDurate
            ? new AudioLetto(mime, memoria.GetBuffer().AsMemory(0, (int)memoria.Length), new TimeSpan(durata), new TimeSpan(massima))
            : new AudioLetto("audio/aac", letto[BytePerDurate..], new TimeSpan(durata), new TimeSpan(massima));
    }

    public Task<byte[]> Crea(string mime, Stream file, CancellationToken annulla) => Jpeg(CreaAnteprima, mime, file, MassimaAnteprima, annulla);

    public Task<byte[]> InJpeg(string mime, Stream file, CancellationToken annulla) => Jpeg(ConvertiImmagine, mime, file, MassimaConversione, annulla);

    private async Task<byte[]> Jpeg(string comando, string mime, Stream file, int massimo, CancellationToken annulla)
    {
        var jpeg = (await Esegui(comando, mime, file, massimo, annulla)).ToArray();
        return jpeg is [0xFF, 0xD8, 0xFF, ..] ? jpeg : throw new FileNonLeggibile(ErroreElaborazione.FileIlleggibile);
    }

    /// <param name="previsti">Byte della risposta, se si sanno già.</param>
    private async Task<ReadOnlyMemory<byte>> Esegui(string comando, string mime, Stream file, long massimo, CancellationToken annulla, int previsti = 0)
    {
        using var figlio = Process.Start(Avvio(mime, Environment.ProcessId, limiti.Tempo + Margine, comando)) ?? throw new InvalidOperationException("Processo non avviato");
        return await Esegui(figlio, file, massimo, annulla, previsti);
    }

    /// <summary>Comunque vada, al ritorno il figlio è stato fermato.</summary>
    internal async Task<ReadOnlyMemory<byte>> Esegui(Process figlio, Stream file, long massimo, CancellationToken annulla, int previsti = 0)
    {
        using var tempo = CancellationTokenSource.CreateLinkedTokenSource(annulla);
        try
        {
            await AttendiPartenza(figlio, annulla);
            tempo.CancelAfter(limiti.Tempo);

            // Lo standard error di un processo caduto può citare il documento: si svuota e non si registra.
            var errori = figlio.StandardError.BaseStream.CopyToAsync(Stream.Null, tempo.Token);
            var uscita = Limitata(figlio.StandardOutput.BaseStream, massimo, previsti, tempo.Token);
            await Invia(file, figlio.StandardInput.BaseStream, tempo.Token);
            var risultato = await uscita;
            await errori;
            await figlio.WaitForExitAsync(tempo.Token);
            return figlio.ExitCode switch
            {
                0 => risultato,
                UscitaProtetto => throw new FileNonLeggibile(ErroreElaborazione.FileProtetto),
                _ => throw new FileNonLeggibile(ErroreElaborazione.FileIlleggibile),
            };
        }
        catch (OperationCanceledException) when (!annulla.IsCancellationRequested)
        {
            throw new FileNonLeggibile(ErroreElaborazione.FileIlleggibile);
        }
        finally
        {
            if (!figlio.HasExited)
            {
                figlio.Kill(entireProcessTree: true);
            }
        }
    }

    /// <summary>Lato figlio: file da standard input, testo in JSON, immagine in JPEG o audio misurato, su standard output.</summary>
    internal static async Task<int> Figlio(string comando, string mime, int padre, TimeSpan massimo, long byteMassimi)
    {
        var limiti = new LimitiLettura();
        await using var uscita = Console.OpenStandardOutput();
        uscita.WriteByte(Partito);
        await uscita.FlushAsync();
        new Thread(() => Sorveglia(padre, massimo, byteMassimi)) { IsBackground = true }.Start();
        try
        {
            await using var ingresso = Console.OpenStandardInput();
            if (comando is CreaAnteprima or ConvertiImmagine)
            {
                limiti = comando == CreaAnteprima ? limiti : limiti with { LatoAnteprima = limiti.LatoConversione, QualitaAnteprima = limiti.QualitaConversione };
                using var dati = new MemoryStream();
                await ingresso.CopyToAsync(dati);
                await uscita.WriteAsync(CreatoreAnteprima.Crea(mime, dati.ToArray(), limiti));
                return 0;
            }

            if (comando == LeggiAudio)
            {
                using var dati = new MemoryStream();
                await ingresso.CopyToAsync(dati);
                var misurato = LettoreAudio.Leggi(mime, dati.GetBuffer().AsSpan(0, (int)dati.Length));
                var durate = new byte[BytePerDurate];
                BinaryPrimitives.WriteInt64LittleEndian(durate, misurato.Durata.Ticks);
                BinaryPrimitives.WriteInt64LittleEndian(durate.AsSpan(8), misurato.Massima.Ticks);
                await uscita.WriteAsync(durate);
                await uscita.WriteAsync(misurato.Dati ?? []);
                return 0;
            }

            var letto = await new LetturaLocale(limiti).Leggi(mime, ingresso, CancellationToken.None);
            await JsonSerializer.SerializeAsync(uscita, letto, Formato);
            return 0;
        }
        catch (FileNonLeggibile e)
        {
            return e.Errore == ErroreElaborazione.FileProtetto ? UscitaProtetto : UscitaIlleggibile;
        }
        catch (Exception) when (comando is CreaAnteprima or ConvertiImmagine)
        {
            return UscitaIlleggibile;
        }
    }

    /// <summary>
    /// Se il worker muore nessuno ferma più il figlio: si ferma da solo quando non c'è più il padre, e
    /// comunque dopo `massimo` o se occupa troppa memoria, perché quella delle librerie native .NET non la
    /// limita. Un'uscita normale aspetterebbe un lettore che può essere bloccato.
    /// </summary>
    private static void Sorveglia(int padre, TimeSpan massimo, long byteMassimi)
    {
        try
        {
            using var processo = Process.GetProcessById(padre);
            var inizio = Stopwatch.GetTimestamp();
            while (Stopwatch.GetElapsedTime(inizio) < massimo && Environment.WorkingSet < byteMassimi && !processo.WaitForExit(50))
            {
                // Tutto nella condizione.
            }
        }
        catch (ArgumentException)
        {
            // Il padre è già morto.
        }
        catch (Exception)
        {
            // Non si riesce a sorvegliarlo: resta il limite di tempo.
            Thread.Sleep(massimo);
        }

        using var questo = Process.GetCurrentProcess();
        questo.Kill();
    }

    private static async Task AttendiPartenza(Process figlio, CancellationToken annulla)
    {
        using var tempo = CancellationTokenSource.CreateLinkedTokenSource(annulla);
        tempo.CancelAfter(MassimaPartenza);
        var primo = new byte[1];
        try
        {
            if (await figlio.StandardOutput.BaseStream.ReadAsync(primo, tempo.Token) == 1 && primo[0] == Partito)
            {
                return;
            }
        }
        catch (OperationCanceledException) when (!annulla.IsCancellationRequested)
        {
            // Vedi sotto.
        }

        throw new InvalidOperationException("Il processo di lettura non parte");
    }

    internal ProcessStartInfo Avvio(string mime, int padre, TimeSpan massimo, string comando = LeggiTesto)
    {
        // Il programma può essere avviato con il suo eseguibile o con `dotnet Foresta.Worker.dll`.
        var libreria = typeof(LetturaIsolata).Assembly.Location;
        var eseguibile = Path.ChangeExtension(libreria, OperatingSystem.IsWindows() ? "exe" : null);
        var avvio = new ProcessStartInfo
        {
            FileName = File.Exists(eseguibile) ? eseguibile : "dotnet",
            RedirectStandardInput = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
            UseShellExecute = false,
            CreateNoWindow = true,
        };
        if (avvio.FileName == "dotnet")
        {
            avvio.ArgumentList.Add(libreria);
        }

        avvio.ArgumentList.Add(comando);
        avvio.ArgumentList.Add(mime);
        avvio.ArgumentList.Add(padre.ToString(CultureInfo.InvariantCulture));
        avvio.ArgumentList.Add(((int)massimo.TotalMilliseconds).ToString(CultureInfo.InvariantCulture));
        avvio.ArgumentList.Add(limiti.ByteProcesso.ToString(CultureInfo.InvariantCulture));
        foreach (var nome in avvio.Environment.Keys.Except(VariabiliUtili, StringComparer.OrdinalIgnoreCase).ToList())
        {
            avvio.Environment.Remove(nome);
        }

        avvio.Environment["DOTNET_GCHeapHardLimit"] = limiti.ByteMemoria.ToString("X", CultureInfo.InvariantCulture);
        avvio.Environment["DOTNET_gcServer"] = "0";
        avvio.Environment["DOTNET_DbgEnableMiniDump"] = "0";
        return avvio;
    }

    private static async Task Invia(Stream file, Stream destinazione, CancellationToken annulla)
    {
        // Gli errori di lettura del file sono nostri e si propagano; se è il figlio a chiudere, decide il suo codice di uscita.
        var blocco = new byte[128 * 1024];
        int letti;
        while ((letti = await file.ReadAsync(blocco, annulla)) > 0)
        {
            try
            {
                await destinazione.WriteAsync(blocco.AsMemory(0, letti), annulla);
            }
            catch (IOException)
            {
                return;
            }
        }

        try
        {
            destinazione.Close();
        }
        catch (IOException)
        {
            // Vedi sopra.
        }
    }

    private static async Task<ReadOnlyMemory<byte>> Limitata(Stream uscita, long massimo, int previsti, CancellationToken annulla)
    {
        var ricevuti = new MemoryStream(previsti);
        var blocco = new byte[128 * 1024];
        int letti;
        while ((letti = await uscita.ReadAsync(blocco, annulla)) > 0)
        {
            if (ricevuti.Length + letti > massimo)
            {
                throw new FileNonLeggibile(ErroreElaborazione.FileIlleggibile);
            }

            ricevuti.Write(blocco, 0, letti);
        }

        return ricevuti.GetBuffer().AsMemory(0, (int)ricevuti.Length);
    }
}
