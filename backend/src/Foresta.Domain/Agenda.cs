namespace Foresta.Domain;

/// <summary>
/// Ciò che eventi e pagamenti hanno in comune: possono nascere da un contenuto, come proposta che una persona
/// conferma o scarta, si eliminano e si ripristinano (SPEC 4.6, 4.7, 4.11).
/// </summary>
public abstract record VoceAgenda : IDocumento
{
    public static readonly TimeSpan PermanenzaEliminati = Contenuto.PermanenzaCestino;

    /// <summary>In <see cref="EliminatoCon"/>: la proposta non c'è più nell'ultima elaborazione del contenuto.</summary>
    public const string Ritirata = "rielaborazione";

    /// <summary>In <see cref="EliminatoCon"/>: è stata annullata l'azione della chat che l'aveva creata (F-CHA-05).</summary>
    public const string Annullata = "azione";

    public required string Id { get; init; }
    public required string FamigliaId { get; init; }
    public int SchemaVersione { get; init; } = 1;

    /// <summary>Vuoto significa tutta la famiglia.</summary>
    public IReadOnlyList<string> PersoneIds { get; init; } = [];

    /// <summary>Il contenuto da cui nasce (F-CAL-10). Nullo anche dopo la cancellazione definitiva di quel contenuto.</summary>
    public string? ContenutoId { get; init; }
    public string? Citazione { get; init; }

    /// <summary>Falso se la data è stata dedotta.</summary>
    public bool DataCerta { get; init; } = true;

    /// <summary>Creata dalla chat mentre il testo di un contenuto era nel contesto: è come se venisse da lì (SPEC 8.6).</summary>
    public bool DaContenuto { get; init; }

    /// <summary>Nullo per ciò che nasce da una proposta di Foresta.</summary>
    public string? CreatoDa { get; init; }
    public DateTimeOffset CreatoIl { get; init; }

    /// <summary>
    /// Che cosa diceva la proposta quando è nata, una parte per volta: titolo, giorno e ora, oppure fornitore, importo
    /// e scadenza. Rielaborando si riconosce anche se una persona l'ha corretta. Sono hash, così possono restare anche
    /// quando il resto è cancellato.
    /// </summary>
    public IReadOnlyList<string> Impronta { get; init; } = [];

    /// <summary>Le parole significative del titolo di un evento proposto, anche queste come hash e per lo stesso motivo.</summary>
    public IReadOnlyList<string> Parole { get; init; } = [];

    /// <summary>Una persona l'ha modificata, riproposta o ripristinata: rielaborare il contenuto non la cambia più.</summary>
    public bool Toccata { get; init; }
    public string? DecisoDa { get; init; }
    public DateTimeOffset? DecisoIl { get; init; }
    public DateTimeOffset? EliminatoIl { get; init; }

    /// <summary>
    /// Il contenuto insieme al quale è stata eliminata, che ripristinato la riporta, oppure <see cref="Ritirata"/>
    /// o <see cref="Annullata"/>.
    /// Nullo se l'ha eliminata una persona: in quel caso torna solo se lo chiede una persona.
    /// </summary>
    public string? EliminatoCon { get; init; }

    /// <summary>
    /// Cancellata in modo definitivo. Il documento, svuotato, resta finché esiste il contenuto: senza, rielaborarlo
    /// farebbe tornare la proposta.
    /// </summary>
    public DateTimeOffset? CancellatoIl { get; init; }

    /// <summary>Proposta ancora da decidere.</summary>
    public abstract bool DaDecidere { get; }

    public abstract bool Scartata { get; }

    /// <summary>È ancora come l'ha creata un'azione della chat: annullarla non perde nulla (F-CHA-05).</summary>
    public virtual bool Intatta => !Toccata;

    /// <summary>Con cui mostrarla in un elenco.</summary>
    public abstract string Nome { get; }

    /// <summary>Confermata, o scritta a mano.</summary>
    public bool Confermata => !DaDecidere && !Scartata;

    public bool NataComeProposta => CreatoDa is null;

