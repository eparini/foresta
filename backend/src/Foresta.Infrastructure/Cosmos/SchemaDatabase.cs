using System.Collections.ObjectModel;
using Foresta.Application;
using Foresta.Domain;
using Microsoft.Azure.Cosmos;

namespace Foresta.Infrastructure.Cosmos;

/// <summary>Contenitori di SPEC 7.2. Li crea il deploy.</summary>
public static class SchemaDatabase
{
    public const string Nome = "foresta";
    public const string Frammenti = "frammenti-v1";
    public const int DimensioniVettore = 1536;

    private const int SoloSeIndicatoNelDocumento = -1;
    private const int Giorno = 24 * 60 * 60;

    /// <param name="testoItaliano">
    /// Indice full-text in italiano: è in anteprima e va prima attivato sull'account. Senza, la
    /// ricerca usa solo i vettori e un filtro testuale.
    /// </param>
    /// <param name="indiceVettori">L'emulatore Linux accetta solo `DiskANN`.</param>
    public static IReadOnlyList<ContainerProperties> Contenitori(
        bool testoItaliano, VectorIndexType indiceVettori = VectorIndexType.QuantizedFlat) =>
    [
        new("utenti", "/id"),
        new("sessioni", "/utenteId") { DefaultTimeToLive = SoloSeIndicatoNelDocumento },
        new("richieste", "/utenteId") { DefaultTimeToLive = Giorno },
        new("inviti", "/email") { DefaultTimeToLive = SoloSeIndicatoNelDocumento },
        new("famiglie", "/famigliaId"),
        CreaContenuti(),
        CreaFrammenti(testoItaliano, indiceVettori),
        new("eventi", "/famigliaId"),
        new("pagamenti", "/famigliaId"),
        new("liste", "/famigliaId"),
        new("conversazioni", "/membroId"),
        new("notifiche", "/famigliaId") { DefaultTimeToLive = 60 * Giorno },
        new("briefing", "/membroId") { DefaultTimeToLive = 7 * Giorno },
    ];

    public static string ContenitoreDi(Type tipo) => tipo.Name switch
    {
        nameof(Utente) => "utenti",
        nameof(Sessione) => "sessioni",
        nameof(RichiestaEseguita) => "richieste",
        nameof(Invito) => "inviti",
        nameof(Famiglia) or nameof(Membro) or nameof(Area) => "famiglie",
        nameof(Contenuto) or nameof(CancellazioneContenuto) or nameof(ImprontaFile) or nameof(RiordinoFile) or nameof(SpesaAi) or nameof(IndiceContenuto) => "contenuti",
        nameof(Conversazione) or nameof(MessaggioChat) => "conversazioni",
        _ => throw new ArgumentOutOfRangeException(nameof(tipo), tipo.Name, null),
    };

    public static string ContenitoreDi(IEnumerable<Scrittura> scritture) =>
        scritture.Select(s => ContenitoreDi((s switch
        {
            Scrittura.Crea(var documento) => documento,
            Scrittura.Sostituisci(var documento, _) => documento,
            _ => throw new ArgumentOutOfRangeException(nameof(scritture)),
        }).GetType())).Distinct().Single();

    /// <summary>Valore di `tipo` nei contenitori con più tipi di documento, nullo dove il tipo è uno solo.</summary>
    public static string? TipoDi(Type tipo) => tipo.Name switch
    {
        nameof(CancellazioneContenuto) => "cancellazione",
        nameof(ImprontaFile) => "impronta",
        nameof(RiordinoFile) => "riordino",
        nameof(SpesaAi) => "spesa",
        nameof(IndiceContenuto) => "indice",
        nameof(Conversazione) => "conversazione",
        nameof(MessaggioChat) => "messaggio",
        nameof(Famiglia) or nameof(Membro) or nameof(Area) or nameof(Contenuto) => tipo.Name.ToLowerInvariant(),
        _ => null,
    };

    /// <summary>Senza indici composti Cosmos DB rifiuta l'ordinamento per istante e identificativo.</summary>
    private static ContainerProperties CreaContenuti()
    {
        var contenitore = new ContainerProperties("contenuti", "/famigliaId") { DefaultTimeToLive = SoloSeIndicatoNelDocumento };
        contenitore.IndexingPolicy.IncludedPaths.Add(new IncludedPath { Path = "/*" });
        foreach (var istante in new[] { "/creatoIl", "/eliminatoIl" })
        {
            contenitore.IndexingPolicy.CompositeIndexes.Add(
            [
                new CompositePath { Path = istante, Order = CompositePathSortOrder.Descending },
                new CompositePath { Path = "/id", Order = CompositePathSortOrder.Descending },
            ]);
        }

        return contenitore;
    }

    private static ContainerProperties CreaFrammenti(bool testoItaliano, VectorIndexType indiceVettori)
    {
        var contenitore = new ContainerProperties(Frammenti, "/famigliaId")
        {
            VectorEmbeddingPolicy = new VectorEmbeddingPolicy(new Collection<Embedding>
            {
                new()
                {
                    Path = "/vettore",
                    DataType = VectorDataType.Float32,
                    DistanceFunction = DistanceFunction.Cosine,
                    Dimensions = DimensioniVettore,
                },
            }),
        };
        var indici = contenitore.IndexingPolicy;
        indici.IncludedPaths.Add(new IncludedPath { Path = "/*" });
        indici.ExcludedPaths.Add(new ExcludedPath { Path = "/vettore/*" });
        indici.VectorIndexes.Add(new VectorIndexPath { Path = "/vettore", Type = indiceVettori });

        if (testoItaliano)
        {
            contenitore.FullTextPolicy = new FullTextPolicy
            {
                DefaultLanguage = "it-IT",
                FullTextPaths = [new FullTextPath { Path = "/testo", Language = "it-IT" }, new FullTextPath { Path = "/titolo", Language = "it-IT" }],
            };
            indici.FullTextIndexes.Add(new FullTextIndexPath { Path = "/testo" });
            indici.FullTextIndexes.Add(new FullTextIndexPath { Path = "/titolo" });
        }

        return contenitore;
    }
}
