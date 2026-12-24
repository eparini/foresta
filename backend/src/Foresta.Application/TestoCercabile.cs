using System.Collections.Frozen;
using System.Globalization;
using System.Text.RegularExpressions;

namespace Foresta.Application;

/// <param name="Certo">Falso se si può solo proporre in una domanda: lo stesso punto può avere più letture.</param>
public sealed record ImportoTrovato(int Inizio, int Fine, long Centesimi, bool Certo);

/// <param name="Certa">Come per gli importi.</param>
/// <param name="Intera">Scritta con giorno, mese e anno, non dedotta.</param>
public sealed record DataTrovata(int Inizio, int Fine, DateOnly Valore, bool Certa, bool Intera);

/// <summary>Ciò che una citazione indica.</summary>
public sealed record Riscontro(IReadOnlyList<ImportoTrovato> Importi, IReadOnlyList<DataTrovata> Date);

/// <summary>
/// Importi e date di un testo, con la loro posizione (SPEC 8.3). Si leggono una volta sola dal testo
/// completo: una citazione letta da sola potrebbe aver perso una cifra, l'anno, il segno o la valuta.
/// Un valore è incerto, a meno che non sia scritto in una delle poche forme riconosciute qui e che
/// niente di vicino possa farne parte. Meglio una domanda in più che un valore falso.
/// </summary>
public sealed partial class TestoCercabile
{
    private const int MassimoCitazione = 2000;
    private const int MassimoPezzi = 10;

    /// <summary>Un pezzo che si ripete di più non indica nulla.</summary>
    private const int MassimoRipetizioni = 1000;

    /// <summary>Un numero o una data più lunghi non interessano, e così il tempo resta lineare.</summary>
    private const int MassimoNumero = 16;

    /// <summary>Punteggiatura che può stare tra una parola e un valore. Tutto il resto lo rende incerto.</summary>
    private const string PrimaDiImporto = ".,;:!?\"|*)";
    private const string DopoImporto = ".,;:!?\"|*(";
    private const string AccantoAData = ".,;:!?\"|*()[]-";

    private static readonly string[] Mesi =
        ["gennaio", "febbraio", "marzo", "aprile", "maggio", "giugno", "luglio", "agosto", "settembre", "ottobre", "novembre", "dicembre"];

    private static readonly string[] Giorni = ["domenica", "lunedi", "martedi", "mercoledi", "giovedi", "venerdi", "sabato"];

    /// <summary>Parole che possono seguire un numero sulla stessa riga. Le altre potrebbero cambiarne il senso, come "kWh" o "scorso".</summary>
    private static readonly FrozenSet<string> Seguono = Parole("e o a al alle ore da di con per iva il entro scad scade scadenza presso compresa inclusa");

    /// <summary>Parole che introducono un giorno senza anno: "rata 1/12" non è una data.</summary>
    private static readonly FrozenSet<string> Introducono = Parole($"entro il al per scad scade scadenza {string.Join(' ', Giorni)}");

    private readonly string testo;
    private readonly IReadOnlyList<Spazio> spazi;
    private readonly List<ImportoTrovato> importi = [];
    private readonly List<DataTrovata> date = [];

    /// <summary>Posti in <see cref="date"/> con date dedotte, da completare quando si conoscono tutti gli anni del testo.</summary>
    private readonly List<(int Indice, bool Relativa, DateOnly Base, Func<DateOnly, DateOnly?> Risolvi)> dedotte = [];

    /// <summary>Importi puliti ma senza euro accanto: valgono se lo stesso valore è certo altrove.</summary>
    private readonly List<int> senzaEuro = [];

    /// <summary>Tra quali giorni stanno le altre date, i mesi con anno e gli anni del testo.</summary>
    private (DateOnly PrimoInizio, DateOnly UltimoInizio, DateOnly PrimaFine)? periodi;

    /// <summary>Da quale giorno si conta "domani": l'ultimo messaggio incontrato, altrimenti il riferimento.</summary>
    private DateOnly giornoMessaggio;

