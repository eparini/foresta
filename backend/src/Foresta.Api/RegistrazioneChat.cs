using Foresta.Application;
using Foresta.Infrastructure.Ai;

namespace Foresta.Api;

internal static class RegistrazioneChat
{
    /// <param name="ambiente">Nome dell'ambiente dell'host.</param>
    public static IServiceCollection AggiungiChat(this IServiceCollection servizi, IConfiguration configurazione, string ambiente)
    {
        // Il tetto è uno solo per nucleo (SPEC 11): API e worker devono avere lo stesso valore.
        var limiti = (configurazione.GetSection("Elaborazione").Get<ImpostazioniElaborazione>() ?? new()).Verifica();
        var chat = (configurazione.GetSection("Chat").Get<ImpostazioniChat>() ?? new()).Verifica();

        // Il tempo dell'host copre anche l'attesa delle risposte in corso.
        servizi.Configure<HostOptions>(o => o.ShutdownTimeout = chat.Spegnimento + TimeSpan.FromSeconds(8));
        return servizi
            .AggiungiAiChat(configurazione, ambiente)
            .AddSingleton(limiti)
            .AddSingleton(chat)
            .AddSingleton<BudgetAi>()
            .AddSingleton<ServizioVettori>()
            .AddSingleton<Ricerca>()
            .AddSingleton<ServizioConversazioni>()
            .AddSingleton<ServizioAzioni>()
            .AddSingleton<StrumentiAgenda>()
            .AddSingleton<StrumentiAzioni>()
            .AddSingleton<StrumentiChat>()
            .AddSingleton<MotoreChat>()
            .AddSingleton<RisposteInCorso>()
            .AddHostedService(s => s.GetRequiredService<RisposteInCorso>());
    }
}
