using Foresta.Application;
using Foresta.Domain;
using Microsoft.Extensions.AI;

namespace Foresta.Infrastructure.Ai;

/// <summary>
/// Ruolo `Visione`. Al modello va l'anteprima e non l'originale: costa meno, e non porta con sé la
/// posizione GPS né altri metadati della fotografia.
/// </summary>
public sealed class DescrizioneChat(RuoloModello ruolo, IAnteprime anteprime) : IDescrizioneImmagini
{
    /// <summary>[A] Istruzioni e un'immagine di 1280 pixel, per eccesso. Il costo vero arriva con la risposta.</summary>
    private const int TokenIngresso = 3500;

    private static readonly string Istruzioni = PromptEstrazione.Leggi("descrizione-1.md");

    public long Stima() => ruolo.Stima(TokenIngresso);

    /// <returns>Un testo vuoto se l'immagine non si può descrivere: resta consultabile, non è un errore.</returns>
    public async Task<Descrizione> Descrivi(string mime, Stream file, CancellationToken annulla)
    {
        // Né la libreria delle anteprime né il modello leggono HEIC.
        if (!FormatoFile.ConAnteprima(mime))
        {
            return new Descrizione("", 0);
        }

        byte[] jpeg;
        try
        {
            jpeg = await anteprime.Crea(mime, file, annulla);
        }
        catch (FileNonLeggibile)
        {
            return new Descrizione("", 0);
        }

        try
        {
            var (testo, costo) = await ruolo.Chiedi(Istruzioni, new DataContent(jpeg, "image/jpeg"), TokenIngresso, null, annulla);
            return new Descrizione(testo, costo);
        }
        catch (RichiestaRifiutata e)
        {
            return new Descrizione("", e.Costo);
        }
    }
}