    public TestoCercabile(string testo, DateOnly riferimento)
    {
        (this.testo, spazi) = TestoNormale.Di(testo);
        Riferimento = giornoMessaggio = riferimento;
        for (var i = 0; i < this.testo.Length;)
        {
            i = char.IsAsciiDigit(this.testo[i]) ? Numero(i) : char.IsLetter(this.testo[i]) ? Parola(i) : i + 1;
        }

        var certi = importi.Where(i => i.Certo).Select(i => i.Centesimi).ToHashSet();
        senzaEuro.ForEach(i => importi[i] = importi[i] with { Certo = certi.Contains(importi[i].Centesimi) });
        date = CompletaDedotte();
    }

    public DateOnly Riferimento { get; }

    public IReadOnlyList<ImportoTrovato> Importi => importi;

    public IReadOnlyList<DataTrovata> Date => date;

    /// <summary>
    /// Nullo se la citazione non si ritrova nel testo. Può essere fatta di più pezzi uniti da "…". Se un
    /// pezzo si trova in più punti con valori diversi, non si sa quale intendesse e nessuno è certo.
    /// </summary>
    public Riscontro? Cerca(string citazione)
    {
        // I puntini di sospensione normalizzati sono tre punti, come quelli che riempiono una riga: conta prima la citazione intera.
        var normale = citazione.Length > MassimoCitazione ? "" : Riscontri.Normalizza(citazione);
        var pezzi = normale.Length > 0 && testo.Contains(normale, StringComparison.Ordinal)
            ? [normale]
            : normale.Split("...").Select(p => p.Trim(' ', '[', ']', '.')).Where(p => p.Length > 0).ToList();
        var riscontro = new Riscontro([], []);
        foreach (var pezzo in pezzi)
        {
            var punti = pezzo.Length < 3 || pezzi.Count > MassimoPezzi ? [] : Punti(pezzo);
            if (punti.Count == 0)
            {
                return null;
            }

            if (punti.Count <= MassimoRipetizioni)
            {
                riscontro = new Riscontro(
                    [.. riscontro.Importi, .. Toccati(punti, pezzo.Length, importi, i => (i.Inizio, i.Fine), i => i.Centesimi, i => i with { Certo = false })],
                    [.. riscontro.Date, .. Toccati(punti, pezzo.Length, date, d => (d.Inizio, d.Fine), d => d.Valore, d => d with { Certa = false })]);
            }
        }

        return pezzi.Count == 0 ? null : riscontro;
    }

    private List<int> Punti(string pezzo)
    {
        var punti = new List<int>();
        for (var i = testo.IndexOf(pezzo, StringComparison.Ordinal); i >= 0 && punti.Count <= MassimoRipetizioni; i = testo.IndexOf(pezzo, i + 1, StringComparison.Ordinal))
        {
            punti.Add(i);
        }

        return punti;
    }

    private static List<T> Toccati<T, V>(
        List<int> punti, int lunghezza, List<T> trovati, Func<T, (int Inizio, int Fine)> dove, Func<T, V> valore, Func<T, T> incerto)
    {
        var primi = Presso(punti[0]);
        var valori = primi.Select(valore).ToHashSet();
        return punti.Skip(1).All(p => valori.SetEquals(Presso(p).Select(valore)))
            ? primi
            : [.. punti.Take(3).SelectMany(Presso).Select(incerto)];

        List<T> Presso(int punto)
        {
            var (basso, alto) = (0, trovati.Count);
            while (basso < alto)
            {
                var medio = (basso + alto) / 2;
                (basso, alto) = dove(trovati[medio]).Fine <= punto ? (medio + 1, alto) : (basso, medio);
            }

            return [.. trovati.Skip(basso).TakeWhile(t => dove(t).Inizio < punto + lunghezza)];
        }
    }

    private int Numero(int inizio)
    {
        var fine = FineNumero(inizio);
        if (fine - inizio > MassimoNumero)
        {
            return fine;
        }

        var scritto = testo[inizio..fine];
        if (DataNumerica(inizio, fine, scritto) || DataConMese(inizio, ref fine, scritto))
        {
            return fine;
        }

        if (scritto.AsSpan().IndexOfAny("/:-") < 0)
        {
            Importo(inizio, fine, scritto);
        }

        if (!scritto.Contains(','))
        {
            foreach (var pezzo in scritto.Split('.', '\'', '/', '-', ':'))
            {
                Anno(pezzo.Length == 4 || (pezzo.Length == 2 && inizio > 0 && testo[inizio - 1] == '\'') ? pezzo : "", 1, 12);
            }
        }

        return fine;
    }

