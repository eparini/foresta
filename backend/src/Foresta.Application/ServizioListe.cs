using Foresta.Domain;

namespace Foresta.Application;

public sealed record RiferimentoLista(string FamigliaId, string Id);

public interface IRicercaListe
{
    /// <summary>In tutti i nuclei, solo per il job: liste eliminate, o con voci eliminate, a quell'istante o prima.</summary>
    Task<IReadOnlyList<RiferimentoLista>> ConEliminateEntro(DateTimeOffset istante, CancellationToken annulla);
}

/// <param name="Liste">Nullo se chi chiede ha già questa versione.</param>
public sealed record ElencoListe(string Etag, IReadOnlyList<Documento<Lista>>? Liste);

/// <param name="Lista">Nulla se chi chiede ha già questa versione.</param>
public sealed record ListaLetta(string Etag, Documento<Lista>? Lista);

/// <summary>`ModificheVoci` nel contratto.</summary>
public sealed record ModificheVoci(IReadOnlyList<ModificaVoce> Modifiche)
{
    public const int Massimo = 300;

    internal IReadOnlyList<ModificaVoce> Convalida()
    {
        var convalida = new Convalida();
        convalida.Richiedi("modifiche", Modifiche.Count is >= 1 and <= Massimo, $"Da 1 a {Massimo}");
        convalida.Concludi();
        var pulite = Modifiche.Select((m, i) =>
        {
            var campo = $"modifiche[{i}]";
            convalida.Richiedi($"{campo}.voceId", Identificativo.Valido(m?.VoceId), "ULID non valido");
            return m is null ? new ModificaVoce("") : m with
            {
                Testo = m.Testo is null ? null : Riga(convalida, $"{campo}.testo", m.Testo, 200),
                Quantita = m.Quantita is null ? null : Riga(convalida, $"{campo}.quantita", m.Quantita, 40, minimo: 0),
            };
        }).ToList();
        convalida.Concludi();
        return pulite;
    }

    /// <summary>Senza a capo né caratteri invisibili. Il doppio della misura basta per accorgersi che è troppo lunga.</summary>
    internal static string Riga(Convalida convalida, string campo, string testo, int massimo, int minimo = 1) =>
        convalida.Testo(campo, Riscontri.Riga(testo, massimo * 2), massimo, minimo);
}

/// <summary>Liste condivise (F-LIS-01…08). Non generano notifiche (F-LIS-06).</summary>
public sealed class ServizioListe(IDeposito deposito, TimeProvider orologio)
{
    /// <summary>Tutta la famiglia può scrivere insieme sulla stessa lista: più tentativi del solito.</summary>
    private const int Tentativi = 10;

    /// <summary>[A] Oltre, l'app riprova da sola: aspettare di più supererebbe il suo tempo massimo.</summary>
    private static readonly TimeSpan AttesaInFila = TimeSpan.FromSeconds(5);

    /// <summary>
    /// Ogni modifica cambia anche il registro del nucleo, quindi si contenderebbero anche liste diverse: qui le
    /// scritture dello stesso nucleo vanno in fila. Tra processi diversi decide l'ETag. Due nuclei nella stessa fila
    /// si aspettano e basta.
    /// </summary>
    private static readonly SemaphoreSlim[] File = [.. Enumerable.Range(0, 64).Select(_ => new SemaphoreSlim(1))];

    /// <summary>In ordine di creazione, senza le eliminate.</summary>
    /// <param name="giaVista">Dice se chi chiede ha già la versione con quell'ETag: allora basta una lettura per identificativo.</param>
    public Task<ElencoListe> Elenca(Chiamante chi, Func<string, bool> giaVista, CancellationToken annulla) => Elenca(chi.FamigliaId, giaVista, annulla);

    private async Task<ElencoListe> Elenca(string famigliaId, Func<string, bool> giaVista, CancellationToken annulla)
    {
        // L'ETag si legge prima delle liste: se una cambia in mezzo, al giro dopo si rilegge.
        var etag = (await Registro(famigliaId, annulla)).Etag;
        return new ElencoListe(etag, giaVista(etag) ? null :
            [.. (await deposito.Elenca<Lista>(famigliaId, annulla)).Where(l => l.Valore.EliminatoIl is null)
                .OrderBy(l => l.Valore.CreatoIl).ThenBy(l => l.Valore.Id, StringComparer.Ordinal)]);
    }

