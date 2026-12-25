using System.Globalization;
using System.Text.Json;
using System.Text.RegularExpressions;
using Foresta.Domain;

namespace Foresta.Application;

/// <summary>
/// Gli strumenti della chat sulle liste e quelli che scrivono (F-CHA-04, SPEC 8.5). Il modello propone i dati, il
/// codice li convalida e decide se si scrivono subito o se una persona deve confermarli (SPEC 8.6). Nessuno strumento
/// elimina, invita, esporta o chiama indirizzi.
/// </summary>
public sealed partial class StrumentiAzioni(ServizioAzioni azioni, ServizioListe liste, IDeposito deposito, TimeProvider orologio)
{
    public const string Liste = "leggi_liste";
    public const string Evento = "crea_evento";
    public const string Pagamento = "crea_pagamento";
    public const string Nota = "crea_nota";
    public const string Lista = "modifica_lista";
    public const string Correggi = "correggi_contenuto";

    /// <summary>Come `AzioneLista` nel contratto.</summary>
    private const int MassimoVoci = 50;

    private static readonly Dictionary<string, TipoEvento> Tipi = new() { ["evento"] = TipoEvento.Evento, ["scadenza"] = TipoEvento.Scadenza, ["promemoria"] = TipoEvento.Promemoria };

    private static readonly Dictionary<string, Frequenza> Frequenze = new() { ["settimana"] = Frequenza.Settimana, ["mese"] = Frequenza.Mese, ["anno"] = Frequenza.Anno };

    private static readonly string[] Correggibili =
        ["titolo", "tipoDocumento", "personeIds", "areeIds", "dataDocumento", "fornitore", "importoCentesimi", "scadenza", "periodoDa", "periodoA"];

    private sealed record ArgomentiListe(string? ListaId);

    private sealed record ArgomentiEvento(
        string Titolo, string Tipo, string Giorno, string? Ora, string? GiornoFine, string? OraFine, string? Ripeti, string? RipetiFinoAl,
        IReadOnlyList<string> PersoneIds, IReadOnlyList<string> AreeIds);

    private sealed record ArgomentiPagamento(
        string? Fornitore, string? Causale, string Importo, string? Scadenza, string? PeriodoDa, string? PeriodoA, string AreaId, IReadOnlyList<string> PersoneIds);

    private sealed record ArgomentiNota(string Testo, IReadOnlyList<string> PersoneIds, IReadOnlyList<string> AreeIds);

    private sealed record ArgomentiVoce(string Testo, string? Quantita);

    private sealed record ArgomentiLista(string? ListaId, string? NuovaLista, IReadOnlyList<ArgomentiVoce> Aggiungi, IReadOnlyList<string> Spunta);

    private sealed record ArgomentiCorreggi(
        string Id, string? Titolo, string? Tipo, IReadOnlyList<string>? PersoneIds, IReadOnlyList<string>? AreeIds, string? DataDocumento, string? Fornitore,
        string? Importo, string? Scadenza, string? PeriodoDa, string? PeriodoA, IReadOnlyList<string> Svuota);

    /// <summary>Si dice al modello, che può correggersi.</summary>
    private sealed class NonValido(string messaggio) : Exception(messaggio);

    public static bool Esiste(string nome) => nome == Liste || Scrive(nome);

    public static bool Scrive(string nome) => nome is Evento or Pagamento or Nota or Lista or Correggi;

