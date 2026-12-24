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
/// Il risultato contiene soltanto identificativi del nucleo, importi e date ritrovati nel testo.
/// </summary>
public sealed class Valutazione
{
    private const string Euro = "EUR";
    private const int MassimoOpzioni = 4;

    /// <summary>Dieci milioni di euro: oltre è un errore di lettura.</summary>
    private const long MassimoCentesimi = 1_000_000_000;

    private static readonly CultureInfo Italiano = CultureInfo.GetCultureInfo("it-IT");

    private readonly RispostaCatalogo risposta;
    private readonly RichiestaCatalogo richiesta;
    private readonly DateOnly riferimento;
    private readonly string testo;
    private readonly DateOnly? dataDocumento;
    private readonly IReadOnlyCollection<DateOnly> basi;
    private readonly List<DomandaVerifica> domande = [];
    private readonly string prefisso;

    private Valutazione(RispostaCatalogo risposta, RichiestaCatalogo richiesta, string testoCompleto, string prefisso)
    {
        this.risposta = risposta;
        this.richiesta = richiesta;
        this.prefisso = prefisso;
        riferimento = DateOnly.FromDateTime(Roma.Locale(richiesta.DataRiferimento).DateTime);
        testo = Riscontri.Normalizza(testoCompleto);

        // Una data nel futuro lontano è un errore di lettura.
        dataDocumento = Data(risposta.DataDocumento, riferimento.AddYears(1));
        basi = [riferimento, .. dataDocumento is { } data ? [data] : Array.Empty<DateOnly>(), .. DateDeiMessaggi()];
    }

    /// <param name="testoCompleto">Tutto il testo del contenuto, anche la parte non inviata al modello.</param>
    /// <param name="prefisso">Rende diverse le domande di elaborazioni diverse: una risposta vecchia non vale per una domanda nuova.</param>
    public static Catalogazione Valuta(RispostaCatalogo risposta, RichiestaCatalogo richiesta, string testoCompleto, string prefisso) =>
        new Valutazione(risposta, richiesta, testoCompleto, prefisso).Esegui();

