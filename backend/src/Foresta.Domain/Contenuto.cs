using System.Text.Json.Serialization;

namespace Foresta.Domain;

public enum Categoria { Documento, Immagine, Audio, Nota }

public enum Origine { Condivisione, Scanner, Registrazione, Incolla, Scritta, Chat, File }

public enum StatoContenuto { InCaricamento, InElaborazione, DaVerificare, Pronto, Errore }

public enum TipoDocumento
{
    Bolletta, Fattura, Ricevuta, Ricetta, Referto, Circolare, Contratto,
    Assicurazione, Fiscale, Garanzia, Identita, Nota, Altro,
}

public enum PassoElaborazione { InCoda, LetturaTesto, Catalogazione }

public enum ErroreElaborazione
{
    FileIlleggibile, FileProtetto, FileNonCorrispondente, AudioTroppoLungo, ServizioNonDisponibile, Sconosciuto,
}

public sealed record Contenuto : IDocumento
{
    public static readonly TimeSpan PermanenzaCestino = TimeSpan.FromDays(30);

    public required string Id { get; init; }
    public required string FamigliaId { get; init; }

    /// <summary>Lo distingue dagli altri documenti del contenitore `contenuti`.</summary>
    public string Tipo { get; init; } = "contenuto";
    public int SchemaVersione { get; init; } = 1;
    public required Categoria Categoria { get; init; }
    public required Origine Origine { get; init; }
    public required StatoContenuto Stato { get; init; }
    public string Visibilita { get; init; } = "famiglia";
    public string? LottoId { get; init; }
    public required string Titolo { get; init; }
    public TipoDocumento? TipoDocumento { get; init; }
    public string? Riassunto { get; init; }

    /// <summary>Vuoto significa tutta la famiglia (F-CAT-02).</summary>
    public IReadOnlyList<string> PersoneIds { get; init; } = [];
    public IReadOnlyList<string> AreeIds { get; init; } = [];
    public DateOnly? DataDocumento { get; init; }
    public required DateTimeOffset DataRiferimento { get; init; }
    public DatiEstratti DatiEstratti { get; init; } = new();
    public IReadOnlyList<string> CampiCorretti { get; init; } = [];

    /// <summary>
    /// Tra i campi corretti, quelli che ha corretto un'azione della chat, con il suo identificativo: finché resta
    /// scritto qui l'azione si può annullare senza perdere la correzione di una persona (F-CHA-05).
    /// </summary>
    public IReadOnlyDictionary<string, string> CorrettiDaAzioni { get; init; } = new Dictionary<string, string>();

    /// <summary>La prima domanda aperta; le altre restano in <see cref="AltreDomande"/>.</summary>
    public DomandaVerifica? DomandaVerifica { get; init; }
    public IReadOnlyList<DomandaVerifica> AltreDomande { get; init; } = [];

    /// <summary>Tutte quelle aperte.</summary>
    public IEnumerable<DomandaVerifica> Domande => DomandaVerifica is null ? [] : AltreDomande.Prepend(DomandaVerifica);

    /// <summary>Solo per le note. Per i file il testo sta in `testo.json`.</summary>
    public string? Testo { get; init; }
    public FileContenuto? File { get; init; }

    /// <summary>Solo `in_caricamento`: fin quando vale l'ultimo URL di scrittura rilasciato.</summary>
    public DateTimeOffset? CaricamentoScadeIl { get; init; }
    public bool HaAnteprima { get; init; }
    public Elaborazione Elaborazione { get; init; } = new();
    public required string CreatoDa { get; init; }
    public required DateTimeOffset CreatoIl { get; init; }
    public required DateTimeOffset AggiornatoIl { get; init; }
    public string? EliminatoDa { get; init; }
    public DateTimeOffset? EliminatoIl { get; init; }

    public Contenuto AvviaElaborazione(DateTimeOffset adesso) =>
        EliminatoIl is null && (Stato is StatoContenuto.InCaricamento or StatoContenuto.Errore || Trascrivibile)
            ? InCoda(adesso)
            : throw RegolaViolata.StatoNonCompatibile();

