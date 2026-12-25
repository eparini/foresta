using System.Globalization;
using Foresta.Domain;

namespace Foresta.Application;

/// <summary>
/// Catalogazione controllata. I campi con una domanda aperta sono vuoti: un valore incerto non entra
/// nei dati finché una persona non lo sceglie.
/// </summary>
public sealed record Catalogazione(
    string? Titolo,
    TipoDocumento TipoDocumento,
    string? Riassunto,
    IReadOnlyList<string> PersoneIds,
    IReadOnlyList<string> AreeIds,
    DateOnly? DataDocumento,
    DatiEstratti DatiEstratti,
    IReadOnlyList<DomandaVerifica> Domande)
{
    /// <summary>Qualche elenco del modello era troppo lungo ed è stato tagliato.</summary>
    public bool Incompleta { get; init; }

    /// <summary>Eventi e pagamento da proporre.</summary>
    public Estratto Estratto { get; init; } = Estratto.Vuoto;

    /// <summary>F-CAT-05: i campi corretti da una persona restano come sono adesso.</summary>
    public Contenuto Applica(Contenuto attuale)
    {
        var dati = attuale.DatiEstratti;
        var importo = Campo("importoCentesimi", DatiEstratti.ImportoCentesimi, dati.ImportoCentesimi);
        return attuale with
        {
            Titolo = Campo("titolo", Titolo ?? attuale.Titolo, attuale.Titolo),
            TipoDocumento = Campo("tipoDocumento", TipoDocumento, attuale.TipoDocumento),
            Riassunto = Campo("riassunto", Riassunto, attuale.Riassunto),
            PersoneIds = Campo("personeIds", PersoneIds, attuale.PersoneIds),
            AreeIds = Campo("areeIds", AreeIds, attuale.AreeIds),
            DataDocumento = Campo("dataDocumento", DataDocumento, attuale.DataDocumento),
            DatiEstratti = new DatiEstratti
            {
                Fornitore = Campo("fornitore", DatiEstratti.Fornitore, dati.Fornitore),
                ImportoCentesimi = importo,
                Valuta = importo is null ? null : Campo("importoCentesimi", DatiEstratti.Valuta, dati.Valuta),
                Scadenza = Campo("scadenza", DatiEstratti.Scadenza, dati.Scadenza),
                PeriodoDa = Campo("periodoDa", DatiEstratti.PeriodoDa, dati.PeriodoDa),
                PeriodoA = Campo("periodoA", DatiEstratti.PeriodoA, dati.PeriodoA),
            },
        };

        T Campo<T>(string nome, T nuovo, T presente) => attuale.CampiCorretti.Contains(nome) ? presente : nuovo;
    }
}

/// <summary>
/// Regole di SPEC 8.3. Qui si decide che cosa è certo: il modello può solo aggiungere dubbi, mai toglierne.
/// Entrano nei dati soltanto identificativi del nucleo, importi e date ritrovati interi nel testo. Titolo,
/// riassunto, tipo e fornitore sono invece parole del modello: qui si ripuliscono e basta.
/// </summary>
public sealed class Valutazione
{
    private const string Euro = "EUR";
    private const int MassimoOpzioni = 4;

    /// <summary>Quelli del contratto.</summary>
    private static readonly string[] CampiConDomanda = ["personeIds", "areeIds", "dataDocumento", "importoCentesimi", "scadenza"];

    /// <summary>Dieci milioni di euro: oltre è un errore di lettura.</summary>
    private const long MassimoCentesimi = 1_000_000_000;

    private static readonly CultureInfo Italiano = CultureInfo.GetCultureInfo("it-IT");

    private readonly RispostaCatalogo risposta;
    private readonly RichiestaCatalogo richiesta;
    private readonly TestoCercabile testo;
    private readonly DettoAVoce? detto;
    private readonly HashSet<DateOnly> dateIntere;
    private readonly DateOnly? dataDocumento;
    private readonly List<DomandaVerifica> domande = [];
    private readonly string prefisso;
    private PagamentoEstratto? pagamentoEstratto;

    private Valutazione(RispostaCatalogo risposta, RichiestaCatalogo richiesta, TestoCercabile testo, string prefisso)
    {
        this.risposta = risposta;
        this.richiesta = richiesta;
        this.prefisso = prefisso;
        this.testo = testo;
        detto = richiesta.Categoria == Categoria.Audio ? new DettoAVoce(string.Join('\n', richiesta.Pagine.Select(p => p.Testo))) : null;
        dateIntere = [.. testo.Date.Where(d => d.Certa).Select(d => d.Valore)];

        // Una data nel futuro lontano è un errore di lettura.
        dataDocumento = NelTesto(risposta.DataDocumento) is { } data && data <= testo.Riferimento.AddYears(1) ? data : null;
    }

