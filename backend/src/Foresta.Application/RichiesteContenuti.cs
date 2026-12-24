using System.Globalization;
using System.Text.RegularExpressions;
using Foresta.Domain;

namespace Foresta.Application;

// Corpi delle richieste sui contenuti, con i nomi di contracts/openapi.yaml.

public sealed record NuovoContenuto(
    Origine Origine, string? LottoId = null, DateTimeOffset? DataRiferimento = null, NuovoFile? File = null, NuovaNota? Nota = null);

public sealed partial record NuovoFile(string NomeOriginale, string Mime, long Byte, string Sha256, bool ConsentiDoppione = false)
{
    internal FileContenuto Convalida(Convalida convalida)
    {
        var mime = FormatoFile.Normalizza(Mime);
        convalida.Richiedi("file.mime", mime.Length <= 127 && FormatoMime().IsMatch(mime), "Tipo non valido");
        convalida.Richiedi("file.byte", Byte >= 1, "Almeno 1");
        convalida.Richiedi("file.sha256", FormatoSha256().IsMatch(Sha256), "64 cifre esadecimali minuscole");
        return new FileContenuto { NomeOriginale = convalida.Testo("file.nomeOriginale", NomeOriginale, 255), Mime = mime, Byte = Byte, Sha256 = Sha256 };
    }

    [GeneratedRegex(@"^[a-z0-9][a-z0-9!#$&^_.+-]*/[a-z0-9][a-z0-9!#$&^_.+-]*\z")]
    private static partial Regex FormatoMime();

    [GeneratedRegex(@"^[0-9a-f]{64}\z")]
    private static partial Regex FormatoSha256();
}

public sealed record NuovaNota(string Testo, IReadOnlyList<string>? PersoneIds = null, IReadOnlyList<string>? AreeIds = null)
{
    public const int MassimoCaratteri = 50_000;
}

public sealed record RispostaVerifica(string DomandaId, string OpzioneId);