    /// <summary>
    /// Nuovo testo di una nota, che va rielaborata. Vale anche durante un'elaborazione: la presa in
    /// carico decade, quindi il risultato del testo vecchio viene scartato.
    /// </summary>
    public Contenuto ModificaTestoNota(string testo, DateTimeOffset adesso) =>
        EliminatoIl is null && Categoria == Categoria.Nota
            ? InCoda(adesso) with { Testo = testo }
            : throw RegolaViolata.StatoNonCompatibile();

    /// <summary>
    /// Un'esecuzione del worker prende il contenuto fino a `finoAl`: due messaggi per lo stesso
    /// contenuto non pagano due volte. Il tentativo si conta subito, così vale anche se il processo muore.
    /// </summary>
    public Contenuto PrendiInCarico(string presa, DateTimeOffset finoAl, DateTimeOffset adesso) =>
        EliminatoIl is null && Stato == StatoContenuto.InElaborazione && !InCarico(adesso)
            ? this with
            {
                Elaborazione = Elaborazione with
                {
                    Tentativi = Elaborazione.Tentativi + 1,
                    TentativiInvio = Elaborazione.TentativiInvio + 1,
                    Passo = PassoElaborazione.LetturaTesto,
                    RinviataAl = null,
                    RiprendeDal = null,
                    Presa = presa,
                    PresaFinoAl = finoAl,
                },
                AggiornatoIl = adesso,
            }
            : throw RegolaViolata.StatoNonCompatibile();

    /// <summary>
    /// Un audio archiviato prima che ci fosse la trascrizione. Trascriverlo costa, quindi lo chiede una persona e mai il
    /// server da solo (SPEC 8.4).
    /// </summary>
    public bool Trascrivibile =>
        Stato == StatoContenuto.Pronto && Categoria == Categoria.Audio && File is { Trascritto: false } file && FormatoFile.TestoRicercabile(file.Mime);

    /// <summary>Si può mostrare a tutto il nucleo: non è nel cestino né ancora in arrivo.</summary>
    public bool Consultabile => EliminatoIl is null && Stato != StatoContenuto.InCaricamento;

    public bool InCarico(DateTimeOffset adesso) => Elaborazione.Presa is not null && Elaborazione.PresaFinoAl > adesso;

    /// <summary>Falso se nel frattempo il contenuto è passato a un'altra esecuzione o è tornato in coda.</summary>
    public bool PresoDa(string presa) => Stato == StatoContenuto.InElaborazione && Elaborazione.Presa == presa;

    public Contenuto PassaACatalogazione(DateTimeOffset adesso) =>
        Stato == StatoContenuto.InElaborazione
            ? this with { Elaborazione = Elaborazione with { Passo = PassoElaborazione.Catalogazione }, AggiornatoIl = adesso }
            : throw RegolaViolata.StatoNonCompatibile();

    /// <summary>Torna in coda senza aver concluso. Un'interruzione che non dipende dal contenuto non conta come tentativo.</summary>
    public Contenuto Rilascia(bool contaTentativo, DateTimeOffset? rinviataAl, DateTimeOffset adesso, DateTimeOffset? riprendeDal = null) =>
        Stato == StatoContenuto.InElaborazione
            ? this with
            {
                Elaborazione = Elaborazione with
                {
                    Tentativi = Elaborazione.Tentativi - (contaTentativo ? 0 : 1),
                    TentativiInvio = Elaborazione.TentativiInvio - (contaTentativo ? 0 : 1),
                    Passo = PassoElaborazione.InCoda,
                    RinviataAl = rinviataAl,
                    RiprendeDal = riprendeDal,
                    Presa = null,
                    PresaFinoAl = null,
                },
                AggiornatoIl = adesso,
            }
            : throw RegolaViolata.StatoNonCompatibile();