    // Importi.

    private void Importo(int inizio, int fine, string scritto)
    {
        var prima = EuroPrima(inizio);
        var dopo = EuroDopo(fine);
        var suoPrima = prima >= 0 && !ConteseDa(NumeroPrimaDi(prima), n => EuroPrima(n) >= 0);
        var suoDopo = dopo >= 0 && !ConteseDa(NumeroDopo(dopo), n => EuroDopo(FineNumero(n)) >= 0);
        var pulito = ImportoCanonico().IsMatch(scritto)
            && PulitoPrima(suoPrima ? prima : inizio, PrimaDiImporto, completo: suoPrima || scritto.Contains(','), suoPrima)
            && PulitoDopo(suoDopo ? dopo : fine, DopoImporto, completo: suoDopo || scritto.Contains(','), ogniParola: suoDopo);

        var letto = Centesimi(scritto) * Moltiplicatore(fine);
        var conEuro = prima >= 0 || dopo >= 0;
        if (letto is { } valore && (conEuro || scritto.AsSpan().IndexOfAny(",.") >= 0 || Moltiplicatore(fine) > 1))
        {
            if (pulito && !(suoPrima || suoDopo))
            {
                senzaEuro.Add(importi.Count);
            }

            importi.Add(new ImportoTrovato(inizio, fine, valore, pulito && (suoPrima || suoDopo)));
        }

        if (!pulito)
        {
            foreach (var unito in Uniti(inizio, fine).Select(Centesimi).OfType<long>())
            {
                importi.Add(new ImportoTrovato(inizio, fine, unito, false));
            }
        }
    }

    /// <summary>In "25 € 300" il simbolo può essere di tutti e due i numeri. Non lo è di una data, né di un numero che ha già il suo.</summary>
    private bool ConteseDa(int numero, Func<int, bool> haIlSuo) =>
        numero >= 0 && !haIlSuo(numero) && !EData(numero);

    /// <summary>Le letture possibili se il numero è stato spezzato: serve a proporre quello giusto.</summary>
    private IEnumerable<string> Uniti(int inizio, int fine)
    {
        var inizi = new List<int> { inizio };
        for (var i = Vicino(inizio, -1); i >= 0 && inizi.Count < 3; i = Vicino(i, -1))
        {
            inizi.Add(i);
        }

        var seguente = Vicino(fine, 1);
        var fini = seguente < 0 ? new[] { fine } : [fine, FineNumero(seguente)];
        return from i in inizi
               from f in fini
               where (i, f) != (inizio, fine) && f - i <= MassimoNumero && testo.AsSpan(i, f - i).IndexOfAny(",.") >= 0 | EuroPrima(i) >= 0 | EuroDopo(f) >= 0
               select testo[i..f];
    }

    /// <summary>L'inizio di un numero incompleto separato da `i` solo da spazi e segni, oppure -1.</summary>
    private int Vicino(int i, int verso)
    {
        var j = i;
        while (Math.Abs(j - i) < 3 && Carattere(verso < 0 ? j - 1 : j) is var c && c != '\0' && !char.IsLetterOrDigit(c) && c is not ('€' or '%'))
        {
            j += verso;
        }

        if (!char.IsAsciiDigit(Carattere(verso < 0 ? j - 1 : j)))
        {
            return -1;
        }

        var inizio = verso < 0 ? InizioNumero(j) : j;
        return inizio >= 0 && !Completo(Scritto(verso < 0 ? inizio : j)) | verso > 0 ? inizio : -1;
    }

