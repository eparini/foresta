using Foresta.Domain;

namespace Foresta.Application;

/// <summary>Il nucleo ha raggiunto il tetto di oggi: si riprende a `Riprende`.</summary>
public sealed class TettoSuperato(DateTimeOffset riprende) : Exception("tetto_superato")
{
    public DateTimeOffset Riprende { get; } = riprende;
}

/// <summary>Quanto ha speso un'esecuzione, per i log: distingue ciò che è certo da ciò che è solo possibile.</summary>
public class ContoAi(BudgetAi budget)
{
    /// <summary>Milionesimi di euro.</summary>
    public long Totale { get; private set; }

    /// <summary>Stima di ciò che può essere stato speso in più, senza che un servizio lo abbia confermato.</summary>
    public long Possibile { get; private set; }

    /// <exception cref="TettoSuperato" />
    public async Task<T> Spendi<T>(string famigliaId, long stima, Func<Task<T>> chiamata, Func<T, long> costo, CancellationToken annulla)
    {
        var partita = false;
        try
        {
            var risultato = await budget.Spendi(famigliaId, stima, () =>
            {
                partita = true;
                return chiamata();
            }, costo, annulla);
            Totale += costo(risultato);
            return risultato;
        }
        catch (RichiestaRifiutata e)
        {
            (Totale, Possibile) = e.Stimato ? (Totale, Possibile + e.Costo) : (Totale + e.Costo, Possibile);
            throw;
        }
        catch (Exception e) when (partita && !BudgetAi.NonPagata(e))
        {
            // Come nel tetto: finché non si sa quanto è costata vale la stima.
            Possibile += stima;
            throw;
        }
    }
}

/// <summary>
/// Tetto giornaliero di spesa AI per nucleo (SPEC 11). La stima si registra prima della chiamata e si
/// corregge dopo: più worker insieme non lo superano, e una chiamata interrotta resta contata.
/// </summary>
public sealed class BudgetAi(IDeposito deposito, ImpostazioniElaborazione impostazioni, TimeProvider orologio)
{
    private const long MicroEuroPerCentesimo = 10_000;

    /// <summary>Tutti i contenuti di un nucleo aggiornano lo stesso documento: i conflitti sono normali.</summary>
    private const int Ripetizioni = 30;

    /// <param name="costo">Quanto è costata davvero, dal risultato.</param>
    /// <exception cref="TettoSuperato" />
    public async Task<T> Spendi<T>(string famigliaId, long stima, Func<Task<T>> chiamata, Func<T, long> costo, CancellationToken annulla)
    {
        var giorno = DateOnly.FromDateTime(Roma.Locale(orologio.GetUtcNow()).DateTime);
        await Registra(famigliaId, giorno, stima, controlla: true, annulla);
        T risultato;
        try
        {
            risultato = await chiamata();
        }
        catch (Exception e) when (NonPagata(e))
        {
            await Registra(famigliaId, giorno, -stima, controlla: false, CancellationToken.None);
            throw;
        }
        catch (RichiestaRifiutata e)
        {
            await Registra(famigliaId, giorno, e.Costo - stima, controlla: false, CancellationToken.None);
            throw;
        }

        await Registra(famigliaId, giorno, costo(risultato) - stima, controlla: false, CancellationToken.None);
        return risultato;
    }

    /// <summary>Senza prenotare: per dire subito di no, prima di salvare una domanda.</summary>
    /// <exception cref="TettoSuperato" />
    public async Task Verifica(string famigliaId, long stima, CancellationToken annulla)
    {
        var giorno = Roma.Giorno(orologio.GetUtcNow());
        Controlla(giorno, (await deposito.Leggi<SpesaAi>(famigliaId, SpesaAi.IdDi(giorno), annulla))?.Valore.MicroEuro ?? 0, stima);
    }

    /// <summary>Un documento che da solo costa più del tetto passa se è il primo del giorno: altrimenti non passerebbe mai.</summary>
    private void Controlla(DateOnly giorno, long spesi, long stima)
    {
        var tetto = impostazioni.TettoGiornalieroCentesimi * MicroEuroPerCentesimo;
        if (tetto <= 0 || (spesi > 0 && spesi + stima > tetto))
        {
            throw new TettoSuperato(Roma.InizioDi(giorno.AddDays(1)));
        }
    }

    /// <summary>Il servizio non ha ricevuto la richiesta, o l'ha rifiutata prima di lavorarci.</summary>
    public static bool NonPagata(Exception errore) => errore is ServizioNonDisponibile { ForsePagato: false } or FileNonLeggibile { ForsePagato: false };

    private async Task Registra(string famigliaId, DateOnly giorno, long microEuro, bool controlla, CancellationToken annulla)
    {
        if (microEuro == 0 && !controlla)
        {
            return;
        }

        await Application.Ripetizioni.SuConflitto(async () =>
        {
            var letta = await deposito.Leggi<SpesaAi>(famigliaId, SpesaAi.IdDi(giorno), annulla);
            var spesi = letta?.Valore.MicroEuro ?? 0;
            if (controlla)
            {
                Controlla(giorno, spesi, microEuro);
            }

            var nuova = (letta?.Valore ?? new SpesaAi { Id = SpesaAi.IdDi(giorno), FamigliaId = famigliaId, MicroEuro = 0 })
                with
            { MicroEuro = Math.Max(0, spesi + microEuro) };
            await deposito.Scrivi(famigliaId, [letta is null ? new Scrittura.Crea(nuova) : new Scrittura.Sostituisci(nuova, letta.Etag)], annulla);
            return true;
        }, Ripetizioni);
    }
}
