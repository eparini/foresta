namespace Foresta.Application;

/// <summary>Limiti dell'elaborazione, tutti [A]: si cambiano dalla configurazione del worker.</summary>
public sealed record ImpostazioniElaborazione
{
    /// <summary>SPEC 8.1.</summary>
    public int Tentativi { get; init; } = 3;

    /// <summary>Attesa dopo il primo tentativo fallito, poi quadruplica.</summary>
    public TimeSpan PrimaAttesa { get; init; } = TimeSpan.FromSeconds(30);

    /// <summary>
    /// Oltre questo tempo l'elaborazione si interrompe. È meno di <see cref="DurataPresa"/>, che è meno
    /// di <see cref="MessaggioNascosto"/>: quando un messaggio ricompare, chi lo aveva ha di certo finito.
    /// </summary>
    public TimeSpan TempoMassimo { get; init; } = TimeSpan.FromMinutes(8);
    public TimeSpan DurataPresa { get; init; } = TimeSpan.FromMinutes(10);
    public TimeSpan MessaggioNascosto { get; init; } = TimeSpan.FromMinutes(12);

    /// <summary>
    /// Tempo per frammenti e vettori, dopo l'elaborazione dello stesso messaggio. Se non basta si riprende da
    /// dove si era: ciò che è pagato è già salvato.
    /// </summary>
    public TimeSpan TempoIndice { get; init; } = TimeSpan.FromMinutes(3);

    /// <summary>
    /// Scadenza di una sola chiamata al servizio dei vettori. Una chiamata iniziata entro <see cref="TempoIndice"/> si
    /// lascia finire: interromperla vorrebbe dire, forse, pagarla per niente.
    /// </summary>
    public TimeSpan TempoVettori { get; init; } = TimeSpan.FromSeconds(30);

    /// <summary>Tetto di spesa AI al giorno per nucleo (SPEC 11), in centesimi.</summary>
    public int TettoGiornalieroCentesimi { get; init; } = 200;

    /// <summary>Quanto testo si invia al modello. Il controllo delle citazioni usa comunque tutto il testo.</summary>
    public int CaratteriModello { get; init; } = 60_000;

    /// <summary>Quante pagine al massimo si mandano all'OCR per un documento.</summary>
    public int PagineOcr { get; init; } = 50;

    /// <summary>SPEC 8.2: sotto questa soglia l'immagine si descrive.</summary>
    public int CaratteriUtiliImmagine { get; init; } = 40;

    /// <summary>F-ACQ-03: oltre, un audio non si trascrive.</summary>
    public TimeSpan DurataAudio { get; init; } = TimeSpan.FromMinutes(60);

    /// <summary>Attesa prima del prossimo tentativo, dopo `falliti` andati male.</summary>
    public TimeSpan Attesa(int falliti) => PrimaAttesa * Math.Pow(4, Math.Max(0, falliti - 1));

    public ImpostazioniElaborazione Verifica() =>
        Tentativi >= 1 && TempoMassimo > TimeSpan.Zero && TempoMassimo < DurataPresa && DurataPresa < MessaggioNascosto
        && TempoIndice > TimeSpan.Zero && TempoVettori > TimeSpan.Zero && TempoIndice + TempoVettori < DurataPresa && TempoMassimo + TempoIndice + TempoVettori < MessaggioNascosto && CaratteriModello > 0 && PagineOcr > 0 && DurataAudio > TimeSpan.Zero
            ? this
            : throw new InvalidOperationException("Limiti dell'elaborazione incoerenti");
}
