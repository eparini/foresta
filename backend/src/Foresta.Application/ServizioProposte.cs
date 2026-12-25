using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Foresta.Domain;

namespace Foresta.Application;

/// <summary>Un evento trovato in un contenuto. Valori e riscontri nel testo li ha già controllati il chiamante.</summary>
/// <param name="Citazione">Il punto del testo da cui viene, ritrovato dal codice e non dettato dal modello.</param>
/// <param name="DataCerta">Falso se la data è stata dedotta.</param>
public sealed record PropostaEvento(NuovoEvento Dati, string? Citazione, bool DataCerta);

/// <param name="Dati">Senza `Pagato`: quello lo decide chi conferma.</param>
/// <param name="GiaPagato">F-PAG-06: è una ricevuta, o il documento dice che è già saldato.</param>
/// <param name="DataDocumento">Solo di una ricevuta: diventa la data di pagamento se chi conferma non ne sceglie un'altra.</param>
public sealed record PropostaPagamento(
    NuovoPagamento Dati, string? Citazione, bool DataCerta, string Valuta = Pagamento.Euro, bool GiaPagato = false, DateOnly? DataDocumento = null);

/// <param name="Rifiutate">Proposte con valori impossibili: non sono entrate nei dati.</param>
public sealed record EsitoProposte(int Create, int Aggiornate, int Ritirate, int Rifiutate);

/// <summary>
/// Le proposte che nascono da un contenuto (F-CAL-03, F-PAG-02). Per il worker: si può ripetere quante volte si
/// vuole, anche con un risultato diverso. Ciò che una persona ha modificato, deciso o eliminato non cambia e non
/// torna; le altre proposte diventano quelle dell'ultima elaborazione.
/// </summary>
public sealed class ServizioProposte(IDeposito deposito, IRicercaAgenda ricerca, Etichette etichette, Collegati collegati, TimeProvider orologio)
{
    /// <summary>
    /// Per tipo, come gli eventi di SPEC 8.3. Crearne altrettante e ritirare quelle di prima riempie giusto una
    /// transazione di Cosmos DB, che ha 100 operazioni.
    /// </summary>
    public const int Massimo = 50;

    /// <summary>L'identificativo viene dal contenuto e dal posto, che di norma è la posizione nell'elenco.</summary>
    public static string IdDi<T>(string contenutoId, int posizione) where T : VoceAgenda =>
        Identificativo.DaChiave($"{contenutoId}:{(typeof(T) == typeof(Evento) ? "evento" : "pagamento")}:{posizione}");

    /// <summary>
    /// Da scrivere nella stessa transazione che cambia il contenuto: se poi <see cref="Allinea(string, string, CancellationToken)"/>
    /// non riesce, lo fa il job.
    /// </summary>
    /// <param name="nuova">Ciò che ha trovato l'elaborazione appena finita. Nulla se è una persona ad aver corretto il contenuto.</param>
    internal async Task<Scrittura> Segna(string famigliaId, string contenutoId, Estratto? nuova, CancellationToken annulla)
    {
        var id = EstrazioneContenuto.IdDi(contenutoId);
        var attuale = await deposito.Leggi<EstrazioneContenuto>(famigliaId, id, annulla);
        var segnata = (attuale?.Valore ?? new EstrazioneContenuto { Id = id, FamigliaId = famigliaId, ContenutoId = contenutoId }) with { DaAllineareDal = orologio.GetUtcNow() };
        segnata = nuova is null ? segnata : segnata with { Eventi = nuova.Eventi, Pagamento = nuova.Pagamento };
        return attuale is null ? new Scrittura.Crea(segnata) : new Scrittura.Sostituisci(segnata, attuale.Etag);
    }

    /// <summary>
    /// Per un contenuto catalogato prima che nascessero le proposte: si crea il pagamento da ciò che è già estratto,
    /// senza richiamare il modello. Gli eventi non erano stati conservati.
    /// </summary>
    /// <returns>Falso se nel frattempo ci ha pensato qualcun altro.</returns>
    internal async Task<bool> Recupera(string famigliaId, string contenutoId, CancellationToken annulla)
    {
        if (await deposito.Leggi<EstrazioneContenuto>(famigliaId, EstrazioneContenuto.IdDi(contenutoId), annulla) is not null)
        {
            return false;
        }

        try
        {
            await deposito.Scrivi(famigliaId, [await Segna(famigliaId, contenutoId, null, annulla)], annulla);
        }
        catch (ConflittoScrittura)
        {
            return false;
        }

        await Allinea(famigliaId, contenutoId, annulla);
        return true;
    }

