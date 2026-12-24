using Foresta.Application;
using Microsoft.Extensions.AI;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;

namespace Foresta.Infrastructure.Ai;

public static class RegistrazioneAi
{
    private const string Simulato = "simulato";

    /// <summary>
    /// Sceglie chi legge le immagini e chi cataloga. I fornitori veri non ci sono ancora: senza
    /// `Ai:Fornitore` l'avvio si ferma, non si ripiega mai su quelli simulati.
    /// </summary>
    /// <param name="ambiente">Nome dell'ambiente dell'host.</param>
    public static IServiceCollection AggiungiAi(this IServiceCollection servizi, IConfiguration configurazione, string ambiente)
    {
        if (configurazione["Ai:Fornitore"] != Simulato)
        {
            throw new InvalidOperationException("Manca un fornitore valido in Ai:Fornitore");
        }

        // Dati inventati in un archivio vero sarebbero indistinguibili da quelli letti. Oltre all'ambiente
        // conta dove finiscono i dati: devono stare tutti su questo computer.
        var locale = new[] { "Cosmos:Endpoint", "File:Endpoint", "Code:Endpoint" }
            .All(nome => Uri.TryCreate(configurazione[nome], UriKind.Absolute, out var indirizzo) && indirizzo.IsLoopback);
        if (ambiente != "Development" || !locale)
        {
            throw new InvalidOperationException("I fornitori simulati funzionano solo in sviluppo e con gli emulatori locali");
        }

        return servizi
            .AddSingleton<IChatClient>(new ModelloSimulato())
            .AddSingleton<ICatalogatore>(s => new CatalogatoreChat(s.GetRequiredService<IChatClient>(), ModelloSimulato.Nome, new PrezzoModello(250_000, 2_000_000)))
            .AddSingleton<IRiconoscimentoTesto>(new OcrSimulato())
            .AddSingleton<IDescrizioneImmagini>(new DescrizioneSimulata());
    }
}
