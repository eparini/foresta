namespace Foresta.Application;

/// <summary>Il servizio dei vettori non risponde: fino a `Riprende` non lo si chiama e non si paga.</summary>
public sealed class VettoriInPausa(DateTimeOffset riprende) : Exception("vettori_in_pausa")
{
    public DateTimeOffset Riprende { get; } = riprende;
}

/// <summary>
/// Il solo modo di chiedere vettori, uno per processo. Ogni chiamata ha una scadenza breve; dopo alcuni guasti di
/// seguito si smette di chiamare per un po', e finita la pausa basta un altro guasto per raddoppiarla. Così un
/// servizio bloccato non trattiene né il worker né chi aspetta una risposta in chat.
/// </summary>
public sealed class ServizioVettori(IVettori vettori, ImpostazioniElaborazione impostazioni, TimeProvider orologio)
{
    /// <summary>[A]</summary>
    public const int GuastiDiSeguito = 3;
    public static readonly TimeSpan PrimaPausa = TimeSpan.FromMinutes(1);
    public static readonly TimeSpan MassimaPausa = TimeSpan.FromMinutes(15);

    private readonly Lock blocco = new();
    private int guasti;
    private DateTimeOffset riprende;

    public string Modello => vettori.Modello;

    /// <exception cref="VettoriInPausa" />
    /// <exception cref="TettoSuperato" />
    /// <exception cref="ServizioNonDisponibile">Anche per una scadenza: può essere già stata pagata, quindi la stima resta contata.</exception>
    /// <exception cref="RichiestaRifiutata" />
    public Task<VettoriCalcolati> Calcola(string famigliaId, IReadOnlyList<string> testi, ContoAi conto, CancellationToken annulla)
    {
        lock (blocco)
        {
            if (riprende > orologio.GetUtcNow())
            {
                throw new VettoriInPausa(riprende);
            }
        }

        return conto.Spendi(famigliaId, vettori.Stima(testi), () => Chiama(testi, annulla), v => v.Costo, annulla);
    }

    private async Task<VettoriCalcolati> Chiama(IReadOnlyList<string> testi, CancellationToken annulla)
    {
        using var scadenza = CancellationTokenSource.CreateLinkedTokenSource(annulla);
        scadenza.CancelAfter(impostazioni.TempoVettori);
        try
        {
            var calcolati = await vettori.Calcola(testi, scadenza.Token);
            lock (blocco)
            {
                guasti = 0;
            }

            return calcolati;
        }
        catch (ServizioNonDisponibile)
        {
            Guasto();
            throw;
        }
        catch (Exception e) when (e is not RichiestaRifiutata && scadenza.IsCancellationRequested && !annulla.IsCancellationRequested)
        {
            Guasto();
            throw new ServizioNonDisponibile(e) { Motivo = "tempo_scaduto", ForsePagato = true };
        }
    }

    private void Guasto()
    {
        lock (blocco)
        {
            var adesso = orologio.GetUtcNow();
            guasti++;

            // Le chiamate partite prima della pausa e finite male dopo non la allungano.
            if (guasti >= GuastiDiSeguito && riprende <= adesso)
            {
                riprende = adesso + TimeSpan.FromTicks(Math.Min(PrimaPausa.Ticks << Math.Min(guasti - GuastiDiSeguito, 10), MassimaPausa.Ticks));
            }
        }
    }
}
