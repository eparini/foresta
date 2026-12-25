using Foresta.Domain;

namespace Foresta.Application;

/// <summary>
/// Eventi e pagamenti seguono il contenuto da cui nascono (F-ELI-02, F-ELI-04). Stanno in altri contenitori, quindi
/// si adeguano dopo di lui: prima si salva il contenuto con un <see cref="CollegatiDaAllineare"/>, poi si guarda com'è
/// adesso il contenuto e si portano le voci a corrispondere. Si può ripetere in ogni momento.
/// </summary>
public sealed class Collegati(IDeposito deposito, IRicercaAgenda ricerca, TimeProvider orologio)
{
    /// <summary>Da scrivere nella stessa transazione che elimina, ripristina o cancella il contenuto.</summary>
    /// <param name="ancheConfermati">Nullo se qui nessuno lo sceglie: vale ancora la scelta di un'eliminazione rimasta a metà.</param>
    internal async Task<Scrittura> Segna(string famigliaId, string contenutoId, bool? ancheConfermati, CancellationToken annulla)
    {
        var id = CollegatiDaAllineare.IdDi(contenutoId);
        var attuale = await deposito.Leggi<CollegatiDaAllineare>(famigliaId, id, annulla);
        var segno = new CollegatiDaAllineare
        {
            Id = id,
            FamigliaId = famigliaId,
            ContenutoId = contenutoId,
            CreatoIl = orologio.GetUtcNow(),
            AncheConfermati = ancheConfermati ?? attuale?.Valore is { Fatto: false, AncheConfermati: true },
        };
        return attuale is null ? new Scrittura.Crea(segno) : new Scrittura.Sostituisci(segno, attuale.Etag);
    }

    /// <summary>Fa ciò che resta da fare, se resta qualcosa.</summary>
    internal async Task Completa(string famigliaId, string contenutoId, CancellationToken annulla)
    {
        if (await deposito.Leggi<CollegatiDaAllineare>(famigliaId, CollegatiDaAllineare.IdDi(contenutoId), annulla) is { Valore.Fatto: false })
        {
            await Allinea(famigliaId, contenutoId, annulla);
        }
    }

    public Task Allinea(string famigliaId, string contenutoId, CancellationToken annulla) => Ripetizioni.SuConflitto(async () =>
    {
        // Il segno si legge per primo e si conclude per ultimo: se nel frattempo il contenuto è stato eliminato o
        // ripristinato ancora, il segno è un altro e si ricomincia da capo.
        var segno = await deposito.Leggi<CollegatiDaAllineare>(famigliaId, CollegatiDaAllineare.IdDi(contenutoId), annulla);
        var contenuto = (await deposito.Leggi<Contenuto>(famigliaId, contenutoId, annulla))?.Valore;
        var ancheConfermati = segno?.Valore is { Fatto: false, AncheConfermati: true };
        await Allinea<Evento>(famigliaId, contenutoId, contenuto, ancheConfermati, annulla);
        await Allinea<Pagamento>(famigliaId, contenutoId, contenuto, ancheConfermati, annulla);
        if (contenuto is null)
        {
            // È testo del contenuto.
            await deposito.Elimina<EstrazioneContenuto>(famigliaId, EstrazioneContenuto.IdDi(contenutoId), annulla);
        }

        if (segno is { Valore.Fatto: false })
        {
            await deposito.Sostituisci(segno, segno.Valore.Concludi(), annulla);
        }
        else if ((await deposito.Leggi<CollegatiDaAllineare>(famigliaId, CollegatiDaAllineare.IdDi(contenutoId), annulla))?.Etag != segno?.Etag)
        {
            // Non c'è nulla da concludere, quindi nessuna scrittura si accorgerebbe che lo stato è cambiato.
            throw new ConflittoScrittura();
        }

        return true;
    });

    /// <summary>
    /// Da chiamare dopo aver creato o riaperto una proposta: il contenuto può essere finito nel cestino mentre si
    /// salvava, e allora chi lo ha eliminato può non averla vista.
    /// </summary>
    internal async Task<Documento<T>> Ricontrolla<T>(Documento<T> salvata, CancellationToken annulla) where T : VoceAgenda
    {
        var voce = salvata.Valore;
        if (!voce.DaDecidere || await OrigineAttiva(voce, annulla))
        {
            return salvata;
        }

        await Allinea(voce.FamigliaId, voce.ContenutoId!, annulla);
        return await deposito.Leggi<T>(voce.FamigliaId, voce.Id, annulla) ?? throw new RegolaViolata("non_trovato");
    }

