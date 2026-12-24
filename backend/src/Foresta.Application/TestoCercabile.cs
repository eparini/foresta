using System.Collections.Frozen;
using System.Globalization;
using System.Text;

namespace Foresta.Application;

/// <param name="Centesimi">In euro. Nullo se il numero non è un importo: percentuali, orari, altre valute.</param>
/// <param name="Certo">Falso se si può leggere anche in un altro modo: si propone, ma non conferma nulla.</param>
public sealed record ImportoTrovato(int Inizio, int Fine, long? Centesimi, bool Certo);

/// <param name="Certa">Come per gli importi.</param>
/// <param name="SenzaAnno">L'anno è dedotto: vale la prima ricorrenza dalla data di riferimento in poi.</param>
/// <param name="ContataDa">Solo per "domani" e simili.</param>
public sealed record DataTrovata(int Inizio, int Fine, DateOnly Valore, bool Certa, bool SenzaAnno = false, DateOnly? ContataDa = null)
{
    public bool Intera => !SenzaAnno && ContataDa is null;

    /// <summary>Se resta la stessa contandola da un altro giorno, per esempio la data del documento.</summary>
    public bool AncheDa(DateOnly giorno) =>
        (ContataDa ?? giorno) == giorno && (!SenzaAnno || TestoCercabile.Ricorrenza(Valore.Month, Valore.Day, giorno) == Valore);
}

/// <summary>Valori che una citazione conferma.</summary>
public sealed record Riscontro(IReadOnlySet<long> Importi, IReadOnlyList<DataTrovata> Date);

/// <summary>
/// Importi e date di un testo, ciascuno intero e con la sua posizione (SPEC 8.3). Si leggono una volta
/// sola dal testo completo: una citazione serve solo a indicarne la posizione, perché letta da sola
/// potrebbe aver perso una cifra, l'anno, il segno o la valuta. Nel dubbio un valore non è certo.
/// </summary>
public sealed class TestoCercabile
{
    private const int MassimoCitazione = 2000;
    private const int MassimoPezzi = 10;

    /// <summary>Un pezzo che si ripete di più non indica nulla.</summary>
    private const int MassimoRipetizioni = 1000;

    private static readonly string[] Mesi =
        ["gennaio", "febbraio", "marzo", "aprile", "maggio", "giugno", "luglio", "agosto", "settembre", "ottobre", "novembre", "dicembre"];

    private static readonly string[] Giorni = ["domenica", "lunedi", "martedi", "mercoledi", "giovedi", "venerdi", "sabato"];

    private static readonly FrozenSet<string> Euro = Parole("€ euro eur");

    /// <summary>Senza le sigle che in italiano sono anche altro, come CUP o GEL.</summary>
    private static readonly FrozenSet<string> AltreValute = Parole("""
        usd gbp chf jpy cny cad aud nzd hkd sgd sek nok dkk isk pln czk huf ron bgn rsd mkd bam mdl hrk uah rub try ils aed sar qar kwd egp mad tnd
        zar inr krw thb idr myr php vnd brl mxn ars clp itl btc eth kr kn sfr frs dollaro dollari dollar dollars sterlina sterline pound pounds
        franco franchi yen yuan rublo rubli zloty fiorino fiorini lira lire rupia rupie peso pesos
        """);

    /// <summary>Parole che possono seguire un importo senza valuta. Qualsiasi altra potrebbe essere un'unità di misura.</summary>
    private static readonly FrozenSet<string> DopoImporto = Parole("e entro da per con iva scad scade scadenza");
    private static readonly FrozenSet<string> PrimaDiOrario = Parole("ore ora alle dalle h");
    private static readonly FrozenSet<string> PrimaDiData = Parole($"il entro al dal del di giorno scad scade scadenza data {string.Join(' ', Giorni)}");
    private static readonly FrozenSet<string> Spostano = Parole("scorso scorsa passato passata prossimo prossima seguente successivo successiva us");
    private static readonly FrozenSet<string> Ripetono = Parole("ogni i il tutti dal al scorso scorsa prossimo prossima");
    private static readonly FrozenSet<string> PrimaDiMessaggio = Parole("inviato data date sent giorno");

