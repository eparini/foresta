using Foresta.Domain;

namespace Foresta.Application;

/// <summary>SPEC 7.1.</summary>
public static class PercorsiFile
{
    public static string Cartella(string famigliaId, string contenutoId) => $"{famigliaId}/{contenutoId}/";

    /// <summary>
    /// Dove scrive l'app. È diverso dall'originale, che nasce solo dopo la verifica: così un URL
    /// ancora valido non può sostituire un file già verificato.
    /// </summary>
    public static string Caricamento(Contenuto contenuto) => $"{Cartella(contenuto.FamigliaId, contenuto.Id)}caricamento";

    public static string Originale(Contenuto contenuto) =>
        $"{Cartella(contenuto.FamigliaId, contenuto.Id)}originale.{FormatoFile.EstensioneDi(contenuto.File!.Mime, contenuto.File.NomeOriginale)}";

    public static string Testo(Contenuto contenuto) => $"{Cartella(contenuto.FamigliaId, contenuto.Id)}testo.json";

    public static string Anteprima(Contenuto contenuto) => $"{Cartella(contenuto.FamigliaId, contenuto.Id)}anteprima.jpg";
}
