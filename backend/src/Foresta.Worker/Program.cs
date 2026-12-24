using Foresta.Worker;
using Foresta.Worker.Lettura;

// Lo stesso programma fa da processo figlio che legge un solo file (vedi LetturaIsolata). Il figlio non
// deve toccare Avvio: caricherebbe librerie che non gli servono.
return args is [LetturaIsolata.Comando, var mime]
    ? await LetturaIsolata.Figlio(mime)
    : await Avvio.Esegui(args);