    /// <summary>Senza identificativo solo i nomi: per aggiungere una voce non serve leggere le altre.</summary>
    /// <exception cref="JsonException" />
    public async Task<EsitoStrumento> LeggiListe(Chiamante chi, ChiamataStrumento chiamata, CancellationToken annulla)
    {
        var tutte = await liste.Tutte(chi.FamigliaId, annulla);
        if (StrumentiChat.Argomenti<ArgomentiListe>(chiamata).ListaId is not { } id)
        {
            return Esito(
                new { avvertenza = StrumentiChat.Avvertenza, liste = tutte.Select(l => new { l.Id, l.Nome, daPrendere = l.Presenti().Count(v => !v.Spuntata) }) },
                tutte.Any(l => l.DaContenuto));
        }

        if (tutte.FirstOrDefault(l => l.Id == id) is not { } lista)
        {
            return StrumentiChat.Errore($"listaId sconosciuto: usa quelli restituiti da {Liste} con listaId null");
        }

        var voci = lista.Presenti();
        return Esito(
            new
            {
                avvertenza = StrumentiChat.Avvertenza,
                lista.Id,
                lista.Nome,
                daPrendere = voci.Where(v => !v.Spuntata).Select(v => new { v.Id, v.Testo, v.Quantita }),
                spuntate = voci.Where(v => v.Spuntata).Select(v => new { v.Id, v.Testo, v.Quantita }),
            },
            lista.DaContenuto || voci.Any(v => v.DaContenuto));

        static EsitoStrumento Esito(object dati, bool daContenuto) => new(JsonSerializer.Serialize(dati, RispostaScritta.Formato), []) { TestoDiContenuti = daContenuto };
    }

    /// <param name="risposta">Quella in preparazione, da cui nasce l'azione.</param>
    /// <param name="visti">Contenuti già usciti dagli strumenti in questa conversazione.</param>
    /// <param name="numero">Quante azioni ha già la risposta.</param>
    /// <param name="daContenuto">Il testo di un contenuto è, o è stato, nel contesto: serve la conferma (F-CHA-06).</param>
    /// <returns>Nullo se la risposta non è più attesa.</returns>
    public async Task<EsitoStrumento?> Esegui(
        Chiamante chi, MessaggioChat risposta, AnagrafeChat anagrafe, IReadOnlyCollection<string> visti, int numero, bool daContenuto, ChiamataStrumento chiamata,
        CancellationToken annulla)
    {
        if (numero >= AzioneChat.Massimo)
        {
            return StrumentiChat.Errore($"Al massimo {AzioneChat.Massimo} azioni per risposta: di' che cosa resta da fare");
        }

        var adesso = orologio.GetUtcNow();
        var vuota = new AzioneChat
        {
            Id = Identificativo.DaChiave($"{risposta.Id}:azione:{numero}"),
            MembroId = risposta.MembroId,
            FamigliaId = risposta.FamigliaId,
            ConversazioneId = risposta.ConversazioneId,
            MessaggioId = risposta.Id,
            Numero = numero,
            DaContenuto = daContenuto,
            CreataIl = adesso,
            AggiornataIl = adesso,
        };

        AzioneChat? azione;
        try
        {
            azione = chiamata.Nome switch
            {
                Evento => vuota with { Evento = CreaEvento(vuota, anagrafe, StrumentiChat.Argomenti<ArgomentiEvento>(chiamata), adesso) },
                Pagamento => vuota with { Pagamento = CreaPagamento(vuota, anagrafe, StrumentiChat.Argomenti<ArgomentiPagamento>(chiamata), adesso) },
                Nota => vuota with { Nota = CreaNota(vuota, anagrafe, StrumentiChat.Argomenti<ArgomentiNota>(chiamata)) },
                Lista => await CambiaLista(vuota, StrumentiChat.Argomenti<ArgomentiLista>(chiamata), annulla) is { } cambio ? vuota with { Lista = cambio } : null,
                _ => await CorreggiContenuto(vuota, anagrafe, visti, StrumentiChat.Argomenti<ArgomentiCorreggi>(chiamata), adesso, annulla) is { } correzione
                    ? vuota with { Correzione = correzione } : null,
            };
        }
        catch (JsonException)
        {
            return StrumentiChat.Errore("Argomenti non validi");
        }
        catch (NonValido e)
        {
            return StrumentiChat.Errore(e.Message);
        }
        catch (DatiNonValidi e)
        {
            return StrumentiChat.Errore(string.Join("; ", e.Errori.Select(c => $"{c.Key}: {string.Join(", ", c.Value)}")));
        }

        if (azione is null)
        {
            return new EsitoStrumento(JsonSerializer.Serialize(new { azione = "nessuna", nota = "È già così: non c'è nulla da cambiare" }, RispostaScritta.Formato), []);
        }

        try
        {
            if (!await azioni.Registra(azione, annulla))
            {
                return null;
            }
        }
        catch (ConflittoScrittura)
        {
            return StrumentiChat.Errore(TroppeScritture);
        }

        if (!daContenuto)
        {
            try
            {
                azione = await azioni.Conferma(chi, azione.Id, CancellationToken.None);
            }
            catch (RegolaViolata e)
            {
                await azioni.Dimentica(azione);
                return StrumentiChat.Errore(e.Codice == "limite_raggiunto" ? "Limite raggiunto: troppe liste, o troppe voci in questa lista" : "Intanto è cambiato: rileggi e riprova");
            }
            catch (ConflittoScrittura)
            {
                // Non si sa se è arrivata fino in fondo: la scheda resta, e confermarla o rinunciare la sistema.
                return StrumentiChat.Errore($"{TroppeScritture}. Non riprovare: la persona può confermarla sulla scheda che mostra l'app") with { Azione = azione };
            }
        }

        return new EsitoStrumento(
            JsonSerializer.Serialize(
                azione.Stato == StatoAzione.Eseguita
                    ? new { azione = "eseguita", nota = "La scheda con i dati e il pulsante Annulla la mostra l'app" }
                    : new { azione = "da_confermare", nota = "Non è stato scritto nulla: la persona decide sulla scheda che mostra l'app. Non dire che è fatto" },
                RispostaScritta.Formato),
            [])
        {
            Azione = azione,
        };
    }

