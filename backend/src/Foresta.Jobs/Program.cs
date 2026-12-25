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
builder.Services.AddSingleton<Pulizia>();
using var host = builder.Build();

var log = host.Services.GetRequiredService<ILogger<Pulizia>>();
var esito = await host.Services.GetRequiredService<Pulizia>().Esegui(CancellationToken.None);
log.LogInformation(
    "Pulizia: {Scaduti} scaduti, {Incompleti} incompleti, {Riaccodati} riaccodati, {Cartelle} cartelle cancellate, {Riordinati} riordinati, {DaIndicizzare} da indicizzare, {Conversazioni} conversazioni, {Collegati} con eventi o pagamenti da adeguare, {Voci} eventi e pagamenti cancellati, {Allineate} con proposte da allineare, {Recuperati} catalogati prima delle proposte",
    esito.Scaduti, esito.Incompleti, esito.Riaccodati, esito.CartelleCancellate, esito.Riordinati, esito.DaIndicizzare, esito.Conversazioni, esito.Collegati, esito.Voci, esito.Allineate, esito.Recuperati);
foreach (var (id, errore) in esito.Falliti)
{
    log.LogError("Pulizia non riuscita per {Id}: {Errore}", id, errore);
}

return esito.Falliti.Count == 0 ? 0 : 1;