    private Catalogazione Esegui()
    {
        var persone = Persone();
        var aree = Aree();
        var data = DataDelDocumento();
        var dati = risposta.Pagamento is { } pagamento ? DatiPagamento(pagamento) : SenzaPagamento();
        return new Catalogazione(
            Testo(risposta.Titolo, 200), RispostaCatalogo.Tipi[risposta.TipoDocumento], Testo(risposta.Riassunto, 1000), persone, aree, data, dati, domande);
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

    private DateOnly? DataDelDocumento()
    {
        if (!Dubbi("dataDocumento").Any() && (risposta.DataDocumento is null || dataDocumento is not null))
        {
            return dataDocumento;
        }

        ChiediData("dataDocumento", "La data del documento è", "Qual è la data del documento?", "Nessuna data", dataDocumento);
        return null;
    }

    private DatiEstratti DatiPagamento(RispostaPagamento pagamento)
    {
        var citato = Riscontri.Citato(pagamento.Citazione, testo);
        var citazione = citato ? Riscontri.Normalizza(pagamento.Citazione) : "";

        long? importo = pagamento.ImportoCentesimi;
        if (Dubbi("importoCentesimi").Any()
            || importo is < 0 or > MassimoCentesimi
            || !Riscontri.Importi(citazione).Contains(importo.Value))
        {
            ChiediImporto(importo, citazione);
            importo = null;
        }

        var scadenza = Data(pagamento.Scadenza, riferimento.AddYears(50));
        var scadenzaCerta = !Dubbi("scadenza").Any() && (pagamento.Scadenza is null || (scadenza is { } giorno
            && Riscontri.Date(citazione, basi).Contains(giorno)
            && !(dataDocumento is { } data && giorno < data.AddYears(-1))));
        if (!scadenzaCerta)
        {
            ChiediScadenza(scadenza);
            scadenza = null;
        }

        var da = Data(pagamento.PeriodoDa, riferimento.AddYears(50));
        var a = Data(pagamento.PeriodoA, riferimento.AddYears(50));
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

    /// <summary>Il modello può dirsi in dubbio su importo o scadenza anche senza proporre un pagamento.</summary>
    private DatiEstratti SenzaPagamento()
    {
        if (Dubbi("importoCentesimi").Any())
        {
            ChiediImporto(null, "");
        }

        if (Dubbi("scadenza").Any())
        {
            ChiediScadenza(null);
        }

        return new DatiEstratti();
    }

    private void ChiediImporto(long? proposto, string citazione)
    {
        // Si propone solo ciò che è scritto nel documento.
        var nelTesto = Riscontri.Importi(testo);
        var candidati = Dubbi("importoCentesimi").SelectMany(d => d.Opzioni)
            .Select(o => long.TryParse(o, NumberStyles.None, CultureInfo.InvariantCulture, out var centesimi) ? centesimi : (long?)null)
            .Prepend(proposto).OfType<long>().Concat(Riscontri.Importi(citazione))
            .Where(i => i is >= 0 and <= MassimoCentesimi && nelTesto.Contains(i)).Distinct().Take(MassimoOpzioni - 1).ToList();
        Chiedi(
            "importoCentesimi",
            candidati.Count == 0 ? "Qual è l'importo?" : $"L'importo è {Elenco(candidati.Select(Scritto))}?",
            candidati.Count == 0 ? [] : [.. candidati.Select(i => (Scritto(i), new[] { i.ToString(CultureInfo.InvariantCulture) })), ("Nessun importo", [])]);

        static string Scritto(long centesimi) => $"{(centesimi / 100m).ToString("#,##0.00", Italiano)} €";
    }

    private void ChiediScadenza(DateOnly? proposta) =>
        ChiediData("scadenza", "La scadenza è", "Qual è la scadenza?", "Nessuna scadenza", proposta);

    private void ChiediData(string campo, string inizio, string aperta, string nessuna, DateOnly? proposta)
    {
        var nelTesto = Riscontri.Date(testo, basi);
        var candidate = Dubbi(campo).SelectMany(d => d.Opzioni).Select(o => Data(o, riferimento.AddYears(50)))
            .Prepend(proposta).OfType<DateOnly>().Where(nelTesto.Contains).Distinct().Take(MassimoOpzioni - 1).ToList();
        Chiedi(
            campo,
            candidate.Count == 0 ? aperta : $"{inizio} {Elenco(candidate.Select(d => ConArticolo(d.Day) + Scritta(d)))}?",
            candidate.Count == 0 ? [] : [.. candidate.Select(d => (Scritta(d), new[] { d.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture) })), (nessuna, [])]);

        static string Scritta(DateOnly data) => data.ToString("d MMMM yyyy", Italiano);

        static string ConArticolo(int giorno) => giorno is 8 or 11 ? "l'" : "il ";
    }

    private void Chiedi(string campo, string domanda, IReadOnlyList<(string Etichetta, string[] Valori)> opzioni) =>
        domande.Add(new DomandaVerifica(
            $"{prefisso}-{campo}", campo, domanda, [.. opzioni.Select((o, i) => new OpzioneVerifica($"{i + 1}", o.Etichetta, o.Valori))]));

    private IEnumerable<RispostaDubbio> Dubbi(string campo) => risposta.Dubbi.Where(d => d.Campo == campo);

    /// <summary>In un messaggio copiato, "domani" si conta dalla data del messaggio (SPEC 8.3).</summary>
    private IEnumerable<DateOnly> DateDeiMessaggi() =>
        richiesta.Categoria == Categoria.Nota ? Riscontri.Date(testo, []).Order().Take(20) : [];

    /// <summary>Nulla se non è una data vera, scritta come `YYYY-MM-DD`.</summary>
    private static DateOnly? Data(string? scritta, DateOnly massima) =>
        DateOnly.TryParseExact(scritta, "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var data) && data.Year >= 1900 && data <= massima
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
