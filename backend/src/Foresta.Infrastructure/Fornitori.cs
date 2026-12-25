using Microsoft.Extensions.Configuration;

namespace Foresta.Infrastructure;

/// <summary>Chi fa il lavoro fuori da Foresta, scelto in configurazione: un simulatore, quello vero o nessuno.</summary>
internal static class Fornitori
{
    public const string Simulato = "simulato";
    public const string Nessuno = "nessuno";

    /// <summary>
    /// Senza un valore valido chi chiama ferma l'avvio: non si ripiega mai sui simulati, né si usano per caso quelli
    /// veri.
    /// </summary>
    /// <param name="nome">Dove sta in configurazione, per esempio `Ai:Fornitore`.</param>
    /// <param name="vero">Come si chiama quello vero.</param>
    /// <param name="ambiente">Nome dell'ambiente dell'host.</param>
    public static string? Scelto(IConfiguration configurazione, string nome, string vero, string ambiente)
    {
        var locali = new[] { "Cosmos:Endpoint", "File:Endpoint", "Code:Endpoint" }
            .Select(n => Uri.TryCreate(configurazione[n], UriKind.Absolute, out var indirizzo) ? indirizzo.IsLoopback : (bool?)null)
            .ToList();
        var scelto = configurazione[nome];

        // Dati inventati in un archivio vero sarebbero indistinguibili da quelli letti. Oltre all'ambiente
        // conta dove finiscono i dati: devono stare tutti su questo computer.
        if (scelto == Simulato && (ambiente != "Development" || !locali.TrueForAll(l => l == true)))
        {
            throw new InvalidOperationException("I fornitori simulati funzionano solo in sviluppo e con gli emulatori locali");
        }

        // I runner di GitHub impostano CI. Senza una variabile d'ambiente .NET dice "Production": da sola non basta.
        if (scelto == vero && (ambiente != "Production" || !locali.TrueForAll(l => l == false) || !string.IsNullOrEmpty(configurazione["CI"])))
        {
            throw new InvalidOperationException("I fornitori veri costano o avvisano persone vere: funzionano solo in produzione, mai con gli emulatori o in CI");
        }

        return scelto;
    }
}
