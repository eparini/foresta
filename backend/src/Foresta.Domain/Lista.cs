namespace Foresta.Domain;

/// <summary>
/// Una lista con le sue voci (SPEC 7.7, F-LIS-01…08). Le voci stanno nell'ordine in cui sono state aggiunte, comprese
/// quelle eliminate da poco.
/// </summary>
public sealed record Lista : IDocumento
{
    /// <summary>[A] F-LIS-08.</summary>
    public const int MassimoPerNucleo = 30;

    /// <summary>[A] F-LIS-08, senza le eliminate.</summary>
    public const int MassimoVoci = 300;

    /// <summary>
    /// [A] Voci eliminate che si ricordano: oltre, si dimenticano le più vecchie anche prima dei 30 giorni. Un documento
    /// di Cosmos DB non può superare 2 MB.
    /// </summary>
    public const int MassimoEliminate = 500;

    public static readonly TimeSpan PermanenzaEliminate = Contenuto.PermanenzaCestino;

    public required string Id { get; init; }
    public required string FamigliaId { get; init; }
    public string Tipo { get; init; } = "lista";
    public int SchemaVersione { get; init; } = 1;
    public required string Nome { get; init; }
    public IReadOnlyList<VoceLista> Voci { get; init; } = [];

    /// <summary>Quante modifiche alle voci ci sono state. Ordina ciò che succede nello stesso istante.</summary>
    public int Modifiche { get; init; }
    public required DateTimeOffset CreatoIl { get; init; }
    public required DateTimeOffset AggiornatoIl { get; init; }
    public DateTimeOffset? EliminatoIl { get; init; }

    /// <summary>L'azione della chat che l'ha creata, o eliminata annullandosi. Nullo appena una persona cambia la lista (F-CHA-05).</summary>
    public string? AzioneId { get; init; }

    /// <summary>Il nome l'ha scritto la chat mentre il testo di un contenuto era nel contesto (SPEC 8.6).</summary>
    public bool DaContenuto { get; init; }

    /// <summary>[A] F-LIS-01, in quest'ordine e prima di ogni altra. L'identificativo è lo stesso in ogni nucleo.</summary>
    public static IReadOnlyList<Lista> Iniziali(string famigliaId, DateTimeOffset adesso) =>
        [.. new[] { ("lista-spesa", "Spesa"), ("lista-farmacia", "Farmacia") }.Select((l, indice) => new Lista
        {
            Id = l.Item1,
            FamigliaId = famigliaId,
            Nome = l.Item2,
            CreatoIl = adesso.AddMilliseconds(indice - 2),
            AggiornatoIl = adesso,
        })];

    /// <summary>ULID creato dall'app, oppure `lista-…` per quelle iniziali.</summary>
    public static bool IdValido(string id) =>
        Identificativo.Valido(id) || (id.Length is > 6 and <= 40 && id.StartsWith("lista-", StringComparison.Ordinal) && id[6..].All(char.IsAsciiLetterLower));

    /// <summary>Da mostrare: prima quelle da prendere, in ordine di aggiunta, poi le spuntate, dall'ultima.</summary>
    public IReadOnlyList<VoceLista> Presenti() =>
        [.. Voci.Where(v => v.EliminataIl is null).OrderBy(v => v.Spuntata).ThenByDescending(v => v.OrdineSpunta)];

    public Lista Rinomina(string nome, DateTimeOffset adesso) =>
        EliminatoIl is not null ? throw RegolaViolata.StatoNonCompatibile()
        : nome == Nome ? this
        : this with { Nome = nome, AzioneId = null, DaContenuto = false, AggiornatoIl = adesso };

    public Lista Elimina(DateTimeOffset adesso) => EliminatoIl is not null ? this : this with { EliminatoIl = adesso, AzioneId = null, AggiornatoIl = adesso };

    public Lista Ripristina(DateTimeOffset adesso) =>
        EliminatoIl is null ? this
        : DaCancellare(adesso) ? throw new RegolaViolata("non_trovato")
        : this with { EliminatoIl = null, AzioneId = null, AggiornatoIl = adesso };

    public bool DaCancellare(DateTimeOffset adesso) => adesso >= EliminatoIl + PermanenzaEliminate;

    /// <summary>
    /// F-LIS-02, F-LIS-05, F-LIS-07: nell'ordine ricevuto, tutte o nessuna. Ripetute non cambiano nulla, e allora la
    /// lista è la stessa.
    /// </summary>
    public Lista Applica(IEnumerable<ModificaVoce> modifiche, string membroId, DateTimeOffset adesso)
    {
        var voci = Voci.Where(v => !v.Scaduta(adesso)).ToList();
        var posti = voci.Index().ToDictionary(v => v.Item.Id, v => v.Index);
        var numero = Modifiche;
        foreach (var modifica in modifiche)
        {
            if (!posti.TryGetValue(modifica.VoceId, out var posto))
            {
                // La modifica di una voce che non c'è, per esempio eliminata da più di 30 giorni.
                if (modifica.Testo is not { } testo)
                {
                    continue;
                }

                posto = posti[modifica.VoceId] = voci.Count;
                voci.Add(new VoceLista { Id = modifica.VoceId, Testo = testo, CreataDa = membroId, CreataIl = adesso, Versione = ++numero });
            }

            var cambiata = voci[posto].Applica(modifica, membroId, adesso, numero + 1);
            if (cambiata != voci[posto])
            {
                voci[posto] = cambiata;
                numero++;
            }
        }

        return Con(voci, numero, adesso);
    }

