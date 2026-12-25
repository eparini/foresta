using System.Text.Json.Serialization;
using Foresta.Application;
using Foresta.Domain;

namespace Foresta.Api;

// Risposte della chat, con gli schemi di contracts/openapi.yaml.

/// <summary>Il testo arriva intero al servizio, che lo controlla.</summary>
internal sealed record NuovoMessaggio(string Testo);

internal sealed record VistaConversazione(string Id, string? Titolo, DateTimeOffset CreataIl, DateTimeOffset AggiornataIl)
{
    public static VistaConversazione Di(Conversazione c) => new(c.Id, c.Titolo, c.CreataIl, c.AggiornataIl);
}

internal sealed record VistaPaginaConversazioni(IEnumerable<VistaConversazione> Elementi, string? Cursore);

internal sealed record VistaMessaggi(VistaConversazione Conversazione, IEnumerable<VistaMessaggio> Messaggi, string? Cursore);

internal sealed record VistaMessaggio(
    string Id, AutoreMessaggio Autore, StatoMessaggio Stato, string Testo, string? Evidenza, IEnumerable<VistaFonte> Fonti,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] IEnumerable<VistaVoceCitata>? Voci,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] IEnumerable<VistaAzione>? Azioni,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] string? CodiceErrore, DateTimeOffset CreatoIl)
{
    public static VistaMessaggio Di(MessaggioChat m, Citati citati) => new(
        m.Id, m.Autore, m.Stato, m.Testo, m.Evidenza, m.Fonti.Select(f => VistaFonte.Di(f, citati.Contenuti.GetValueOrDefault(f.ContenutoId))),
        m.Autore == AutoreMessaggio.Persona ? null : m.Voci.Select(v => VistaVoceCitata.Di(v, citati)),
        m.Autore == AutoreMessaggio.Persona ? null : (citati.Azioni.GetValueOrDefault(m.Id) ?? []).Select(VistaAzione.Di), m.CodiceErrore, m.CreatoIl);
}

internal sealed record VistaFonte(
    string ContenutoId, string? Titolo, [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] Categoria? Categoria,
    string? Estensione, int? Pagina, int? Secondo, bool Disponibile)
{
    public static VistaFonte Di(FonteMessaggio citata, Contenuto? contenuto) => Di(citata.ContenutoId, contenuto, citata.Pagina, citata.Secondo);

    /// <param name="contenuto">Nullo se non si può aprire.</param>
    public static VistaFonte Di(string contenutoId, Contenuto? contenuto, int? pagina = null, int? secondo = null) =>
        new(contenutoId, contenuto?.Titolo, contenuto?.Categoria, contenuto?.File?.Estensione, pagina, secondo, contenuto is not null);
}

/// <param name="Giorno">Della prossima ricorrenza dell'evento, della scadenza o, se manca, del pagamento.</param>
internal sealed record VistaVoceCitata(
    TipoVoce Tipo, string Id, string? Titolo, DateOnly? Giorno, long? ImportoCentesimi, string? Valuta, bool DaConfermare, bool Disponibile)
{
    public static VistaVoceCitata Di(VoceCitata citata, Citati citati) => citati.Voci.GetValueOrDefault(citata) switch
    {
        Evento e => new(citata.Tipo, citata.Id, e.Nome, e.Prossima(citati.Oggi), null, null, e.DaDecidere, true),
        Pagamento p => new(citata.Tipo, citata.Id, p.Nome, p.Scadenza ?? p.PagatoIl, p.ImportoCentesimi, p.Valuta, p.DaDecidere, true),
        _ => new(citata.Tipo, citata.Id, null, null, null, null, false, false),
    };
}

/// <summary>`EventoChat` nel contratto: ci sono solo i campi del suo tipo.</summary>
internal sealed record VistaEvento([property: JsonIgnore] string Nome)
{
    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public string? DomandaId { get; init; }

    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public string? RispostaId { get; init; }

    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public string? Strumento { get; init; }

    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public string? Testo { get; init; }

    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public VistaFonte? Fonte { get; init; }

    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public VistaAzione? Azione { get; init; }

    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public VistaMessaggio? Messaggio { get; init; }

    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public string? Codice { get; init; }

    public static VistaEvento Di(EventoChat evento) => evento switch
    {
        EventoChat.Inizio(var domandaId, var rispostaId) => new("inizio") { DomandaId = domandaId, RispostaId = rispostaId },
        EventoChat.Strumento(var nome) => new("strumento") { Strumento = nome },
        EventoChat.Testo(var pezzo) => new("testo") { Testo = pezzo },
        EventoChat.Fonte(var citata, var contenuto) => new("fonte") { Fonte = VistaFonte.Di(citata, contenuto) },
        EventoChat.Azione(var mostrata) => new("azione") { Azione = VistaAzione.Di(mostrata) },
        EventoChat.Fine(var messaggio, var citati) => new("fine") { Messaggio = VistaMessaggio.Di(messaggio, citati) },
        EventoChat.Errore(var codice) => new("errore") { Codice = codice },
        _ => throw new ArgumentOutOfRangeException(nameof(evento)),
    };
}
