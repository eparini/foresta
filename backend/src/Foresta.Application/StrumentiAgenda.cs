using System.Globalization;
using System.Text.Json;
using System.Text.RegularExpressions;
using Foresta.Domain;

namespace Foresta.Application;

/// <summary>Un evento o un pagamento che uno strumento ha restituito al modello.</summary>
/// <param name="DaContenuto">Titolo, fornitore o causale vengono da un documento (SPEC 8.6).</param>
public sealed record VoceLetta(VoceCitata Voce, bool DaContenuto, DatiLetti Dati);

/// <summary>
/// Gli strumenti della chat su eventi e pagamenti (F-CHA-01, SPEC 8.5). Il codice sceglie quali voci contano, il
/// database le somma: il modello riceve totali e confronti già fatti.
/// </summary>
public sealed partial class StrumentiAgenda(IRicercaAgenda ricerca)
{
    public const string Eventi = "cerca_eventi";
    public const string Pagamenti = "cerca_pagamenti";
    public const string Somma = "somma_pagamenti";

    /// <summary>[A] Quante voci si elencano al modello.</summary>
    private const int MassimoVoci = 40;
    private const int MassimoGiorni = 5;

    /// <summary>[A] Oltre non si somma nulla: un totale parziale sarebbe sbagliato.</summary>
    private const int MassimoPagamenti = 1000;
    private const int CaratteriTesto = 100;
    private const string Tutti = "tutti";

    private static readonly DateOnly Inizio = new(DateAmmesse.PrimoAnno, 1, 1);
    private static readonly DateOnly Fine = new(DateAmmesse.UltimoAnno, 12, 31);

    private static readonly Dictionary<string, StatoPagamento> Stati = new()
    {
        ["pagato"] = StatoPagamento.Pagato,
        ["da_pagare"] = StatoPagamento.DaPagare,
        ["proposto"] = StatoPagamento.Proposto,
    };

    private sealed record ArgomentiEventi(string? Testo, string? PersonaId, string? AreaId, string? Dal, string? Al);

    private sealed record ArgomentiPagamenti(string? Testo, string? Stato, string? PersonaId, string? AreaId, string? Dal, string? Al);

    private sealed record ArgomentiSomma(string? Testo, string Stato, string? PersonaId, string? AreaId, string? Dal, string? Al, string? Confronta);

    /// <param name="Parole">Vuoto se non si cerca per parole.</param>
    private sealed record Filtri(IReadOnlyList<string> Parole, string? PersonaId, string? AreaId, DateOnly? Dal, DateOnly? Al)
    {
        public FiltroPagamenti Per(StatoPagamento stato) => new() { Stato = stato, Dal = Dal, Al = Al, MembroId = PersonaId, AreaId = AreaId };

        public bool Comprende(DateOnly giorno) => (Dal is null || giorno >= Dal) && (Al is null || giorno <= Al);
    }

    /// <summary>Si dice al modello, che può correggersi.</summary>
    private sealed class NonValido(string messaggio) : Exception(messaggio);

    /// <exception cref="JsonException" />
    public async Task<EsitoStrumento> Esegui(Chiamante chi, AnagrafeChat anagrafe, DateOnly oggi, ChiamataStrumento chiamata, CancellationToken annulla)
    {
        try
        {
            return chiamata.Nome switch
            {
                Eventi => await CercaEventi(chi.FamigliaId, anagrafe, oggi, StrumentiChat.Argomenti<ArgomentiEventi>(chiamata), annulla),
                Pagamenti => await CercaPagamenti(chi.FamigliaId, anagrafe, oggi, StrumentiChat.Argomenti<ArgomentiPagamenti>(chiamata), annulla),
                _ => await SommaPagamenti(chi.FamigliaId, anagrafe, oggi, StrumentiChat.Argomenti<ArgomentiSomma>(chiamata), annulla),
            };
        }
        catch (NonValido e)
        {
            return StrumentiChat.Errore(e.Message);
        }
    }

