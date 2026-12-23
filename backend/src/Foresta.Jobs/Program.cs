using Microsoft.Extensions.Hosting;

// Il job parte ogni ora, fa il lavoro dovuto e termina. Le attività arrivano dalla fase 1 (cestino).
var builder = Host.CreateApplicationBuilder(args);
using var host = builder.Build();
