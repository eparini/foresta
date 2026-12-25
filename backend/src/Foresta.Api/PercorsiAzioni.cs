using System.Text.Json;
using System.Text.Json.Serialization;
using Foresta.Application;
using Foresta.Domain;

namespace Foresta.Api;

/// <summary>Il nome di ogni percorso è l'`operationId` del contratto.</summary>
internal static class PercorsiAzioni
{
    public static void MapAzioni(this IEndpointRouteBuilder percorsi)
    {
        var azioni = percorsi.MapGroup("/azioni").RichiediChiamante();

        azioni.MapPost("/{azioneId}/conferma", async (string azioneId, HttpContext http, ServizioAzioni servizio, CancellationToken annulla) =>
            await Vista(servizio, http, await servizio.Conferma(http.Chiamante(), azioneId, annulla), annulla)).WithName("confermaAzione");

        azioni.MapPost("/{azioneId}/annulla", async (string azioneId, HttpContext http, ServizioAzioni servizio, CancellationToken annulla) =>
            await Vista(servizio, http, await servizio.Annulla(http.Chiamante(), azioneId, annulla), annulla)).WithName("annullaAzione");
    }

    private static async Task<VistaAzione> Vista(ServizioAzioni servizio, HttpContext http, AzioneChat azione, CancellationToken annulla) =>
        VistaAzione.Di((await servizio.Mostra(http.Chiamante(), [azione], annulla))[0]);
}

/// <summary>`Azione` nel contratto: c'è solo il campo del suo tipo.</summary>
internal sealed record VistaAzione(string Id, TipoAzione Tipo, StatoAzione Stato, string? RisultatoId)
{
    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public VistaNuovoEvento? Evento { get; init; }

    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public VistaNuovoPagamento? Pagamento { get; init; }

    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public VistaNuovaNota? Nota { get; init; }

    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public VistaAzioneLista? Lista { get; init; }

    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public VistaCorrezione? Correzione { get; init; }

    public static VistaAzione Di(AzioneMostrata mostrata)
    {
        var a = mostrata.Azione;
        return new VistaAzione(a.Id, a.Genere, a.Stato, mostrata.RisultatoId)
        {
            Evento = a.Evento is { } e ? new(e.Titolo, e.Tipo, e.Giorno, e.Ora, e.GiornoFine, e.OraFine, e.Ripetizione, e.PersoneIds, e.AreeIds) : null,
            Pagamento = a.Pagamento is { } p ? new(p.Fornitore, p.Causale, p.ImportoCentesimi, p.Scadenza, p.PeriodoDa, p.PeriodoA, p.AreaId, p.PersoneIds) : null,
            Nota = a.Nota is { } n ? new(n.Testo, n.PersoneIds, n.AreeIds) : null,
            Lista = a.Lista is { } l ? new(mostrata.NomeLista ?? l.Nome, l.Nuova, l.Aggiunte.Select(v => new VistaVoceDaAggiungere(v.Testo, v.Quantita)), l.Spuntate.Select(v => v.Testo)) : null,
            Correzione = a.Correzione is { } c ? VistaCorrezione.Di(c, mostrata) : null,
        };
    }
}

/// <summary>I campi facoltativi del contratto non si scrivono, se mancano.</summary>
internal sealed record VistaNuovoEvento(
    string Titolo, TipoEvento Tipo, DateOnly Giorno,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] TimeOnly? Ora,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] DateOnly? GiornoFine,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] TimeOnly? OraFine,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] Ripetizione? Ripetizione,
    IReadOnlyList<string> PersoneIds, IReadOnlyList<string> AreeIds);

/// <inheritdoc cref="VistaNuovoEvento"/>
internal sealed record VistaNuovoPagamento(
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] string? Fornitore,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] string? Causale,
    long ImportoCentesimi,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] DateOnly? Scadenza,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] DateOnly? PeriodoDa,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] DateOnly? PeriodoA,
    string AreaId, IReadOnlyList<string> PersoneIds);

internal sealed record VistaNuovaNota(string Testo, IReadOnlyList<string> PersoneIds, IReadOnlyList<string> AreeIds);

internal sealed record VistaAzioneLista(string Nome, bool Nuova, IEnumerable<VistaVoceDaAggiungere> Aggiunte, IEnumerable<string> Spuntate);

internal sealed record VistaVoceDaAggiungere(string Testo, string? Quantita);

internal sealed record VistaCampoCorretto(
    string Campo, string? Prima, string? Dopo, [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] string? Valuta);

internal sealed record VistaCorrezione(string ContenutoId, string? Titolo, IEnumerable<VistaCampoCorretto> Campi)
{
    public static VistaCorrezione Di(Correzione c, AzioneMostrata mostrata) => new(
        c.ContenutoId, mostrata.TitoloContenuto, c.Campi.Select(campo => new VistaCampoCorretto(campo, Leggibile(campo, c.Prima, mostrata.Nomi), Leggibile(campo, c.Dopo, mostrata.Nomi),
            campo == "importoCentesimi" ? c.Prima.DatiEstratti.Valuta ?? c.Dopo.DatiEstratti.Valuta : null)));

    private static string? Leggibile(string campo, ValoriContenuto valori, IReadOnlyDictionary<string, string> nomi) => campo switch
    {
        "personeIds" => Nomi(valori.PersoneIds, nomi),
        "areeIds" => Nomi(valori.AreeIds, nomi),
        "tipoDocumento" => valori.TipoDocumento is { } tipo ? JsonNamingPolicy.SnakeCaseLower.ConvertName(tipo.ToString()) : null,
        _ => valori.Valore(campo),
    };

    private static string? Nomi(IReadOnlyList<string> ids, IReadOnlyDictionary<string, string> nomi) =>
        ids.Count == 0 ? null : string.Join(", ", ids.Select(id => nomi.GetValueOrDefault(id)).OfType<string>());
}