    private readonly string testo;
    private readonly IReadOnlyList<Spazio> spazi;
    private readonly List<ImportoTrovato> importi = [];
    private readonly List<DataTrovata> date = [];

    /// <summary>Importi senza valuta, per indice: sono euro solo se nel testo non ce n'è un'altra.</summary>
    private readonly List<int> senzaValuta = [];
    private bool altraValuta;

    /// <summary>Da quale giorno si conta "domani": l'ultimo messaggio incontrato, altrimenti il riferimento.</summary>
    private DateOnly giornoMessaggio;

    public TestoCercabile(string testo, DateOnly riferimento)
    {
        (this.testo, spazi) = TestoNormale.Di(testo);
        Riferimento = giornoMessaggio = riferimento;
        Leggi();
    }

    public DateOnly Riferimento { get; }

    public IReadOnlyList<ImportoTrovato> Importi => importi;

    public IReadOnlyList<DataTrovata> Date => date;

    /// <summary>
    /// Nullo se la citazione non si ritrova nel testo. Può essere fatta di più pezzi uniti da "…". Se un
    /// pezzo si trova in più punti con valori diversi, non si sa quale intendesse e non ne conferma nessuno.
    /// </summary>
    public Riscontro? Cerca(string citazione)
    {
        if (citazione.Length > MassimoCitazione)
        {
            return null;
        }

        // I puntini di sospensione normalizzati sono tre punti.
        var pezzi = Riscontri.Normalizza(citazione).Split("...").Select(p => p.Trim(' ', '[', ']', '.')).Where(p => p.Length > 0).ToList();
        if (pezzi.Count is 0 or > MassimoPezzi)
        {
            return null;
        }

        var (trovati, trovate) = (new HashSet<long>(), new List<DataTrovata>());
        foreach (var pezzo in pezzi)
        {
            var punti = pezzo.Length < 3 ? [] : Punti(pezzo);
            if (punti.Count == 0)
            {
                return null;
            }

            if (punti.Count <= MassimoRipetizioni)
            {
                trovati.UnionWith(Concordi(punti, pezzo.Length, importi, i => (i.Inizio, i.Fine), i => (i.Centesimi, i.Certo)).Where(i => i.Certo).Select(i => i.Centesimi!.Value));
                trovate.AddRange(Concordi(punti, pezzo.Length, date, d => (d.Inizio, d.Fine), d => (d.Valore, d.Certa)).Where(d => d.Certa));
            }
        }

        return new Riscontro(trovati, trovate);
    }

    /// <summary>Il primo giorno così da `da` in poi.</summary>
    internal static DateOnly? Ricorrenza(int mese, int giorno, DateOnly da) =>
        // Otto anni: tra due 29 febbraio possono passarne tanti.
        Enumerable.Range(da.Year, 9).Select(anno => Data(anno, mese, giorno)).FirstOrDefault(d => d >= da);

    private List<int> Punti(string pezzo)
    {
        var punti = new List<int>();
        for (var i = testo.IndexOf(pezzo, StringComparison.Ordinal); i >= 0 && punti.Count <= MassimoRipetizioni; i = testo.IndexOf(pezzo, i + 1, StringComparison.Ordinal))
        {
            punti.Add(i);
        }

        return punti;
    }