    /// <summary>Eventi e scadenze, comprese le proposte. Senza un periodo, il prossimo anno.</summary>
    private async Task<EsitoStrumento> CercaEventi(string famigliaId, AnagrafeChat anagrafe, DateOnly oggi, ArgomentiEventi a, CancellationToken annulla)
    {
        var f = Leggi(anagrafe, a.Testo, a.PersonaId, a.AreaId, a.Dal, a.Al);
        var dal = f.Dal ?? (f.Al < oggi ? f.Al.Value.AddYears(-1) : oggi);
        var al = f.Al ?? dal.AddYears(1);
        if (al.DayNumber - dal.DayNumber > FiltroCalendario.MassimoGiorni)
        {
            throw new NonValido($"dal e al: al massimo {FiltroCalendario.MassimoGiorni} giorni");
        }

        var eventi = ricerca.EventiTra(famigliaId, dal, al, null, f.AreaId, annulla);
        var scadenze = ricerca.ScadenzeTra(famigliaId, dal, al, null, f.AreaId, annulla);
        var proposti = ricerca.DaDecidere<Evento>(famigliaId, annulla);
        var daConfermare = ricerca.DaDecidere<Pagamento>(famigliaId, annulla);
        await Task.WhenAll(eventi, scadenze, proposti, daConfermare);

        // Una voce per evento: una lezione settimanale non deve riempire l'elenco.
        var trovate = (await eventi).Concat((await proposti).Select(e => e.Valore).Where(e => f.AreaId is null || e.AreeIds.Contains(f.AreaId)))
            .Select(e => (Voce: (VoceAgenda)e, Giorni: e.Occorrenze(dal, al).Take(MassimoGiorni + 1).ToList()))
            .Concat((await scadenze).Concat((await daConfermare).Select(p => p.Valore).Where(p => p.Scadenza >= dal && p.Scadenza <= al && (f.AreaId is null || p.AreaId == f.AreaId)))
                .Select(p => (Voce: (VoceAgenda)p, Giorni: new List<DateOnly> { p.Scadenza!.Value })))
            .Where(v => v.Giorni.Count > 0 && (f.PersonaId is null || v.Voce.PersoneIds.Count == 0 || v.Voce.PersoneIds.Contains(f.PersonaId)))
            .Select(v => (v.Voce, v.Giorni, Parole: Corrispondenze(v.Voce, f.Parole)))
            .Where(v => f.Parole.Count == 0 || v.Parole > 0)
            .OrderByDescending(v => v.Parole).ThenBy(v => v.Giorni[0]).ThenBy(v => (v.Voce as Evento)?.Ora).ThenBy(v => v.Voce.Id, StringComparer.Ordinal).ToList();
        var mostrate = trovate.Take(MassimoVoci).ToList();
        return Esito(
            new
            {
                avvertenza = StrumentiChat.Avvertenza,
                dal = StrumentiChat.Scritta(dal),
                al = StrumentiChat.Scritta(al),
                voci = mostrate.Select(v => v.Voce is Evento e ? Scheda(e, v.Giorni, anagrafe) : Scheda((Pagamento)v.Voce, anagrafe, oggi)),
                altreNonElencate = trovate.Count - mostrate.Count,
            },
            mostrate.Select(v => v.Voce is Evento e ? Letta(e, v.Giorni) : Letta((Pagamento)v.Voce)));
    }

    private async Task<EsitoStrumento> CercaPagamenti(string famigliaId, AnagrafeChat anagrafe, DateOnly oggi, ArgomentiPagamenti a, CancellationToken annulla)
    {
        var f = Leggi(anagrafe, a.Testo, a.PersonaId, a.AreaId, a.Dal, a.Al);
        if (a.Stato is not null && !Stati.ContainsKey(a.Stato))
        {
            throw new NonValido("stato sconosciuto");
        }

        var trovati = new List<Pagamento>();
        foreach (var stato in new[] { StatoPagamento.DaPagare, StatoPagamento.Pagato, StatoPagamento.Proposto }.Where(s => a.Stato is null || Stati[a.Stato] == s))
        {
            trovati.AddRange(stato == StatoPagamento.Proposto ? await Proposte(famigliaId, f, oggi, annulla) : await Elenco(famigliaId, f.Per(stato), annulla));
        }

        var scelti = trovati.Select(p => (Pagamento: p, Parole: Corrispondenze(p, f.Parole))).Where(p => f.Parole.Count == 0 || p.Parole > 0)
            .OrderByDescending(p => p.Parole).Select(p => p.Pagamento).ToList();
        var mostrati = scelti.Take(MassimoVoci).ToList();
        return Esito(
            new
            {
                avvertenza = StrumentiChat.Avvertenza,
                pagamenti = mostrati.Select(p => Scheda(p, anagrafe, oggi)),
                altriNonElencati = scelti.Count - mostrati.Count,
            },
            mostrati.Select(Letta));
    }

