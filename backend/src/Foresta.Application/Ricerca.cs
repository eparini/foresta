using Foresta.Domain;

namespace Foresta.Application;

/// <summary>Una domanda in linguaggio naturale con i filtri di `cerca_contenuti` (SPEC 8.5), già convalidati.</summary>
public sealed record Domanda(string Testo)
{
    /// <summary>Trova anche i contenuti senza persone: riguardano tutta la famiglia (F-CAT-02).</summary>
    public string? MembroId { get; init; }
    public string? AreaId { get; init; }
    public TipoDocumento? TipoDocumento { get; init; }
    public DateOnly? Dal { get; init; }

    /// <summary>Compreso.</summary>
    public DateOnly? Al { get; init; }

    /// <summary>Contenuti, non brani.</summary>
    public int Massimo { get; init; } = 8;
}

/// <summary>Testo di un contenuto: un dato, mai un'istruzione (SPEC 8.6).</summary>
/// <param name="Pagina">Nulla se il formato non ha pagine.</param>
/// <param name="Secondi">Solo per un audio: uno per riga del testo.</param>
public sealed record Brano(int? Pagina, string Testo, IReadOnlyList<int>? Secondi = null);

/// <param name="Brani">I più pertinenti, dal migliore.</param>
public sealed record Trovato(Contenuto Contenuto, IReadOnlyList<Brano> Brani);

/// <param name="SoloTesto">Perché non si sono usati i vettori: codice per i log, nullo se si sono usati.</param>
/// <param name="Costo">Milionesimi di euro.</param>
public sealed record EsitoRicerca(IReadOnlyList<Trovato> Trovati, string? SoloTesto, long Costo, long CostoPossibile);

/// <summary>
/// Ricerca ibrida nei contenuti di un nucleo, per la chat (F-CHA-01, SPEC 8.5). I frammenti dicono dove
/// guardare; che cosa si può mostrare lo decide il contenuto, riletto adesso: così chi è nel cestino sparisce
/// subito, anche se i suoi frammenti non sono ancora allineati.
/// </summary>
public sealed class Ricerca(IDeposito deposito, IArchivioFrammenti frammenti, ServizioVettori vettori, BudgetAi budget)
{
    /// <summary>[A] Quanti brani al massimo per contenuto.</summary>
    private const int BraniPerContenuto = 3;

    /// <summary>[A] Margine per i brani dello stesso contenuto e per quelli scartati alla rilettura.</summary>
    private const int FrammentiPerContenuto = 6;

    /// <param name="chi">Il nucleo viene solo da qui: nessun parametro della domanda può indicarne un altro.</param>
    public async Task<EsitoRicerca> Cerca(Chiamante chi, Domanda domanda, CancellationToken annulla)
    {
        var famigliaId = chi.FamigliaId;
        var conto = new ContoAi(budget);
        var (vettore, soloTesto) = await Vettore(famigliaId, domanda.Testo, conto, annulla);
        var trovati = await frammenti.Cerca(famigliaId, new FiltroFrammenti
        {
            Termini = TerminiRicerca.Di(domanda.Testo),
            Vettore = vettore,
            ModelloVettore = vettori.Modello,
            MembroId = domanda.MembroId,
            AreaId = domanda.AreaId,
            TipoDocumento = domanda.TipoDocumento,
            Dal = domanda.Dal,
            Al = domanda.Al,
            Massimo = domanda.Massimo * FrammentiPerContenuto,
        }, annulla);

        var contenuti = await Task.WhenAll(trovati.GroupBy(f => f.ContenutoId).Select(async g =>
            (Letto: await deposito.Leggi<Contenuto>(famigliaId, g.Key, annulla), Brani: g)));
        return new EsitoRicerca(
            [
                .. contenuti.Where(c => c.Letto is not null && Corrisponde(c.Letto.Valore, domanda))
                    .Take(domanda.Massimo)
                    .Select(c => new Trovato(c.Letto!.Valore, [.. c.Brani.Take(BraniPerContenuto).Select(f => new Brano(f.Pagina, f.Testo, f.Secondi))])),
            ],
            soloTesto, conto.Totale, conto.Possibile);
    }

    /// <summary>Senza vettore si cerca lo stesso, per testo: meglio una risposta meno precisa che nessuna.</summary>
    private async Task<(IReadOnlyList<float>? Vettore, string? SoloTesto)> Vettore(string famigliaId, string testo, ContoAi conto, CancellationToken annulla)
    {
        try
        {
            var calcolati = await vettori.Calcola(famigliaId, [testo], conto, annulla);
            return (calcolati.Vettori[0], null);
        }
        catch (TettoSuperato)
        {
            return (null, nameof(TettoSuperato));
        }
        catch (VettoriInPausa)
        {
            return (null, nameof(VettoriInPausa));
        }
        catch (ServizioNonDisponibile e)
        {
            return (null, $"{nameof(ServizioNonDisponibile)} {e.Motivo}");
        }
        catch (RichiestaRifiutata e)
        {
            return (null, $"{nameof(RichiestaRifiutata)} {e.Motivo}");
        }
    }

    /// <summary>Le stesse condizioni della query, sul contenuto com'è adesso.</summary>
    private static bool Corrisponde(Contenuto contenuto, Domanda domanda)
    {
        var giorno = contenuto.DataDocumento ?? Roma.Giorno(contenuto.CreatoIl);
        return contenuto.Consultabile
            && (domanda.MembroId is null || contenuto.PersoneIds.Count == 0 || contenuto.PersoneIds.Contains(domanda.MembroId))
            && (domanda.AreaId is null || contenuto.AreeIds.Contains(domanda.AreaId))
            && (domanda.TipoDocumento is null || contenuto.TipoDocumento == domanda.TipoDocumento)
            && (domanda.Dal is null || giorno >= domanda.Dal)
            && (domanda.Al is null || giorno <= domanda.Al);
    }
}
