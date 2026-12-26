using Foresta.Application;
using Foresta.Infrastructure;
using Foresta.Infrastructure.Ai;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;

// Il job parte ogni ora, fa il lavoro dovuto e termina (SPEC 10). L'ora di Roma la decide il codice.
var builder = Host.CreateApplicationBuilder(args);
builder.Services.AddSingleton(TimeProvider.System);
builder.Services.AggiungiDati(builder.Configuration);
builder.Services.AddSingleton(RegistrazioneAi.ModelloDeiVettori(builder.Configuration, builder.Environment.EnvironmentName));
builder.Services.AddSingleton<Collegati>();
builder.Services.AddSingleton<Etichette>();
builder.Services.AddSingleton<ServizioProposte>();
builder.Services.AddSingleton<ServizioCestino>();
builder.Services.AddSingleton<ServizioListe>();
builder.Services.AddSingleton<Pulizia>();
builder.Services.AddSingleton<ServizioEliminazione>();
builder.Services.AddSingleton<ServizioEsportazioni>();
builder.Services.AddSingleton<ServizioAgenda>();
builder.Services.AddSingleton<ServizioBriefing>();
builder.Services.AddSingleton<Annunci>();
builder.Services.AddSingleton<Promemoria>();
using var host = builder.Build();

var log = host.Services.GetRequiredService<ILogger<Pulizia>>();

// Per primo: gli altri lavori non trovano più ciò che resta di un nucleo eliminato.
var eliminazioni = await host.Services.GetRequiredService<ServizioEliminazione>().CompletaTutte(CancellationToken.None);
log.LogInformation(
    "Nuclei eliminati: {Nuclei} da ripassare, {Documenti} documenti cancellati, {Dimenticati} conclusi", eliminazioni.Nuclei, eliminazioni.Documenti, eliminazioni.Dimenticati);
var esportazioni = await host.Services.GetRequiredService<ServizioEsportazioni>().Cura(CancellationToken.None);
log.LogInformation("Esportazioni: {Riaccodate} riaccodate, {Scadute} scadute", esportazioni.Riaccodate, esportazioni.Scadute);
var esito = await host.Services.GetRequiredService<Pulizia>().Esegui(CancellationToken.None);
log.LogInformation(
    "Pulizia: {Scaduti} scaduti, {Incompleti} incompleti, {Riaccodati} riaccodati, {Cartelle} cartelle cancellate, {Riordinati} riordinati, {DaIndicizzare} da indicizzare, {Conversazioni} conversazioni, {Collegati} con eventi o pagamenti da adeguare, {Voci} eventi e pagamenti cancellati, {Allineate} con proposte da allineare, {Recuperati} catalogati prima delle proposte, {Liste} liste ripulite",
    esito.Scaduti, esito.Incompleti, esito.Riaccodati, esito.CartelleCancellate, esito.Riordinati, esito.DaIndicizzare, esito.Conversazioni, esito.Collegati, esito.Voci, esito.Allineate, esito.Recuperati, esito.Liste);
var briefing = await host.Services.GetRequiredService<ServizioBriefing>().PreparaTutti(CancellationToken.None);
log.LogInformation("Briefing: {Preparati} preparati", briefing.Preparati);
var promemoria = await host.Services.GetRequiredService<Promemoria>().Prepara(CancellationToken.None);
var notifiche = await host.Services.GetRequiredService<Annunci>().Recupera(CancellationToken.None);
log.LogInformation("Notifiche: {Creati} promemoria, {Riprese} riaccodate", promemoria.Creati, notifiche.Riprese);
IReadOnlyList<(string Id, string Errore)> falliti =
    [.. eliminazioni.Falliti, .. esportazioni.Falliti, .. esito.Falliti, .. briefing.Falliti, .. promemoria.Falliti, .. notifiche.Falliti];
foreach (var (id, errore) in falliti)
{
    log.LogError("Lavoro non riuscito per {Id}: {Errore}", id, errore);
}

return falliti.Count == 0 ? 0 : 1;
