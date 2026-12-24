using Foresta.Application;
using Foresta.Worker.Lettura;

namespace Foresta.Worker;

public static class RegistrazioneWorker
{
    public static IServiceCollection AggiungiElaborazione(this IServiceCollection servizi, IConfiguration configurazione)
    {
        var limiti = (configurazione.GetSection("Elaborazione").Get<ImpostazioniElaborazione>() ?? new()).Verifica();
        var lettura = new LetturaIsolata(new LimitiLettura());
        var inParallelo = configurazione.GetValue("Worker:InParallelo", 2);
        return servizi
            .AddSingleton(limiti)
            .AddSingleton<ILetturaLocale>(lettura)
            .AddSingleton<IAnteprime>(lettura)
            .AddSingleton<IConversioneImmagini>(lettura)
            .AddSingleton<Etichette>()
            .AddSingleton<BudgetAi>()
            .AddSingleton<Elaboratore>()
            .AddSingleton<Indicizzatore>()
            .AddSingleton(s => ActivatorUtilities.CreateInstance<CicloCoda>(s, Math.Max(1, inParallelo)));
    }
}
