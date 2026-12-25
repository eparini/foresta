using Foresta.Domain;

namespace Foresta.Application;

/// <summary>SPEC 7.1.</summary>
public static class PercorsiFile
{
    /// <summary>Tutto ciò che un nucleo ha in un contenitore di file, foto dei membri comprese.</summary>
    public static string Nucleo(string famigliaId) => $"{famigliaId}/";

    /// <summary>Nel contenitore `esportazioni`.</summary>
    public static string CartellaEsportazione(string famigliaId, string esportazioneId) => $"{Nucleo(famigliaId)}{esportazioneId}/";

    public static string FileEsportazione(Esportazione esportazione, string versione) => $"{CartellaEsportazione(esportazione.FamigliaId, esportazione.Id)}{versione}.zip";

    public static string Cartella(string famigliaId, string contenutoId) => $"{famigliaId}/{contenutoId}/";

    /// <summary>
    /// Dove scrive l'app. È diverso dall'originale, che nasce solo dopo la verifica: così un URL
    /// ancora valido non può sostituire un file già verificato.
    /// </summary>
    public static string Caricamento(Contenuto contenuto) => $"{Cartella(contenuto.FamigliaId, contenuto.Id)}caricamento";

    /// <summary>Ogni verifica usa un nome nuovo, che non si sovrascrive mai: vale quello indicato nel contenuto.</summary>
    public static string Originale(Contenuto contenuto) => contenuto.File is { Versione: { } versione, Estensione: { } estensione }
        ? $"{Originali(contenuto)}{versione}.{estensione}"
        : throw new InvalidOperationException("File non ancora verificato");

    /// <summary>Inizio comune a tutte le copie, comprese quelle non accettate.</summary>
    public static string Originali(Contenuto contenuto) => $"{Cartella(contenuto.FamigliaId, contenuto.Id)}originale-";

    public static string Testo(Contenuto contenuto) => $"{Cartella(contenuto.FamigliaId, contenuto.Id)}testo.json";

    public static string Anteprima(Contenuto contenuto) => $"{Cartella(contenuto.FamigliaId, contenuto.Id)}anteprima.jpg";
}
