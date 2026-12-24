using System.Buffers.Binary;
using System.Security.Cryptography;
using System.Text;
using Foresta.Application;
using Foresta.Infrastructure.Cosmos;
using Microsoft.Extensions.AI;

namespace Foresta.Infrastructure.Ai;

/// <summary>
/// Vettori finti: ogni parola vale una direzione scelta dalla sua impronta, quindi due testi sono vicini se hanno
/// parole in comune. Non conosce i significati: non dice nulla sulla qualità di un modello vero.
/// </summary>
internal sealed class VettoriSimulati : IEmbeddingGenerator<string, Embedding<float>>
{
    public const string Nome = "vettori-simulati";

    public Task<GeneratedEmbeddings<Embedding<float>>> GenerateAsync(
        IEnumerable<string> values, EmbeddingGenerationOptions? options = null, CancellationToken cancellationToken = default)
    {
        cancellationToken.ThrowIfCancellationRequested();
        var testi = values.ToList();
        return Task.FromResult(new GeneratedEmbeddings<Embedding<float>>(testi.Select(t => new Embedding<float>(Di(t))))
        {
            Usage = new UsageDetails { InputTokenCount = testi.Sum(t => (t.Length / 4) + 1) },
        });
    }

    private static float[] Di(string testo)
    {
        var vettore = new double[SchemaDatabase.DimensioniVettore];

        // Un testo senza parole non deve dare un vettore nullo.
        vettore[0] = 0.01;
        var parole = new string([.. Riscontri.Normalizza(testo).Select(c => char.IsLetterOrDigit(c) ? c : ' ')])
            .Split(' ', StringSplitOptions.RemoveEmptyEntries).SelectMany(TerminiRicerca.Di).Select(TerminiRicerca.Radice);
        foreach (var (parola, volte) in parole.CountBy(p => p))
        {
            var impronta = SHA256.HashData(Encoding.UTF8.GetBytes(parola));
            var peso = Math.Sqrt(volte);
            for (var i = 0; i < 4; i++)
            {
                vettore[BinaryPrimitives.ReadUInt32LittleEndian(impronta.AsSpan(i * 4)) % vettore.Length] += (impronta[16 + i] & 1) == 0 ? peso : -peso;
            }
        }

        var norma = Math.Sqrt(vettore.Sum(v => v * v));
        return [.. vettore.Select(v => (float)(v / norma))];
    }

    public object? GetService(Type serviceType, object? serviceKey = null) => null;

    public void Dispose()
    {
        // Niente da liberare.
    }
}
