using System.Text.RegularExpressions;
using Foresta.Domain;

namespace Foresta.Application;

/// <summary>Persone e aree di contenuti, eventi e pagamenti (F-CAT-02, F-IMP-05).</summary>
public sealed partial class Etichette(IDeposito deposito, IRicercaContenuti ricerca, IRicercaAgenda agenda, ICodaElaborazione coda, TimeProvider orologio)
{
    public static bool AreaValida(string? id) => id is not null && FormatoArea().IsMatch(id);

    /// <summary>
    /// Persone e aree devono esistere nel nucleo ed essere attive. Chi corregge un contenuto può
    /// però lasciare quelle che ha già, per esempio un'area archiviata.
    /// </summary>
    public async Task Convalida(
        Convalida convalida, string famigliaId, IReadOnlyList<string>? personeIds, IReadOnlyList<string>? areeIds, Contenuto? attuale, CancellationToken annulla)
    {
        await Persone(convalida, famigliaId, "personeIds", personeIds, attuale?.PersoneIds, annulla);
        await Aree(convalida, famigliaId, "areeIds", areeIds, attuale?.AreeIds, annulla);
    }

    public async Task Persone(
        Convalida convalida, string famigliaId, string campo, IReadOnlyList<string>? scelte, IReadOnlyList<string>? attuali, CancellationToken annulla)
    {
        if (scelte is { Count: > 0 })
        {
            Richiedi(convalida, campo, scelte, [.. await PersoneAttive(famigliaId, annulla), .. attuali ?? []]);
        }
    }

    public async Task Aree(
        Convalida convalida, string famigliaId, string campo, IReadOnlyList<string>? scelte, IReadOnlyList<string>? attuali, CancellationToken annulla)
    {
        if (scelte is { Count: > 0 })
        {
            Richiedi(convalida, campo, scelte, [.. await AreeAttive(famigliaId, annulla), .. attuali ?? []]);
        }
    }

    public async Task<IReadOnlySet<string>> PersoneAttive(string famigliaId, CancellationToken annulla) =>
        (await deposito.Elenca<Membro>(famigliaId, annulla)).Where(m => m.Valore.RimossoIl is null).Select(m => m.Valore.Id).ToHashSet();

    public async Task<IReadOnlySet<string>> AreeAttive(string famigliaId, CancellationToken annulla) =>
        (await deposito.Elenca<Area>(famigliaId, annulla)).Where(a => !a.Valore.Archiviata).Select(a => a.Valore.Id).ToHashSet();

    private static void Richiedi(Convalida convalida, string campo, IReadOnlyList<string> scelte, HashSet<string> ammesse) =>
        convalida.Richiedi(campo, scelte.Distinct().Count() == scelte.Count && scelte.All(s => s is not null && ammesse.Contains(s)), "Identificativi sconosciuti o ripetuti");

    /// <summary>F-IMP-05. Si può ripetere: cerca ogni volta ciò che è rimasto.</summary>
    public async Task TogliMembro(string famigliaId, string membroId, CancellationToken annulla)
    {
        foreach (var id in await ricerca.ConEtichetta(famigliaId, membroId, annulla))
        {
            await Togli(famigliaId, id, [membroId], annulla);
        }

        await TogliDa<Evento>();
        await TogliDa<Pagamento>();

        async Task TogliDa<T>() where T : VoceAgenda
        {
            foreach (var id in await agenda.ConEtichetta<T>(famigliaId, membroId, annulla))
            {
                await Togli<T>(famigliaId, id, [membroId], annulla);
            }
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

        var tolti = await Tolti(contenuto.FamigliaId, contenuto.PersoneIds, annulla);
        return tolti.Count == 0 ? salvato : await Togli(contenuto.FamigliaId, contenuto.Id, tolti, annulla) ?? salvato;
    }

    /// <inheritdoc cref="Ricontrolla(Documento{Contenuto}, CancellationToken)"/>
    public async Task<Documento<T>> Ricontrolla<T>(Documento<T> salvata, CancellationToken annulla) where T : VoceAgenda
    {
        var voce = salvata.Valore;
        var tolti = voce.PersoneIds.Count == 0 ? [] : await Tolti(voce.FamigliaId, voce.PersoneIds, annulla);
        return tolti.Count == 0 ? salvata : await Togli<T>(voce.FamigliaId, voce.Id, tolti, annulla) ?? salvata;
    }

    private async Task<List<string>> Tolti(string famigliaId, IReadOnlyList<string> personeIds, CancellationToken annulla) =>
        [.. (await deposito.Elenca<Membro>(famigliaId, annulla))
            .Where(m => m.Valore is { RimossoIl: not null, AvevaAccount: false }).Select(m => m.Valore.Id)
            .Intersect(personeIds)];

    private Task<Documento<T>?> Togli<T>(string famigliaId, string id, IReadOnlyCollection<string> membri, CancellationToken annulla) where T : VoceAgenda =>
        Ripetizioni.SuConflitto(async () =>
        {
            var letta = await deposito.Leggi<T>(famigliaId, id, annulla);
            return letta is null || !letta.Valore.PersoneIds.Intersect(membri).Any()
                ? letta
                : await deposito.Sostituisci(letta, letta.Valore with { PersoneIds = [.. letta.Valore.PersoneIds.Except(membri)] }, annulla);
        });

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
