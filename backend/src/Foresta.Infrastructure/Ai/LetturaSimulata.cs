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
        var contenuto = dati.GetBuffer().AsSpan(0, (int)dati.Length);
        var inizio = contenuto.LastIndexOf(Encoding.ASCII.GetBytes(Segno));
        var testo = inizio < 0 ? "" : Encoding.UTF8.GetString(contenuto[(inizio + Segno.Length)..]);
        return new TestoRiconosciuto(
            [.. (pagine ?? [1]).Select((numero, i) => new PaginaTesto(numero, i == 0 ? testo : "", OrigineTesto.Ocr))], Stima(pagine?.Count ?? 1));
    }
}

internal sealed class DescrizioneSimulata : IDescrizioneImmagini
{
    private const long Costo = 1_000;

    public long Stima() => Costo;

    public Task<Descrizione> Descrivi(string mime, Stream file, CancellationToken annulla) =>
        Task.FromResult(new Descrizione("Fotografia senza testo leggibile (descrizione simulata).", Costo));
}
