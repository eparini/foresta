using Foresta.Domain;

namespace Foresta.Application;

/// <summary>Limiti della chat, tutti [A]: si cambiano dalla configurazione dell'API, sezione `Chat`.</summary>
public sealed record ImpostazioniChat
{
    /// <summary>Oltre, la risposta si interrompe. È meno di <see cref="MessaggioChat.AttesaMassima"/>: chi la dà per persa non la vedrà arrivare.</summary>
    public TimeSpan TempoMassimo { get; init; } = TimeSpan.FromSeconds(150);

    /// <summary>Chiamate a strumenti per risposta (SPEC 8.5).</summary>
    public int Strumenti { get; init; } = 8;

    /// <summary>Domande precedenti nel contesto, con la risposta (SPEC 8.5).</summary>
    public int Interazioni { get; init; } = 10;

    /// <summary>Token di ingresso e uscita di tutte le chiamate al modello per una risposta.</summary>
    public int TokenMassimi { get; init; } = 100_000;

    /// <summary>Quanto testo restituisce `leggi_contenuto` in una volta.</summary>
    public int CaratteriLettura { get; init; } = 20_000;

    /// <summary>Dopo quanto silenzio si manda una riga di commento.</summary>
    public TimeSpan Silenzio { get; init; } = TimeSpan.FromSeconds(15);

    /// <summary>Quanto si aspettano le risposte in corso quando il server si spegne. Container Apps ne concede 30 in tutto.</summary>
    public TimeSpan Spegnimento { get; init; } = TimeSpan.FromSeconds(20);

    public ImpostazioniChat Verifica() =>
        TempoMassimo > TimeSpan.Zero && TempoMassimo + TimeSpan.FromSeconds(15) < MessaggioChat.AttesaMassima
        && Strumenti > 0 && Interazioni >= 0 && TokenMassimi > 0 && CaratteriLettura > 0 && Silenzio > TimeSpan.Zero && Spegnimento >= TimeSpan.Zero
            ? this
            : throw new InvalidOperationException("Limiti della chat incoerenti");
}

/// <summary>Da che cosa può derivare una risposta. Solo numeri e identificativi.</summary>
/// <param name="Visti">Identificativi dei contenuti restituiti dagli strumenti.</param>
/// <param name="Voci">Eventi e pagamenti restituiti dagli strumenti.</param>
/// <param name="Escluse">Come <see cref="MessaggioChat.Escluse"/>.</param>
public sealed record Provenienza(int Numero, IReadOnlyList<string> Visti, IReadOnlyList<VoceCitata> Voci, IReadOnlyList<int> Escluse);

/// <summary>Query sul contenitore `conversazioni`. Le ultime due riguardano tutti i membri: solo per il job.</summary>
public interface IRicercaConversazioni
{
    /// <summary>Con almeno un messaggio, dalla più recente.</summary>
    /// <param name="dopo">`ordine` dell'ultima della pagina precedente.</param>
    Task<IReadOnlyList<Conversazione>> Conversazioni(string membroId, string? dopo, int massimo, CancellationToken annulla);

    /// <summary>Dal più recente.</summary>
    /// <param name="prima">Solo quelli con un `numero` minore.</param>
    Task<IReadOnlyList<MessaggioChat>> Messaggi(string membroId, string conversazioneId, int? prima, int massimo, CancellationToken annulla);

    /// <summary>Tutte le risposte di quella conversazione, anche in corso o non riuscite, dalla prima.</summary>
    Task<IReadOnlyList<Provenienza>> Provenienze(string membroId, string conversazioneId, CancellationToken annulla);

    Task<IReadOnlyList<string>> IdMessaggi(string membroId, string conversazioneId, CancellationToken annulla);

    /// <summary>Di qualunque stato, anche quelle in corso di eliminazione.</summary>
    Task<IReadOnlyList<string>> IdConversazioni(string membroId, CancellationToken annulla);

    /// <summary>Messaggi di conversazioni che possono non esserci più.</summary>
    Task<IReadOnlyList<string>> IdMessaggi(string membroId, CancellationToken annulla);

    /// <summary>Nate da quelle risposte, in ordine.</summary>
    Task<IReadOnlyList<AzioneChat>> Azioni(string membroId, IReadOnlyCollection<string> messaggiIds, CancellationToken annulla);

    /// <param name="conversazioneId">Nullo per tutte quelle del membro.</param>
    Task<IReadOnlyList<string>> IdAzioni(string membroId, string? conversazioneId, CancellationToken annulla);

    Task<IReadOnlyList<(string MembroId, string Id)>> InEliminazione(CancellationToken annulla);

    /// <summary>Nucleo e membro di chi ha almeno un documento.</summary>
    Task<IReadOnlyList<(string FamigliaId, string MembroId)>> Proprietari(CancellationToken annulla);
}

/// <param name="Argomenti">JSON scritto dal modello, da non credere.</param>
public sealed record ChiamataStrumento(string Id, string Nome, string Argomenti);

/// <summary>Un passo della conversazione inviata al modello.</summary>
public abstract record TurnoChat
{
    public sealed record Persona(string Testo) : TurnoChat;

    /// <param name="Json">Una risposta precedente, nello stesso formato che si chiede.</param>
    public sealed record Foresta(string Json) : TurnoChat;

    /// <param name="Esiti">Uno per chiamata, in JSON. Il testo dei contenuti sta dentro stringhe (SPEC 8.6).</param>
    public sealed record Strumenti(string Testo, IReadOnlyList<ChiamataStrumento> Chiamate, IReadOnlyList<string> Esiti) : TurnoChat;
}

/// <summary>Ciò che il modello deve sapere per capire la domanda. Nessun identificativo del nucleo.</summary>
/// <param name="Oggi">Giorno di Roma, con il giorno della settimana.</param>
/// <param name="ChiChiede">Identificativo in `Membri`: serve a capire "la mia ricetta".</param>
public sealed record ContestoChat(string Oggi, string ChiChiede, IReadOnlyList<MembroNoto> Membri, IReadOnlyList<AreaNota> Aree);

/// <param name="Conclusiva">Il modello deve rispondere: gli strumenti sono finiti.</param>
public sealed record RichiestaChat(ContestoChat Contesto, IReadOnlyList<TurnoChat> Turni, bool Conclusiva);

/// <param name="Json">Se non ci sono chiamate è la risposta, da leggere con <see cref="RispostaScritta.Leggi"/>.</param>
public sealed record EsitoModelloChat(string Json, IReadOnlyList<ChiamataStrumento> Chiamate, long Token, long Costo);

/// <summary>Il modello con il ruolo `Chat` (SPEC 8.4). Chiede strumenti, non li esegue.</summary>
public interface IModelloChat
{
    /// <summary>Falso se l'API è stata avviata senza un fornitore: la chat risponde `chat_non_disponibile`.</summary>
    bool Disponibile { get; }

    /// <summary>Da scrivere in ogni risposta.</summary>
    string Modello { get; }

    string VersionePrompt { get; }

    /// <summary>Per eccesso, uscita compresa.</summary>
    long Token(RichiestaChat richiesta);

    long Stima(RichiestaChat richiesta);

    /// <param name="pezzo">Riceve il JSON mentre arriva.</param>
    /// <exception cref="ServizioNonDisponibile" />
    /// <exception cref="RichiestaRifiutata" />
    Task<EsitoModelloChat> Rispondi(RichiestaChat richiesta, Action<string> pezzo, CancellationToken annulla);
}