/// <summary>F-CAT-05. Un campo nullo non è stato inviato e resta com'è.</summary>
public sealed record ModificaContenuto(
    string? Titolo = null,
    TipoDocumento? TipoDocumento = null,
    string? Riassunto = null,
    IReadOnlyList<string>? PersoneIds = null,
    IReadOnlyList<string>? AreeIds = null,
    DateOnly? DataDocumento = null,
    string? Fornitore = null,
    long? ImportoCentesimi = null,
    DateOnly? Scadenza = null,
    DateOnly? PeriodoDa = null,
    DateOnly? PeriodoA = null,
    string? Testo = null,
    IReadOnlyList<string>? CampiDaAzzerare = null,
    RispostaVerifica? RispostaVerifica = null)
{
    private const string Euro = "EUR";

    private static readonly HashSet<string> Azzerabili =
        ["riassunto", "dataDocumento", "fornitore", "importoCentesimi", "scadenza", "periodoDa", "periodoA"];

    /// <summary>Campi toccati, con i nomi del JSON.</summary>
    private IEnumerable<string> Campi => new (string Nome, object? Valore)[]
    {
        ("titolo", Titolo),
        ("tipoDocumento", TipoDocumento),
        ("riassunto", Riassunto),
        ("personeIds", PersoneIds),
        ("areeIds", AreeIds),
        ("dataDocumento", DataDocumento),
        ("fornitore", Fornitore),
        ("importoCentesimi", ImportoCentesimi),
        ("scadenza", Scadenza),
        ("periodoDa", PeriodoDa),
        ("periodoA", PeriodoA),
        ("testo", Testo),
    }.Where(c => c.Valore is not null).Select(c => c.Nome).Concat(CampiDaAzzerare ?? []);

    internal ModificaContenuto Convalida(Convalida convalida)
    {
        convalida.Richiedi("importoCentesimi", ImportoCentesimi is null or >= 0, "Non negativo");
        convalida.Richiedi("testo", Testo is null || (Testo.Length <= NuovaNota.MassimoCaratteri && !string.IsNullOrWhiteSpace(Testo)), $"Da 1 a {NuovaNota.MassimoCaratteri} caratteri");
        convalida.Richiedi("campiDaAzzerare", (CampiDaAzzerare ?? []).All(c => c is not null && Azzerabili.Contains(c)), "Campi sconosciuti");
        convalida.Richiedi("", Campi.Any() || RispostaVerifica is not null, "Nessun campo da modificare");
        convalida.Richiedi("campiDaAzzerare", Campi.Distinct().Count() == Campi.Count(), "Un campo compare due volte");
        return this with
        {
            Titolo = Titolo is null ? null : convalida.Testo("titolo", Titolo, 200),
            Riassunto = Riassunto is null ? null : convalida.Testo("riassunto", Riassunto, 1000, minimo: 0),
            Fornitore = Fornitore is null ? null : convalida.Testo("fornitore", Fornitore, 200, minimo: 0),
        };
    }

    /// <summary>F-CAT-03: la risposta alla domanda aperta diventa una correzione come le altre.</summary>
    internal ModificaContenuto ConRisposta(Contenuto contenuto)
    {
        if (RispostaVerifica is null)
        {
            return this;
        }

        if (contenuto is not { Stato: StatoContenuto.DaVerificare, EliminatoIl: null, DomandaVerifica: { } domanda } || domanda.Id != RispostaVerifica.DomandaId)
        {
            throw RegolaViolata.StatoNonCompatibile();
        }

        var valori = domanda.Opzioni.SingleOrDefault(o => o.Id == RispostaVerifica.OpzioneId)?.Valori
            ?? throw new DatiNonValidi("rispostaVerifica", "Opzione sconosciuta");
        if (Campi.Contains(domanda.Campo))
        {
            throw new DatiNonValidi("rispostaVerifica", "Il campo è anche corretto a mano");
        }

        if (valori.Count == 0 && Azzerabili.Contains(domanda.Campo))
        {
            return this with { CampiDaAzzerare = [.. CampiDaAzzerare ?? [], domanda.Campo] };
        }

        return domanda.Campo switch
        {
            "personeIds" => this with { PersoneIds = valori },
            "areeIds" => this with { AreeIds = valori },
            "dataDocumento" => this with { DataDocumento = Data(valori[0]) },
            "scadenza" => this with { Scadenza = Data(valori[0]) },
            "importoCentesimi" => this with { ImportoCentesimi = long.Parse(valori[0], NumberStyles.None, CultureInfo.InvariantCulture) },
            _ => throw new InvalidOperationException("Domanda su un campo non previsto"),
        };

        static DateOnly Data(string valore) => DateOnly.ParseExact(valore, "yyyy-MM-dd", CultureInfo.InvariantCulture);
    }

    /// <summary>F-CAT-05: anche un campo svuotato è una correzione. Un testo nuovo rimette in coda la nota.</summary>
    internal Contenuto Applica(Contenuto contenuto, DateTimeOffset adesso)
    {
        var vuoti = CampiDaAzzerare ?? [];
        var dati = contenuto.DatiEstratti;
        var importo = Nuovo("importoCentesimi", ImportoCentesimi, dati.ImportoCentesimi);
        var corretto = contenuto.RegistraCorrezione([.. Campi], adesso) with
        {
            Titolo = Titolo ?? contenuto.Titolo,
            TipoDocumento = TipoDocumento ?? contenuto.TipoDocumento,
            Riassunto = NuovoTesto("riassunto", Riassunto, contenuto.Riassunto),
            PersoneIds = PersoneIds ?? contenuto.PersoneIds,
            AreeIds = AreeIds ?? contenuto.AreeIds,
            DataDocumento = Nuovo("dataDocumento", DataDocumento, contenuto.DataDocumento),
            DatiEstratti = dati with
            {
                Fornitore = NuovoTesto("fornitore", Fornitore, dati.Fornitore),
                ImportoCentesimi = importo,
                Valuta = importo is null ? null : dati.Valuta ?? Euro,
                Scadenza = Nuovo("scadenza", Scadenza, dati.Scadenza),
                PeriodoDa = Nuovo("periodoDa", PeriodoDa, dati.PeriodoDa),
                PeriodoA = Nuovo("periodoA", PeriodoA, dati.PeriodoA),
            },
        };
        return Testo is null ? corretto : corretto.ModificaTestoNota(Testo, adesso);

        T? Nuovo<T>(string campo, T? inviato, T? attuale) where T : struct => vuoti.Contains(campo) ? null : inviato ?? attuale;

        string? NuovoTesto(string campo, string? inviato, string? attuale) =>
            vuoti.Contains(campo) || inviato is "" ? null : inviato ?? attuale;
    }
}