    /// <summary>F-CAT-03. Le note non diventano mai `da_verificare` (SPEC 8.3).</summary>
    public Contenuto ConcludiElaborazione(IReadOnlyList<DomandaVerifica> domande, DateTimeOffset adesso)
    {
        if (Stato != StatoContenuto.InElaborazione)
        {
            throw RegolaViolata.StatoNonCompatibile();
        }

        var aperte = Categoria == Categoria.Nota
            ? []
            : domande.Where(d => !CampiCorretti.Contains(d.Campo)).ToList();
        return ConDomande(aperte) with
        {
            Elaborazione = Elaborazione with { Passo = null, RinviataAl = null, RiprendeDal = null, Presa = null, PresaFinoAl = null },
            AggiornatoIl = adesso,
        };
    }

    public Contenuto SegnaErrore(ErroreElaborazione errore, DateTimeOffset adesso) =>
        Stato == StatoContenuto.InElaborazione
            ? this with
            {
                Stato = StatoContenuto.Errore,
                Elaborazione = Elaborazione with { Errore = errore, Passo = null, RinviataAl = null, RiprendeDal = null, Presa = null, PresaFinoAl = null },
                AggiornatoIl = adesso,
            }
            : throw RegolaViolata.StatoNonCompatibile();

    /// <summary>F-CAT-05: registra i campi corretti da una persona e chiude le domande relative.</summary>
    public Contenuto RegistraCorrezione(IReadOnlyCollection<string> campi, DateTimeOffset adesso)
    {
        if (EliminatoIl is not null || Stato == StatoContenuto.InCaricamento)
        {
            throw RegolaViolata.StatoNonCompatibile();
        }

        var corretto = this with
        {
            CampiCorretti = [.. CampiCorretti.Union(campi)],
            CorrettiDaAzioni = CorrettiDaAzioni.Where(c => !campi.Contains(c.Key)).ToDictionary(),
            AggiornatoIl = adesso,
        };
        if (Stato != StatoContenuto.DaVerificare || DomandaVerifica is null)
        {
            return corretto;
        }

        return corretto.ConDomande(
            [.. AltreDomande.Prepend(DomandaVerifica).Where(d => !campi.Contains(d.Campo))]);
    }

    public ValoriContenuto Valori() => new(Titolo, TipoDocumento, Riassunto, PersoneIds, AreeIds, DataDocumento, DatiEstratti);

    /// <summary>F-CHA-04: come una correzione fatta a mano. Ripetuta non cambia nulla.</summary>
    /// <exception cref="RegolaViolata">`azione_superata` se il contenuto non è più quello mostrato nella scheda.</exception>
    public Contenuto Correggi(Correzione correzione, string azioneId, DateTimeOffset adesso)
    {
        var campi = correzione.Campi;
        if (!Consultabile)
        {
            throw RegolaViolata.AzioneSuperata();
        }

        if (CorrettiDa(azioneId, campi))
        {
            return this;
        }

        return Valori().Uguali(correzione.Prima, campi) && campi.Where(CampiCorretti.Contains).SequenceEqual(correzione.GiaCorretti)
            ? RegistraCorrezione(campi, adesso).Con(correzione.Dopo, campi) with
            {
                CorrettiDaAzioni = CorrettiDaAzioni.Where(c => !campi.Contains(c.Key)).Concat(campi.Select(c => KeyValuePair.Create(c, azioneId))).ToDictionary(),
            }
            : throw RegolaViolata.AzioneSuperata();
    }

    /// <summary>
    /// L'azione ha corretto questo contenuto e nessuno l'ha annullata: ne resta traccia finché una persona non ha
    /// corretto tutti i suoi campi.
    /// </summary>
    public bool CorrettoDa(string azioneId) => CorrettiDaAzioni.Values.Contains(azioneId);