    /// <summary>
    /// Letto con indulgenza, per proporlo: conta come virgola l'ultimo segno seguito da una o due cifre.
    /// </summary>
    private static long? Centesimi(string scritto)
    {
        var numero = scritto.Replace(" ", "");
        var segno = numero.LastIndexOfAny([',', '.']);
        var decimali = numero.Length - segno - 1;
        var cifre = string.Concat(numero.Where(char.IsAsciiDigit)) + (segno > 0 && decimali is 1 or 2 ? new string('0', 2 - decimali) : "00");

        // Undici cifre sono già un miliardo di euro: così i prodotti non possono traboccare.
        return cifre.Length <= 11 && !scritto.Contains('/') && !scritto.Contains(':') ? long.Parse(cifre, CultureInfo.InvariantCulture) : null;
    }

    private long Moltiplicatore(int fine)
    {
        var parola = ParolaDopo(SaltaSpazio(EuroDopo(fine) is >= 0 and var dopo ? dopo : fine));
        return parola switch
        {
            "mila" or "k" => 1_000,
            "mln" => 1_000_000,
            _ => parola.StartsWith("milion", StringComparison.Ordinal) ? 1_000_000 : 1,
        };
    }

    /// <summary>L'inizio del simbolo o della parola subito prima, oppure -1. In mezzo solo spazi o un a capo.</summary>
    private int EuroPrima(int inizio)
    {
        var i = inizio > 0 && spazi[inizio - 1] is Spazio.Spazi or Spazio.Riga ? inizio - 1 : inizio;
        var parola = InizioParola(i);
        return Carattere(i - 1) == '€' ? i - 1 : testo[parola..i] is "euro" or "eur" ? parola : -1;
    }

    private int EuroDopo(int fine)
    {
        var i = fine < testo.Length && spazi[fine] is Spazio.Spazi or Spazio.Riga ? fine + 1 : fine;
        return Carattere(i) == '€' ? i + 1 : ParolaDopo(i) is "euro" or "eur" ? FineParola(i) : -1;
    }

    // Vicini. Si guarda anche oltre spazi, a capo e pagine: un numero può essere stato spezzato ovunque.

    /// <param name="completo">Si riconosce anche subito dopo un altro valore: in "1542,7 9 €" il 9 può essere un resto.</param>
    private bool PulitoPrima(int i, string ammessi, bool completo, bool conSimbolo = false)
    {
        var j = i;
        while (j > 0 && (testo[j - 1] == ' ' || ammessi.Contains(testo[j - 1])))
        {
            j--;
        }

        var mezzo = testo.AsSpan(j, i - j);
        if (mezzo.Length > 0 && mezzo[^1] is '.' or ',' or ';' && !mezzo.EndsWith("..."))
        {
            return false;
        }

        var prima = Carattere(j - 1);
        return prima switch
        {
            '\0' => true,
            '€' => mezzo.EndsWith(" ") && (!char.IsAsciiDigit(Carattere(SaltaIndietro(j - 1) - 1)) || CompletoPrima(SaltaIndietro(j - 1))),

            // "Bolletta luce - € 84,30": con il simbolo dopo è un separatore, altrimenti può essere un segno meno.
            '-' => conSimbolo && mezzo is " " && spazi[j] == Spazio.Spazi && j > 1 && spazi[j - 2] == Spazio.Spazi && j > 2 && char.IsLetter(testo[j - 3]),
            _ when char.IsAsciiDigit(prima) => completo && mezzo.EndsWith(" ") && CompletoPrima(j),
            _ => char.IsLetter(prima) && mezzo.Length > 0 && !CambiaValore(testo[InizioParola(j)..j]),
        };
    }