    /// <inheritdoc cref="Elenca(Chiamante, Func{string, bool}, CancellationToken)"/>
    public async Task<ListaLetta> Leggi(Chiamante chi, string listaId, Func<string, bool> giaVista, CancellationToken annulla)
    {
        var letta = await deposito.Leggi<Lista>(chi.FamigliaId, listaId, annulla);
        if (letta is null)
        {
            // Può essere una di quelle iniziali, in un nucleo che non ha ancora aperto le liste.
            await Registro(chi.FamigliaId, annulla);
            letta = await deposito.Leggi<Lista>(chi.FamigliaId, listaId, annulla);
        }

        return letta is not { Valore.EliminatoIl: null } ? throw NonTrovata() : new ListaLetta(letta.Etag, giaVista(letta.Etag) ? null : letta);
    }

    /// <summary>La crea o le cambia nome. Ripeterla non cambia nulla.</summary>
    public Task<Documento<Lista>> Salva(Chiamante chi, string listaId, string nome, CancellationToken annulla)
    {
        var convalida = new Convalida();
        nome = ModificheVoci.Riga(convalida, "nome", nome, 60);
        convalida.Concludi();
        return Cambia(chi.FamigliaId, listaId, attuale =>
        {
            // Dopo la nascita di quelle iniziali, che vengono prima.
            var adesso = orologio.GetUtcNow();
            return attuale?.Rinomina(nome, adesso) ?? Nuova(chi.FamigliaId, listaId, nome, adesso);
        }, annulla);
    }

    public Task Elimina(Chiamante chi, string listaId, CancellationToken annulla) =>
        Cambia(chi.FamigliaId, listaId, attuale => (attuale ?? throw NonTrovata()).Elimina(orologio.GetUtcNow()), annulla);

    public Task<Documento<Lista>> Ripristina(Chiamante chi, string listaId, CancellationToken annulla) =>
        Cambia(chi.FamigliaId, listaId, attuale => (attuale ?? throw NonTrovata()).Ripristina(orologio.GetUtcNow()), annulla);

    /// <summary>F-LIS-02, F-LIS-05, F-LIS-07. Se un'altra scrittura arriva prima, si riapplicano alla lista nuova.</summary>
    public Task<Documento<Lista>> Modifica(Chiamante chi, string listaId, ModificheVoci modifiche, CancellationToken annulla)
    {
        var pulite = modifiche.Convalida();
        return Cambia(
            chi.FamigliaId, listaId,
            attuale => attuale is { EliminatoIl: null } ? attuale.Applica(pulite, chi.Membro!.Id, orologio.GetUtcNow()) : throw NonTrovata(), annulla);
    }

    /// <summary>Tutte quelle non eliminate, per la chat.</summary>
    internal async Task<IReadOnlyList<Lista>> Tutte(string famigliaId, CancellationToken annulla) =>
        [.. (await Elenca(famigliaId, _ => false, annulla)).Liste!.Select(l => l.Valore)];

    /// <summary>F-CHA-04, F-CHA-05: come una modifica a mano, ma si può annullare.</summary>
    internal Task Esegui(Chiamante chi, CambioLista cambio, string azioneId, bool daContenuto, CancellationToken annulla) =>
        Cambia(chi.FamigliaId, cambio.ListaId, attuale =>
        {
            var adesso = orologio.GetUtcNow();
            var lista = attuale ?? (cambio.Nuova
                ? Nuova(chi.FamigliaId, cambio.ListaId, cambio.Nome, adesso) with { AzioneId = azioneId, DaContenuto = daContenuto }
                : throw RegolaViolata.AzioneSuperata());
            return lista.Esegui(cambio, azioneId, daContenuto, chi.Membro!.Id, adesso);
        }, annulla);

    /// <inheritdoc cref="Lista.Annulla"/>
    internal async Task Annulla(Chiamante chi, CambioLista cambio, string azioneId, CancellationToken annulla)
    {
        // Se non c'è, non era mai nata, o è stata cancellata in modo definitivo.
        if (await deposito.Leggi<Lista>(chi.FamigliaId, cambio.ListaId, annulla) is not null)
        {
            await Cambia(chi.FamigliaId, cambio.ListaId, attuale => attuale?.Annulla(cambio, azioneId, orologio.GetUtcNow()) ?? throw RegolaViolata.AzioneSuperata(), annulla);
        }
    }