    /// <param name="testo">Tutto il testo del contenuto, anche la parte non inviata al modello.</param>
    /// <param name="prefisso">Rende diverse le domande di elaborazioni diverse: una risposta vecchia non vale per una domanda nuova.</param>
    public static Catalogazione Valuta(RispostaCatalogo risposta, RichiestaCatalogo richiesta, TestoCercabile testo, string prefisso) =>
        new Valutazione(risposta, richiesta, testo, prefisso).Esegui();

    private Catalogazione Esegui()
    {
        var persone = Persone();
        var aree = Aree();
        var data = DataDelDocumento();
        var dati = risposta.Pagamento is { } pagamento ? DatiPagamento(pagamento) : SenzaPagamento();
        if (domande.Count == 0 && richiesta.Categoria != Categoria.Nota && risposta.Dubbi.Any(d => !CampiConDomanda.Contains(d.Campo)))
        {
            // Un dubbio che non sappiamo tradurre in una domanda: una persona guarda il documento e conferma dove sta.
            aree = ChiediAree();
        }

        return new Catalogazione(
            Testo(risposta.Titolo, 200), RispostaCatalogo.Tipi[risposta.TipoDocumento], Testo(risposta.Riassunto, 1000), persone, aree, data, dati, domande)
        { Incompleta = risposta.Incompleta, Estratto = new Estratto(Eventi(), pagamentoEstratto) };
    }

    private IReadOnlyList<string> Persone()
    {
        var noti = richiesta.Membri.ToDictionary(m => m.Id, m => m.Nome);
        if (Certi("personeIds", risposta.PersoneIds, noti) is { } certi)
        {
            return certi;
        }

        // "Tutta la famiglia" occupa un posto. Se i nomi non ci stanno tutti l'app apre la scelta completa.
        var candidati = Candidati("personeIds", noti);
        var opzioni = candidati.Count > 0 ? candidati : [.. noti.Keys];
        Chiedi(
            "personeIds",
            candidati.Count is > 0 and < MassimoOpzioni ? $"È {Elenco(candidati.Select(c => $"per {noti[c]}"))}?" : "Per chi è?",
            opzioni.Count < MassimoOpzioni ? [.. opzioni.Select(o => (noti[o], new[] { o })), ("Tutta la famiglia", [])] : []);
        return [];
    }

    private IReadOnlyList<string> Aree()
    {
        var note = richiesta.Aree.ToDictionary(a => a.Id, a => a.Nome);
        var areaPagamento = risposta.Pagamento?.AreaId;
        if (Certi("areeIds", risposta.AreeIds, note) is { } certe && (areaPagamento is null || note.ContainsKey(areaPagamento)))
        {
            return certe;
        }

        return ChiediAree();
    }

    private IReadOnlyList<string> ChiediAree()
    {
        var note = richiesta.Aree.ToDictionary(a => a.Id, a => a.Nome);
        var candidate = Candidati("areeIds", note);
        Chiedi(
            "areeIds",
            candidate.Count is > 0 and < MassimoOpzioni ? $"L'area giusta è {Elenco(candidate.Select(c => note[c]))}?" : "In quale area va?",
            candidate.Count is > 0 and < MassimoOpzioni ? [.. candidate.Select(c => (note[c], new[] { c })), ("Nessuna area", [])] : []);
        return [];
    }

    /// <summary>Nullo se il modello è in dubbio o ha indicato qualcosa che nel nucleo non c'è.</summary>
    private IReadOnlyList<string>? Certi(string campo, IReadOnlyList<string> scelti, Dictionary<string, string> noti) =>
        Dubbi(campo).Any() || !scelti.All(noti.ContainsKey) ? null : [.. scelti.Distinct()];

    private List<string> Candidati(string campo, Dictionary<string, string> noti) =>
        [.. Dubbi(campo).SelectMany(d => d.Opzioni).Concat(campo == "personeIds" ? risposta.PersoneIds : risposta.AreeIds).Where(noti.ContainsKey).Distinct()];

    /// <summary>Se non si ritrova nel testo resta vuota, senza domanda: non fa scattare nessun promemoria.</summary>
    private DateOnly? DataDelDocumento()
    {
        if (!Dubbi("dataDocumento").Any())
        {
            return dataDocumento;
        }

        ChiediData("dataDocumento", "Qual è la data del documento?", "Nessuna data", dataDocumento, null);
        return null;
    }