    private static Evento CreaEvento(AzioneChat azione, AnagrafeChat anagrafe, ArgomentiEvento a, DateTimeOffset adesso)
    {
        Persone(anagrafe, a.PersoneIds);
        Aree(anagrafe, a.AreeIds);
        var ripeti = a.Ripeti is null ? null : new Ripetizione(Scelta(Frequenze, "ripeti", a.Ripeti), Giorno("ripetiFinoAl", a.RipetiFinoAl));
        if (ripeti is null && a.RipetiFinoAl is not null)
        {
            throw new NonValido("ripetiFinoAl: serve anche ripeti");
        }

        return new NuovoEvento(
            Pulito(a.Titolo)!, Giorno("giorno", a.Giorno) ?? throw new NonValido("giorno: obbligatorio"), Scelta(Tipi, "tipo", a.Tipo), Ora("ora", a.Ora),
            Giorno("giornoFine", a.GiornoFine), Ora("oraFine", a.OraFine), ripeti, a.PersoneIds, a.AreeIds).Convalida(azione.FamigliaId, adesso) with
        {
            Id = Risultato(azione),
            CreatoDa = azione.MembroId,
        };
    }

    private static Pagamento CreaPagamento(AzioneChat azione, AnagrafeChat anagrafe, ArgomentiPagamento a, DateTimeOffset adesso)
    {
        Persone(anagrafe, a.PersoneIds);
        Aree(anagrafe, [a.AreaId]);
        return new NuovoPagamento(
            Centesimi(a.Importo), a.AreaId, Pulito(a.Fornitore), Pulito(a.Causale), Giorno("scadenza", a.Scadenza), Giorno("periodoDa", a.PeriodoDa), Giorno("periodoA", a.PeriodoA),
            a.PersoneIds).Convalida(azione.FamigliaId, adesso) with
        {
            Id = Risultato(azione),
            CreatoDa = azione.MembroId,
        };
    }

    private static NotaDaCreare CreaNota(AzioneChat azione, AnagrafeChat anagrafe, ArgomentiNota a)
    {
        Persone(anagrafe, a.PersoneIds);
        Aree(anagrafe, a.AreeIds);
        var testo = Riscontri.Pulisci(a.Testo).Trim();
        return Riscontri.CaratteriUtili(testo) > 0 && testo.Length <= NuovaNota.MassimoCaratteri
            ? new NotaDaCreare(Risultato(azione), testo, a.PersoneIds, a.AreeIds)
            : throw new NonValido($"testo: da 1 a {NuovaNota.MassimoCaratteri} caratteri");
    }