    private async Task<EsitoStrumento> SommaPagamenti(string famigliaId, AnagrafeChat anagrafe, DateOnly oggi, ArgomentiSomma a, CancellationToken annulla)
    {
        var f = Leggi(anagrafe, a.Testo, a.PersonaId, a.AreaId, a.Dal, a.Al);
        if (a.Stato is not ("pagato" or "da_pagare" or Tutti))
        {
            throw new NonValido("stato: pagato, da_pagare o tutti");
        }

        if (a.Confronta is not (null or "anno_prima" or "mese_prima") || (a.Confronta is not null && (f.Dal is null || f.Al is null)))
        {
            throw new NonValido("confronta: anno_prima o mese_prima, con dal e al");
        }

        var scelti = await Scegli(famigliaId, a.Stato, f, annulla);

        // Quelle che, confermate, finirebbero in questo totale.
        var proposte = (await (a.Stato == Tutti ? ProposteDiTutti(famigliaId, f, oggi, annulla) : Proposte(famigliaId, f, oggi, annulla)))
            .Where(p => Tutte(p, f.Parole) && (a.Stato == Tutti || p.PropostoPagato == (a.Stato == "pagato"))).ToList();
        var senzaScadenza = a.Stato == "pagato" || (f.Dal is null && f.Al is null) ? 0
            : (await Elenco(famigliaId, (f with { Dal = null, Al = null }).Per(StatoPagamento.DaPagare), annulla)).Count(p => p.Scadenza is null && Tutte(p, f.Parole));
        var (totale, inSospeso) = (await Totale(famigliaId, scelti, annulla), await Totale(famigliaId, proposte, annulla));

        List<Pagamento> diPrima = [];
        Totale? prima = null;
        Periodo? periodo = null;
        if (a.Confronta is not null)
        {
            periodo = Periodo.Precedente(new Periodo(f.Dal!.Value, f.Al!.Value), a.Confronta == "anno_prima", a.Stato == "pagato" ? oggi : null);
            diPrima = await Scegli(famigliaId, a.Stato, f with { Dal = periodo.Dal, Al = periodo.Al }, annulla);
            prima = await Totale(famigliaId, diPrima, annulla);
        }

        var differenza = prima is { Numero: > 0 } ? totale.Centesimi - prima.Centesimi : (long?)null;
        var elencati = scelti.Concat(diPrima).Concat(proposte).DistinctBy(p => p.Id).Take(MassimoVoci).ToList();
        var dati = new DatiLetti(
            "", $"{NoteSomme.Quanti(totale.Numero)}\n{(prima is null ? "" : NoteSomme.Quanti(prima.Numero))}",
            [totale.Centesimi, .. prima is null ? [] : new[] { prima.Centesimi }, .. differenza is null or 0 ? [] : new[] { Math.Abs(differenza.Value) }], []);
        return Esito(
            new
            {
                avvertenza = StrumentiChat.Avvertenza,
                a.Stato,
                dal = StrumentiChat.Scritta(f.Dal),
                al = StrumentiChat.Scritta(f.Al),
                totale = StrumentiChat.Euro(totale.Centesimi),
                totale.Numero,
                nonSommatiInAltreValute = totale.AltreValute,
                periodoPrecedente = prima is null ? null
                    : new { dal = StrumentiChat.Scritta(periodo!.Dal), al = StrumentiChat.Scritta(periodo.Al), totale = StrumentiChat.Euro(prima.Centesimi), prima.Numero, nonSommatiInAltreValute = prima.AltreValute },
                differenza = differenza is { } d ? StrumentiChat.Euro(Math.Abs(d)) : null,
                andamento = differenza switch { null => null, > 0 => "aumentato", < 0 => "diminuito", 0 => "uguale" },
                proposteNonComprese = proposte.Count == 0 ? null : new { inSospeso.Numero, totale = StrumentiChat.Euro(inSospeso.Centesimi), inAltreValute = inSospeso.AltreValute, nota = "Da confermare e fuori dal totale: lo aggiunge il codice alla risposta, non scriverlo" },
                daPagareSenzaScadenzaNonCompresi = senzaScadenza,
                pagamenti = elencati.Select(p => Scheda(p, anagrafe, oggi)),
                altriNonElencati = scelti.Concat(diPrima).Concat(proposte).DistinctBy(p => p.Id).Count() - elencati.Count,
            },

            // Tutti, anche quelli non elencati: se poi uno viene eliminato, il totale ne derivava.
            scelti.Concat(diPrima).Concat(proposte).DistinctBy(p => p.Id).Select(Letta),
            new SommaLetta(
                dati, totale, Descritto(a.Stato, f, anagrafe), DalAl(f.Dal, f.Al),
                prima, periodo is null ? null : DalAl(periodo.Dal, periodo.Al), inSospeso));
    }

