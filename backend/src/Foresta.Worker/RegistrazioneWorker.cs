using Foresta.Application;
using Foresta.Worker.Lettura;

namespace Foresta.Worker;

public static class RegistrazioneWorker
{
    public static IServiceCollection AggiungiElaborazione(this IServiceCollection servizi, IConfiguration configurazione)
    {
        var limiti = (configurazione.GetSection("Elaborazione").Get<ImpostazioniElaborazione>() ?? new()).Verifica();
        var lettura = new LetturaIsolata(new LimitiLettura());
        var inParallelo = configurazione.GetValue("Worker:InParallelo", CicloCoda.MinimoInParallelo);
        return servizi
            .AddSingleton(limiti)
            .AddSingleton<ILetturaLocale>(lettura)
            .AddSingleton<ILetturaAudio>(lettura)
            .AddSingleton<IAnteprime>(lettura)
            .AddSingleton<IConversioneImmagini>(lettura)
            .AddSingleton<Etichette>()
            .AddSingleton<Collegati>()
            .AddSingleton<ServizioProposte>()
            .AddSingleton<Annunci>()
            .AddSingleton<ServizioDispositivi>()
            .AddSingleton<Consegna>()
            .AddSingleton<Esportatore>()
            .AddSingleton<ServizioEliminazione>()
            .AddSingleton<BudgetAi>()
            .AddSingleton<Elaboratore>()
            .AddSingleton<ServizioVettori>()
            .AddSingleton<Indicizzatore>()
            .AddSingleton(s => ActivatorUtilities.CreateInstance<CicloCoda>(s, inParallelo));
    }
}
