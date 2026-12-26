using Foresta.Application;
using Foresta.Prove;
using Foresta.Worker.Lettura;

namespace Foresta.Worker.Tests;

/// <summary>Si misura tutto il processo: qui dentro non gira nient'altro.</summary>
[CollectionDefinition(nameof(MemoriaAudioTest), DisableParallelization = true)]
[Collection(nameof(MemoriaAudioTest))]
public class MemoriaAudioTest
{
    [Fact] // SPEC 8.6: un audio arriva a 100 MB, e il worker ne tratta più di uno insieme
    public async Task Un_m4a_grande_non_si_tiene_in_memoria_in_troppe_copie()
    {
        byte[][] pacchetti = [.. Enumerable.Repeat(new byte[5000], 4000)];
        var file = Audio.M4a(pacchetti);
        using var flusso = new MemoryStream(file);
        ILetturaAudio lettura = new LetturaIsolata(new LimitiLettura());
        var prima = GC.GetTotalAllocatedBytes(precise: true);
        var letto = await lettura.Leggi("audio/mp4", flusso, TestContext.Current.CancellationToken);
        var copie = (GC.GetTotalAllocatedBytes(precise: true) - prima) / (double)file.Length;
        Assert.Equal(("audio/aac", pacchetti.Sum(p => p.Length + 7)), (letto.Mime, letto.Dati.Length));

        // L'originale e l'AAC, con un po' di margine.
        Assert.InRange(copie, 2, 2.5);
    }
}