    /// <param name="completo">Il valore ha già i centesimi, l'euro o l'anno: dopo uno spazio possono esserci altri valori.</param>
    private bool PulitoDopo(int i, string ammessi, bool completo, bool ogniParola)
    {
        var j = i;
        while (j < testo.Length && (testo[j] == ' ' || ammessi.Contains(testo[j])))
        {
            j++;
        }

        var mezzo = testo.AsSpan(i, j - i);
        var dopo = Carattere(j);
        if (dopo == '\0')
        {
            return true;
        }

        if (char.IsAsciiDigit(dopo))
        {
            // Una data, un'ora o un altro importo. In "84,30 5" non si sa che cosa sia il 5.
            return completo && mezzo.EndsWith(" ") && (Completo(Scritto(j)) || Scritto(j).Contains(':') || EData(j));
        }

        // "84 euro e 30"
        var parola = ParolaDopo(j);
        if (parola == "e" && char.IsAsciiDigit(Carattere(SaltaSpazio(j + 1))))
        {
            return false;
        }

        return mezzo.Length > 0 && ((dopo == '€' && (mezzo is " " || (completo && mezzo.EndsWith(" "))))
            || (parola.Length > 0 && !CambiaValore(parola) && (ogniParola || mezzo is not " " || spazi[i] is Spazio.Riga or Spazio.Vuoto || Seguono.Contains(parola))));
    }

    /// <summary>"25 mila euro", "meno 84 euro", "84 virgola 30".</summary>
    private static bool CambiaValore(string parola) => parola is "k" or "meno" or "virgola" || parola.StartsWith("mil", StringComparison.Ordinal) || parola.StartsWith("ml", StringComparison.Ordinal);

    /// <summary>Un importo con i centesimi o una data con l'anno: dopo uno spazio comincia un'altra cosa.</summary>
    private static bool Completo(string scritto) => (scritto.Contains(',') && ImportoCanonico().IsMatch(scritto)) || DataIntera().IsMatch(scritto);

    private bool EData(int numero) =>
        DataIntera().IsMatch(Scritto(numero)) || DataBreve().IsMatch(Scritto(numero)) || MeseDopo(FineNumero(numero)) > 0;

    private bool CompletoPrima(int fine)
    {
        if (InizioNumero(fine) is not (>= 0 and var inizio))
        {
            return false;
        }

        // L'anno di "15 gennaio 2027".
        return Completo(testo[inizio..fine]) || (fine - inizio == 4 && inizio > 0 && Mese(testo[InizioParola(inizio - 1)..(inizio - 1)]) > 0);
    }

    // Date.

    private bool DataNumerica(int inizio, int fine, string scritto)
    {
        var parti = scritto.Split('/', '.', '-');
        if (parti.Length == 2 && scritto.Contains('/') && parti.All(p => p.Length <= 2 && p.All(char.IsAsciiDigit)))
        {
            SenzaAnno(inizio, fine, int.Parse(parti[0], CultureInfo.InvariantCulture), int.Parse(parti[1], CultureInfo.InvariantCulture));
            return true;
        }

        if (!DataIntera().IsMatch(scritto) && !DataBreve().IsMatch(scritto))
        {
            return false;
        }

        var (anno, giorno) = parti[0].Length == 4 ? (parti[0], parti[2]) : (parti[2], parti[0]);
        if (Data(anno, parti[1], giorno) is not { } data)
        {
            return false;
        }

        Aggiungi(inizio, fine, data, anno.Length == 4);
        if (giorno.Length == 1 && Vicino(inizio, -1) is >= 0 and var decina && FineNumero(decina) == decina + 1 && Data(anno, parti[1], testo[decina] + giorno) is { } altra)
        {
            date.Add(new DataTrovata(inizio, fine, altra, false, Intera: true));
        }

        if (anno.Length == 2 && Vicino(fine, 1) is >= 0 and var resto && Data(anno + Scritto(resto), parti[1], giorno) is { } lunga)
        {
            date.Add(new DataTrovata(inizio, fine, lunga, false, Intera: true));
        }

        return true;
    }

    /// <summary>"15 gennaio 2027", "15 gen 27", "1° marzo".</summary>
    private bool DataConMese(int inizio, ref int fine, string scritto)
    {
        var mese = MeseDopo(fine);
        if (scritto.Length > 2 || mese == 0)
        {
            return false;
        }

        var spaziato = fine < testo.Length && (testo[fine] == ' ' || testo[fine] is '°' or 'o');
        var fineMese = FineParola(IndiceMese(fine));
        var i = Carattere(fineMese) == '.' ? fineMese + 1 : fineMese;
        i = SaltaSpazio(i);
        var anno = i > fineMese && char.IsAsciiDigit(Carattere(i)) ? Scritto(i) : "";
        if (Data(anno, mese.ToString(CultureInfo.InvariantCulture), scritto) is { } data)
        {
            fine = i + anno.Length;
            Aggiungi(inizio, fine, data, completa: spaziato && anno.Length == 4);
            return true;
        }

        fine = fineMese;
        SenzaAnno(inizio, fine, int.Parse(scritto, CultureInfo.InvariantCulture), mese);
        return true;
    }

