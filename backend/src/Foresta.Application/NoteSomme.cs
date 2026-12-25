using System.Text.RegularExpressions;
using Foresta.Domain;

namespace Foresta.Application;

/// <summary>Che cosa ha sommato `somma_pagamenti`, per dirlo alla persona.</summary>
/// <param name="Filtro">Tutto ciò che ha scelto i pagamenti, periodo compreso.</param>
/// <param name="Periodo">Vuoto se non c'è.</param>
/// <param name="Prima">Il periodo con cui si confronta, se c'è.</param>
/// <param name="Proposte">Quelle che, confermate, cambierebbero il totale.</param>
public sealed record SommaLetta(DatiLetti Dati, Totale Totale, string Filtro, string Periodo, Totale? Prima, string? PeriodoPrima, Totale Proposte);

/// <summary>
/// Ciò che il codice aggiunge a una risposta con un totale (F-CHA-01): quanti pagamenti conta e con quale filtro, le
/// proposte non comprese e, se il modello non riporta nessun totale o scrive un importo che nessuno gli ha dato, il
/// totale del database. Percentuali e importi in lettere non si riconoscono.
/// </summary>
public static partial class NoteSomme
{
    /// <param name="noti">Centesimi restituiti dagli strumenti o scritti nelle fonti citate.</param>
    /// <returns>Vuoto se non si è sommato nulla.</returns>
    public static string Per(string testo, string? evidenza, IReadOnlyList<SommaLetta> somme, IReadOnlySet<long> noti, DateOnly oggi)
    {
        if (somme.Count == 0)
        {
            return "";
        }

        var scritti = new TestoCercabile(testo, oggi).Importi;
        IReadOnlyList<ImportoTrovato> mostrati = evidenza is null ? scritti : [.. scritti, .. new TestoCercabile(evidenza, oggi).Importi];
        static bool Riporta(SommaLetta s, IReadOnlyList<ImportoTrovato> importi) => importi.Any(i => s.Dati.Importi.Contains(i.Centesimi));

        // Un importo scritto può essere vero e non rispondere, come quello di un solo pagamento.
        var daDire = Estraneo(testo, scritti, noti) || !somme.Any(s => Riporta(s, scritti.Count > 0 ? scritti : mostrati));

        // Con delle proposte in sospeso tacere inganna: meglio una nota di troppo.
        var usate = somme.Where(s => daDire || Riporta(s, mostrati) || s.Proposte.Numero + s.Proposte.AltreValute > 0)
            .DistinctBy(s => (s.Filtro, s.PeriodoPrima)).ToList();
        return string.Join("\n\n", usate.Select(s => $"{(daDire ? Totale(s) : Contati(s))}{Proposte(s.Proposte, usate.Count > 1 ? s.Periodo : "")}"));
    }

    private static string Contati(SommaLetta s) =>
        $"{(s.Totale.Numero switch { 0 => "Nel totale non c'è nessun pagamento", 1 => "Nel totale c'è 1 pagamento", var n => $"Nel totale ci sono {n} pagamenti" })} (filtro: {s.Filtro})."
        + (s.Prima is { } prima ? $" Il confronto è con {Quanti(prima.Numero)}{s.PeriodoPrima}." : "");

    private static string Totale(SommaLetta s) =>
        $"Totale calcolato dall'archivio: {StrumentiChat.Euro(s.Totale.Centesimi)}, da {Quanti(s.Totale.Numero)} (filtro: {s.Filtro})."
        + (s.Prima is { } prima ? $" Il confronto è con {StrumentiChat.Euro(prima.Centesimi)}, da {Quanti(prima.Numero)}{s.PeriodoPrima}." : "");

    private static string Proposte(Totale proposte, string periodo)
    {
        var euro = StrumentiChat.Euro(proposte.Centesimi);
        return (proposte.Numero, proposte.AltreValute) switch
        {
            (0, 0) => "",
            (0, 1) => $" C'è una proposta da confermare{periodo}, in un'altra valuta, che non è compresa.",
            (0, var altre) => $" Ci sono {altre} proposte da confermare{periodo}, in altre valute, che non sono comprese.",
            (1, var altre) => $" C'è una proposta da confermare{periodo}, per {euro}, che non è compresa.{Anche(altre)}",
            (var numero, var altre) => $" Ci sono {numero} proposte da confermare{periodo}, per {euro}, che non sono comprese.{Anche(altre)}",
        };

        static string Anche(int altre) => altre switch { 0 => "", 1 => " Ce n'è anche una in un'altra valuta.", _ => $" Ce ne sono anche {altre} in altre valute." };
    }

    internal static string Quanti(int numero) => numero == 1 ? "1 pagamento" : $"{numero} pagamenti";

    /// <summary>Un numero può avere più letture: ne basta una nota.</summary>
    private static bool Estraneo(string testo, IReadOnlyList<ImportoTrovato> scritti, IReadOnlySet<long> noti)
    {
        var normale = Riscontri.Normalizza(testo);
        return scritti.GroupBy(i => (i.Inizio, i.Fine)).Any(g =>
            (EuroDopo().IsMatch(normale[g.Key.Fine..]) || EuroPrima().IsMatch(normale[..g.Key.Inizio])) && !g.Any(i => noti.Contains(i.Centesimi)));
    }

    [GeneratedRegex(@"^\s?(?:(?:mila|milion[ei](?: di)?)\s?)?(?:€|euro\b|eur\b)", RegexOptions.CultureInvariant)]
    private static partial Regex EuroDopo();

    [GeneratedRegex(@"(?:€|\beuro|\beur)\s?\z", RegexOptions.CultureInvariant)]
    private static partial Regex EuroPrima();
}