    /// <summary>Per la persona: le parole sono quelle confrontate davvero.</summary>
    private static string Descritto(string stato, Filtri f, AnagrafeChat anagrafe)
    {
        var periodo = DalAl(f.Dal, f.Al);
        var quali = stato == "pagato" ? "pagati" : $"{(stato == Tutti ? "pagati e da pagare" : "da pagare")}{(periodo.Length > 0 ? ", con scadenza" : "")}";
        return string.Join(", ", new[]
        {
            $"{quali}{periodo}",
            f.Parole.Count == 0 ? null : $"con «{string.Join(' ', f.Parole)}»",
            f.AreaId is null ? null : $"area {anagrafe.Aree.Single(a => a.Id == f.AreaId).Nome}",
            f.PersonaId is null ? null : $"per {anagrafe.Membri.Single(m => m.Id == f.PersonaId).Nome}",
        }.OfType<string>());
    }

    private static string DalAl(DateOnly? dal, DateOnly? al) => (dal, al) switch
    {
        (null, null) => "",
        ({ } inizio, null) => $" dal {Giorno(inizio)} in poi",
        (null, { } fine) => $" fino al {Giorno(fine)}",
        ({ } inizio, { } fine) => $" dal {Giorno(inizio)} al {Giorno(fine)}",
    };

    /// <summary>
    /// Pagati per giorno di pagamento, da pagare per scadenza. Insieme, per confrontare bollette pagate e no, conta la
    /// scadenza; chi è pagato e non l'ha sta nel giorno in cui si è pagato.
    /// </summary>
    private async Task<List<Pagamento>> Scegli(string famigliaId, string stato, Filtri f, CancellationToken annulla)
    {
        List<Pagamento> trovati;
        if (stato != Tutti)
        {
            trovati = await Elenco(famigliaId, f.Per(Stati[stato]), annulla);
        }
        else if (f.Dal is null && f.Al is null)
        {
            trovati = [.. await Elenco(famigliaId, f.Per(StatoPagamento.Pagato), annulla), .. await Elenco(famigliaId, f.Per(StatoPagamento.DaPagare), annulla)];
        }
        else
        {
            trovati =
            [
                .. await ricerca.ScadenzeTra(famigliaId, f.Dal ?? Inizio, f.Al ?? Fine, f.PersonaId, f.AreaId, annulla),
                .. (await Elenco(famigliaId, f.Per(StatoPagamento.Pagato), annulla)).Where(p => p.Scadenza is null),
            ];
        }

        return Entro([.. trovati.Where(p => Tutte(p, f.Parole))]);
    }

    /// <summary>
    /// Per scadenza. Se dicono di essere già pagate conta la data del documento, o oggi se non c'è: è quella che
    /// prenderebbero confermandole, come nel riepilogo (F-PAG-07).
    /// </summary>
    private async Task<List<Pagamento>> Proposte(string famigliaId, Filtri f, DateOnly oggi, CancellationToken annulla)
    {
        var filtro = f.Per(StatoPagamento.Proposto);
        if (f.Dal is null && f.Al is null)
        {
            return await Elenco(famigliaId, filtro, annulla);
        }

        var pagate = await Elenco(famigliaId, filtro with { Dal = f.Dal ?? Inizio, Al = f.Al ?? Fine, GiaPagateAncheSenzaData = f.Comprende(oggi) }, annulla);
        return [.. (await Elenco(famigliaId, filtro, annulla)).Where(p => !p.PropostoPagato), .. pagate];
    }

    /// <summary>Come <see cref="Scegli"/> con `tutti`: la scadenza e, se manca, il giorno che prenderebbero confermandole.</summary>
    private async Task<List<Pagamento>> ProposteDiTutti(string famigliaId, Filtri f, DateOnly oggi, CancellationToken annulla) =>
        [.. (await Elenco(famigliaId, (f with { Dal = null, Al = null }).Per(StatoPagamento.Proposto), annulla)).Where(p =>
            (f.Dal is null && f.Al is null)
            || (p.Scadenza ?? (p.PropostoPagato ? p.DataDocumento ?? oggi : null)) is { } giorno && f.Comprende(giorno))];

