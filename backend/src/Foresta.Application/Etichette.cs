using System.Text.RegularExpressions;
using Foresta.Domain;

namespace Foresta.Application;

/// <summary>Persone e aree di un contenuto (F-CAT-02, F-IMP-05).</summary>
public sealed partial class Etichette(IDeposito deposito, IRicercaContenuti ricerca, ICodaElaborazione coda, TimeProvider orologio)
{
    public static bool AreaValida(string? id) => id is not null && FormatoArea().IsMatch(id);

    /// <summary>
    /// Persone e aree devono esistere nel nucleo ed essere attive. Chi corregge un contenuto può
    /// però lasciare quelle che ha già, per esempio un'area archiviata.
    /// </summary>
    public async Task Convalida(
        Convalida convalida, string famigliaId, IReadOnlyList<string>? personeIds, IReadOnlyList<string>? areeIds, Contenuto? attuale, CancellationToken annulla)
    {
        if (personeIds is { Count: > 0 })
        {
            var attive = (await deposito.Elenca<Membro>(famigliaId, annulla)).Where(m => m.Valore.RimossoIl is null).Select(m => m.Valore.Id);
            Richiedi("personeIds", personeIds, attive.Concat(attuale?.PersoneIds ?? []));
        }

        if (areeIds is { Count: > 0 })
        {
            var attive = (await deposito.Elenca<Area>(famigliaId, annulla)).Where(a => !a.Valore.Archiviata).Select(a => a.Valore.Id);
            Richiedi("areeIds", areeIds, attive.Concat(attuale?.AreeIds ?? []));
        }

        void Richiedi(string campo, IReadOnlyList<string> scelte, IEnumerable<string> ammesse) =>
            convalida.Richiedi(
                campo, scelte.Distinct().Count() == scelte.Count && scelte.All(ammesse.ToHashSet().Contains), "Identificativi sconosciuti o ripetuti");
    }

    /// <summary>F-IMP-05. Si può ripetere: cerca ogni volta i contenuti rimasti.</summary>
    public async Task TogliMembro(string famigliaId, string membroId, CancellationToken annulla)
    {
        foreach (var id in await ricerca.ConEtichetta(famigliaId, membroId, annulla))
        {
            await Togli(famigliaId, id, [membroId], annulla);
        }
    }

    /// <summary>
    /// Da chiamare dopo aver salvato nuove persone. Se una è stata rimossa mentre si salvava, la
    /// pulizia della rimozione può essere già passata: l'etichetta si toglie qui.
    /// </summary>
    public async Task<Documento<Contenuto>> Ricontrolla(Documento<Contenuto> salvato, CancellationToken annulla)
    {
        var contenuto = salvato.Valore;
        if (contenuto.PersoneIds.Count == 0)
        {
            return salvato;
        }

        var tolti = (await deposito.Elenca<Membro>(contenuto.FamigliaId, annulla))
            .Where(m => m.Valore is { RimossoIl: not null, AvevaAccount: false }).Select(m => m.Valore.Id)
            .Intersect(contenuto.PersoneIds).ToList();
        return tolti.Count == 0 ? salvato : await Togli(contenuto.FamigliaId, contenuto.Id, tolti, annulla) ?? salvato;
    }

    private async Task<Documento<Contenuto>?> Togli(string famigliaId, string contenutoId, IReadOnlyCollection<string> membri, CancellationToken annulla)
    {
        var rimasto = await Ripetizioni.SuConflitto(async () =>
        {
            var letto = await deposito.Leggi<Contenuto>(famigliaId, contenutoId, annulla);
            if (letto is null || !letto.Valore.PersoneIds.Intersect(membri).Any())
            {
                return letto;
            }

            var senza = letto.Valore with { PersoneIds = [.. letto.Valore.PersoneIds.Except(membri)], AggiornatoIl = orologio.GetUtcNow() };
            var etag = await deposito.Scrivi(famigliaId, [new Scrittura.Sostituisci(senza, letto.Etag)], annulla);
            return new Documento<Contenuto>(senza, etag[0]);
        });
        if (rimasto is not null)
        {
            await coda.ChiediAllineamento(rimasto.Valore);
        }

        return rimasto;
    }

    [GeneratedRegex(@"^(area-[a-z]+|[0-9A-HJKMNP-TV-Z]{26})\z")]
    private static partial Regex FormatoArea();
}
