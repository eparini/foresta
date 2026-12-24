using System.Text.Json;
using System.Text.Json.Serialization;
using Foresta.Domain;

namespace Foresta.Application;

/// <summary>Il testo già estratto da un contenuto: `testo.json` per i file, il contenuto stesso per le note.</summary>
public sealed class ArchivioTesti(IArchivioFile file)
{
    private static readonly JsonSerializerOptions Formato = new(JsonSerializerDefaults.Web)
    {
        Converters = { new JsonStringEnumConverter(JsonNamingPolicy.SnakeCaseLower, allowIntegerValues: false) },
    };

    /// <summary>
    /// Nullo se non c'è ancora, se viene da un'altra copia dell'originale o se è rovinato: chi elabora
    /// rilegge l'originale, chi cerca ne fa a meno.
    /// </summary>
    public async Task<TestoEstratto?> Leggi(Contenuto contenuto, CancellationToken annulla)
    {
        if (contenuto.File is not { } dati)
        {
            return DiNota(contenuto);
        }

        await using var json = await file.Leggi(PercorsiFile.Testo(contenuto), annulla);
        try
        {
            var testo = json is null ? null : await JsonSerializer.DeserializeAsync<TestoEstratto>(json, Formato, annulla);
            return testo is not null && testo.VersioneFile == dati.Versione ? testo : null;
        }
        catch (JsonException)
        {
            return null;
        }
    }

    /// <returns>Il testo com'è stato salvato, senza caratteri che non si possono mostrare.</returns>
    internal async Task<TestoEstratto> Salva(Contenuto contenuto, TestoEstratto estratto, CancellationToken annulla)
    {
        var pulito = estratto with
        {
            Pagine = [.. estratto.Pagine.Select(p => p with { Testo = Riscontri.Pulisci(p.Testo), Nome = p.Nome is null ? null : Riscontri.Riga(p.Nome, 100) })],
        };
        await file.Salva(PercorsiFile.Testo(contenuto), JsonSerializer.SerializeToUtf8Bytes(pulito, Formato), "application/json", annulla);
        return pulito;
    }

    internal static TestoEstratto DiNota(Contenuto contenuto) =>
        new() { VersioneFile = "", Pagine = [new PaginaTesto(1, Riscontri.Pulisci(contenuto.Testo ?? ""))] };
}