    /// <summary>F-CHA-05: tornano i valori, le domande e i campi liberi di prima. Ripetuta non cambia nulla.</summary>
    /// <param name="eseguita">Falso se per quanto si sa la correzione non è in vigore: se non ce n'è traccia non c'è nulla da annullare.</param>
    /// <exception cref="RegolaViolata">`azione_superata` se intanto qualcuno ha corretto uno di quei campi.</exception>
    public Contenuto AnnullaCorrezione(Correzione correzione, string azioneId, bool eseguita, DateTimeOffset adesso)
    {
        var campi = correzione.Campi;
        if (!eseguita && !CorrettoDa(azioneId))
        {
            return this;
        }

        if (!Consultabile)
        {
            throw RegolaViolata.AzioneSuperata();
        }

        if (!CorrettiDa(azioneId, campi) || !Valori().Uguali(correzione.Dopo, campi))
        {
            return Valori().Uguali(correzione.Prima, campi) && campi.Where(CampiCorretti.Contains).SequenceEqual(correzione.GiaCorretti)
                ? this
                : throw RegolaViolata.AzioneSuperata();
        }

        var tornato = Con(correzione.Prima, campi) with
        {
            CampiCorretti = [.. CampiCorretti.Where(c => !campi.Contains(c) || correzione.GiaCorretti.Contains(c))],
            CorrettiDaAzioni = CorrettiDaAzioni.Where(c => !campi.Contains(c.Key)).ToDictionary(),
            AggiornatoIl = adesso,
        };

        // Se intanto si sta rielaborando, le domande le farà l'elaborazione.
        return Stato is StatoContenuto.Pronto or StatoContenuto.DaVerificare && correzione.Domande.Count > 0
            ? tornato.ConDomande([.. correzione.Domande, .. Domande.Where(d => correzione.Domande.All(c => c.Id != d.Id))])
            : tornato;
    }

    private bool CorrettiDa(string azioneId, IEnumerable<string> campi) => campi.All(c => CorrettiDaAzioni.GetValueOrDefault(c) == azioneId);

    private Contenuto Con(ValoriContenuto valori, IReadOnlyList<string> campi)
    {
        var dati = valori.DatiEstratti;
        return this with
        {
            Titolo = campi.Contains("titolo") ? valori.Titolo : Titolo,
            TipoDocumento = campi.Contains("tipoDocumento") ? valori.TipoDocumento : TipoDocumento,
            Riassunto = campi.Contains("riassunto") ? valori.Riassunto : Riassunto,
            PersoneIds = campi.Contains("personeIds") ? valori.PersoneIds : PersoneIds,
            AreeIds = campi.Contains("areeIds") ? valori.AreeIds : AreeIds,
            DataDocumento = campi.Contains("dataDocumento") ? valori.DataDocumento : DataDocumento,
            DatiEstratti = DatiEstratti with
            {
                Fornitore = campi.Contains("fornitore") ? dati.Fornitore : DatiEstratti.Fornitore,
                ImportoCentesimi = campi.Contains("importoCentesimi") ? dati.ImportoCentesimi : DatiEstratti.ImportoCentesimi,
                Valuta = campi.Contains("importoCentesimi") ? dati.Valuta : DatiEstratti.Valuta,
                Scadenza = campi.Contains("scadenza") ? dati.Scadenza : DatiEstratti.Scadenza,
                PeriodoDa = campi.Contains("periodoDa") ? dati.PeriodoDa : DatiEstratti.PeriodoDa,
                PeriodoA = campi.Contains("periodoA") ? dati.PeriodoA : DatiEstratti.PeriodoA,
            },
        };
    }

    public Contenuto Elimina(string membroId, DateTimeOffset adesso) =>
        EliminatoIl is not null ? this : this with { EliminatoDa = membroId, EliminatoIl = adesso, AggiornatoIl = adesso };

    public Contenuto Ripristina(DateTimeOffset adesso) =>
        EliminatoIl is null ? this : this with { EliminatoDa = null, EliminatoIl = null, AggiornatoIl = adesso };

    public bool DaCancellare(DateTimeOffset adesso) => adesso >= EliminatoIl + PermanenzaCestino;

