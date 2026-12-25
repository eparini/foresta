using System.Globalization;
using Foresta.Worker;
using Foresta.Worker.Lettura;

// Lo stesso programma fa da processo figlio che legge un solo file (vedi LetturaIsolata). Il figlio non
// deve toccare Avvio: caricherebbe librerie che non gli servono.
return args is [LetturaIsolata.LeggiTesto or LetturaIsolata.CreaAnteprima or LetturaIsolata.ConvertiImmagine or LetturaIsolata.LeggiAudio, var mime, var padre, var millisecondi, var byteMassimi]
    ? await LetturaIsolata.Figlio(
        args[0],
        mime,
        int.Parse(padre, CultureInfo.InvariantCulture),
        TimeSpan.FromMilliseconds(int.Parse(millisecondi, CultureInfo.InvariantCulture)),
        long.Parse(byteMassimi, CultureInfo.InvariantCulture))
    : await Avvio.Esegui(args);