    /// <summary>Falso se il contenuto da cui nasce è nel cestino o non c'è più: una proposta da sola non può tornare.</summary>
    internal async Task<bool> OrigineAttiva(VoceAgenda voce, CancellationToken annulla) =>
        voce.ContenutoId is null || await deposito.Leggi<Contenuto>(voce.FamigliaId, voce.ContenutoId, annulla) is { Valore.EliminatoIl: null };

    /// <summary>
    /// Cancellazione definitiva di un evento o di un pagamento eliminato da 30 giorni. Se nasceva da una proposta e
    /// il contenuto c'è ancora, ne resta il segno vuoto: rielaborando il contenuto non deve tornare.
    /// </summary>
    internal Task<bool> Cancella<T>(string famigliaId, string id, CancellationToken annulla) where T : VoceAgenda => Ripetizioni.SuConflitto(async () =>
    {
        var adesso = orologio.GetUtcNow();
        if (await deposito.Leggi<T>(famigliaId, id, annulla) is not { } letta || !letta.Valore.DaCancellare(adesso))
        {
            return false;
        }

        var voce = letta.Valore;
        if (voce is { NataComeProposta: true, ContenutoId: { } contenutoId, EliminatoCon: null }
            && await deposito.Leggi<Contenuto>(famigliaId, contenutoId, annulla) is not null)
        {
            await deposito.Sostituisci(letta, (T)voce.Svuota(adesso), annulla);
        }
        else
        {
            await deposito.Elimina<T>(famigliaId, id, annulla);
        }

        return true;
    });

    private async Task Allinea<T>(string famigliaId, string contenutoId, Contenuto? contenuto, bool ancheConfermati, CancellationToken annulla) where T : VoceAgenda
    {
        foreach (var letta in await ricerca.Di<T>(famigliaId, contenutoId, annulla))
        {
            var voce = letta.Valore;
            if (contenuto is not null)
            {
                var nuova = contenuto.EliminatoIl is not { } eliminatoIl ? voce.Riporta(contenutoId)
                    : voce.ContenutoId == contenutoId && (voce.DaDecidere || (ancheConfermati && voce.Confermata)) ? voce.Elimina(eliminatoIl, contenutoId)
                    : voce;
                await Salva(letta, nuova);
            }
            else if (voce.ContenutoId == contenutoId && (!voce.Confermata || ancheConfermati || voce.EliminatoCon == contenutoId))
            {
                // Una proposta ancora visibile si nasconde prima di cancellarla: chi la conferma in questo istante
                // cambia il documento, e allora si ricomincia.
                await Salva(letta, voce.Elimina(orologio.GetUtcNow(), contenutoId));
                await deposito.Elimina<T>(famigliaId, voce.Id, annulla);
            }
            else
            {
                await Salva(letta, voce.Sciogli(contenutoId));
            }
        }

        async Task Salva(Documento<T> letta, T nuova)
        {
            if (nuova != letta.Valore)
            {
                await deposito.Sostituisci(letta, nuova, annulla);
            }
        }
    }
}

internal static class AccessoAgenda
{
    /// <summary>Un evento o un pagamento del nucleo di chi chiama, anche se eliminato.</summary>
    public static async Task<Documento<T>> Trova<T>(this IDeposito deposito, Chiamante chi, string id, CancellationToken annulla) where T : VoceAgenda =>
        await deposito.Leggi<T>(chi.FamigliaId, id, annulla) is { Valore.CancellatoIl: null } trovata ? trovata : throw new RegolaViolata("non_trovato");

    public static async Task<Documento<T>> Sostituisci<T>(this IDeposito deposito, Documento<T> letto, T nuovo, CancellationToken annulla) where T : class, IDocumento =>
        new(nuovo, (await deposito.Scrivi(Partizione(nuovo), [new Scrittura.Sostituisci(nuovo, letto.Etag)], annulla))[0]);

    private static string Partizione(IDocumento documento) => documento switch
    {
        VoceAgenda voce => voce.FamigliaId,
        CollegatiDaAllineare segno => segno.FamigliaId,
        _ => throw new ArgumentOutOfRangeException(nameof(documento)),
    };
}