    /// <summary>
    /// Porta le proposte a corrispondere al contenuto com'è adesso, con le correzioni delle persone. Se il contenuto è
    /// nel cestino le nasconde, e il segno resta: si riprende quando viene ripristinato.
    /// </summary>
    public Task Allinea(string famigliaId, string contenutoId, CancellationToken annulla)
    {
        var ripetuta = false;
        return Ripetizioni.SuConflitto(async () =>
        {
            // Il segno si legge per primo e si toglie per ultimo: se intanto il contenuto è cambiato ancora si ricomincia,
            // anche se chi l'ha cambiato ha già finito. Le proposte appena scritte potrebbero essere quelle di prima.
            var segno = await deposito.Leggi<EstrazioneContenuto>(famigliaId, EstrazioneContenuto.IdDi(contenutoId), annulla);
            if (segno is null || (segno.Valore.DaAllineareDal is null && !ripetuta))
            {
                return false;
            }

            ripetuta = true;
            var contenuto = (await deposito.Leggi<Contenuto>(famigliaId, contenutoId, annulla))?.Valore;
            if (contenuto is not { EliminatoIl: null })
            {
                // Chi le stava salvando può essersi interrotto dopo che l'eliminazione aveva già finito.
                await collegati.Allinea(famigliaId, contenutoId, annulla);
                return false;
            }

            if (contenuto.Stato == StatoContenuto.InElaborazione)
            {
                // Lo fa l'elaborazione quando finisce: il contenuto non ha ancora ciò che ha trovato.
                return false;
            }

            await Allinea(contenuto, new Estratto(segno.Valore.Eventi ?? [], segno.Valore.Pagamento), annulla);
            await deposito.Scrivi(famigliaId, [new Scrittura.Sostituisci(segno.Valore with { DaAllineareDal = null }, segno.Etag)], annulla);
            return true;
        });
    }

    /// <summary>
    /// Le proposte prima che il contenuto sia salvato (SPEC 8.1, passo 7). Il segno si scrive per primo: se il worker
    /// si interrompe e intanto il contenuto è finito nel cestino, il messaggio ripetuto si scarta e resta solo il job.
    /// </summary>
    /// <remarks>
    /// Chi non ha più la presa non deve scrivere nulla: un altro può aver già finito, con un testo diverso. Il segno
    /// si scrive insieme al contenuto, che resta uguale, solo per il suo ETag: se nel frattempo è cambiato si ricomincia
    /// dal controllo. Eventi e pagamenti stanno in altri contenitori, dove una scrittura può sempre arrivare tardi:
    /// per questo si ricontrolla dopo, e chi è stato superato rimette le proposte di chi ha finito.
    /// </remarks>
    /// <param name="applica">I risultati sul contenuto com'è adesso.</param>
    internal async Task Anticipa(string famigliaId, string contenutoId, string presa, Func<Contenuto, Contenuto> applica, Estratto estratto, CancellationToken annulla)
    {
        var contenuto = await Ripetizioni.SuConflitto(async () =>
        {
            if (await deposito.Leggi<Contenuto>(famigliaId, contenutoId, annulla) is not { } letto || !letto.Valore.PresoDa(presa))
            {
                return null;
            }

            await deposito.Scrivi(famigliaId, [new Scrittura.Sostituisci(letto.Valore, letto.Etag), await Segna(famigliaId, contenutoId, estratto, annulla)], annulla);
            return letto.Valore;
        });
        if (contenuto is null)
        {
            return;
        }

        try
        {
            await Allinea(applica(contenuto), estratto, annulla, c => c.PresoDa(presa));
        }
        finally
        {
            if (await deposito.Leggi<Contenuto>(famigliaId, contenutoId, annulla) is not { } adesso || !adesso.Valore.PresoDa(presa))
            {
                await Riallinea(famigliaId, contenutoId, annulla);
            }
        }
    }