    private DatiEstratti DatiPagamento(RispostaPagamento pagamento)
    {
        var citato = testo.Cerca(pagamento.Citazione);
        long? importo = pagamento.ImportoCentesimi;
        if (Dubbi("importoCentesimi").Any()
            || importo is < 0 or > MassimoCentesimi
            || citato?.Importi.Any(i => i.Certo && i.Centesimi == importo) != true
            || detto?.Incerto(importo.Value) == true)
        {
            ChiediImporto(importo, citato);
            importo = null;
        }

        var scadenza = Data(pagamento.Scadenza);
        var scadenzaCerta = !Dubbi("scadenza").Any() && (pagamento.Scadenza is null || (scadenza is { } giorno
            && citato?.Date.Any(d => d.Valore == giorno && d.Certa) == true
            && !(dataDocumento is { } data && giorno < data.AddYears(-1))));
        pagamentoEstratto = new PagamentoEstratto(
            Testo(pagamento.Causale, 200),
            richiesta.Aree.Any(area => area.Id == pagamento.AreaId) ? pagamento.AreaId : null,
            pagamento.GiaPagato,
            citato is null ? null : Testo(pagamento.Citazione, 500),
            scadenzaCerta || pagamento.Scadenza is null ? null : Dedotta(scadenza, citato),
            scadenza);
        if (!scadenzaCerta)
        {
            ChiediScadenza(scadenza, citato);
            scadenza = null;
        }

        var da = NelTesto(pagamento.PeriodoDa);
        var a = NelTesto(pagamento.PeriodoA);
        var periodo = da is null || a is null || da <= a;
        return new DatiEstratti
        {
            Fornitore = Testo(pagamento.Fornitore, 200),
            ImportoCentesimi = importo,
            Valuta = importo is null ? null : Euro,
            Scadenza = scadenza,
            PeriodoDa = periodo ? da : null,
            PeriodoA = periodo ? a : null,
        };
    }

    /// <summary>La scadenza incerta da proporre insieme al pagamento, da controllare: quella del modello solo se si ricava dal testo.</summary>
    private DateOnly? Dedotta(DateOnly? proposta, Riscontro? citato)
    {
        var trovata = proposta is { } giorno && (testo.Date.Any(d => d.Valore == giorno) || Detta(giorno)) ? giorno : citato?.Date.FirstOrDefault(d => !d.Intera)?.Valore;
        return trovata < dataDocumento?.AddYears(-1) ? null : trovata;
    }

    /// <summary>A voce, in lettere e senza anno: si propone, ma resta da controllare.</summary>
    private bool Detta(DateOnly giorno) => Plausibile(giorno) && detto?.Giorno(giorno) == true;

    private bool Plausibile(DateOnly giorno) => giorno >= testo.Riferimento.AddYears(-1) && giorno <= testo.Riferimento.AddYears(3);

    /// <summary>F-CAL-03. Un evento è sempre una proposta, ma senza una data che si ricavi dal testo non lo è nemmeno.</summary>
    private List<EventoEstratto> Eventi() =>
        [.. risposta.Eventi.Select(Evento).OfType<EventoEstratto>().DistinctBy(e => (Riscontri.Normalizza(e.Titolo), e.Giorno, e.Ora))];

    private EventoEstratto? Evento(RispostaEvento evento)
    {
        var parti = evento.Inizio.Split('T');
        var citato = testo.Cerca(evento.Citazione);
        var scelto = Data(parti[0]);

        // Se nel punto citato c'è una data diversa, il modello ha contato male: vale quella scritta, da controllare.
        var trovate = citato is { Date.Count: > 0 } ? citato.Date : testo.Date;
        var giorno = scelto is { } d && trovate.Any(t => t.Valore == d) ? d
            : citato?.Date.FirstOrDefault()?.Valore ?? (scelto is { } parlato && Detta(parlato) ? parlato : null);
        if (giorno is null || (Testo(evento.Titolo, 200) ?? Testo(evento.Citazione, 200)) is not { } titolo)
        {
            return null;
        }

        TimeOnly? ora = !evento.InteraGiornata && parti.Length == 2 && TimeOnly.TryParseExact(parti[1], ["HH:mm", "HH:mm:ss"], CultureInfo.InvariantCulture, DateTimeStyles.None, out var letta)
            ? letta
            : null;
        var oraCitata = ora is null || (citato is not null && testo.ContieneOra(ora.Value, evento.Citazione));
        return new EventoEstratto(
            titolo,
            giorno.Value,
            oraCitata || testo.ContieneOra(ora!.Value, null) ? ora : null,
            citato is null ? null : Testo(evento.Citazione, 500),
            DataCerta: oraCitata && giorno == scelto && citato?.Date.Any(t => t.Valore == giorno && t.Certa) == true);
    }