    /// <summary>Oltre i 30 giorni non si ripristina più. Ciò che è stato eliminato con un contenuto ne segue la sorte.</summary>
    public bool DaCancellare(DateTimeOffset adesso) =>
        CancellatoIl is null && EliminatoCon is null or Ritirata or Annullata
        && adesso >= EliminatoIl + PermanenzaEliminati;

    /// <summary>Le sue informazioni, tolte in modo definitivo. Restano solo gli identificativi.</summary>
    public abstract VoceAgenda Svuota(DateTimeOffset adesso);

    public void RichiediModificabile()
    {
        if (Scartata || EliminatoIl is not null)
        {
            throw RegolaViolata.StatoNonCompatibile();
        }
    }
}

public static class VociAgenda
{
    public static T Elimina<T>(this T voce, DateTimeOffset adesso, string? con = null) where T : VoceAgenda =>
        voce.EliminatoIl is not null ? voce : voce with { EliminatoIl = adesso, EliminatoCon = con };

    /// <summary>F-ELI-01. Dopo il ripristino chiesto da una persona, la voce non segue più il contenuto né le rielaborazioni.</summary>
    public static T Ripristina<T>(this T voce) where T : VoceAgenda =>
        voce.EliminatoIl is null ? voce : voce with { EliminatoIl = null, EliminatoCon = null, Toccata = true };

    /// <summary>L'azione della chat annullata si ripete. Non conta come modifica: si può annullare di nuovo.</summary>
    public static T RipetiAzione<T>(this T voce) where T : VoceAgenda =>
        voce.EliminatoIl is null ? voce
        : voce is { EliminatoCon: VoceAgenda.Annullata, CancellatoIl: null } ? voce with { EliminatoIl = null, EliminatoCon = null }
        : throw RegolaViolata.AzioneSuperata();

    /// <summary>F-CHA-05. Se qualcuno l'ha già eliminata non c'è altro da fare.</summary>
    public static T AnnullaAzione<T>(this T voce, DateTimeOffset adesso) where T : VoceAgenda =>
        voce.EliminatoIl is not null ? voce
        : voce.Intatta ? voce.Elimina(adesso, VoceAgenda.Annullata)
        : throw RegolaViolata.AzioneSuperata();

    /// <summary>Il contenuto `contenutoId` è tornato dal cestino.</summary>
    public static T Riporta<T>(this T voce, string contenutoId) where T : VoceAgenda =>
        voce.EliminatoCon == contenutoId ? voce with { EliminatoIl = null, EliminatoCon = null } : voce;

    /// <summary>F-ELI-02: il contenuto non c'è più, la voce confermata resta. La citazione era testo del contenuto.</summary>
    public static T Sciogli<T>(this T voce, string contenutoId) where T : VoceAgenda
    {
        var sciolta = voce.ContenutoId == contenutoId ? voce with { ContenutoId = null, Citazione = null, Impronta = [], Parole = [] } : voce;
        return sciolta is Pagamento { RicevutaContenutoId: var ricevuta } p && ricevuta == contenutoId
            ? (T)(VoceAgenda)(p with { RicevutaContenutoId = null })
            : sciolta;
    }
}

public enum StatoEvento { Proposto, Confermato, Scartato }

public enum TipoEvento { Evento, Scadenza, Promemoria }

public enum Frequenza { Settimana, Mese, Anno }

/// <param name="FinoAl">Ultimo giorno in cui può cominciare una ricorrenza. Nullo se non finisce.</param>
public sealed record Ripetizione(Frequenza Ogni, DateOnly? FinoAl = null);

/// <summary>Giorni e ore sono locali, nel fuso di <see cref="FusoOrario"/> (SPEC 7.5).</summary>
public sealed record Evento : VoceAgenda
{
    public required StatoEvento Stato { get; init; }
    public required TipoEvento Tipo { get; init; }
    public required string Titolo { get; init; }
    public required DateOnly Giorno { get; init; }

    /// <summary>Nulla per l'intera giornata.</summary>
    public TimeOnly? Ora { get; init; }
    public DateOnly? GiornoFine { get; init; }
    public TimeOnly? OraFine { get; init; }
    public string FusoOrario { get; init; } = "Europe/Rome";
    public Ripetizione? Ripetizione { get; init; }
    public IReadOnlyList<string> AreeIds { get; init; } = [];