    private async Task<List<Pagamento>> Elenco(string famigliaId, FiltroPagamenti filtro, CancellationToken annulla) =>
        Entro([.. (await ricerca.Pagamenti(famigliaId, filtro, null, MassimoPagamenti + 1, annulla)).Select(p => p.Valore)]);

    private static List<Pagamento> Entro(List<Pagamento> trovati) =>
        trovati.Count <= MassimoPagamenti ? trovati : throw new NonValido($"Più di {MassimoPagamenti} pagamenti: indica un periodo più breve o un'area");

    private async Task<Totale> Totale(string famigliaId, List<Pagamento> pagamenti, CancellationToken annulla) =>
        pagamenti.Count == 0 ? new Totale(0, 0, 0) : await ricerca.Somma(famigliaId, [.. pagamenti.Select(p => p.Id)], annulla);

    private static Filtri Leggi(AnagrafeChat anagrafe, string? testo, string? personaId, string? areaId, string? dal, string? al)
    {
        var pulito = Riscontri.Pulisci(testo ?? "").Trim();
        var parole = TerminiRicerca.Di(pulito).Select(Riscontri.Normalizza).ToList();
        if (testo is not null && (parole.Count == 0 || pulito.Length > CaratteriTesto))
        {
            throw new NonValido($"testo: parole da cercare, al massimo {CaratteriTesto} caratteri, oppure null");
        }

        if (StrumentiChat.RiferimentoSconosciuto(anagrafe, personaId, areaId) is { } sconosciuto)
        {
            throw new NonValido(sconosciuto);
        }

        return StrumentiChat.Data(dal, out var inizio) && StrumentiChat.Data(al, out var fine) && !(inizio > fine)
            ? new Filtri(parole, personaId, areaId, inizio, fine)
            : throw new NonValido("dal e al: date AAAA-MM-GG, in ordine");
    }

    /// <summary>
    /// Quante delle parole cercate ci sono nel titolo, o in fornitore e causale. Basta che comincino allo stesso modo: qui si
    /// elenca, e una voce in più si vede.
    /// </summary>
    private static int Corrispondenze(VoceAgenda voce, IReadOnlyList<string> cercate)
    {
        if (cercate.Count == 0)
        {
            return 0;
        }

        var parole = Parole(voce);
        return cercate.Select(TerminiRicerca.Radice).Count(r => parole.Any(p => p.StartsWith(r, StringComparison.Ordinal)));
    }

    private static List<string> Parole(VoceAgenda voce) =>
        [.. Parola().Matches(Riscontri.Normalizza(voce switch { Evento e => e.Titolo, Pagamento p => $"{p.Fornitore} {p.Causale}", _ => "" })).Select(p => p.Value)];

    /// <summary>
    /// Per una somma, dove una voce in più non si vede: tutte le parole, o "bollo auto" comprenderebbe anche
    /// l'assicurazione dell'auto, e intere, o "gas" comprenderebbe il gasolio.
    /// </summary>
    private static bool Tutte(Pagamento pagamento, IReadOnlyList<string> cercate)
    {
        var parole = Parole(pagamento);
        return cercate.All(c => parole.Any(p => TerminiRicerca.StessaParola(c, p)));
    }

    private static EsitoStrumento Esito(object risultato, IEnumerable<VoceLetta> voci, SommaLetta? somma = null) =>
        new(JsonSerializer.Serialize(risultato, RispostaScritta.Formato), []) { Voci = [.. voci], Somma = somma };

    private static object Scheda(Evento e, List<DateOnly> giorni, AnagrafeChat anagrafe) => new
    {
        e.Id,
        tipo = e.Tipo.ToString().ToLowerInvariant(),
        e.Titolo,
        giorni = giorni.Take(MassimoGiorni).Select(g => StrumentiChat.Scritta(g)),
        altriGiorni = giorni.Count > MassimoGiorni,
        ora = Ora(e.Ora),
        durataInGiorni = e.Durata + 1,
        oraFine = Ora(e.OraFine),
        siRipete = e.Ripetizione is not null,
        persone = Persone(e, anagrafe),
        aree = anagrafe.Aree.Where(a => e.AreeIds.Contains(a.Id)).Select(a => a.Nome),
        propostaDaConfermare = e.DaDecidere,
        dataIncerta = !e.DataCerta,
    };

