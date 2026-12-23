// Il consumo della coda arriva con la catalogazione, nella fase 1.
var builder = Host.CreateApplicationBuilder(args);
await builder.Build().RunAsync();