    public override bool DaDecidere => Stato == StatoEvento.Proposto;

    public override bool Scartata => Stato == StatoEvento.Scartato;

    public override string Nome => Titolo;

    /// <summary>Quanti giorni dopo l'inizio finisce ogni ricorrenza.</summary>
    public int Durata => GiornoFine is { } fine ? Math.Max(0, fine.DayNumber - Giorno.DayNumber) : 0;

    public Evento Decidi(bool conferma, string membroId, DateTimeOffset adesso)
    {
        var stato = conferma ? StatoEvento.Confermato : StatoEvento.Scartato;
        if (!DaDecidere)
        {
            return !NataComeProposta ? throw RegolaViolata.StatoNonCompatibile()
                : Stato == stato ? this : throw new RegolaViolata("gia_deciso");
        }

        RichiediModificabile();
        return this with { Stato = stato, DecisoDa = membroId, DecisoIl = adesso };
    }

    public Evento Riproponi() =>
        !NataComeProposta || EliminatoIl is not null ? throw RegolaViolata.StatoNonCompatibile()
        : DaDecidere ? this
        : this with { Stato = StatoEvento.Proposto, DecisoDa = null, DecisoIl = null, Toccata = true };

    public override VoceAgenda Svuota(DateTimeOffset adesso) => new Evento
    {
        Id = Id,
        FamigliaId = FamigliaId,
        Stato = StatoEvento.Scartato,
        Tipo = Tipo,
        Titolo = "",
        Giorno = default,
        ContenutoId = ContenutoId,
        CreatoIl = CreatoIl,
        Impronta = Impronta,
        Parole = Parole,
        EliminatoIl = EliminatoIl,
        CancellatoIl = adesso,
    };

    /// <summary>
    /// Giorni di inizio delle occorrenze che toccano il periodo, estremi compresi: un evento di più
    /// giorni già cominciato è incluso, con il suo giorno di inizio. Si calcola sempre dalla data iniziale:
    /// il 31 gennaio mensile diventa 28 febbraio e poi torna 31 marzo.
    /// </summary>
    public IEnumerable<DateOnly> Occorrenze(DateOnly dal, DateOnly al)
    {
        for (var n = PrimoIndice(dal.AddDays(-Durata)); ; n++)
        {
            var giorno = Ripetizione?.Ogni switch
            {
                Frequenza.Settimana => Giorno.AddDays(7 * n),
                Frequenza.Mese => Giorno.AddMonths(n),
                Frequenza.Anno => Giorno.AddYears(n),
                _ => Giorno,
            };
            if (giorno > al || giorno > Ripetizione?.FinoAl)
            {
                yield break;
            }

            if (giorno.AddDays(Durata) >= dal)
            {
                yield return giorno;
            }

            if (Ripetizione is null)
            {
                yield break;
            }
        }
    }

    /// <summary>
    /// F-CAL-04: il giorno da mostrare quando non si parla di una ricorrenza precisa. È la prima non ancora finita o, se
    /// sono finite tutte, l'ultima: come nel dettaglio dell'app.
    /// </summary>
    public DateOnly Prossima(DateOnly oggi)
    {
        foreach (var giorno in Occorrenze(oggi, DateOnly.MaxValue))
        {
            return giorno;
        }

        // In un anno ne cade almeno una, qualunque sia la frequenza.
        return Ripetizione?.FinoAl is { } fine ? Occorrenze(fine.AddYears(-1), fine).Append(Giorno).Max() : Giorno;
    }

    private int PrimoIndice(DateOnly dal) => dal <= Giorno
        ? 0
        : Ripetizione?.Ogni switch
        {
            Frequenza.Settimana => (dal.DayNumber - Giorno.DayNumber) / 7,
            Frequenza.Mese => Math.Max(0, ((dal.Year - Giorno.Year) * 12) + dal.Month - Giorno.Month - 1),
            Frequenza.Anno => Math.Max(0, dal.Year - Giorno.Year - 1),
            _ => 0,
        };
}

