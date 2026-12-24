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
public sealed class LetturaIsolata(LimitiLettura limiti) : ILetturaLocale
{
    internal const string Comando = "leggi-testo";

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

    private static readonly TimeSpan MassimaPartenza = TimeSpan.FromSeconds(30);

    private static readonly JsonSerializerOptions Formato = JsonSerializerOptions.Web;

    public async Task<TestoLocale> Leggi(string mime, Stream file, CancellationToken annulla)
    {
        using var figlio = Process.Start(Avvio(mime)) ?? throw new InvalidOperationException("Processo non avviato");
        using var tempo = CancellationTokenSource.CreateLinkedTokenSource(annulla);
        try
        {
            await AttendiPartenza(figlio, annulla);
            tempo.CancelAfter(limiti.Tempo);

            // Lo standard error di un processo caduto può citare il documento: si svuota e non si registra.
            var errori = figlio.StandardError.BaseStream.CopyToAsync(Stream.Null, tempo.Token);
            var uscita = Limitata(figlio.StandardOutput.BaseStream, ((long)limiti.Caratteri * BytePerCarattere) + (1024 * 1024), tempo.Token);
            await Invia(file, figlio.StandardInput.BaseStream, tempo.Token);
            var risultato = await uscita;
            await errori;
            await figlio.WaitForExitAsync(tempo.Token);
            return figlio.ExitCode switch
            {
                0 => JsonSerializer.Deserialize<TestoLocale>(risultato, Formato) ?? throw new FileNonLeggibile(ErroreElaborazione.FileIlleggibile),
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

    /// <summary>Lato figlio: file da standard input, testo in JSON su standard output.</summary>
    internal static async Task<int> Figlio(string mime)
    {
        await using var uscita = Console.OpenStandardOutput();
        uscita.WriteByte(Partito);
        await uscita.FlushAsync();
        try
        {
            await using var ingresso = Console.OpenStandardInput();
            var letto = await new LetturaLocale(new LimitiLettura()).Leggi(mime, ingresso, CancellationToken.None);
            await JsonSerializer.SerializeAsync(uscita, letto, Formato);
            return 0;
        }
        catch (FileNonLeggibile e)
        {
            return e.Errore == ErroreElaborazione.FileProtetto ? UscitaProtetto : UscitaIlleggibile;
        }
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

    private ProcessStartInfo Avvio(string mime)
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

        avvio.ArgumentList.Add(Comando);
        avvio.ArgumentList.Add(mime);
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

    private static async Task<byte[]> Limitata(Stream uscita, long massimo, CancellationToken annulla)
    {
        using var ricevuti = new MemoryStream();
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

        return ricevuti.ToArray();
    }
}