    /// <summary>Rimette il segno, così se si interrompe finisce il job, e ricomincia dall'estrazione salvata.</summary>
    private async Task Riallinea(string famigliaId, string contenutoId, CancellationToken annulla)
    {
        await Ripetizioni.SuConflitto(async () =>
        {
            // Se non c'è, il contenuto è stato cancellato: non deve rinascere.
            if (await deposito.Leggi<EstrazioneContenuto>(famigliaId, EstrazioneContenuto.IdDi(contenutoId), annulla) is { } segno)
            {
                await deposito.Scrivi(famigliaId, [new Scrittura.Sostituisci(segno.Valore with { DaAllineareDal = orologio.GetUtcNow() }, segno.Etag)], annulla);
            }

            return true;
        });
        await Allinea(famigliaId, contenutoId, annulla);
    }

    private Task<EsitoProposte> Allinea(Contenuto contenuto, Estratto estratto, CancellationToken annulla, Func<Contenuto, bool>? finche = null)
    {
        var (eventi, pagamenti) = estratto.Proposte(contenuto);
        return Allinea(contenuto.FamigliaId, contenuto.Id, eventi, pagamenti, annulla, finche);
    }

    /// <summary>Tutte le proposte del contenuto: quelle che non ci sono più si ritirano.</summary>
    /// <param name="finche">Quando non vale più non si scrive altro.</param>
    public async Task<EsitoProposte> Allinea(
        string famigliaId, string contenutoId, IReadOnlyList<PropostaEvento> eventi, IReadOnlyList<PropostaPagamento> pagamenti, CancellationToken annulla,
        Func<Contenuto, bool>? finche = null)
    {
        ArgumentOutOfRangeException.ThrowIfGreaterThan(eventi.Count, Massimo);
        ArgumentOutOfRangeException.ThrowIfGreaterThan(pagamenti.Count, Massimo);
        var persone = await etichette.PersoneAttive(famigliaId, annulla);
        var aree = await etichette.AreeAttive(famigliaId, annulla);
        var adesso = orologio.GetUtcNow();
        var rifiutate = 0;

        var esitoEventi = await Allinea(famigliaId, contenutoId, Valide(eventi, p =>
        {
            var e = (p.Dati with { Titolo = Riscontri.Riga(p.Dati.Titolo, 200) }).Convalida(famigliaId, adesso);
            return e with
            {
                Stato = StatoEvento.Proposto,
                ContenutoId = contenutoId,
                Citazione = Citazione(p.Citazione),
                DataCerta = p.DataCerta,
                PersoneIds = [.. e.PersoneIds.Where(persone.Contains).Distinct()],
                AreeIds = [.. e.AreeIds.Where(aree.Contains).Distinct()],
                Impronta = Impronta(Riscontri.Normalizza(e.Titolo), e.Giorno, e.Ora),
                Parole = Parole(contenutoId, e.Titolo),
            };
        }), finche, annulla);
        var esitoPagamenti = await Allinea(famigliaId, contenutoId, Valide(pagamenti, p =>
        {
            var dati = p.Dati with { Fornitore = Riga(p.Dati.Fornitore), Causale = Riga(p.Dati.Causale), Pagato = null };
            var d = p.Valuta.Length == 3 && p.Valuta.All(char.IsAsciiLetterUpper) ? dati.Convalida(famigliaId, adesso) : throw new DatiNonValidi("valuta", "Codice sconosciuto");
            return d with
            {
                Stato = StatoPagamento.Proposto,
                Valuta = p.Valuta,
                ContenutoId = contenutoId,
                Citazione = Citazione(p.Citazione),
                DataCerta = p.DataCerta,
                PersoneIds = [.. d.PersoneIds.Where(persone.Contains).Distinct()],
                AreaId = aree.Contains(d.AreaId) ? d.AreaId : Area.IdAltro,
                PropostoPagato = p.GiaPagato,
                DataDocumento = p.GiaPagato && p.DataDocumento is { } giorno && DateAmmesse.Contiene(giorno.Year) && giorno <= Roma.Giorno(adesso) ? giorno : null,
                Impronta = Impronta(d.FornitoreNormalizzato, $"{d.ImportoCentesimi} {p.Valuta}", d.Scadenza),
            };
        }), finche, annulla);

        return new EsitoProposte(
            esitoEventi.Create + esitoPagamenti.Create, esitoEventi.Aggiornate + esitoPagamenti.Aggiornate, esitoEventi.Ritirate + esitoPagamenti.Ritirate, rifiutate);

        List<(int Posizione, T Voce)> Valide<P, T>(IReadOnlyList<P> proposte, Func<P, T> converti)
        {
            var valide = new List<(int, T)>();
            foreach (var (posizione, proposta) in proposte.Index())
            {
                try
                {
                    valide.Add((posizione, converti(proposta)));
                }
                catch (DatiNonValidi)
                {
                    rifiutate++;
                }
            }

            return valide;
        }

        static string? Riga(string? testo) => testo is null || Riscontri.Riga(testo, 200) is not { Length: > 0 } riga ? null : riga;

        static string? Citazione(string? testo) => testo is null ? null : Riscontri.Riga(testo, 500);

        string[] Impronta(params object?[] parti) => [.. parti.Select(p => Hash(contenutoId, p))];
    }