public enum StatoPagamento { Proposto, DaPagare, Pagato, Scartato }

/// <summary>Come è stata decisa una proposta. Serve a riconoscere chi ripete la stessa decisione.</summary>
public enum EsitoProposta { DaPagare, Pagato, Abbina, Scarta }

public sealed record Pagamento : VoceAgenda
{
    public const string Euro = "EUR";

    public required StatoPagamento Stato { get; init; }
    public string? Fornitore { get; init; }

    /// <summary>Su questo si filtra, si raggruppa e si abbina. Mai vuoto se il fornitore c'è.</summary>
    public string? FornitoreNormalizzato { get; init; }
    public string? Causale { get; init; }
    public required long ImportoCentesimi { get; init; }
    public string Valuta { get; init; } = Euro;
    public DateOnly? Scadenza { get; init; }
    public DateOnly? PeriodoDa { get; init; }
    public DateOnly? PeriodoA { get; init; }

    /// <summary>Una sola, così i totali non contano due volte (SPEC 7.6).</summary>
    public required string AreaId { get; init; }
    public string? RicevutaContenutoId { get; init; }
    public string? PagatoDa { get; init; }

    /// <summary>Giorno del pagamento a Roma.</summary>
    public DateOnly? PagatoIl { get; init; }
    public int? AnnoPagamento { get; init; }
    public int? MesePagamento { get; init; }

    /// <summary>F-PAG-06: il documento è una ricevuta, o dice che è già saldato.</summary>
    public bool PropostoPagato { get; init; }

    /// <summary>Solo di una ricevuta. È la data di pagamento predefinita quando si conferma.</summary>
    public DateOnly? DataDocumento { get; init; }

    public EsitoProposta? Esito { get; init; }

    /// <summary>Su una proposta abbinata: il pagamento che ne ha ricevuto la ricevuta (F-PAG-05).</summary>
    public string? AbbinatoA { get; init; }

    /// <summary>
    /// Il contrario di <see cref="AbbinatoA"/>: la proposta che gli ha dato la ricevuta. Resta finché l'abbinamento non
    /// si annulla, anche se intanto qualcuno corregge il pagamento.
    /// </summary>
    public string? AbbinatoCon { get; init; }

    /// <summary>Falso appena una persona corregge chi o quando, o toglie il "pagato": da lì vale la sua scelta.</summary>
    public bool PagatoConAbbinamento { get; init; }

    public override bool DaDecidere => Stato == StatoPagamento.Proposto;

    public override bool Scartata => Stato == StatoPagamento.Scartato;

    public override string Nome => Causale ?? Fornitore ?? "";

    public override bool Intatta => base.Intatta && Stato == StatoPagamento.DaPagare && RicevutaContenutoId is null && AbbinatoCon is null;

    /// <summary>F-PAG-03: calcolato, mai salvato.</summary>
    public bool InRitardo(DateOnly oggi) => Stato == StatoPagamento.DaPagare && Scadenza < oggi;

    /// <summary>[A] SPEC 7.6: quanto può essere vecchio, all'arrivo della ricevuta, un pagamento già segnato pagato a mano.</summary>
    public const int GiorniPagatoAMano = 60;

    /// <summary>
    /// F-PAG-05: solo una ricevuta si abbina. Due bollette uguali di mesi diversi sono due pagamenti. Un pagamento già
    /// segnato pagato a mano aspetta solo la ricevuta; se è nato lui stesso da una ricevuta, ce l'ha già.
    /// </summary>
    public bool SiAbbinaA(Pagamento altro) =>
        DaDecidere && PropostoPagato && EliminatoIl is null && ContenutoId is not null && FornitoreNormalizzato is not null
        && altro is { EliminatoIl: null, RicevutaContenutoId: null }
        && (altro.Stato == StatoPagamento.DaPagare || (altro is { Stato: StatoPagamento.Pagato, PropostoPagato: false, PagatoConAbbinamento: false } && PagatoDaPoco(altro)))
        && altro.Id != Id && altro.ContenutoId != ContenutoId
        && altro.FornitoreNormalizzato == FornitoreNormalizzato && altro.ImportoCentesimi == ImportoCentesimi && altro.Valuta == Valuta;