    /// <returns>Nullo se non c'è nulla da cambiare.</returns>
    private async Task<CambioLista?> CambiaLista(AzioneChat azione, ArgomentiLista a, CancellationToken annulla)
    {
        if (a.ListaId is null == a.NuovaLista is null)
        {
            throw new NonValido("listaId per una lista che c'è, oppure nuovaLista con il nome: uno solo dei due");
        }

        if (a.Aggiungi.Count > MassimoVoci || a.Spunta.Count > MassimoVoci || a.Aggiungi.Any(v => v is null) || a.Spunta.Distinct().Count() != a.Spunta.Count)
        {
            throw new NonValido($"aggiungi e spunta: al massimo {MassimoVoci} voci, senza ripetizioni");
        }

        var tutte = await liste.Tutte(azione.FamigliaId, annulla);
        Lista? lista = null;
        var convalida = new Convalida();
        string nome;
        if (a.NuovaLista is not null)
        {
            nome = ModificheVoci.Riga(convalida, "nuovaLista", a.NuovaLista!, 60);
            convalida.Concludi();
            if (tutte.FirstOrDefault(l => Riscontri.Normalizza(l.Nome) == Riscontri.Normalizza(nome)) is { } uguale)
            {
                throw new NonValido($"C'è già una lista con questo nome: usa listaId {uguale.Id}");
            }

            if (a.Spunta.Count > 0)
            {
                throw new NonValido("spunta: una lista nuova non ha voci");
            }
        }
        else
        {
            lista = tutte.FirstOrDefault(l => l.Id == a.ListaId) ?? throw new NonValido($"listaId sconosciuto: usa quelli restituiti da {Liste}");
            nome = lista.Nome;
        }

        var presenti = lista?.Presenti() ?? [];
        var daPrendere = presenti.Where(v => !v.Spuntata).Select(v => Riscontri.Normalizza(v.Testo)).ToHashSet();
        var aggiunte = a.Aggiungi
            .Select((v, i) => new VoceDaCambiare(
                Identificativo.DaChiave($"{azione.Id}:voce:{i}"),
                ModificheVoci.Riga(convalida, $"aggiungi[{i}].testo", v.Testo, 200),
                v.Quantita is null || ModificheVoci.Riga(convalida, $"aggiungi[{i}].quantita", v.Quantita, 40, minimo: 0) is not { Length: > 0 } quantita ? null : quantita)).ToList();
        convalida.Concludi();

        // Una voce uguale ancora da prendere basta, a meno che non si dica quanta ne serve.
        aggiunte = [.. aggiunte.Where(v => v.Quantita is not null || daPrendere.Add(Riscontri.Normalizza(v.Testo)))];
        var spuntate = a.Spunta.Select(id => presenti.FirstOrDefault(v => v.Id == id) ?? throw new NonValido($"spunta: id sconosciuto, usa quelli restituiti da {Liste} con listaId"))
            .Where(v => !v.Spuntata).Select(v => new VoceDaCambiare(v.Id, v.Testo, v.Quantita)).ToList();
        return lista is not null && aggiunte.Count + spuntate.Count == 0
            ? null
            : new CambioLista(lista?.Id ?? Risultato(azione), nome, lista is null, aggiunte, spuntate);
    }