    /// <summary>
    /// F-CHA-04. Ripetuta non cambia nulla, e dopo un annullamento riporta le stesse voci. Una voce che intanto una
    /// persona ha toccato resta com'è.
    /// </summary>
    /// <exception cref="RegolaViolata">`azione_superata` se la lista o tutte le sue voci non ci sono più.</exception>
    public Lista Esegui(CambioLista cambio, string azioneId, bool daContenuto, string membroId, DateTimeOffset adesso)
    {
        if (EliminatoIl is not null && AzioneId != azioneId)
        {
            throw RegolaViolata.AzioneSuperata();
        }

        var voci = Voci.Where(v => !v.Scaduta(adesso)).ToList();
        var (numero, presenti) = (Modifiche, 0);
        foreach (var aggiunta in cambio.Aggiunte)
        {
            var posto = voci.FindIndex(v => v.Id == aggiunta.VoceId);
            if (posto < 0)
            {
                voci.Add(new VoceLista
                {
                    Id = aggiunta.VoceId,
                    Testo = aggiunta.Testo,
                    Quantita = aggiunta.Quantita,
                    CreataDa = membroId,
                    CreataIl = adesso,
                    Versione = ++numero,
                    AzioneId = azioneId,
                    DaContenuto = daContenuto,
                });
            }
            else if (voci[posto].EliminataIl is not null && voci[posto].AzioneId == azioneId)
            {
                voci[posto] = voci[posto] with { EliminataIl = null, Versione = ++numero };
            }

            presenti += posto < 0 || voci[posto].EliminataIl is null ? 1 : 0;
        }

        foreach (var spuntata in cambio.Spuntate)
        {
            var posto = voci.FindIndex(v => v.Id == spuntata.VoceId && v.EliminataIl is null && v.Testo == spuntata.Testo);
            if (posto < 0)
            {
                continue;
            }

            presenti++;
            if (!voci[posto].Spuntata)
            {
                voci[posto] = voci[posto] with { SpuntataDa = membroId, SpuntataIl = adesso, OrdineSpunta = ++numero, Versione = numero, AzioneId = azioneId, AzionePrima = voci[posto].AzioneId };
            }
        }

        var viva = EliminatoIl is null ? this : this with { EliminatoIl = null, AggiornatoIl = adesso };
        return presenti == 0 ? throw RegolaViolata.AzioneSuperata() : viva.Con(voci, numero, adesso);
    }

    /// <summary>F-CHA-05: solo le voci che nessuno ha più toccato. Una lista nata con l'azione se ne va, se resta vuota.</summary>
    public Lista Annulla(CambioLista cambio, string azioneId, DateTimeOffset adesso)
    {
        var voci = Voci.ToList();
        var numero = Modifiche;
        for (var posto = 0; posto < voci.Count; posto++)
        {
            var voce = voci[posto];
            if (voce.AzioneId != azioneId || voce.EliminataIl is not null)
            {
                continue;
            }

            if (cambio.Aggiunte.Any(a => a.VoceId == voce.Id))
            {
                voci[posto] = voce with { EliminataIl = adesso, Versione = ++numero };
            }
            else if (voce.Spuntata)
            {
                voci[posto] = voce with { SpuntataDa = null, SpuntataIl = null, OrdineSpunta = 0, Versione = ++numero, AzioneId = voce.AzionePrima, AzionePrima = null };
            }
        }

        var senza = Con(voci, numero, adesso);
        return cambio.Nuova && AzioneId == azioneId && EliminatoIl is null && voci.All(v => v.EliminataIl is not null)
            ? senza with { EliminatoIl = adesso, AggiornatoIl = adesso }
            : senza;
    }

    /// <summary>Se `numero` non è cresciuto non è cambiato nulla, e la lista è la stessa.</summary>
    private Lista Con(List<VoceLista> voci, int numero, DateTimeOffset adesso)
    {
        if (numero == Modifiche)
        {
            return this;
        }

        if (voci.Count(v => v.EliminataIl is null) > MassimoVoci)
        {
            throw new RegolaViolata("limite_raggiunto");
        }

        var dimenticate = voci.Where(v => v.EliminataIl is not null).OrderByDescending(v => v.Versione).Skip(MassimoEliminate).Select(v => v.Id).ToHashSet();
        return this with { Voci = [.. voci.Where(v => !dimenticate.Contains(v.Id))], Modifiche = numero, AggiornatoIl = adesso };
    }