    /// <summary>Si conta dall'arrivo della ricevuta: ciò che si propone non cambia mentre la proposta aspetta.</summary>
    private bool PagatoDaPoco(Pagamento altro) => altro.PagatoIl?.AddDays(GiorniPagatoAMano) >= DateOnly.FromDateTime(CreatoIl.UtcDateTime);

    /// <summary>
    /// Falso se è ancora da decidere, vero se questa stessa decisione è già stata presa.
    /// </summary>
    /// <exception cref="RegolaViolata">`gia_deciso` se ne è stata presa un'altra.</exception>
    public bool GiaDeciso(EsitoProposta esito) =>
        !DaDecidere && (!NataComeProposta ? throw RegolaViolata.StatoNonCompatibile()
            : Esito == esito ? true : throw new RegolaViolata("gia_deciso"));

    public Pagamento ConfermaDaPagare(string membroId, DateTimeOffset adesso) =>
        Decidi(EsitoProposta.DaPagare, membroId, adesso) with { Stato = StatoPagamento.DaPagare };

    public Pagamento ConfermaPagato(string membroId, DateTimeOffset adesso, string pagatoDa, DateOnly pagatoIl) =>
        Decidi(EsitoProposta.Pagato, membroId, adesso).Paga(pagatoDa, pagatoIl);

    public Pagamento Scarta(string membroId, DateTimeOffset adesso) =>
        Decidi(EsitoProposta.Scarta, membroId, adesso) with { Stato = StatoPagamento.Scartato };

    /// <summary>
    /// F-PAG-05. I due pagamenti vanno salvati nella stessa transazione. Se l'altro è già pagato riceve solo la
    /// ricevuta: chi e quando restano com'erano, anche annullando.
    /// </summary>
    public (Pagamento Proposta, Pagamento Abbinato) Abbina(Pagamento altro, string membroId, DateTimeOffset adesso, string pagatoDa, DateOnly pagatoIl) =>
        SiAbbinaA(altro)
            ? (Decidi(EsitoProposta.Abbina, membroId, adesso) with { Stato = StatoPagamento.Scartato, AbbinatoA = altro.Id },
                altro.Stato == StatoPagamento.Pagato
                    ? altro with { RicevutaContenutoId = ContenutoId, AbbinatoCon = Id }
                    : altro.Paga(pagatoDa, pagatoIl) with { RicevutaContenutoId = ContenutoId, AbbinatoCon = Id, PagatoConAbbinamento = true })
            : throw RegolaViolata.StatoNonCompatibile();

    /// <summary>Annulla la decisione. Un abbinamento va annullato anche sull'altro pagamento.</summary>
    public Pagamento Riproponi() =>
        !NataComeProposta || EliminatoIl is not null ? throw RegolaViolata.StatoNonCompatibile()
        : DaDecidere ? this
        : NonPagato() with { Stato = StatoPagamento.Proposto, DecisoDa = null, DecisoIl = null, Esito = null, AbbinatoA = null, AbbinatoCon = null, Toccata = true };

    /// <summary>
    /// Toglie ciò che era venuto dall'abbinamento con `proposta`, e solo quello: se nel frattempo una persona ha
    /// cambiato la ricevuta, chi ha pagato o quando, la sua scelta resta.
    /// </summary>
    public Pagamento SciogliAbbinamento(Pagamento proposta)
    {
        if (AbbinatoCon != proposta.Id)
        {
            return this;
        }

        var senza = this with { AbbinatoCon = null, RicevutaContenutoId = RicevutaContenutoId == proposta.ContenutoId ? null : RicevutaContenutoId };
        return PagatoConAbbinamento ? senza.NonPagato() with { Stato = StatoPagamento.DaPagare } : senza;
    }