    /// <summary>Con l'anno di due cifre è certa solo nella forma "15/01/27" e se dopo non ce ne sono altre.</summary>
    private void Aggiungi(int inizio, int fine, DateOnly data, bool completa)
    {
        var messaggio = IntestazioneMessaggio(inizio, fine);
        var pulita = PulitoPrima(inizio, AccantoAData, completo: true) && (messaggio || PulitoDopo(fine, AccantoAData, completa, ogniParola: true));

        // "€ 4.8.01" è un importo rovinato.
        var breve = DataBreve().IsMatch(testo[inizio..fine])
            && (EuroPrima(inizio) is var prima && (prima < 0 || NumeroPrimaDi(prima) >= 0)) && (EuroDopo(fine) is var dopo && (dopo < 0 || NumeroDopo(dopo) >= 0));
        date.Add(new DataTrovata(inizio, fine, data, pulita && (completa || breve), Intera: true));
        if (pulita && messaggio)
        {
            giornoMessaggio = data;
        }
        else
        {
            Periodo(data, data);
        }
    }

    private void SenzaAnno(int inizio, int fine, int giorno, int mese)
    {
        DateOnly? Risolvi(DateOnly da) => Ricorrenza(mese, giorno, da);
        if (Risolvi(giornoMessaggio) is not null)
        {
            var prima = SaltaIndietro(inizio);
            var forma = Introducono.Contains(testo[InizioParola(prima)..prima]) && PulitoDopo(fine, AccantoAData, completo: false, ogniParola: false);
            Dedotta(inizio, fine, forma, relativa: false, Risolvi);
        }
    }

    private int Parola(int inizio)
    {
        var fine = FineParola(inizio);
        var parola = fine - inizio > 12 ? "" : testo[inizio..fine];
        if (Mese(parola) is > 0 and var mese)
        {
            // "dicembre 2024", "dicembre '24"
            var i = SaltaSpazio(fine);
            i = Carattere(i) == '\'' ? i + 1 : i;
            if (char.IsAsciiDigit(Carattere(i)) && Scritto(i) is { Length: 2 or 4 } anno)
            {
                Anno(anno, mese, mese);
                return i + anno.Length;
            }
        }

        var giorno = Array.IndexOf(Giorni, parola);
        int? aggiunti = parola switch { "oggi" or "stasera" => 0, "domani" => 1, "dopodomani" => 2, _ => null };
        var dopo = fine + 1 < testo.Length && Carattere(fine) is ',' or '.' ? SaltaSpazio(fine + 1) : SaltaSpazio(fine);
        if ((giorno < 0 && aggiunti is null) || (giorno >= 0 && char.IsAsciiDigit(Carattere(dopo))))
        {
            // In "giovedì 15 gennaio" il giorno è un altro.
            return fine;
        }

        var prima = SaltaIndietro(inizio);
        var forma = (giorno < 0 || Introducono.Contains(testo[InizioParola(prima)..prima])) && PulitoDopo(fine, AccantoAData, completo: true, ogniParola: false);

        // Detto di giovedì, "giovedì" è il prossimo.
        Dedotta(inizio, fine, forma, relativa: true, da => da.AddDays(aggiunti ?? (((giorno - (int)da.DayOfWeek + 6) % 7) + 1)));
        return fine;
    }

    private void Dedotta(int inizio, int fine, bool forma, bool relativa, Func<DateOnly, DateOnly?> risolvi)
    {
        dedotte.Add((date.Count, relativa, giornoMessaggio, risolvi));
        date.Add(new DataTrovata(inizio, fine, risolvi(giornoMessaggio)!.Value, forma, Intera: false));
    }

