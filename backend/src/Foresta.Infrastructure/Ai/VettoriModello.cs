using System.ClientModel;
using Foresta.Application;
using Foresta.Infrastructure.Cosmos;
using Microsoft.Extensions.AI;

namespace Foresta.Infrastructure.Ai;

/// <summary>Ruolo `Embedding` (SPEC 8.4) su un qualsiasi generatore: calcola i costi e traduce gli errori.</summary>
/// <param name="prezzo">Milionesimi di euro per milione di token.</param>
public sealed class VettoriModello(IEmbeddingGenerator<string, Embedding<float>> client, string modello, long prezzo) : IVettori
{
    /// <summary>Per eccesso: in italiano un token è in media più lungo.</summary>
    private const int CaratteriPerToken = 3;

    /// <summary>Il limite del servizio per una richiesta.</summary>
    private const long MassimoToken = 300_000;

    public string Modello => modello;

    public long Stima(IReadOnlyList<string> testi) => Costo(testi.Sum(t => (t.Length / CaratteriPerToken) + 1L));

    public async Task<VettoriCalcolati> Calcola(IReadOnlyList<string> testi, CancellationToken annulla)
    {
        var stima = Stima(testi);
        GeneratedEmbeddings<Embedding<float>> risposta;
        try
        {
            risposta = await client.GenerateAsync(testi, new EmbeddingGenerationOptions { ModelId = modello, Dimensions = SchemaDatabase.DimensioniVettore }, annulla);
        }
        catch (ClientResultException e) when (ErroriServizio.DelClient(e, stima) is { } tradotto)
        {
            throw tradotto;
        }
        catch (Exception e) when (!annulla.IsCancellationRequested && ErroriServizio.DiRete(e) is { } tradotto)
        {
            throw tradotto;
        }
        catch (Exception e) when (!annulla.IsCancellationRequested && e is not (ServizioNonDisponibile or RichiestaRifiutata))
        {
            throw new RichiestaRifiutata(stima) { Motivo = "risposta_anomala", Stimato = true };
        }

        // Un consumo assente o impossibile non deve allargare il tetto di spesa: vale la stima.
        long? token = risposta.Usage?.InputTokenCount is > 0 and <= MassimoToken and var letti ? letti : null;
        var costo = token is { } veri ? Costo(veri) : stima;

        // Un vettore sbagliato nel database darebbe risultati a caso, senza errori.
        return risposta.Count == testi.Count && risposta.All(v => Valido(v.Vector.Span))
            ? new VettoriCalcolati([.. risposta.Select(v => v.Vector.ToArray())], costo)
            : throw new RichiestaRifiutata(costo) { Motivo = "vettori_anomali", Stimato = token is null };
    }

    private long Costo(long token) => new PrezzoModello(prezzo, 0).Costo(token, 0);

    private static bool Valido(ReadOnlySpan<float> vettore)
    {
        if (vettore.Length != SchemaDatabase.DimensioniVettore)
        {
            return false;
        }

        var norma = 0d;
        foreach (var v in vettore)
        {
            norma += (double)v * v;
        }

        // Con lo zero il coseno non è definito.
        return double.IsFinite(norma) && norma > 0;
    }
}