    private Contenuto InCoda(DateTimeOffset adesso) => this with
    {
        Stato = StatoContenuto.InElaborazione,
        Elaborazione = Elaborazione with
        {
            Passo = PassoElaborazione.InCoda,
            RinviataAl = null,
            RiprendeDal = null,
            Errore = null,
            TentativiInvio = 0,
            Presa = null,
            PresaFinoAl = null,
        },
        AggiornatoIl = adesso,
    };

    private Contenuto ConDomande(IReadOnlyList<DomandaVerifica> domande) => this with
    {
        Stato = domande.Count == 0 ? StatoContenuto.Pronto : StatoContenuto.DaVerificare,
        DomandaVerifica = domande.Count == 0 ? null : domande[0],
        AltreDomande = [.. domande.Skip(1)],
    };
}

/// <summary>
/// Prende il posto di un contenuto cancellato in modo definitivo, con lo stesso identificativo. Il
/// contenuto sparisce subito, i file li cancella il job. Resta più a lungo della chiave di
/// idempotenza (24 ore): ripetere la richiesta di creazione non deve far rinascere il contenuto.
/// </summary>
public sealed record CancellazioneContenuto : IDocumento
{
    /// <summary>
    /// Supera la durata di un URL di scrittura e di un'elaborazione in corso: nessuno può più
    /// aggiungere file alla cartella dopo che è stata svuotata.
    /// </summary>
    public static readonly TimeSpan Attesa = TimeSpan.FromHours(1);

    public required string Id { get; init; }
    public required string FamigliaId { get; init; }
    public string Tipo { get; init; } = "cancellazione";
    public int SchemaVersione { get; init; } = 1;
    public required DateTimeOffset CancellatoIl { get; init; }
    public DateTimeOffset? FileCancellatiIl { get; init; }

    /// <summary>TTL di Cosmos DB, in secondi: -1 significa mai, finché ci sono file da cancellare.</summary>
    public int Ttl { get; init; } = -1;

    public CancellazioneContenuto SenzaFile(DateTimeOffset adesso) => this with { FileCancellatiIl = adesso, Ttl = 48 * 60 * 60 };
}

/// <summary>
/// Nasce insieme all'accettazione di un file: dice al job in quale cartella cercare ciò che resta
/// del caricamento, senza elencare tutto l'archivio.
/// </summary>
public sealed record RiordinoFile : IDocumento
{
    /// <summary>Supera la durata di un URL di scrittura e di una `completa` ancora in corso.</summary>
    public static readonly TimeSpan Attesa = TimeSpan.FromHours(1);

    public required string Id { get; init; }
    public required string FamigliaId { get; init; }
    public required string ContenutoId { get; init; }
    public string Tipo { get; init; } = "riordino";
    public int SchemaVersione { get; init; } = 1;
    public required DateTimeOffset CreatoIl { get; init; }

    public static string IdDi(string contenutoId) => $"riordino-{contenutoId}";

    public static RiordinoFile Di(Contenuto contenuto, DateTimeOffset adesso) =>
        new() { Id = IdDi(contenuto.Id), FamigliaId = contenuto.FamigliaId, ContenutoId = contenuto.Id, CreatoIl = adesso };
}

/// <summary>
/// Nasce insieme all'eliminazione, al ripristino e alla cancellazione di un contenuto: eventi e pagamenti stanno in
/// altri contenitori e si adeguano subito dopo. Se qualcosa si interrompe in mezzo, il job riprende da qui.
/// </summary>
public sealed record CollegatiDaAllineare : IDocumento
{
    public required string Id { get; init; }
    public required string FamigliaId { get; init; }
    public required string ContenutoId { get; init; }
    public string Tipo { get; init; } = "collegati";
    public int SchemaVersione { get; init; } = 1;
    public required DateTimeOffset CreatoIl { get; init; }

    /// <summary>F-ELI-04: chi ha eliminato il contenuto ha scelto di eliminare anche ciò che è confermato.</summary>
    public bool AncheConfermati { get; init; }
    public bool Fatto { get; init; }