    /// <summary>
    /// Una data dedotta è certa solo se ogni altra data, mese o anno del testo la porterebbe allo stesso
    /// giorno. Le date crescono con quella da cui si contano: basta provare la prima e l'ultima.
    /// </summary>
    private List<DataTrovata> CompletaDedotte()
    {
        if (periodi is not var (primo, ultimo, fine) || dedotte.Count == 0)
        {
            return date;
        }

        var (completate, copiate) = (new List<DataTrovata>(date.Count), 0);
        foreach (var (indice, relativa, da, risolvi) in dedotte)
        {
            var trovata = date[indice];
            var concorde = relativa ? ultimo <= da && da <= fine : risolvi(primo) == trovata.Valore && risolvi(ultimo) == trovata.Valore;
            completate.AddRange(date.Skip(copiate).Take(indice - copiate));
            completate.Add(trovata with { Certa = trovata.Certa && concorde });
            copiate = indice + 1;
            if (!concorde)
            {
                completate.AddRange(new[] { risolvi(primo), risolvi(ultimo) }.OfType<DateOnly>().Distinct().Where(d => d != trovata.Valore)
                    .Select(d => trovata with { Valore = d, Certa = false }));
            }
        }

        completate.AddRange(date.Skip(copiate));
        return completate;
    }

    private void Anno(string scritto, int dalMese, int alMese)
    {
        if (scritto.Length > 0 && Data(scritto, $"{dalMese}", "1") is { } inizio)
        {
            Periodo(inizio, new DateOnly(inizio.Year, alMese, DateTime.DaysInMonth(inizio.Year, alMese)));
        }
    }

    private void Periodo(DateOnly inizio, DateOnly fine) =>
        periodi = periodi is var (primo, ultimo, prima)
            ? (inizio < primo ? inizio : primo, inizio > ultimo ? inizio : ultimo, fine < prima ? fine : prima)
            : (inizio, inizio, fine);

    /// <summary>"[10/12/2026, 08:15] Ada: …" o "Inviato: giovedì 10 dicembre 2026 08:15": data a inizio riga seguita dall'ora.</summary>
    private bool IntestazioneMessaggio(int inizio, int fine)
    {
        var riga = inizio;
        while (riga > 0 && spazi[riga - 1] is not (Spazio.Riga or Spazio.Vuoto) && inizio - riga < 30)
        {
            riga--;
        }

        return PrimaDellaData().IsMatch(testo[riga..inizio]) && OraDopoLaData().IsMatch(testo[fine..Math.Min(testo.Length, fine + 18)]);
    }

    /// <summary>Il primo giorno così da `da` in poi.</summary>
    private static DateOnly? Ricorrenza(int mese, int giorno, DateOnly da)
    {
        // Otto anni: tra due 29 febbraio possono passarne tanti.
        for (var anno = da.Year; anno <= da.Year + 8; anno++)
        {
            if (Data(anno, mese, giorno) is { } data && data >= da)
            {
                return data;
            }
        }

        return null;
    }

    private static DateOnly? Data(string anno, string mese, string giorno) =>
        anno.Length is 2 or 4 && int.TryParse(anno, NumberStyles.None, CultureInfo.InvariantCulture, out var a) && int.TryParse(giorno, NumberStyles.None, CultureInfo.InvariantCulture, out var g)
            ? Data(anno.Length == 4 ? a : a < 70 ? 2000 + a : 1900 + a, int.Parse(mese, CultureInfo.InvariantCulture), g)
            : null;

    private static DateOnly? Data(int anno, int mese, int giorno) =>
        DateAmmesse.Contiene(anno) && mese is >= 1 and <= 12 && giorno >= 1 && giorno <= DateTime.DaysInMonth(anno, mese)
            ? new DateOnly(anno, mese, giorno)
            : null;

    private static int Mese(string parola) =>
        1 + Array.FindIndex(Mesi, m => m == parola || (parola.Length == 3 && m.StartsWith(parola, StringComparison.Ordinal)) || (parola == "sett" && m == "settembre"));

    private int MeseDopo(int fine) => Mese(ParolaDopo(IndiceMese(fine)));

