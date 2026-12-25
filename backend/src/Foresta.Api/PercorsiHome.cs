using System.Text.Json.Serialization;
using Foresta.Application;
using Foresta.Domain;

namespace Foresta.Api;

/// <summary>Il nome di ogni percorso è l'`operationId` del contratto.</summary>
internal static class PercorsiHome
{
    public static void MapHome(this IEndpointRouteBuilder percorsi) =>
        percorsi.MapGet("/briefing", async (HttpContext http, ServizioBriefing servizio, ServizioAgenda agenda, ServizioContenuti contenuti, CancellationToken annulla) =>
        {
            var chi = http.Chiamante();
            var briefing = await servizio.Leggi(chi, annulla);
            IReadOnlyCollection<VoceAgenda> voci = [.. briefing.Decisioni.Select(d => (VoceAgenda?)d.Evento?.Valore ?? d.Pagamento?.Valore).OfType<VoceAgenda>()];
            var diVoci = await agenda.Riferimenti(chi, voci, annulla);
            var diContenuti = await contenuti.Riferimenti(chi, [.. briefing.Decisioni.Select(d => d.Contenuto).OfType<Documento<Contenuto>>()], annulla);
            return new VistaBriefing(
                briefing.Giorno,
                briefing.PreparatoIl,
                null,
                briefing.Decisioni.Select(d => new VistaDecisioneDaPrendere(
                    d.Evento is { } e ? VistaEventoAgenda.Di(e, diVoci) : null,
                    d.Pagamento is { } p ? VistaPagamento.Di(p, diVoci) : null,
                    d.Contenuto is { } c ? VistaSintesi.Di(c, diContenuti) : null)),
                briefing.AltreDecisioni,
                briefing.Agenda,
                briefing.Pagamenti,
                briefing.Novita.Select(n => new VistaNovita(VistaAutore.Di(n.AutoreId, diVoci.Nomi), n.Quanti, n.AreeIds, n.ContenutoId, n.Dal)));
        }).RichiediChiamante().WithName("leggiBriefing");
}

/// <param name="Introduzione">Sempre nulla: finché il committente non decide di pagarla, la frase è un testo dell'app (SPEC 10).</param>
internal sealed record VistaBriefing(
    DateOnly Giorno, DateTimeOffset PreparatoIl, string? Introduzione, IEnumerable<VistaDecisioneDaPrendere> Decisioni, int AltreDecisioni,
    IReadOnlyList<VoceCalendario> Agenda, IReadOnlyList<VoceCalendario> Pagamenti, IEnumerable<VistaNovita> Novita);

/// <summary>`DecisioneDaPrendere` nel contratto: c'è solo il campo che serve.</summary>
internal sealed record VistaDecisioneDaPrendere(
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] VistaEventoAgenda? Evento,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] VistaPagamento? Pagamento,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] VistaSintesi? Contenuto);

internal sealed record VistaNovita(VistaAutore Autore, int Quanti, IReadOnlyList<string> AreeIds, string? ContenutoId, DateOnly Dal);