    /// <summary>TTL di Cosmos DB, in secondi: -1 significa mai, finché c'è da fare.</summary>
    public int Ttl { get; init; } = -1;

    public static string IdDi(string contenutoId) => $"collegati-{contenutoId}";

    public CollegatiDaAllineare Concludi() => this with { Fatto = true, Ttl = 24 * 60 * 60 };
}

/// <summary>
/// Ciò che il modello ha trovato in un contenuto e che diventa una proposta (F-CAL-03, F-PAG-02), già controllato. Si
/// conserva perché le proposte seguono le correzioni di una persona senza richiamare il modello. Persone, aree, importo
/// e date certe stanno solo nel contenuto.
/// </summary>
public sealed record EstrazioneContenuto : IDocumento
{
    public required string Id { get; init; }
    public required string FamigliaId { get; init; }
    public required string ContenutoId { get; init; }
    public string Tipo { get; init; } = "estrazione";
    public int SchemaVersione { get; init; } = 1;

    /// <summary>Nullo se il contenuto è stato catalogato prima che gli eventi si conservassero: per averli va rielaborato.</summary>
    public IReadOnlyList<EventoEstratto>? Eventi { get; init; }
    public PagamentoEstratto? Pagamento { get; init; }

    /// <summary>Da quando le proposte possono non corrispondere più al contenuto. Nullo se corrispondono.</summary>
    public DateTimeOffset? DaAllineareDal { get; init; }

    public static string IdDi(string contenutoId) => $"estrazione-{contenutoId}";
}

/// <param name="Citazione">Nulla se non si ritrova nel testo.</param>
/// <param name="DataCerta">SPEC 8.3: giorno, mese e anno scritti nel punto citato.</param>
public sealed record EventoEstratto(string Titolo, DateOnly Giorno, TimeOnly? Ora, string? Citazione, bool DataCerta);

/// <param name="AreaId">Nulla se quella scelta dal modello non c'è nel nucleo.</param>
/// <param name="ScadenzaDedotta">Quando la scadenza non è certa, e quindi nel contenuto manca.</param>
/// <param name="ScadenzaTrovata">
/// Quella del modello, anche se nel contenuto manca o qualcuno l'ha corretta. Serve solo a riconoscere l'evento che la
/// ripete. Nulla anche nelle estrazioni salvate prima che ci fosse.
/// </param>
public sealed record PagamentoEstratto(
    string? Causale, string? AreaId, bool GiaPagato, string? Citazione, DateOnly? ScadenzaDedotta, DateOnly? ScadenzaTrovata = null);

/// <summary>
/// Si riscrive insieme a ogni nuovo file con quello SHA-256: due aggiunte contemporanee dello
/// stesso file entrano in conflitto e la seconda trova la prima (F-ACQ-10).
/// </summary>
public sealed record ImprontaFile : IDocumento
{
    /// <summary>Lo SHA-256.</summary>
    public required string Id { get; init; }
    public required string FamigliaId { get; init; }
    public string Tipo { get; init; } = "impronta";
    public int SchemaVersione { get; init; } = 1;

    /// <summary>TTL di Cosmos DB, in secondi: serve solo mentre due richieste si sovrappongono.</summary>
    public int Ttl { get; init; } = 60 * 60;
}

/// <summary>Spesa AI di un nucleo in un giorno di Roma (SPEC 11), comprese le chiamate ancora in corso.</summary>
public sealed record SpesaAi : IDocumento
{
    public required string Id { get; init; }
    public required string FamigliaId { get; init; }
    public string Tipo { get; init; } = "spesa";
    public int SchemaVersione { get; init; } = 1;

    /// <summary>Milionesimi di euro: una chiamata costa meno di un centesimo.</summary>
    public required long MicroEuro { get; init; }

    /// <summary>TTL di Cosmos DB, in secondi.</summary>
    public int Ttl { get; init; } = 7 * 24 * 60 * 60;