    private int IndiceMese(int fine)
    {
        var i = Carattere(fine) == '°' || ParolaDopo(fine) == "o" ? fine + 1 : fine;
        return Carattere(i) is ' ' or '-' or '/' or '.' ? i + 1 : i;
    }

    // Movimenti nel testo.

    private char Carattere(int i) => i >= 0 && i < testo.Length ? testo[i] : '\0';

    private int SaltaSpazio(int i) => Carattere(i) == ' ' ? i + 1 : i;

    private int SaltaIndietro(int i) => Carattere(i - 1) == ' ' ? i - 1 : i;

    private string Scritto(int numero) => testo[numero..Math.Min(FineNumero(numero), numero + MassimoNumero + 1)];

    /// <summary>Un numero con tutto ciò che gli è attaccato: "15/01/2027" non contiene "5/01/2027", né "1.284,30" "284,30".</summary>
    private int FineNumero(int i)
    {
        while (char.IsAsciiDigit(Carattere(i)) || (Carattere(i) is '.' or ',' or '\'' or '/' or ':' or '-' && char.IsAsciiDigit(Carattere(i + 1))))
        {
            i++;
        }

        return i;
    }

    /// <summary>-1 se il numero che finisce in `fine` è troppo lungo.</summary>
    private int InizioNumero(int fine)
    {
        var i = fine;
        while (fine - i <= MassimoNumero && (char.IsAsciiDigit(Carattere(i - 1)) || (Carattere(i - 1) is '.' or ',' or '\'' or '/' or ':' or '-' && char.IsAsciiDigit(Carattere(i - 2)))))
        {
            i--;
        }

        return fine - i <= MassimoNumero ? i : -1;
    }

    private int NumeroPrimaDi(int i) => char.IsAsciiDigit(Carattere(SaltaIndietro(i) - 1)) ? InizioNumero(SaltaIndietro(i)) : -1;

    private int NumeroDopo(int i) => char.IsAsciiDigit(Carattere(SaltaSpazio(i))) ? SaltaSpazio(i) : -1;

    private string ParolaDopo(int i) => testo[Math.Min(i, testo.Length)..Math.Min(FineParola(i), testo.Length)];

    /// <summary>Le parole che interessano sono corte: oltre non si guarda, così il tempo resta lineare.</summary>
    private int FineParola(int i)
    {
        while (char.IsLetter(Carattere(i)))
        {
            i++;
        }

        return i;
    }

    private int InizioParola(int fine)
    {
        var i = fine;
        while (fine - i < 20 && char.IsLetter(Carattere(i - 1)))
        {
            i--;
        }

        return i;
    }

    private static FrozenSet<string> Parole(string elenco) => elenco.Split(' ').ToFrozenSet();

    /// <summary>"84", "84,30", "1284,30", "1.284,30": fino a nove cifre.</summary>
    [GeneratedRegex(@"^(?:0|[1-9][0-9]{0,8}|[1-9][0-9]{0,2}(?:\.[0-9]{3}){1,2})(?:,[0-9]{2})?$", RegexOptions.CultureInvariant)]
    private static partial Regex ImportoCanonico();

    [GeneratedRegex(@"^(?:[0-9]{1,2}([/.-])[0-9]{1,2}\1[0-9]{4}|[0-9]{4}([/-])[0-9]{2}\2[0-9]{2})$", RegexOptions.CultureInvariant)]
    private static partial Regex DataIntera();

    [GeneratedRegex(@"^[0-9]{1,2}([/.-])[0-9]{1,2}\1[0-9]{2}$", RegexOptions.CultureInvariant)]
    private static partial Regex DataBreve();

    [GeneratedRegex(@"^[\[(]?(?:(?:inviato|data|date|sent) ?: ?)?(?:[a-z]{6,9},? )?$", RegexOptions.CultureInvariant)]
    private static partial Regex PrimaDellaData();

    [GeneratedRegex(@"^,? ?(?:- ?|alle |ore |alle ore )?[0-9]{1,2}:[0-9]{2}", RegexOptions.CultureInvariant)]
    private static partial Regex OraDopoLaData();
}