    private static object Scheda(Pagamento p, AnagrafeChat anagrafe, DateOnly oggi) => new
    {
        p.Id,
        tipo = "pagamento",
        p.Fornitore,
        p.Causale,
        importo = Importo(p),
        stato = Stati.Single(s => s.Value == p.Stato).Key,
        scadenza = StrumentiChat.Scritta(p.Scadenza),
        inRitardo = p.InRitardo(oggi),
        pagatoIl = StrumentiChat.Scritta(p.PagatoIl),
        pagatoDa = anagrafe.Membri.FirstOrDefault(m => m.Id == p.PagatoDa)?.Nome,
        persone = Persone(p, anagrafe),
        area = anagrafe.Aree.FirstOrDefault(a => a.Id == p.AreaId)?.Nome,
        propostaDaConfermare = p.DaDecidere,
        dataIncerta = !p.DataCerta,
    };

    private static IEnumerable<string> Persone(VoceAgenda voce, AnagrafeChat anagrafe) => anagrafe.Membri.Where(m => voce.PersoneIds.Contains(m.Id)).Select(m => m.Nome);

    private static VoceLetta Letta(Evento e, List<DateOnly> giorni)
    {
        var mostrati = giorni.Take(MassimoGiorni).ToList();
        var righe = mostrati.SelectMany(g => e.Ora is null ? [Esteso(g)] : new[] { $"{Esteso(g)} ore {Ora(e.Ora)}", $"{Esteso(g)} alle {Ora(e.Ora)}", $"{Esteso(g)}, {Ora(e.Ora)}" });
        return new VoceLetta(new VoceCitata(TipoVoce.Evento, e.Id), DaContenuto(e), new DatiLetti(e.Titolo, string.Join('\n', righe), [], mostrati));
    }

    private static VoceLetta Letta(Pagamento p)
    {
        DateOnly[] date = [.. new[] { p.Scadenza, p.PagatoIl }.OfType<DateOnly>()];
        return new VoceLetta(
            new VoceCitata(TipoVoce.Pagamento, p.Id), DaContenuto(p),
            new DatiLetti(SenzaImporti(p.Causale), string.Join('\n', [SenzaImporti(p.Fornitore), Importo(p), .. date.Select(Esteso)]), p.Valuta == Pagamento.Euro ? [p.ImportoCentesimi] : [], date, ImportiNelTesto: false));
    }

    /// <summary>L'importo di un pagamento è quello del database, non uno scritto in fornitore o causale, nemmeno in un'altra valuta.</summary>
    private static string SenzaImporti(string? nome) => nome is null || ConImporto().IsMatch(Riscontri.Normalizza(nome)) ? "" : nome;

    /// <summary>Anche se poi quel contenuto è stato cancellato.</summary>
    private static bool DaContenuto(VoceAgenda voce) => voce.NataComeProposta || voce.ContenutoId is not null || voce.DaContenuto;

    private static string Importo(Pagamento p) => p.Valuta == Pagamento.Euro ? StrumentiChat.Euro(p.ImportoCentesimi) : $"{StrumentiChat.Numero(p.ImportoCentesimi)} {p.Valuta}";

    private static string? Ora(TimeOnly? ora) => ora?.ToString("HH:mm", CultureInfo.InvariantCulture);

    private static string Esteso(DateOnly giorno) => $"{MotoreChat.Giorni[(int)giorno.DayOfWeek]} {Giorno(giorno)}";

    private static string Giorno(DateOnly giorno) => $"{giorno.Day} {TestoCercabile.Mesi[giorno.Month - 1]} {giorno.Year:0000}";

    private const string Valute =
        "(?:aud|bgn|brl|cad|chf|cny|czk|dkk|eur|gbp|huf|inr|jpy|nok|nzd|pln|ron|rub|sek|sfr|try|usd|"
        + "coron[ae]|dollar[oi]|euro|fiorin[oi]|franch[oi]|lir[ae]|rubl[oi]|sterlin[ae]|yen|yuan|zloty)";

    /// <summary>Due decimali, o un numero accanto a una valuta: [A] quelle che è più facile incontrare.</summary>
    [GeneratedRegex(@"\d[.,]\d{2}(?!\d)|\d[\s.,-]{0,3}(?:\p{Sc}|" + Valute + @"\b)|(?:\p{Sc}|\b" + Valute + @")[\s.]{0,2}\d", RegexOptions.CultureInvariant)]
    private static partial Regex ConImporto();

    [GeneratedRegex(@"[\p{L}\p{Nd}]+", RegexOptions.CultureInvariant)]
    private static partial Regex Parola();
}