    /// <summary>Per il job: senza le voci eliminate da 30 giorni.</summary>
    public Lista SenzaScadute(DateTimeOffset adesso) =>
        Voci.Any(v => v.Scaduta(adesso)) ? this with { Voci = [.. Voci.Where(v => !v.Scaduta(adesso))] } : this;
}

public sealed record VoceLista
{
    public required string Id { get; init; }
    public required string Testo { get; init; }
    public string? Quantita { get; init; }
    public required string CreataDa { get; init; }
    public required DateTimeOffset CreataIl { get; init; }

    /// <summary>Nullo se non è spuntata.</summary>
    public string? SpuntataDa { get; init; }
    public DateTimeOffset? SpuntataIl { get; init; }

    /// <summary>Cresce con ogni spunta della lista. Zero se non è spuntata.</summary>
    public int OrdineSpunta { get; init; }

    /// <summary>Resta segnata per 30 giorni: un telefono rimasto senza rete non la fa tornare (F-LIS-07).</summary>
    public DateTimeOffset? EliminataIl { get; init; }

    /// <summary><see cref="Lista.Modifiche"/> dell'ultima volta che è cambiata.</summary>
    public int Versione { get; init; }

    /// <summary>L'azione della chat che l'ha cambiata per ultima. Nullo appena la tocca una persona: annullando resta com'è (F-CHA-05).</summary>
    public string? AzioneId { get; init; }

    /// <summary>L'azione che l'aveva cambiata prima di quella che l'ha spuntata: annullata la spunta, la voce torna sua.</summary>
    public string? AzionePrima { get; init; }

    /// <summary>L'ha aggiunta la chat mentre il testo di un contenuto era nel contesto. Resta anche se una persona la modifica (SPEC 8.6).</summary>
    public bool DaContenuto { get; init; }

    public bool Spuntata => SpuntataDa is not null;

    public bool Scaduta(DateTimeOffset adesso) => adesso >= EliminataIl + Lista.PermanenzaEliminate;

    /// <summary>Cambia solo i campi indicati. Se non cambia nulla è uguale a prima, anche nella versione.</summary>
    internal VoceLista Applica(ModificaVoce modifica, string membroId, DateTimeOffset adesso, int numero)
    {
        if (EliminataIl is not null && modifica.Eliminata != false)
        {
            return this;
        }

        var nuova = this with
        {
            Testo = modifica.Testo ?? Testo,
            Quantita = modifica.Quantita is { } quantita ? (quantita.Length == 0 ? null : quantita) : Quantita,
            EliminataIl = modifica.Eliminata == true ? adesso : null,
        };
        if (modifica.Spuntata is { } spuntata && spuntata != Spuntata)
        {
            nuova = spuntata
                ? nuova with { SpuntataDa = membroId, SpuntataIl = adesso, OrdineSpunta = numero }
                : nuova with { SpuntataDa = null, SpuntataIl = null, OrdineSpunta = 0 };
        }

        return nuova == this ? this : nuova with { Versione = numero, AzioneId = null, AzionePrima = null };
    }
}

/// <summary>`ModificaVoce` nel contratto. Un campo nullo non è stato inviato e resta com'è.</summary>
/// <param name="Quantita">Vuota per toglierla.</param>
public sealed record ModificaVoce(string VoceId, string? Testo = null, string? Quantita = null, bool? Spuntata = null, bool? Eliminata = null);

/// <summary>
/// Un documento per nucleo, che cambia insieme a ogni lista: dice quante sono e se qualcosa è cambiato con una sola
/// lettura per identificativo. Se c'è, le liste iniziali sono già nate: eliminate, non tornano (F-LIS-01).
/// </summary>
public sealed record RegistroListe : IDocumento
{
    public const string IdFisso = "registro";

    public string Id { get; init; } = IdFisso;
    public required string FamigliaId { get; init; }
    public string Tipo { get; init; } = "registro";
    public int SchemaVersione { get; init; } = 1;

    /// <summary>Identificativi delle liste non eliminate.</summary>
    public IReadOnlyList<string> Attive { get; init; } = [];
    public int Modifiche { get; init; }

    /// <summary>`lista` com'è dopo una modifica.</summary>
    public RegistroListe Con(Lista lista)
    {
        var (cera, resta) = (Attive.Contains(lista.Id), lista.EliminatoIl is null);
        return !cera && resta && Attive.Count >= Lista.MassimoPerNucleo
            ? throw new RegolaViolata("limite_raggiunto")
            : this with { Attive = cera == resta ? Attive : resta ? [.. Attive, lista.Id] : [.. Attive.Where(id => id != lista.Id)], Modifiche = Modifiche + 1 };
    }
}
