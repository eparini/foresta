using System.Text.RegularExpressions;
using Foresta.Application;
using Foresta.Infrastructure.Ai;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Logging;

namespace Foresta.Infrastructure.Notifiche;

public static partial class RegistrazioneNotifiche
{
    private const string Vero = "firebase";

    /// <summary>Per il worker, l'unico che invia. Si sceglie con `Notifiche:Fornitore`; si può partire anche senza.</summary>
    /// <param name="ambiente">Nome dell'ambiente dell'host.</param>
    public static IServiceCollection AggiungiNotifiche(this IServiceCollection servizi, IConfiguration configurazione, string ambiente) =>
        Fornitori.Scelto(configurazione, "Notifiche:Fornitore", Vero, ambiente) switch
        {
            Fornitori.Simulato => servizi.AddSingleton<IInvioNotifiche, InvioSimulato>(),
            Fornitori.Nessuno => servizi.AddSingleton<IInvioNotifiche, InvioAssente>(),
            Vero => Firebase(servizi, configurazione),
            _ => throw new InvalidOperationException("Manca un fornitore valido in Notifiche:Fornitore"),
        };

    /// <summary>Legge subito tutta la configurazione: se manca qualcosa si ferma l'avvio, non la prima notifica.</summary>
    private static IServiceCollection Firebase(IServiceCollection servizi, IConfiguration configurazione)
    {
        var sezione = configurazione.GetSection("Notifiche:Firebase");
        var progetto = Valore("Progetto", Progetto());
        var federazione = new FederazioneGoogle(Valore("Risorsa", Risorsa()), Valore("Provider", Provider()), Valore("Account", Account()));
        var identita = RegistrazioneAi.Identita(configurazione["AZURE_CLIENT_ID"]);
        var http = RegistrazioneAi.Http();
        return servizi.AddSingleton<IInvioNotifiche>(s =>
            new InvioFirebase(http, new IdentitaGoogleCloud(http, identita, federazione, s.GetRequiredService<TimeProvider>()), progetto));

        string Valore(string nome, Regex forma) =>
            sezione[nome] is { } valore && forma.IsMatch(valore) ? valore : throw new InvalidOperationException($"Manca un valore valido in {sezione.Path}:{nome}");
    }

    [GeneratedRegex(@"^[a-z][a-z0-9-]{4,28}[a-z0-9]\z")]
    private static partial Regex Progetto();

    [GeneratedRegex(@"^api://[A-Za-z0-9./_-]+\z")]
    private static partial Regex Risorsa();

    [GeneratedRegex(@"^//iam\.googleapis\.com/projects/[0-9]+/locations/global/workloadIdentityPools/[a-z0-9-]+/providers/[a-z0-9-]+\z")]
    private static partial Regex Provider();

    [GeneratedRegex(@"^[a-z0-9-]+@[a-z0-9-]+\.iam\.gserviceaccount\.com\z")]
    private static partial Regex Account();
}

/// <summary>In sviluppo: nessun telefono riceve nulla, e nel log resta che cosa sarebbe partito.</summary>
internal sealed class InvioSimulato(ILogger<InvioSimulato> log) : IInvioNotifiche
{
    public bool Attivo => true;

    public Task<EsitoInvio> Invia(string fid, MessaggioNotifica messaggio, CancellationToken annulla)
    {
        log.LogInformation("Notifica {NotificaId} per {MembroId}: {Tipo}, simulata", messaggio.NotificaId, messaggio.MembroId, messaggio.Tipo);
        return Task.FromResult(EsitoInvio.Inviato);
    }
}

/// <summary>Finché Firebase non c'è.</summary>
internal sealed class InvioAssente : IInvioNotifiche
{
    public bool Attivo => false;

    public Task<EsitoInvio> Invia(string fid, MessaggioNotifica messaggio, CancellationToken annulla) => throw new NotSupportedException();
}
