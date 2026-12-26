using System.Globalization;
using System.Text.RegularExpressions;

namespace Foresta.Application;

/// <param name="Certo">Falso se si può solo proporre in una domanda: lo stesso punto può avere più letture.</param>
public sealed record ImportoTrovato(int Inizio, int Fine, long Centesimi, bool Certo);

/// <param name="Certa">Come per gli importi. Una data senza anno o relativa non lo è mai.</param>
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

    internal static readonly string[] Mesi =
        ["gennaio", "febbraio", "marzo", "aprile", "maggio", "giugno", "luglio", "agosto", "settembre", "ottobre", "novembre", "dicembre"];

    private static readonly string[] Giorni = ["domenica", "lunedi", "martedi", "mercoledi", "giovedi", "venerdi", "sabato"];

    private static readonly string[] Numeri =
        ["un", "due", "tre", "quattro", "cinque", "sei", "sette", "otto", "nove", "dieci", "undici", "dodici"];

    /// <summary>Un giorno appena passato si propone insieme al prossimo.</summary>
    private const int GiorniAppenaPassati = 90;

    private readonly string testo;
    private readonly IReadOnlyList<Spazio> spazi;
    private readonly List<ImportoTrovato> importi = [];
    private readonly List<DataTrovata> date = [];

    /// <summary>Dove sono le date senza anno (`Ricorre`: tornano ogni anno) o relative, e il primo giorno così da una certa data in poi.</summary>
    private readonly List<(int Inizio, int Fine, bool Ricorre, Func<DateOnly, DateOnly?> Risolvi)> dedotte = [];

    /// <summary>Importi puliti ma senza euro accanto: valgono se lo stesso valore è certo altrove.</summary>
    private readonly List<int> senzaEuro = [];

    /// <summary>Le date del testo, contando anche mesi con anno e anni: servono solo a fare proposte.</summary>
    private readonly SortedSet<DateOnly> basi = [];

    /// <summary>
    /// Le parole con cui un modello ha descritto un'immagine (SPEC 8.2): si analizzano a parte, così non
    /// possono completare né confermare ciò che si è letto davvero.
    /// </summary>
    private readonly TestoCercabile? descritto;

    /// <param name="descrizione">Importi e date che contiene si propongono, ma non sono mai certi (SPEC 8.3).</param>
    public TestoCercabile(string testo, DateOnly riferimento, string? descrizione = null)
    {
        descritto = descrizione is null ? null : new TestoCercabile(descrizione, riferimento);
        (this.testo, spazi) = TestoNormale.Di(testo);
        Riferimento = riferimento;
        for (var i = 0; i < this.testo.Length;)
        {
            i = char.IsAsciiDigit(this.testo[i]) ? Numero(i) : char.IsLetter(this.testo[i]) ? Parola(i) : i + 1;
        }

        if (ImportiDaChiedere().IsMatch(descritto is null ? this.testo : $"{this.testo} {descritto.testo}"))
        {
            importi = importi.ConvertAll(i => i with { Certo = false });
        }

        // Prima gli intervalli: un loro estremo non può rendere certo lo stesso valore scritto altrove, né diventarlo.
        var estremi = SegnaIntervalli();
        var certi = importi.Where(i => i.Certo).Select(i => i.Centesimi).ToHashSet();
        senzaEuro.ForEach(i => importi[i] = importi[i] with { Certo = !estremi.Contains(i) && certi.Contains(importi[i].Centesimi) });
        date = [.. date.Concat(dedotte.SelectMany(Proposte)).OrderBy(d => d.Inizio)];
        Importi = descritto is null ? importi : [.. importi, .. descritto.Importi.Select(Incerto)];
        Date = descritto is null ? date : [.. date, .. descritto.Date.Select(Incerta)];
    }

    public DateOnly Riferimento { get; }

    public IReadOnlyList<ImportoTrovato> Importi { get; }

    public IReadOnlyList<DataTrovata> Date { get; }

    /// <summary>
    /// Nullo se la citazione non si ritrova nel testo. Può essere fatta di più pezzi uniti da "…". Se un
    /// pezzo si trova in più punti con valori diversi, non si sa quale intendesse e nessuno è certo.
    /// </summary>
    public Riscontro? Cerca(string citazione) =>
        CercaQui(citazione) ?? (descritto?.CercaQui(citazione) is { } riscontro
            ? new Riscontro([.. riscontro.Importi.Select(Incerto)], [.. riscontro.Date.Select(Incerta)])
            : null);

    /// <summary>
    /// Se quell'ora è scritta nella citazione, o nel testo se è nulla: "16:30", "ore 16", "alle 4 e mezza". Le ore prima
    /// di mezzogiorno valgono anche per il pomeriggio.
    /// </summary>
    public bool ContieneOra(TimeOnly ora, string? citazione) =>
        OrePossibili(citazione is null ? testo : Riscontri.Normalizza(citazione)).Any(o => o == ora || (o.Hour is > 0 and < 12 && o.AddHours(12) == ora))
        || (citazione is null && descritto?.ContieneOra(ora, null) == true);

    private static IEnumerable<TimeOnly> OrePossibili(string normale)
    {
        foreach (Match trovata in Ore().Matches(normale))
        {
            if (trovata.Groups["nome"] is { Success: true, Value: var nome })
            {
                yield return new TimeOnly(nome == "mezzogiorno" ? 12 : 0, 0);
            }
            else if (int.Parse(trovata.Groups["ora"].ValueSpan, CultureInfo.InvariantCulture) is < 24 and var ora)
            {
                var minuti = trovata.Groups["mezza"].Success ? 30 : trovata.Groups["minuti"] is { Success: true } m ? int.Parse(m.ValueSpan, CultureInfo.InvariantCulture) : 0;
                yield return new TimeOnly(ora, minuti);
            }
        }
    }

    private static ImportoTrovato Incerto(ImportoTrovato importo) => importo with { Certo = false };

    private static DataTrovata Incerta(DataTrovata data) => data with { Certa = false };

    private Riscontro? CercaQui(string citazione)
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
                    [.. riscontro.Importi, .. Toccati(punti, pezzo.Length, importi, i => (i.Inizio, i.Fine), i => i.Centesimi, Incerto)],
                    [.. riscontro.Date, .. Toccati(punti, pezzo.Length, date, d => (d.Inizio, d.Fine), d => d.Valore, Incerta)]);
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
                Anno(pezzo.Length == 4 || (pezzo.Length == 2 && inizio > 0 && testo[inizio - 1] == '\'') ? pezzo : "", 1);
            }
        }

        return fine;
    }

    // Importi.

    /// <summary>Di "tra 20 e 30 euro" non si sa quale dei due valga. In mezzo non può esserci una riga vuota: sarebbe un altro punto della pagina.</summary>
    /// <returns>Gli indici degli importi che ne fanno parte.</returns>
    private HashSet<int> SegnaIntervalli()
    {
        var (i, estremi) = (0, new HashSet<int>());
        foreach (Match intervallo in Intervalli().Matches(testo))
        {
            var fine = intervallo.Index + intervallo.Length;
            if (spazi.Skip(intervallo.Index).Take(intervallo.Length).Contains(Spazio.Vuoto))
            {
                continue;
            }

            for (; i < importi.Count && importi[i].Inizio < fine; i++)
            {
                if (importi[i].Inizio >= intervallo.Index)
                {
                    importi[i] = Incerto(importi[i]);
                    estremi.Add(i);
                }
            }
        }

        return estremi;
    }

    private void Importo(int inizio, int fine, string scritto)
    {
        var prima = EuroPrima(inizio);
        var dopo = EuroDopo(fine);
        var suoPrima = prima >= 0 && !ConteseDa(NumeroPrimaDi(prima), n => EuroPrima(n) >= 0);
        var suoDopo = dopo >= 0 && !ConteseDa(NumeroDopo(dopo), n => EuroDopo(FineNumero(n)) >= 0);
        var conCentesimi = scritto.Contains(',');
        var (da, a) = (suoPrima ? prima : inizio, suoDopo ? dopo : fine);

        // In "€ 2,⏎51" il resto può essere ovunque, anche dopo il piede della pagina.
        var interrotto = !conCentesimi && Carattere(fine) is ',' or '.' && fine + 1 < testo.Length && spazi[fine + 1] > Spazio.Spazi;
        var pulito = ImportoCanonico().IsMatch(scritto) && !interrotto
            && PulitoPrima(da, PrimaDiImporto, completo: suoPrima || conCentesimi)
            && PulitoDopo(a, DopoImporto, completo: suoDopo || conCentesimi)
            && !CentesimiDopo().IsMatch(testo[a..Math.Min(testo.Length, a + 80)]);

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
        var j = SaltaSegni(i, verso);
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
    private bool PulitoPrima(int i, string ammessi, bool completo)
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
            _ when char.IsAsciiDigit(prima) => completo && mezzo.EndsWith(" ") && CompletoPrima(j),
            _ => mezzo.Length > 0 && ParolaPrima(j) is var parola && (parola.Length > 1 || parola is "a" or "e") && parola is not ("pagina" or "pag") && !CambiaValore(parola)
                && !(parola == "di" && ParolaPrima(SaltaIndietro(j - 2)) is "meno" or "piu"),
        };
    }

    /// <param name="completo">Il valore ha già i centesimi, l'euro o l'anno: dopo uno spazio possono esserci altri valori.</param>
    private bool PulitoDopo(int i, string ammessi, bool completo)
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

        // "84,30 kWh", "84 euro e cinquanta": sulla stessa riga un importo può essere seguito solo da parole note.
        var parola = ParolaDopo(j);
        var staccata = ammessi == AccantoAData || mezzo is not " " || spazi[i] is Spazio.Riga or Spazio.Vuoto;
        return mezzo.Length > 0 && ((dopo == '€' && (mezzo is " " || (completo && mezzo.EndsWith(" "))))
            || Seguono().IsMatch(testo, j)
            || (staccata && parola.Length > 1 && !CambiaValore(parola)));
    }

    /// <summary>"25 mila euro", "meno 84 euro", "84 virgola 30", "duemila 284,30 euro".</summary>
    private static bool CambiaValore(string parola) => parola.Length > 40 || Cambiano().IsMatch(parola);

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

        if (scritto.Contains('-') && anno.Length == 2 && Data(parti[0], parti[1], parti[2]) is { } rovescia)
        {
            date.Add(new DataTrovata(inizio, fine, rovescia, false, Intera: true));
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

    /// <summary>Con l'anno di due cifre è certa solo nella forma "15/01/27" e se dopo non ce ne sono altre. "20" può essere l'inizio di "2027".</summary>
    private void Aggiungi(int inizio, int fine, DateOnly data, bool completa)
    {
        var pulita = PulitoPrima(inizio, AccantoAData, completo: true) && PulitoDopo(fine, AccantoAData, completa)
            && GiornoAccanto(inizio, -1) is var prima && (prima < 0 || prima == (int)data.DayOfWeek)
            && GiornoAccanto(fine, 1) is var dopo && (dopo < 0 || dopo == (int)data.DayOfWeek);

        // "€ 4.8.01" è un importo rovinato.
        var breve = DataBreve().IsMatch(testo[inizio..fine]) && !testo[inizio..fine].Contains('-') && testo[(fine - 2)..fine] is not ("19" or "20")
            && (EuroPrima(inizio) is var euro && (euro < 0 || NumeroPrimaDi(euro) >= 0)) && (EuroDopo(fine) is var euroDopo && (euroDopo < 0 || NumeroDopo(euroDopo) >= 0));
        date.Add(new DataTrovata(inizio, fine, data, pulita && (completa || breve), Intera: true));
        basi.Add(data);
    }

    /// <summary>In "lunedì 15/01/2027" o "15/01/2027 (lun)", il giorno della settimana. -1 se non c'è.</summary>
    private int GiornoAccanto(int i, int verso) => Giorno(verso < 0 ? ParolaPrima(SaltaSegni(i, verso)) : ParolaDopo(SaltaSegni(i, verso)));

    private void SenzaAnno(int inizio, int fine, int giorno, int mese)
    {
        if (Ricorrenza(mese, giorno, Riferimento) is not null)
        {
            dedotte.Add((inizio, fine, true, da => Ricorrenza(mese, giorno, da)));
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
                Anno(anno, mese);
                return i + anno.Length;
            }
        }

        if (parola is "tra" or "fra" && FraQuanto().Match(testo, inizio) is { Success: true } fra)
        {
            var scritto = fra.Groups["quanti"].Value;
            var quanti = int.TryParse(scritto, NumberStyles.None, CultureInfo.InvariantCulture, out var cifre) ? cifre : 1 + Math.Max(0, Array.IndexOf(Numeri, scritto));
            dedotte.Add((inizio, inizio + fra.Length, false, da => fra.Groups["unita"].Value[0] switch
            {
                'g' => da.AddDays(quanti),
                's' => da.AddDays(7 * quanti),
                _ => da.AddMonths(quanti),
            }));
            return inizio + fra.Length;
        }

        var giorno = parola.Length == 3 ? -1 : Giorno(parola);
        int? aggiunti = parola switch { "oggi" or "stasera" => 0, "domani" => 1, "dopodomani" => 2, _ => null };
        var dopo = fine + 1 < testo.Length && Carattere(fine) is ',' or '.' ? SaltaSpazio(fine + 1) : SaltaSpazio(fine);
        if ((giorno < 0 && aggiunti is null) || (giorno >= 0 && char.IsAsciiDigit(Carattere(dopo))))
        {
            // In "giovedì 15 gennaio" il giorno è un altro.
            return fine;
        }

        // Detto di giovedì, "giovedì" è il prossimo.
        dedotte.Add((inizio, fine, false, da => da.AddDays(aggiunti ?? (((giorno - (int)da.DayOfWeek + 6) % 7) + 1))));
        return fine;
    }

    /// <summary>
    /// Una data senza anno o relativa non è mai certa. Si propone contandola dal riferimento e dalla prima
    /// e ultima data del testo; il 15 dicembre, letto il 23, può essere anche quello appena passato.
    /// </summary>
    private IEnumerable<DataTrovata> Proposte((int Inizio, int Fine, bool Ricorre, Func<DateOnly, DateOnly?> Risolvi) dedotta)
    {
        var passata = dedotta.Ricorre ? dedotta.Risolvi(Riferimento.AddDays(-GiorniAppenaPassati)) : null;
        DateOnly?[] proposte = [dedotta.Risolvi(Riferimento), passata, .. basi.Count > 0 ? new[] { dedotta.Risolvi(basi.Min), dedotta.Risolvi(basi.Max) } : []];
        return proposte.OfType<DateOnly>().Distinct().Select(d => new DataTrovata(dedotta.Inizio, dedotta.Fine, d, Certa: false, Intera: false));
    }

    private void Anno(string scritto, int mese)
    {
        if (scritto.Length > 0 && Data(scritto, $"{mese}", "1") is { } inizio)
        {
            basi.Add(inizio);
        }
    }

    /// <summary>La prossima volta che torna quel giorno e, se è appena passato, anche l'ultima.</summary>
    internal IEnumerable<DateOnly> Ricorrenze(int mese, int giorno) =>
        new[] { Ricorrenza(mese, giorno, Riferimento), Ricorrenza(mese, giorno, Riferimento.AddDays(-GiorniAppenaPassati)) }.OfType<DateOnly>().Distinct();

    /// <summary>Il primo giorno così da `da` in poi.</summary>
    private static DateOnly? Ricorrenza(int mese, int giorno, DateOnly da) =>
        // Otto anni: tra due 29 febbraio possono passarne tanti.
        Enumerable.Range(da.Year, 9).Select(anno => Data(anno, mese, giorno)).FirstOrDefault(d => d >= da);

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

    private static int Giorno(string parola) =>
        Array.FindIndex(Giorni, g => g == parola || (parola.Length == 3 && g.StartsWith(parola, StringComparison.Ordinal)));

    private int MeseDopo(int fine) => Mese(ParolaDopo(IndiceMese(fine)));

    private int IndiceMese(int fine)
    {
        var i = Carattere(fine) == '°' || ParolaDopo(fine) == "o" ? fine + 1 : fine;
        return Carattere(i) is ' ' or '-' or '/' or '.' ? i + 1 : i;
    }

    // Movimenti nel testo.

    private char Carattere(int i) => i >= 0 && i < testo.Length ? testo[i] : '\0';

    private int SaltaSpazio(int i) => Carattere(i) == ' ' ? i + 1 : i;

    /// <summary>Oltre al più tre spazi e segni.</summary>
    private int SaltaSegni(int i, int verso)
    {
        var j = i;
        while (Math.Abs(j - i) < 3 && Carattere(verso < 0 ? j - 1 : j) is var c && c != '\0' && !char.IsLetterOrDigit(c) && c is not ('€' or '%'))
        {
            j += verso;
        }

        return j;
    }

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

    private string ParolaPrima(int fine) => testo[InizioParola(fine)..Math.Max(fine, 0)];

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

    /// <summary>
    /// Senza minuti serve una parola che dica che è un'ora. Con il punto può essere un importo ("16.30 euro") o una data
    /// ("15.01.2027", "il 15.01"): quelli non lo sono mai.
    /// </summary>
    [GeneratedRegex(
        @"(?<![\d.,:/])(?<ora>\d{1,2}) ?[:h] ?(?<minuti>[0-5]\d)(?![\d/])|(?<![\d.,:/])(?<!(?:€|\beuro?|\b(?:il|del|dal|al)) ?)(?<ora>\d{1,2}) ?\. ?(?<minuti>[0-5]\d)(?![\d/]|[.,]\d| ?(?:€|euro?\b))|\b(?:ore|alle|dalle|h) ?(?<ora>\d{1,2})(?![\d/])(?! ?[:.h] ?[0-5]\d)(?: e (?:(?<mezza>mezz[ao])\b|(?<minuti>[0-5]\d)(?!\d)))?|\b(?<nome>mezzogiorno|mezzanotte)\b",
        RegexOptions.CultureInvariant, 2000)]
    private static partial Regex Ore();

    /// <summary>"tra 10 giorni", "fra due settimane", "tra un mese". Non i giorni lavorativi, né "tra un mese e mezzo".</summary>
    [GeneratedRegex(
        @"\G[tf]ra (?<quanti>[1-9][0-9]{0,2}|una?|due|tre|quattro|cinque|sei|sette|otto|nove|dieci|undici|dodici) (?<unita>giorn[oi]|settiman[ae]|mes[ei])\b(?! (?:lavorativ|ferial|e mezz|o ))",
        RegexOptions.CultureInvariant)]
    private static partial Regex FraQuanto();

    /// <summary>"84", "84,30", "1284,30", "1.284,30": fino a nove cifre.</summary>
    [GeneratedRegex(@"^(?:0|[1-9][0-9]{0,8}|[1-9][0-9]{0,2}(?:\.[0-9]{3}){1,2})(?:,[0-9]{2})?$", RegexOptions.CultureInvariant)]
    private static partial Regex ImportoCanonico();

    [GeneratedRegex(@"^(?:[0-9]{1,2}([/.-])[0-9]{1,2}\1[0-9]{4}|[0-9]{4}([/-])[0-9]{2}\2[0-9]{2})$", RegexOptions.CultureInvariant)]
    private static partial Regex DataIntera();

    [GeneratedRegex(@"^[0-9]{1,2}([/.-])[0-9]{1,2}\1[0-9]{2}$", RegexOptions.CultureInvariant)]
    private static partial Regex DataBreve();

    /// <summary>Che cosa può seguire un importo sulla stessa riga: altro potrebbe cambiarne il senso, come "kWh" o "in meno".</summary>
    [GeneratedRegex(@"\G(?:ed? )?(?:alle|ore|il|entro|iva|con|presso|compres[ao]|inclus[ao]|scad|scade|scadenza|da (?:pagare|versare)|per (?:il|lo|la|i|gli|le|l|un|una))\b", RegexOptions.CultureInvariant)]
    private static partial Regex Seguono();

    /// <summary>
    /// "Tra 20 e 30 euro", "da € 20 a € 30". Un periodo dice "dal" e "al", e una data non è un numero solo. In "da 20 euro
    /// alle 12" c'è un'ora; "dalle 20 alle 24" e "dai 10 euro alle 20" possono essere intervalli.
    /// </summary>
    [GeneratedRegex(
        $@"\b(?:(?:tra|fra){Quanto} ed?|(?:da|dai|dagli|dalle){Quanto} (?:fino )?(?:a|ad|ai|agli)|dalle{Quanto} (?:fino )?alle|(?:dai|dagli){Quanto} (?:fino )?alle|da{Quanto} (?:fino )?alle(?!{Ora}))(?:{Quanto}| [0-9]{{1,9}}[/-][0-9]{{1,9}} ?(?:€|(?:euro|eur)\b))",
        RegexOptions.CultureInvariant)]
    private static partial Regex Intervalli();

    /// <summary>Un numero con ciò che può avere intorno in un intervallo.</summary>
    private const string Quanto =
        @"(?: circa)?(?: (?:i|gli|le))?(?: circa)?(?: (?:un )?(?:minimo|massimo) di)?(?: circa)? (?:(?:€|euro|eur) ?)?(?:[0-9]{1,3}(?:\.[0-9]{3})+(?:,[0-9]{1,2})?|[0-9]{1,9}(?:,[0-9]{1,2})?|(?:un|due|tre|quattro|cinque|sei|sette|otto|nove|dieci|quindici|venti|trenta|quaranta|cinquanta|sessanta|settanta|ottanta|novanta|cento|duecento|trecento|cinquecento|mille)\b)(?![.,/:-]?[0-9])(?: ?(?:€|(?:euro|eur)\b))?(?: circa\b)?";

    /// <summary>Dopo "alle": un numero fino a 24 senza euro, e senza ciò che lo fa somigliare a una somma: "10 mila", "15 o 20", "20 / 25".</summary>
    private const string Ora = @"(?: circa)? (?:[01]?[0-9]|2[0-4]|due|tre|quattro|cinque|sei|sette|otto|nove|dieci)(?![0-9]|[.,][0-9]| ?(?:€|(?:euro|eur|mila|k|circa|max|massimo)\b)| o(?:ppure)?" + Quanto + "| ?[/-] ?[0-9])";

    /// <summary>Moltiplicatori, segni in parole e numeri in lettere.</summary>
    [GeneratedRegex(@"^(?:k|meno|piu|virgola|oppure|ml|mln|mld|migliaia|milion[ei]|miliard[oi]|cent|centesim[oi]|mezzo|(?:(?:due|tre|quattro|cinque|sei|sette|otto|nove)?cento?)?(?:(?:vent|trent|quarant|cinquant|sessant|settant|ottant|novant)[aeio]?)?(?:uno|due|tre|quattro|cinque|sei|sette|otto|nove|dieci|undici|dodici|tredici|quattordici|quindici|sedici|diciassette|diciotto|diciannove)?(?:mila|mille)?)$", RegexOptions.CultureInvariant)]
    private static partial Regex Cambiano();

    /// <summary>"12 euro, più cinquanta centesimi": fino alla fine della frase.</summary>
    [GeneratedRegex(@"^[^.;!?]*\bcent(?:esim[oi])?\b", RegexOptions.CultureInvariant)]
    private static partial Regex CentesimiDopo();

    /// <summary>
    /// "Importi in migliaia di euro", "a Suo credito", "rimborso", "storno", "Le verranno restituiti": vale per tutto il
    /// documento. "Carta di credito" non conta, né "da restituire firmato".
    /// </summary>
    [GeneratedRegex(@"(?:\bin |\()(?:migliaia|mila|milioni|mln)\b|\b(?:a (?:(?:suo|tuo|vostro) )?credito\b|nota di (?:ac)?credito\b|rimbors|storn(?:o|i|at[oaie])\b|(?:verra|verranno|sara|saranno|viene|vengono) (?:\w+ )?restituit[oaie]\b|(?:le|vi|ti) restitui(?:amo|remo)\b)", RegexOptions.CultureInvariant)]
    private static partial Regex ImportiDaChiedere();
}