    /// <summary>Il modello può dirsi in dubbio su importo o scadenza anche senza proporre un pagamento.</summary>
    private DatiEstratti SenzaPagamento()
    {
        if (Dubbi("importoCentesimi").Any())
        {
            ChiediImporto(null, null);
        }

        if (Dubbi("scadenza").Any())
        {
            ChiediScadenza(null, null);
        }

        return new DatiEstratti();
    }

    private void ChiediImporto(long? proposto, Riscontro? citato)
    {
        // Si propone solo ciò che è scritto nel documento, o detto in un audio.
        var nelTesto = testo.Importi.Select(i => i.Centesimi).Where(Vale).ToHashSet();
        var candidati = Dubbi("importoCentesimi").SelectMany(d => d.Opzioni)
            .Select(o => long.TryParse(o, NumberStyles.None, CultureInfo.InvariantCulture, out var centesimi) ? centesimi : (long?)null)
            .Prepend(proposto).OfType<long>().Where(i => nelTesto.Contains(i) || detto?.Importo(i) == true).Concat(citato?.Importi.Select(i => i.Centesimi).Where(Vale) ?? [])
            .Where(i => i <= MassimoCentesimi).Distinct().Take(MassimoOpzioni - 1).ToList();
        Chiedi(
            "importoCentesimi",
            candidati.Count == 0 ? "Qual è l'importo?" : $"L'importo è {Elenco(candidati.Select(Scritto))}?",
            candidati.Count == 0 ? [] : [.. candidati.Select(i => (Scritto(i), new[] { i.ToString(CultureInfo.InvariantCulture) })), ("Nessun importo", [])]);

        bool Vale(long centesimi) => detto?.Escluso(centesimi) != true;

        static string Scritto(long centesimi) => $"{(centesimi / 100m).ToString("#,##0.00", Italiano)} €";
    }

    private void ChiediScadenza(DateOnly? proposta, Riscontro? citato) =>
        ChiediData("scadenza", "Qual è la scadenza?", "Nessuna scadenza", proposta, citato);

    /// <summary>La domanda è sempre aperta: la data giusta può non essere tra quelle proposte. La prima è quella del modello.</summary>
    private void ChiediData(string campo, string domanda, string nessuna, DateOnly? proposta, Riscontro? citato)
    {
        var nelTesto = testo.Date.Select(d => d.Valore).ToHashSet();

        // In un audio, se si dicono date per esteso e il modello ne dà un'altra, valgono quelle dette.
        List<DateOnly> dette = detto is null || proposta is not { } data || nelTesto.Contains(data) || Detta(data) ? []
            : [.. testo.Date.Where(d => d.Intera).Select(d => d.Valore), .. detto.Giorni.SelectMany(g => testo.Ricorrenze(g.Mese, g.Giorno))];
        proposta = dette.Count > 0 ? null : proposta;
        var proposte = Dubbi(campo).SelectMany(d => d.Opzioni).Select(Data)
            .Prepend(proposta).OfType<DateOnly>().Where(d => nelTesto.Contains(d) || (d == proposta && Plausibile(d)))
            .Concat(citato?.Date.Select(d => d.Valore) ?? []).Concat(dette).Distinct().Take(MassimoOpzioni - 1).ToList();
        Chiedi(
            campo,
            domanda,
            proposte.Count == 0 ? [] : [.. proposte.Select(d => (d.ToString("d MMMM yyyy", Italiano), new[] { d.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture) })), (nessuna, [])]);
    }

    private void Chiedi(string campo, string domanda, IReadOnlyList<(string Etichetta, string[] Valori)> opzioni) =>
        domande.Add(new DomandaVerifica(
            $"{prefisso}-{campo}", campo, domanda, [.. opzioni.Select((o, i) => new OpzioneVerifica($"{i + 1}", o.Etichetta, o.Valori))]));

    private IEnumerable<RispostaDubbio> Dubbi(string campo) => risposta.Dubbi.Where(d => d.Campo == campo);

    private DateOnly? NelTesto(string? scritta) => Data(scritta) is { } data && dateIntere.Contains(data) ? data : null;

    /// <summary>Nulla se non è una data vera, scritta come `YYYY-MM-DD`.</summary>
    private static DateOnly? Data(string? scritta) =>
        DateOnly.TryParseExact(scritta, "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var data) && DateAmmesse.Contiene(data.Year)
            ? data
            : null;

    private static string? Testo(string valore, int massimo) => Riscontri.Riga(valore, massimo) is { Length: > 0 } riga ? riga : null;

    /// <summary>"Giulia", "Giulia o Marco", "Giulia, Marco o Anna".</summary>
    private static string Elenco(IEnumerable<string> voci)
    {
        var tutte = voci.ToList();
        return tutte.Count == 1 ? tutte[0] : $"{string.Join(", ", tutte[..^1])} o {tutte[^1]}";
    }
}