    public static string IdDi(DateOnly giorno) => $"spesa-{giorno:yyyy-MM-dd}";
}

public sealed record DatiEstratti
{
    public string? Fornitore { get; init; }
    public long? ImportoCentesimi { get; init; }
    public string? Valuta { get; init; }
    public DateOnly? Scadenza { get; init; }
    public DateOnly? PeriodoDa { get; init; }
    public DateOnly? PeriodoA { get; init; }
}

public sealed record FileContenuto
{
    public required string NomeOriginale { get; init; }
    public required string Mime { get; init; }
    public required long Byte { get; init; }
    public required string Sha256 { get; init; }

    /// <summary>Quale copia verificata è l'originale. Nullo finché il file non è stato accettato.</summary>
    public string? Versione { get; init; }

    /// <summary>Estensione con cui è stata salvata la copia accettata: non segue le correzioni di nome o tipo.</summary>
    public string? Estensione { get; init; }
    public int? Pagine { get; init; }

    /// <summary>Solo per un audio, da quando il server lo ha misurato.</summary>
    public int? DurataSecondi { get; init; }

    /// <summary>Solo per un audio: la trascrizione c'è, anche se senza parole.</summary>
    public bool Trascritto { get; init; }
}

public sealed record Elaborazione
{
    /// <summary>Tutti, anche dopo un "Riprova".</summary>
    public int Tentativi { get; init; }

    /// <summary>Dall'ultimo invio in coda: è questo a decidere quando arrendersi (SPEC 8.1).</summary>
    public int TentativiInvio { get; init; }

    /// <summary>Esecuzione del worker che ha il contenuto in carico, e fino a quando.</summary>
    public string? Presa { get; init; }
    public DateTimeOffset? PresaFinoAl { get; init; }
    public string? Modello { get; init; }
    public string? VersionePrompt { get; init; }

    /// <summary>Il modello ha trovato più voci di quante se ne tengano (SPEC 8.3).</summary>
    public bool Incompleta { get; init; }
    public PassoElaborazione? Passo { get; init; }

    /// <summary>Presente se è stato superato il tetto di spesa AI (SPEC 11).</summary>
    public DateTimeOffset? RinviataAl { get; init; }

    /// <summary>Un servizio ha chiesto di aspettare a lungo: il messaggio non è più in coda e allora lo rimette il job.</summary>
    public DateTimeOffset? RiprendeDal { get; init; }
    public ErroreElaborazione? Errore { get; init; }
}

/// <param name="Campo">Nome del campo come nel JSON, per esempio `personeIds`.</param>
public sealed record DomandaVerifica(
    string Id, string Campo, string Domanda, IReadOnlyList<OpzioneVerifica> Opzioni);

/// <param name="Valori">Valori da applicare al campo se l'opzione viene scelta.</param>
public sealed record OpzioneVerifica(string Id, string Etichetta, IReadOnlyList<string> Valori);

/// <summary>
/// Stato dell'indice di ricerca di un contenuto (SPEC 7.4). Sta a parte: aggiornarlo non cambia l'ETag del
/// contenuto, quindi non fa fallire la correzione che una persona sta scrivendo.
/// </summary>
public sealed record IndiceContenuto : IDocumento
{
    public required string Id { get; init; }
    public required string FamigliaId { get; init; }
    public required string ContenutoId { get; init; }
    public string Tipo { get; init; } = "indice";
    public int SchemaVersione { get; init; } = 1;

    /// <summary>Regole con cui sono stati creati i frammenti: se cambiano, si rifanno tutti.</summary>
    public string? Versione { get; init; }

    /// <summary>Con cui si sono chiesti i vettori.</summary>
    public string? ModelloVettori { get; init; }

    /// <summary>ETag del contenuto a cui i frammenti corrispondono. Se è cambiato, vanno riallineati.</summary>
    public string? EtagContenuto { get; init; }
    public int Frammenti { get; init; }