    /// <returns>Nullo se il contenuto ha già quei dati.</returns>
    private async Task<Correzione?> CorreggiContenuto(
        AzioneChat azione, AnagrafeChat anagrafe, IReadOnlyCollection<string> visti, ArgomentiCorreggi a, DateTimeOffset adesso, CancellationToken annulla)
    {
        // Come per `leggi_contenuto`: un identificativo scritto in un documento, o inventato, non apre nulla.
        if (!visti.Contains(a.Id) || await deposito.Leggi<Contenuto>(azione.FamigliaId, a.Id, annulla) is not { Valore: { Consultabile: true } contenuto })
        {
            throw new NonValido($"id sconosciuto: usa quelli restituiti da {StrumentiChat.Cerca}");
        }

        // Può lasciare quelle che ha già, anche di chi è stato rimosso o di un'area archiviata.
        Persone(anagrafe, a.PersoneIds?.Except(contenuto.PersoneIds).ToList() ?? []);
        Aree(anagrafe, a.AreeIds?.Except(contenuto.AreeIds).ToList() ?? []);
        TipoDocumento? tipo = a.Tipo is null ? null : RispostaCatalogo.Tipi.TryGetValue(a.Tipo, out var noto) ? noto : throw new NonValido("tipo sconosciuto");
        var convalida = new Convalida();
        var modifica = new ModificaContenuto(
            Pulito(a.Titolo), tipo, null, a.PersoneIds?.Distinct().ToList(), a.AreeIds?.Distinct().ToList(), Giorno("dataDocumento", a.DataDocumento), Pulito(a.Fornitore),
            a.Importo is null ? null : Centesimi(a.Importo), Giorno("scadenza", a.Scadenza), Giorno("periodoDa", a.PeriodoDa), Giorno("periodoA", a.PeriodoA),
            CampiDaAzzerare: a.Svuota.Count == 0 ? null : a.Svuota).Convalida(convalida);
        convalida.Concludi();
        var (prima, dopo) = (contenuto.Valori(), modifica.Applica(contenuto, adesso).Valori());
        List<string> campi = [.. Correggibili.Where(c => prima.Valore(c) != dopo.Valore(c))];
        return campi.Count == 0 ? null : Correzione.Di(contenuto, campi, dopo);
    }

    private const string TroppeScritture = "Non riuscita: troppe scritture insieme";

    /// <summary>L'identificativo di ciò che nasce, scelto prima di scriverlo.</summary>
    private static string Risultato(AzioneChat azione) => Identificativo.DaChiave($"{azione.Id}:risultato");

    private static string? Pulito(string? testo) => testo is null ? null : Riscontri.Pulisci(testo).Trim();

    private static void Persone(AnagrafeChat anagrafe, IReadOnlyList<string> ids) => Noti("persone", ids, anagrafe.Attivi.Select(m => m.Id));

    private static void Aree(AnagrafeChat anagrafe, IReadOnlyList<string> ids) => Noti("aree", ids, anagrafe.Aree.Where(a => !a.Archiviata).Select(a => a.Id));

    private static void Noti(string quali, IReadOnlyList<string> ids, IEnumerable<string> noti)
    {
        if (ids.Except(noti).Any() || ids.Distinct().Count() != ids.Count)
        {
            throw new NonValido($"{quali}: usa gli id del primo messaggio, una volta sola");
        }
    }

    private static T Scelta<T>(Dictionary<string, T> scelte, string campo, string valore) =>
        scelte.TryGetValue(valore, out var scelta) ? scelta : throw new NonValido($"{campo}: {string.Join(", ", scelte.Keys)}");

    private static DateOnly? Giorno(string campo, string? scritto) =>
        StrumentiChat.Data(scritto, out var data) ? data : throw new NonValido($"{campo}: data AAAA-MM-GG");

    private static TimeOnly? Ora(string campo, string? scritta) =>
        scritta is null ? null : TimeOnly.TryParseExact(scritta, "HH:mm", CultureInfo.InvariantCulture, DateTimeStyles.None, out var ora) ? ora : throw new NonValido($"{campo}: HH:MM");

    /// <summary>In euro, come lo scrive una persona: i centesimi li conta il codice.</summary>
    private static long Centesimi(string importo)
    {
        if (Importo().Match(importo.Replace("€", "", StringComparison.Ordinal).Trim()) is not { Success: true } letto)
        {
            throw new NonValido("importo: in euro, per esempio 84,30");
        }

        return (long.Parse(letto.Groups[1].Value.Replace(".", "", StringComparison.Ordinal), CultureInfo.InvariantCulture) * 100)
            + (letto.Groups[2].Success ? long.Parse(letto.Groups[2].Value, CultureInfo.InvariantCulture) : 0);
    }

    /// <summary>Un punto separa solo le migliaia: "84.30" non si indovina.</summary>
    [GeneratedRegex(@"^(\d{1,9}|\d{1,3}(?:\.\d{3}){1,2})(?:,(\d{2}))?\z", RegexOptions.CultureInvariant)]
    private static partial Regex Importo();
}
