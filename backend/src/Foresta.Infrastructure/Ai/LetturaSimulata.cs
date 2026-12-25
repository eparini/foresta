using System.Globalization;
using System.Text;
using Foresta.Application;

namespace Foresta.Infrastructure.Ai;

/// <summary>
/// Finge di leggere un'immagine: restituisce il testo UTF-8 scritto in fondo al file dopo
/// <see cref="Segno"/>, nulla se non c'è. In un PDF vale per la prima pagina richiesta.
/// </summary>
internal sealed class OcrSimulato : IRiconoscimentoTesto
{
    public const string Segno = "TESTO-SIMULATO:";

    /// <summary>Inventato, dell'ordine di grandezza di quelli veri.</summary>
    private const long CostoPagina = 1_500;

    public long Stima(int pagine) => pagine * CostoPagina;

    public async Task<TestoRiconosciuto> Riconosci(string mime, Stream file, IReadOnlyList<int>? pagine, CancellationToken annulla)
    {
        using var dati = new MemoryStream();
        await file.CopyToAsync(dati, annulla);
        var testo = Scritto(dati.GetBuffer().AsSpan(0, (int)dati.Length)) ?? "";
        return new TestoRiconosciuto(
            [.. (pagine ?? [1]).Select((numero, i) => new PaginaTesto(numero, i == 0 ? testo : "", OrigineTesto.Ocr))], Stima(pagine?.Count ?? 1));
    }

    internal static string? Scritto(ReadOnlySpan<byte> file) =>
        file.LastIndexOf(Encoding.ASCII.GetBytes(Segno)) is >= 0 and var inizio ? Encoding.UTF8.GetString(file[(inizio + Segno.Length)..]) : null;
}

/// <summary>
/// Finge di trascrivere: una battuta per ogni riga scritta in fondo al file dopo <see cref="OcrSimulato.Segno"/>, che
/// può cominciare con il secondo, come in "75|Poi il pane". Senza quel segno, una frase fissa: così anche una
/// registrazione vera mostra qualcosa nell'app.
/// </summary>
internal sealed class TrascrizioneSimulata : ITrascrizione
{
    private const long CostoOra = 330_000;

    private static readonly string[] Finta = ["Questa è una trascrizione simulata.", "Le parole vere si leggeranno con il servizio di Azure."];

    public long Stima(TimeSpan durata) => (long)Math.Ceiling(durata.TotalHours * CostoOra);

    public async Task<Trascrizione> Trascrivi(string mime, ReadOnlyMemory<byte> audio, CancellationToken annulla)
    {
        // Lo stesso conto che ha già fatto chi elabora: qui non c'è un servizio che lo rifaccia.
        await Task.Yield();
        var righe = OcrSimulato.Scritto(audio.Span) is { } scritto ? scritto.Split('\n', StringSplitOptions.RemoveEmptyEntries) : Finta;
        var brani = righe.Select((riga, i) => riga.Split('|', 2) is [var secondo, var testo] && int.TryParse(secondo, NumberStyles.None, CultureInfo.InvariantCulture, out var da)
            ? new BranoAudio(TimeSpan.FromSeconds(da), testo)
            : new BranoAudio(TimeSpan.FromSeconds(3 * i), riga)).ToList();
        var durata = brani.Count == 0 ? TimeSpan.Zero : brani[^1].Inizio + TimeSpan.FromSeconds(3);
        return new Trascrizione(brani, durata, Stima(durata));
    }
}

internal sealed class DescrizioneSimulata : IDescrizioneImmagini
{
    private const long Costo = 1_000;

    public long Stima() => Costo;

    public Task<Descrizione> Descrivi(string mime, Stream file, CancellationToken annulla) =>
        Task.FromResult(new Descrizione("Fotografia senza testo leggibile (descrizione simulata).", Costo));
}