    private static string Hash(string contenutoId, object? valore) =>
        Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes($"{contenutoId}|{Convert.ToString(valore, CultureInfo.InvariantCulture)}")))[..16];

    /// <summary>Senza parole vuote né numeri, e senza badare a singolare e plurale.</summary>
    private static IReadOnlyList<string> Parole(string contenutoId, string titolo) =>
        [.. TerminiRicerca.Di(Riscontri.Normalizza(titolo)).Where(p => p.Any(char.IsLetter)).Select(TerminiRicerca.Radice).Distinct().Select(p => Hash(contenutoId, p))];

    private async Task<(int Create, int Aggiornate, int Ritirate)> Allinea<T>(
        string famigliaId, string contenutoId, IReadOnlyList<(int Posizione, T Voce)> nuove, Func<Contenuto, bool>? finche, CancellationToken annulla) where T : VoceAgenda
    {
        var (salvate, esito) = await Ripetizioni.SuConflitto<(List<T>?, (int, int, int))>(async () =>
        {
            if (await deposito.Leggi<Contenuto>(famigliaId, contenutoId, annulla) is not { Valore: { EliminatoIl: null } attuale })
            {
                return (null, (0, 0, 0));
            }

            if (finche?.Invoke(attuale) == false)
            {
                return ([], (0, 0, 0));
            }

            var esistenti = (await ricerca.Di<T>(famigliaId, contenutoId, annulla))
                .Where(v => v.Valore.ContenutoId == contenutoId && v.Valore.NataComeProposta).ToDictionary(v => v.Valore.Id);
            var scritture = new List<(T Voce, string? Etag)>();
            var ritirate = 0;
            foreach (var (voce, salvata) in Assegna(contenutoId, nuove, esistenti))
            {
                if (salvata is null)
                {
                    scritture.Add((voce, null));
                }
                else if (!DiPersone(salvata.Valore) && !Uguali(voce with { Id = salvata.Valore.Id, CreatoIl = salvata.Valore.CreatoIl }, salvata.Valore))
                {
                    scritture.Add((voce with { Id = salvata.Valore.Id, CreatoIl = salvata.Valore.CreatoIl }, salvata.Etag));
                }

                if (salvata is not null)
                {
                    esistenti.Remove(salvata.Valore.Id);
                }
            }

            foreach (var superata in esistenti.Values.Where(v => !DiPersone(v.Valore) && v.Valore.EliminatoIl is null))
            {
                scritture.Add((superata.Valore.Elimina(orologio.GetUtcNow(), VoceAgenda.Ritirata), superata.Etag));
                ritirate++;
            }

            if (scritture.Count > 0)
            {
                await deposito.Scrivi(
                    famigliaId, [.. scritture.Select(s => s.Etag is { } etag ? (Scrittura)new Scrittura.Sostituisci(s.Voce, etag) : new Scrittura.Crea(s.Voce))], annulla);
            }

            var create = scritture.Count(s => s.Etag is null);
            return (scritture.Select(s => s.Voce).ToList(), (create, scritture.Count - create - ritirate, ritirate));
        });

        if (salvate is not { Count: 0 })
        {
            // Mentre si salvava, il contenuto può essere stato eliminato o un membro rimosso. Se era già eliminato, un
            // tentativo precedente può essersi interrotto proprio qui.
            if (await deposito.Leggi<Contenuto>(famigliaId, contenutoId, CancellationToken.None) is not { Valore.EliminatoIl: null })
            {
                await collegati.Allinea(famigliaId, contenutoId, CancellationToken.None);
            }

            foreach (var voce in (salvate ?? []).Where(v => v.PersoneIds.Count > 0))
            {
                await etichette.Ricontrolla(new Documento<T>(voce, ""), CancellationToken.None);
            }
        }

        return esito;
    }

    /// <summary>
    /// A quale proposta già salvata corrisponde ognuna di quelle nuove, o nessuna se è da creare. Prima quelle che
    /// dicono lo stesso, ovunque siano: in un testo cambiato un evento può scivolare di posto. Poi quelle in cui è
    /// cambiato il titolo o il giorno, ma non tutti e due (fornitore e importo per i pagamenti): il modello può aver
    /// scelto altre parole, o qualcuno ha corretto la data. Altrimenti è un'altra voce e prende un posto libero, anche
    /// se al suo c'è una proposta già decisa: non deve sparire con quella.
    /// </summary>
    /// <remarks>
    /// Con un evento su cui una persona ha già scelto si è più severi, perché corrispondergli vuol dire non mostrarsi.
    /// In un altro giorno è sempre un evento nuovo: una riunione scartata non nasconde la successiva. Nello stesso
    /// giorno, con un altro titolo, è lo stesso solo se i titoli hanno in comune una parola significativa.
    /// </remarks>
    private static List<(T Voce, Documento<T>? Attuale)> Assegna<T>(
        string contenutoId, IReadOnlyList<(int Posizione, T Voce)> nuove, IReadOnlyDictionary<string, Documento<T>> esistenti) where T : VoceAgenda
    {
        var prese = new HashSet<string>();
        var scelte = new Documento<T>?[nuove.Count];
        Cerca((nuova, salvata, _) => nuova.Impronta.SequenceEqual(salvata.Impronta));
        Cerca((nuova, salvata, _) => Uguale(nuova, salvata, 0) && (!Scelto(salvata) || Uguale(nuova, salvata, 1)));

        // Fuori posto il giorno o l'importo non bastano: due cose diverse possono averlo uguale.
        Cerca((nuova, salvata, suoPosto) => suoPosto && Uguale(nuova, salvata, 1) && (!Scelto(salvata) || ParoleDi(salvata).Intersect(nuova.Parole).Any()));

        var assegnate = new List<(T, Documento<T>?)>();
        var libero = nuove.Count == 0 ? 0 : nuove.Max(n => n.Posizione) + 1;
        foreach (var (i, (posizione, voce)) in nuove.Index())
        {
            var id = scelte[i]?.Valore.Id ?? IdDi<T>(contenutoId, posizione);
            while (scelte[i] is null && esistenti.ContainsKey(id))
            {
                id = IdDi<T>(contenutoId, libero++);
            }

            assegnate.Add((voce with { Id = id }, scelte[i]));
        }

        return assegnate;

        void Cerca(Func<T, T, bool, bool> corrisponde)
        {
            foreach (var (i, (posizione, voce)) in nuove.Index())
            {
                var propria = IdDi<T>(contenutoId, posizione);
                if (scelte[i] is null && esistenti.Values.Where(v => !prese.Contains(v.Valore.Id) && corrisponde(voce, v.Valore, v.Valore.Id == propria))
                    .OrderByDescending(v => v.Valore.Id == propria).ThenBy(v => v.Valore.Id, StringComparer.Ordinal).FirstOrDefault() is { } trovata)
                {
                    scelte[i] = trovata;
                    prese.Add(trovata.Valore.Id);
                }
            }
        }

        static bool Scelto(T voce) => voce is Evento && DiPersone(voce);

        // Le proposte salvate prima che le parole si conservassero hanno ancora il titolo, se non sono state cancellate.
        IReadOnlyList<string> ParoleDi(T voce) => voce is Evento { Parole.Count: 0 } evento ? Parole(contenutoId, evento.Titolo) : voce.Parole;

        static bool Uguale(T a, T b, int parte) => a.Impronta.Count > parte && b.Impronta.Count > parte && a.Impronta[parte] == b.Impronta[parte];
    }

    /// <summary>Una persona l'ha vista e ha scelto: non si tocca più.</summary>
    private static bool DiPersone(VoceAgenda voce) =>
        !voce.DaDecidere || voce.Toccata || voce.CancellatoIl is not null || (voce.EliminatoIl is not null && voce.EliminatoCon != VoceAgenda.Ritirata);

    /// <summary>Riscrivere una proposta uguale farebbe fallire la decisione di chi la sta guardando.</summary>
    private static bool Uguali<T>(T a, T b) => JsonSerializer.Serialize(a) == JsonSerializer.Serialize(b);
}