    /// <summary>F-PAG-04, anche per correggere chi e quando. Una proposta si conferma, non si segna.</summary>
    public Pagamento SegnaPagato(string membroId, DateOnly giorno)
    {
        RichiediConfermato();
        return Stato == StatoPagamento.Pagato && PagatoDa == membroId && PagatoIl == giorno ? this : Paga(membroId, giorno);
    }

    public Pagamento AnnullaPagato()
    {
        RichiediConfermato();
        return Stato == StatoPagamento.DaPagare ? this : NonPagato() with { Stato = StatoPagamento.DaPagare };
    }

    /// <summary>F-PAG-05. Con nullo la toglie. Non cambia lo stato.</summary>
    public Pagamento ConRicevuta(string? contenutoId)
    {
        RichiediConfermato();
        return this with { RicevutaContenutoId = contenutoId };
    }

    public override VoceAgenda Svuota(DateTimeOffset adesso) => new Pagamento
    {
        Id = Id,
        FamigliaId = FamigliaId,
        Stato = StatoPagamento.Scartato,
        ImportoCentesimi = 0,
        AreaId = "",
        ContenutoId = ContenutoId,
        CreatoIl = CreatoIl,
        Impronta = Impronta,
        EliminatoIl = EliminatoIl,
        CancellatoIl = adesso,
    };

    private Pagamento Decidi(EsitoProposta esito, string membroId, DateTimeOffset adesso) =>
        DaDecidere && EliminatoIl is null
            ? this with { Esito = esito, DecisoDa = membroId, DecisoIl = adesso }
            : throw RegolaViolata.StatoNonCompatibile();

    private Pagamento Paga(string membroId, DateOnly giorno) => this with
    {
        Stato = StatoPagamento.Pagato,
        PagatoDa = membroId,
        PagatoIl = giorno,
        AnnoPagamento = giorno.Year,
        MesePagamento = giorno.Month,
        PagatoConAbbinamento = false,
    };

    private Pagamento NonPagato() => this with { PagatoDa = null, PagatoIl = null, AnnoPagamento = null, MesePagamento = null, PagatoConAbbinamento = false };

    private void RichiediConfermato()
    {
        if (!Confermata || EliminatoIl is not null)
        {
            throw RegolaViolata.StatoNonCompatibile();
        }
    }
}

/// <param name="Al">Compreso.</param>
public sealed record Periodo(DateOnly Dal, DateOnly Al)
{
    public static Periodo Di(int anno, int? mese) => mese is { } m
        ? new(new DateOnly(anno, m, 1), UltimoDelMese(anno, m))
        : new(new DateOnly(anno, 1, 1), new DateOnly(anno, 12, 31));

    /// <summary>
    /// SPEC 7.6, l'unico punto che lo decide. Un anno si confronta con quello prima, un mese con il mese prima. Se
    /// il periodo è ancora in corso si confrontano gli stessi giorni, da quello iniziale fino a `oggi`; un giorno
    /// che là non esiste (29 febbraio, 31) diventa l'ultimo del mese. Finito, si confronta per intero, anche se la
    /// lunghezza è diversa.
    /// </summary>
    public static Periodo Precedente(int anno, int? mese, DateOnly oggi) => Precedente(Di(anno, mese), mese is null, oggi);

    /// <summary>Per un periodo qualsiasi, un anno o un mese prima.</summary>
    /// <param name="oggi">Nullo se si guarda alle scadenze: quelle future ci sono già, e il periodo si confronta per intero.</param>
    public static Periodo Precedente(Periodo attuale, bool anno, DateOnly? oggi)
    {
        DateOnly Prima(DateOnly giorno) => anno ? giorno.AddYears(-1) : giorno.AddMonths(-1);
        var al = Prima(attuale.Al);
        return new Periodo(
            Prima(attuale.Dal),
            oggi is { } giorno && giorno >= attuale.Dal && giorno <= attuale.Al ? Prima(giorno)
            : attuale.Dal < attuale.Al && attuale.Al == UltimoDelMese(attuale.Al.Year, attuale.Al.Month) ? UltimoDelMese(al.Year, al.Month)
            : al);
    }

    private static DateOnly UltimoDelMese(int anno, int mese) => new(anno, mese, DateTime.DaysInMonth(anno, mese));
}