    /// <summary>Frammenti che si trovano solo per testo, o con il vettore di un titolo precedente.</summary>
    public int VettoriMancanti { get; init; }

    /// <summary>Di quelli mancanti, rifiutati una volta: si riprovano una volta sola, da <see cref="RifareDopo"/>.</summary>
    public int DaRifare { get; init; }
    public DateTimeOffset? RifareDopo { get; init; }

    /// <summary>Di quelli mancanti, rifiutati due volte: non si chiedono più finché il loro testo non cambia.</summary>
    public int Rifiutati { get; init; }

    /// <summary>Di seguito.</summary>
    public int Falliti { get; init; }

    /// <summary>Prima di allora non si chiedono altri vettori: guasto o tetto di spesa.</summary>
    public DateTimeOffset? RiprovaDopo { get; init; }
    public string? Presa { get; init; }
    public DateTimeOffset? PresaFinoAl { get; init; }

    /// <summary>Da quando un messaggio per questo contenuto aspetta in coda. Nullo se nessuno lo ha messo da parte.</summary>
    public DateTimeOffset? AccodatoIl { get; init; }

    public static string IdDi(string contenutoId) => $"indice-{contenutoId}";

    public bool InCarico(DateTimeOffset adesso) => Presa is not null && PresaFinoAl > adesso;

    /// <param name="modello">Quello di adesso: vettori di modelli diversi non si confrontano.</param>
    /// <param name="nelCestino">Per un contenuto nel cestino non si spende: i vettori possono aspettare.</param>
    public bool DaAllineare(string versione, string modello, string etagContenuto, bool nelCestino, DateTimeOffset adesso) =>
        Versione != versione || ModelloVettori != modello || EtagContenuto != etagContenuto
        || (!nelCestino && !(RiprovaDopo > adesso)
            && (VettoriMancanti > DaRifare + Rifiutati || (DaRifare > 0 && !(RifareDopo > adesso))));
}

public sealed record Frammento : IDocumento
{
    public required string Id { get; init; }
    public required string FamigliaId { get; init; }
    public required string ContenutoId { get; init; }
    public required int Ordine { get; init; }
    public int? Pagina { get; init; }
    public double? InizioSecondi { get; init; }

    /// <summary>Solo per un audio: il secondo in cui comincia ogni riga di `Testo`.</summary>
    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public IReadOnlyList<int>? Secondi { get; init; }
    public required string Testo { get; init; }

    /// <summary>Del contenuto. Si cerca anche qui: il brano da solo spesso non dice di che cosa parla.</summary>
    public string? Titolo { get; init; }

    /// <summary>Il contenuto non ha testo: `Testo` dice solo titolo, tipo, data e riassunto.</summary>
    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingDefault)]
    public bool Scheda { get; init; }

    /// <summary>Assente finché non è stato calcolato: nel frattempo il frammento si trova per testo.</summary>
    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public IReadOnlyList<float>? Vettore { get; init; }
    public string? ModelloVettore { get; init; }

    /// <summary>SHA-256 di modello e testo da cui viene il vettore: se è la stessa non si ripaga.</summary>
    public string? Impronta { get; init; }

    /// <summary>Come `Impronta`, di ciò per cui il servizio ha dato una risposta inutilizzabile, e quante volte.</summary>
    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public string? ImprontaRifiutata { get; init; }

    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingDefault)]
    public int Rifiuti { get; init; }
    public IReadOnlyList<string> PersoneIds { get; init; } = [];
    public IReadOnlyList<string> AreeIds { get; init; } = [];
    public TipoDocumento? TipoDocumento { get; init; }
    public DateOnly? DataDocumento { get; init; }

    /// <summary>`dataDocumento` o, se manca, il giorno di Roma in cui è stato aggiunto: su questo si filtra il periodo.</summary>
    public DateOnly? Giorno { get; init; }
    public bool Attivo { get; init; } = true;

    public static string IdDi(string contenutoId, int ordine) => $"{contenutoId}-{ordine:0000}";
}