    /// <summary>Ciò che il pezzo tocca, se in ogni punto in cui si trova tocca gli stessi valori.</summary>
    private static List<T> Concordi<T, V>(List<int> punti, int lunghezza, List<T> trovati, Func<T, (int Inizio, int Fine)> dove, Func<T, V> valore)
    {
        var primi = Toccati(punti[0]);
        var valori = primi.Select(valore).ToHashSet();
        return punti.Skip(1).All(p => valori.SetEquals(Toccati(p).Select(valore))) ? primi : [];

        List<T> Toccati(int punto)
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

    private void Leggi()
    {
        for (var i = 0; i < testo.Length;)
        {
            if (char.IsAsciiDigit(testo[i]))
            {
                i = Numero(i);
            }
            else if (char.IsLetter(testo[i]))
            {
                var fine = FineParola(i);
                Relativa(i, fine);
                altraValuta |= AltreValute.Contains(testo[i..fine]);
                i = fine;
            }
            else
            {
                altraValuta |= AltroSimbolo(testo[i]);
                i++;
            }
        }

        foreach (var i in altraValuta ? senzaValuta : [])
        {
            importi[i] = importi[i] with { Certo = false };
        }
    }

    /// <summary>Un numero con tutto ciò che gli è attaccato: "15/01/2027" non contiene "5/01/2027", né "1.284,30" "284,30".</summary>
    private int Numero(int inizio)
    {
        var fine = FineNumero(inizio);
        return DataNumerica(inizio, fine) ? fine : DataConMese(inizio, fine) ?? Importo(inizio, fine);
    }

    // Importi.

    private int Importo(int inizio, int fine)
    {
        var (valore, precedenti, certo) = (testo[inizio..fine], new StringBuilder(), true);

        // Migliaia separate da uno spazio. "2 150,00" può anche essere una quantità e un prezzo.
        var gruppiCerti = true;
        while (valore.Length <= 3 || precedenti.Length > 0)
        {
            if (!valore.All(char.IsAsciiDigit) || Da(fine) is not (Spazio.Stretto or Spazio.Singolo))
            {
                break;
            }

            var prossimo = FineNumero(fine + 1);
            var gruppo = testo[(fine + 1)..prossimo];
            if (gruppo.Length < 3 || !gruppo[..3].All(char.IsAsciiDigit) || !(gruppo.Length == 3 || (gruppo.Length == 6 && gruppo[3] is ',' or '.')))
            {
                break;
            }

            gruppiCerti &= Da(fine) == Spazio.Stretto;
            precedenti.Append(valore);
            (valore, fine) = (gruppo, prossimo);
        }

        valore = precedenti.Append(valore).ToString();
        var prima = Prima(inizio);
        var dopo = Dopo(fine);
        var euro = prima.Euro || dopo.Euro;
        certo &= !prima.Meno && !dopo.Meno && !prima.Spezzato && (gruppiCerti || prima.Euro);
        var letto = prima.Attaccato || prima.Altro || dopo.Altro ? null : Centesimi(valore);
        long? centesimi = letto is { } l && (euro || l.Virgola || l.Punto) ? l.Valore : null;
        if (centesimi is not null && !euro)
        {
            // "84.30" può essere un orario o una versione, "84,30 kWh" un consumo.
            certo &= letto!.Value.Virgola && !dopo.Parola;
            senzaValuta.Add(importi.Count);
        }

        importi.Add(new ImportoTrovato(inizio, fine, centesimi, certo && centesimi is not null));
        return fine;
    }

    /// <summary>Nullo se non è scritto come un importo, per esempio con uno o tre decimali.</summary>
    private static (long Valore, bool Virgola, bool Punto)? Centesimi(string numero)
    {
        var decimali = numero.Length > 3 && numero[^3] is ',' or '.' ? numero[^3] : '\0';
        var intero = decimali == '\0' ? numero : numero[..^3];
        var gruppi = intero.Split('.', ',', '\'');
        if (gruppi.Length > 1)
        {
            var separatore = intero[gruppi[0].Length];
            var regolari = gruppi[0].Length is >= 1 and <= 3 && gruppi[0][0] != '0' && gruppi.Skip(1).All(g => g.Length == 3)
                && intero.All(c => char.IsAsciiDigit(c) || c == separatore) && separatore != decimali && !(separatore == ',' && decimali == '\0');
            if (!regolari)
            {
                return null;
            }
        }

        // Nove cifre: dieci milioni di euro sono già troppi, e il prodotto non può traboccare.
        var cifre = string.Concat(gruppi) + (decimali == '\0' ? "00" : numero[^2..]);
        return cifre.Length <= 11 && long.TryParse(cifre, NumberStyles.None, CultureInfo.InvariantCulture, out var centesimi)
            ? (centesimi, decimali == ',', decimali == '.')
            : null;
    }

    private readonly record struct Contorno(bool Euro, bool Altro, bool Meno, bool Parola, bool Attaccato, bool Spezzato);

    /// <summary>Che cosa precede un numero: valuta, segno, o altro che lo rende incerto.</summary>
    private Contorno Prima(int inizio)
    {
        var i = SaltaIndietro(inizio);
        var vicino = i == inizio;
        var meno = i > 0 && testo[i - 1] == '-';
        i = meno ? SaltaIndietro(i - 1) : i;
        if (i == 0)
        {
            return new Contorno(Meno: meno, Euro: false, Altro: false, Parola: false, Attaccato: false, Spezzato: false);
        }

        // "€. 84,30"
        var simbolo = testo[i - 1] == '.' && i > 1 && testo[i - 2] == '€' ? i - 1 : i;
        var parola = InizioParola(simbolo);
        var segno = testo[parola..simbolo];
        var euro = Euro.Contains(segno);
        var altro = AltreValute.Contains(segno) || AltroSimbolo(testo[i - 1]) || PrimaDiOrario.Contains(segno);
        var c = testo[i - 1];
        var separatore = c is '.' or ',' or '\'' or '/' or ':';
        var primaCifra = i > 1 && char.IsAsciiDigit(testo[i - 2]);
        if (euro)
        {
            // "- € 84,30", e "25 € 300" dove non si sa di chi sia il simbolo.
            var j = SaltaIndietro(parola);
            meno |= j > 0 && testo[j - 1] == '-';
            euro = !(j > 0 && char.IsAsciiDigit(testo[j - 1]));
            return new Contorno(euro, false, meno, false, false, false);
        }

        return new Contorno(
            Euro: false,
            altro,
            meno,
            Parola: false,
            Attaccato: vicino && !meno && (char.IsLetterOrDigit(c) || c is ',' or '/' or '#' || (c == '.' && i > 1 && testo[i - 2] != '.' && !char.IsLetter(testo[i - 2]))),
            Spezzato: !vicino && separatore && primaCifra);
    }

    private Contorno Dopo(int fine)
    {
        var i = SaltaAvanti(fine);
        var spazio = Da(fine);
        if (i == testo.Length)
        {
            return default;
        }

        var c = testo[i];
        var parola = char.IsLetter(c) || c == '€' ? testo[i..FineParola(i)] : "";
        var euro = Euro.Contains(parola);
        if (euro)
        {
            var dopo = i + parola.Length;
            var j = SaltaAvanti(dopo);
            return new Contorno(!(j < testo.Length && char.IsAsciiDigit(testo[j])), false, MenoFinale(dopo), false, false, false);
        }

        return new Contorno(
            Euro: false,
            Altro: c is '%' or '‰' || AltroSimbolo(c) || AltreValute.Contains(parola) || parola is "percento" or "cento"
                || (parola == "per" && string.CompareOrdinal(testo, i, "per cento", 0, 9) == 0),
            Meno: MenoFinale(fine),
            Parola: spazio is Spazio.Nessuno or Spazio.Stretto or Spazio.Singolo && ((parola.Length > 0 && !DopoImporto.Contains(parola)) || c is '/' or '#'),
            Attaccato: false,
            Spezzato: false);
    }

    /// <summary>"84,30-" o "84,30 -" a fine riga. In "84,30 - scade il…" è solo un trattino.</summary>
    private bool MenoFinale(int fine)
    {
        var i = SaltaAvanti(fine);
        return i < testo.Length && testo[i] == '-' && (i == fine || i + 1 == testo.Length || Da(i + 1) is Spazio.Largo or Spazio.Riga);
    }

    // Date.

    private bool DataNumerica(int inizio, int fine)
    {
        var numero = testo[inizio..Math.Min(fine, inizio + 11)];
        var parti = numero.Split('/', '.', '-');
        if (parti.Length is not (2 or 3) || parti.Any(p => p.Length is < 1 or > 4 || !p.All(char.IsAsciiDigit)))
        {
            return false;
        }

        var segni = numero.Where(c => !char.IsAsciiDigit(c)).Distinct().ToList();
        if (segni.Count != 1)
        {
            return false;
        }

        var valori = parti.Select(p => int.Parse(p, CultureInfo.InvariantCulture)).ToArray();
        var isolata = !(inizio > 0 && (char.IsLetterOrDigit(testo[inizio - 1]) || testo[inizio - 1] == '#'))
            && !(fine < testo.Length && ((char.IsLetter(testo[fine]) && !(testo[fine] == 't' && parti[0].Length == 4)) || testo[fine] == '#'));

        // "1 5/01/2027": un giorno di una cifra dopo un'altra cifra può essere un 15 spezzato.
        var intera = parti[0].Length != 1 || !(inizio > 1 && Da(inizio - 1) is Spazio.Singolo or Spazio.Stretto && char.IsAsciiDigit(testo[inizio - 2]));
        if (parti.Length == 2)
        {
            if (segni[0] != '/' || parti.Any(p => p.Length > 2) || Ricorrenza(valori[1], valori[0], giornoMessaggio) is not { } prossima)
            {
                return false;
            }

            // Senza anno somiglia a "rata 1/12": conta solo dopo una parola che introduce una data.
            var i = SaltaIndietro(inizio);
            i = i > 0 && testo[i - 1] is ':' or '.' ? i - 1 : i;
            if (!PrimaDiData.Contains(testo[InizioParola(i)..i]))
            {
                return false;
            }

            date.Add(new DataTrovata(inizio, fine, prossima, isolata && intera && Anno(fine) is (null, _, true), SenzaAnno: true));
            return true;
        }

        var (giorno, anno) = parti[0].Length == 4 ? (2, 0) : (0, 2);
        if (parti[1].Length > 2 || parti[giorno].Length > 2 || parti[anno].Length is not (2 or 4) || Data(AnnoIntero(parti[anno]), valori[1], valori[giorno]) is not { } data)
        {
            return false;
        }

        // "15/01/20 27": l'anno può essere spezzato.
        var annoIntero = parti[anno].Length == 4 || !(Da(fine) is Spazio.Singolo or Spazio.Stretto && FineNumero(fine + 1) == fine + 3 && char.IsAsciiDigit(testo[fine + 1]));
        var certa = isolata && intera && annoIntero;
        date.Add(new DataTrovata(inizio, fine, data, certa));
        if (certa && IntestazioneMessaggio(inizio, fine))
        {
            giornoMessaggio = data;
        }

        return true;
    }

    /// <summary>"15 gennaio 2027", "15-gen-27", "1° marzo". Nullo se il numero non è seguito da un mese.</summary>
    private int? DataConMese(int inizio, int fine)
    {
        if (fine - inizio > 2 || (inizio > 0 && (char.IsLetterOrDigit(testo[inizio - 1]) || testo[inizio - 1] == '#')))
        {
            return null;
        }

        var i = fine;
        if (i < testo.Length && (testo[i] == '°' || (testo[i] == 'o' && FineParola(i) == i + 1)))
        {
            i++;
        }

        if (i < testo.Length && testo[i] is ' ' or '-' or '/' or '.')
        {
            i++;
        }

        if (i >= testo.Length || !char.IsLetter(testo[i]))
        {
            return null;
        }

        var fineMese = FineParola(i);
        var nome = testo[i..fineMese];
        var mese = 1 + Array.FindIndex(Mesi, m => m == nome || (nome.Length == 3 && m.StartsWith(nome, StringComparison.Ordinal)) || (nome == "sett" && m == "settembre"));
        var giorno = int.Parse(testo[inizio..fine], CultureInfo.InvariantCulture);
        if (mese == 0)
        {
            return null;
        }

        // "1 5 gennaio": vedi DataNumerica.
        var intera = fine - inizio != 1 || !(inizio > 1 && Da(inizio - 1) is Spazio.Singolo or Spazio.Stretto && char.IsAsciiDigit(testo[inizio - 2]));
        var (anno, fineAnno, certo) = Anno(fineMese);
        var data = anno is { } scritto ? Data(scritto, mese, giorno) : Ricorrenza(mese, giorno, giornoMessaggio);
        if (data is not { } valore)
        {
            return null;
        }

        date.Add(new DataTrovata(inizio, fineAnno, valore, certo && intera, SenzaAnno: anno is null));
        if (certo && anno is not null && IntestazioneMessaggio(inizio, fineAnno))
        {
            giornoMessaggio = valore;
        }

        return fineAnno;
    }

    /// <summary>
    /// L'anno dopo giorno e mese. Non certo se c'è un numero che potrebbe esserlo: "15 gennaio 24" a fine
    /// frase è il 2024, "15 gennaio 24 rate" non si sa.
    /// </summary>
    private (int? Anno, int Fine, bool Certo) Anno(int fine)
    {
        var i = fine;
        while (i < testo.Length && testo[i] is ' ' or '.' or ',' or '/' or '-' or '\'')
        {
            i++;
        }

        if (i < testo.Length && char.IsLetter(testo[i]))
        {
            var parola = testo[i..FineParola(i)];
            if (Spostano.Contains(parola) || (parola == "u" && string.CompareOrdinal(testo, i, "u.s", 0, 3) == 0))
            {
                return (null, fine, false);
            }

            if (parola is not ("del" or "dell" or "anno"))
            {
                return (null, fine, true);
            }

            i += parola.Length;
            while (i < testo.Length && testo[i] is ' ' or '\'')
            {
                i++;
            }
        }

        if (i >= testo.Length || !char.IsAsciiDigit(testo[i]))
        {
            return (null, fine, true);
        }

        var fineNumero = FineNumero(i);
        var numero = testo[i..fineNumero];
        if (!numero.All(char.IsAsciiDigit) || numero.Length is not (2 or 4))
        {
            // Un orario, un importo: l'anno non c'è.
            return (null, fine, true);
        }

        if (numero.Length == 4)
        {
            return AnnoIntero(numero) is var anno && DateAmmesse.Contiene(anno) ? (anno, fineNumero, true) : (null, fine, false);
        }

        // Dopo può esserci solo la fine della riga o un segno di punteggiatura.
        var j = SaltaAvanti(fineNumero);
        var chiuso = j == testo.Length || Da(fineNumero) is Spazio.Riga or Spazio.Largo || testo[j] is ',' or ';' or ')' or ']' or '.';
        return (AnnoIntero(numero), fineNumero, chiuso && !Enumerable.Range(fine, i - fine).Any(k => spazi[k] is Spazio.Riga or Spazio.Largo));
    }

    private void Relativa(int inizio, int fine)
    {
        var parola = testo[inizio..fine];
        var giorno = Array.IndexOf(Giorni, parola);
        int? aggiunti = parola switch
        {
            "oggi" or "stasera" => 0,
            "domani" => 1,
            "dopodomani" => 2,

            // Detto di giovedì, "giovedì" è il prossimo.
            _ => giorno < 0 ? null : ((giorno - (int)giornoMessaggio.DayOfWeek + 6) % 7) + 1,
        };
        if (aggiunti is not { } giorni)
        {
            return;
        }

        var certa = true;
        if (giorno >= 0)
        {
            // In "giovedì 15 gennaio" il giorno è un altro; "ogni giovedì" non è una data.
            var i = SaltaAvanti(fine);
            i = i < testo.Length && testo[i] is ',' or '.' or '-' ? SaltaAvanti(i + 1) : i;
            if (i < testo.Length && char.IsAsciiDigit(testo[i]))
            {
                return;
            }

            var p = SaltaIndietro(inizio);
            certa = !(i < testo.Length && char.IsLetter(testo[i]) && Spostano.Contains(testo[i..FineParola(i)])) && !Ripetono.Contains(testo[InizioParola(p)..p]);
        }

        date.Add(new DataTrovata(inizio, fine, giornoMessaggio.AddDays(giorni), certa, ContataDa: giornoMessaggio));
    }

    /// <summary>"[10/12/2026, 08:15] Ada: …" o "Inviato: giovedì 10 dicembre 2026 08:15": data a inizio riga seguita dall'ora.</summary>
    private bool IntestazioneMessaggio(int inizio, int fine)
    {
        var i = fine;
        while (i < testo.Length && testo[i] is ' ' or ',' or '-')
        {
            i++;
        }

        if (i < testo.Length && testo[i] == 'a' && string.CompareOrdinal(testo, i, "alle ", 0, 5) == 0)
        {
            i += string.CompareOrdinal(testo, i, "alle ore ", 0, 9) == 0 ? 9 : 5;
        }

        if (i >= testo.Length || !char.IsAsciiDigit(testo[i]) || !testo[i..FineNumero(i)].Contains(':'))
        {
            return false;
        }

        // Le parole prima della data, fino a inizio riga: poche e note.
        for (var j = inizio; ;)
        {
            while (j > 0 && spazi[j - 1] != Spazio.Riga && testo[j - 1] is ' ' or '[' or '(' or ':' or ',')
            {
                j--;
            }

            if (j == 0 || spazi[j - 1] == Spazio.Riga)
            {
                return true;
            }

            var parola = InizioParola(j);
            if (parola == j || !(PrimaDiMessaggio.Contains(testo[parola..j]) || Giorni.Contains(testo[parola..j]) || testo[parola..j] == "il"))
            {
                return false;
            }

            j = parola;
        }
    }

    // Movimenti nel testo. Su una riga sola: ciò che sta a capo non riguarda il numero.

    private Spazio Da(int i) => i < testo.Length ? spazi[i] : Spazio.Nessuno;

    private int SaltaAvanti(int i) => Da(i) is Spazio.Nessuno or Spazio.Riga ? i : i + 1;

    private int SaltaIndietro(int i) => i > 0 && spazi[i - 1] is not (Spazio.Nessuno or Spazio.Riga) ? i - 1 : i;

    private int FineNumero(int i)
    {
        while (i < testo.Length && (char.IsAsciiDigit(testo[i])
            || (testo[i] is '.' or ',' or '\'' or '/' or ':' or '-' && i + 1 < testo.Length && char.IsAsciiDigit(testo[i + 1]) && i > 0 && char.IsAsciiDigit(testo[i - 1]))))
        {
            i++;
        }

        return i;
    }

    private int FineParola(int i)
    {
        if (testo[i] == '€')
        {
            return i + 1;
        }

        while (i < testo.Length && char.IsLetter(testo[i]))
        {
            i++;
        }

        return i;
    }

    /// <summary>Le parole che interessano sono corte: più indietro non si guarda, così il tempo resta lineare.</summary>
    private int InizioParola(int fine)
    {
        if (fine > 0 && testo[fine - 1] == '€')
        {
            return fine - 1;
        }

        var i = fine;
        while (i > 0 && fine - i < 20 && char.IsLetter(testo[i - 1]))
        {
            i--;
        }

        return i;
    }

    private static bool AltroSimbolo(char c) => c != '€' && char.GetUnicodeCategory(c) == UnicodeCategory.CurrencySymbol;

    private static int AnnoIntero(string anno) =>
        int.Parse(anno, CultureInfo.InvariantCulture) is var numero && anno.Length == 4 ? numero : numero < 70 ? 2000 + numero : 1900 + numero;

    private static DateOnly? Data(int anno, int mese, int giorno) =>
        DateAmmesse.Contiene(anno) && mese is >= 1 and <= 12 && giorno >= 1 && giorno <= DateTime.DaysInMonth(anno, mese)
            ? new DateOnly(anno, mese, giorno)
            : null;

    private static FrozenSet<string> Parole(string elenco) => elenco.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries).ToFrozenSet();
}