    /// <summary>I nomi di tutti i membri, anche di chi è stato rimosso (F-NUC-08).</summary>
    public async Task<IReadOnlyDictionary<string, string>> Nomi(Chiamante chi, CancellationToken annulla) =>
        (await deposito.Elenca<Membro>(chi.FamigliaId, annulla)).ToDictionary(m => m.Valore.Id, m => m.Valore.Nome);

    /// <summary>Per il job: ciò che è eliminato da 30 giorni non si ripristina più, e si cancella (F-ELI-02).</summary>
    internal async Task<bool> Pulisci(RiferimentoLista lista, CancellationToken annulla)
    {
        var adesso = orologio.GetUtcNow();
        if (await deposito.Leggi<Lista>(lista.FamigliaId, lista.Id, annulla) is not { } letta)
        {
            return false;
        }

        if (letta.Valore.DaCancellare(adesso))
        {
            await deposito.Elimina<Lista>(lista.FamigliaId, lista.Id, annulla);
            return true;
        }

        var prima = letta.Etag;
        return (await Cambia(lista.FamigliaId, lista.Id, attuale => (attuale ?? throw NonTrovata()).SenzaScadute(adesso), annulla)).Etag != prima;
    }

    private static Lista Nuova(string famigliaId, string id, string nome, DateTimeOffset adesso)
    {
        if (!Identificativo.Valido(id))
        {
            // Una di quelle iniziali, cancellata in modo definitivo, oppure un nome che non è mai esistito.
            throw Lista.Iniziali(famigliaId, adesso).Any(l => l.Id == id) ? RegolaViolata.StatoNonCompatibile() : new DatiNonValidi("listaId", "Serve un ULID");
        }

        return new Lista { Id = id, FamigliaId = famigliaId, Nome = nome, CreatoIl = adesso, AggiornatoIl = adesso };
    }

    /// <summary>
    /// Lista e registro cambiano nella stessa transazione. Senza cambiamenti non scrive, così chi ha la lista aperta
    /// continua a ricevere `304`.
    /// </summary>
    /// <exception cref="ConflittoScrittura">Troppe scritture insieme: non è cambiato nulla.</exception>
    private async Task<Documento<Lista>> Cambia(string famigliaId, string listaId, Func<Lista?, Lista> cambia, CancellationToken annulla)
    {
        var fila = File[(uint)famigliaId.GetHashCode(StringComparison.Ordinal) % File.Length];
        if (!await fila.WaitAsync(AttesaInFila, annulla))
        {
            throw new ConflittoScrittura();
        }

        try
        {
            return await Ripetizioni.SuConflitto(async () =>
            {
                var registro = await Registro(famigliaId, annulla);
                var letta = await deposito.Leggi<Lista>(famigliaId, listaId, annulla);
                var nuova = cambia(letta?.Valore);
                if (letta is not null && ReferenceEquals(nuova, letta.Valore))
                {
                    return letta;
                }

                var etags = await deposito.Scrivi(famigliaId,
                [
                    letta is null ? new Scrittura.Crea(nuova) : new Scrittura.Sostituisci(nuova, letta.Etag),
                    new Scrittura.Sostituisci(registro.Valore.Con(nuova), registro.Etag),
                ], annulla);
                return new Documento<Lista>(nuova, etags[0]);
            }, Tentativi);
        }
        finally
        {
            fila.Release();
        }
    }

    /// <summary>
    /// F-LIS-01: le liste iniziali nascono la prima volta che qualcuno apre le liste, insieme al registro. Vale per i
    /// nuclei nuovi e per quelli nati prima della fase 4.
    /// </summary>
    private Task<Documento<RegistroListe>> Registro(string famigliaId, CancellationToken annulla) => Ripetizioni.SuConflitto(async () =>
    {
        if (await deposito.Leggi<RegistroListe>(famigliaId, RegistroListe.IdFisso, annulla) is { } registro)
        {
            return registro;
        }

        var iniziali = Lista.Iniziali(famigliaId, orologio.GetUtcNow());
        var nuovo = new RegistroListe { FamigliaId = famigliaId, Attive = [.. iniziali.Select(l => l.Id)] };
        var etags = await deposito.Scrivi(famigliaId, [new Scrittura.Crea(nuovo), .. iniziali.Select(l => new Scrittura.Crea(l))], annulla);
        return new Documento<RegistroListe>(nuovo, etags[0]);
    });

    private static RegolaViolata NonTrovata() => new("non_trovato");
}
