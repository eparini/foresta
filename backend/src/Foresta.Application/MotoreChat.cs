using System.Globalization;
using Foresta.Domain;

namespace Foresta.Application;

/// <summary>Eventi di `inviaMessaggio`, nell'ordine del contratto.</summary>
public abstract record EventoChat
{
    public sealed record Inizio(string DomandaId, string RispostaId) : EventoChat;

    /// <summary>Solo il nome, mai i parametri.</summary>
    public sealed record Strumento(string Nome) : EventoChat;

    public sealed record Testo(string Pezzo) : EventoChat;

    /// <param name="Contenuto">Nullo se non è più disponibile.</param>
    public sealed record Fonte(FonteMessaggio Citata, Contenuto? Contenuto) : EventoChat;

    public sealed record Azione(AzioneMostrata Mostrata) : EventoChat;

    public sealed record Fine(MessaggioChat Messaggio, Citati Citati) : EventoChat;

    public sealed record Errore(string Codice) : EventoChat;
}

/// <summary>Per i log: nessun testo. I costi sono in milionesimi di euro.</summary>
/// <param name="Codice">Nullo se la risposta è riuscita.</param>
/// <param name="Motivo">Codice del fornitore o tipo dell'errore.</param>
public sealed record EsitoChat(
    string? Codice, string? Motivo, int Giri, int Strumenti, int StrumentiRifiutati, long Token, long Costo, long CostoPossibile,
    int Letti, int VociLette, int Fonti, int FontiScartate, int Voci, int VociScartate, bool EvidenzaScartata, int Azioni, int DaConfermare);

/// <summary>
/// Prepara una risposta (F-CHA-01, F-CHA-02, SPEC 8.5). Il modello sceglie che cosa cercare e come scriverlo; nucleo,
/// limiti, fonti ed evidenza li decide il codice.
/// </summary>
public sealed class MotoreChat(
    IModelloChat modello,
    StrumentiChat strumenti,
    StrumentiAzioni scrittura,
    ServizioAzioni azioni,
    ServizioConversazioni conversazioni,
    IDeposito deposito,
    BudgetAi budget,
    ImpostazioniChat impostazioni,
    TimeProvider orologio)
{
    private const int FontiMassime = 20;
    private const int TentativiSalvataggio = 3;
    internal static readonly string[] Giorni = ["domenica", "lunedì", "martedì", "mercoledì", "giovedì", "venerdì", "sabato"];

    /// <summary>Ciò che si accumula mentre si prepara la risposta: serve ai log anche se non riesce.</summary>
    private sealed class Lavoro(ContoAi conto)
    {
        public ContoAi Conto { get; } = conto;
        public List<PezzoLetto> Letti { get; } = [];
        public List<VoceLetta> VociLette { get; } = [];
        public List<SommaLetta> Somme { get; } = [];
        public List<AzioneChat> Azioni { get; } = [];

        /// <summary>Gli esiti di ciò che si è già scritto: un modello che ripete la stessa chiamata non scrive due volte.</summary>
        public Dictionary<(string Nome, string Argomenti), EsitoStrumento> Scritte { get; } = [];

        /// <summary>Il testo di un contenuto, o ciò che ne deriva, è nel contesto del modello (SPEC 8.6).</summary>
        public bool TestoDiContenuti { get; set; }
        public int Giri { get; set; }
        public int Strumenti { get; set; }
        public int Rifiutati { get; set; }
        public long Token { get; set; }
        public long CostoRicerche { get; set; }
        public long PossibileRicerche { get; set; }
        public int Fonti { get; set; }
        public int FontiScartate { get; set; }
        public int Voci { get; set; }
        public int VociScartate { get; set; }
        public bool EvidenzaScartata { get; set; }

        public EsitoChat Esito(string? codice, string? motivo) => new(
            codice, motivo, Giri, Strumenti, Rifiutati, Token, Conto.Totale + CostoRicerche, Conto.Possibile + PossibileRicerche,
            Letti.Select(l => l.Contenuto.Id).Distinct().Count(), VociViste(this).Count, Fonti, FontiScartate, Voci, VociScartate, EvidenzaScartata,
            Azioni.Count, Azioni.Count(a => a.Stato == StatoAzione.DaConfermare));
    }

    /// <summary>Prima di salvare una domanda: che si possa almeno iniziare a rispondere.</summary>
    /// <exception cref="TettoSuperato" />
    /// <exception cref="RegolaViolata">`chat_non_disponibile`.</exception>
    public async Task Ammetti(Chiamante chi, string testo, CancellationToken annulla)
    {
        if (!modello.Disponibile)
        {
            throw new RegolaViolata("chat_non_disponibile");
        }

        var minima = new RichiestaChat(new ContestoChat("", "", [], []), [new TurnoChat.Persona(testo)], false);
        await budget.Verifica(chi.FamigliaId, modello.Stima(minima), annulla);
    }

    /// <summary>
    /// Non dipende dalla connessione di chi ha chiesto: finisce e salva comunque. Non lancia eccezioni: ogni errore
    /// diventa un evento e un messaggio salvato.
    /// </summary>
    /// <param name="emetti">Non deve bloccare né fallire.</param>
    /// <param name="spegnimento">Il server si sta fermando e non può più aspettare.</param>
    public async Task<EsitoChat> Rispondi(Chiamante chi, DomandaAccolta accolta, Action<EventoChat> emetti, CancellationToken spegnimento)
    {
        var lavoro = new Lavoro(new ContoAi(budget));
        emetti(new EventoChat.Inizio(accolta.Domanda.Id, accolta.Risposta.Id));
        MessaggioChat conclusa;
        string? motivo = null;
        if (accolta.Ripetuta)
        {
            conclusa = accolta.Risposta;
        }
        else
        {
            using var tempo = new CancellationTokenSource(impostazioni.TempoMassimo, orologio);
            using var limite = CancellationTokenSource.CreateLinkedTokenSource(tempo.Token, spegnimento);
            try
            {
                conclusa = await Prepara(chi, accolta, lavoro, emetti, limite.Token);
            }
            catch (Exception e)
            {
                (var codice, motivo) = e switch
                {
                    TettoSuperato => ("tetto_ai_raggiunto", null),
                    ServizioNonDisponibile s => ("chat_non_disponibile", s.Motivo),
                    RichiestaRifiutata r => ("chat_non_disponibile", r.Motivo),
                    RispostaNonValida r => ("chat_non_disponibile", $"risposta_non_valida {r.Message}"),
                    RegolaViolata r => (r.Codice, null),
                    OperationCanceledException when spegnimento.IsCancellationRequested => ("errore_interno", "spegnimento"),
                    OperationCanceledException when tempo.IsCancellationRequested => ("chat_non_disponibile", "tempo_scaduto"),
                    _ => ("errore_interno", e.GetType().Name),
                };

                // Una parte del testo può essere già stata mostrata: anche ciò che la persona scrive dopo può derivarne.
                conclusa = accolta.Risposta.Fallito(codice) with { Visti = Visti(lavoro), VociViste = VociViste(lavoro) };
            }

            if (await Salva(conclusa) is { } errore)
            {
                emetti(new EventoChat.Errore(errore.Codice));
                return lavoro.Esito(errore.Codice, errore.Motivo ?? motivo);
            }
        }

        if (conclusa.Stato == StatoMessaggio.Errore)
        {
            emetti(new EventoChat.Errore(conclusa.CodiceErrore!));
            return lavoro.Esito(conclusa.CodiceErrore, motivo);
        }

        try
        {
            var citati = await conversazioni.Citati(chi, [conclusa], CancellationToken.None);
            foreach (var citata in conclusa.Fonti)
            {
                emetti(new EventoChat.Fonte(citata, citati.Contenuti.GetValueOrDefault(citata.ContenutoId)));
            }

            if (accolta.Ripetuta)
            {
                foreach (var azione in citati.Azioni.GetValueOrDefault(conclusa.Id) ?? [])
                {
                    emetti(new EventoChat.Azione(azione));
                }
            }

            emetti(new EventoChat.Fine(conclusa, citati));
            return lavoro.Esito(null, motivo);
        }
        catch (Exception e)
        {
            // La risposta è salvata: l'app la trova rileggendo la conversazione.
            emetti(new EventoChat.Errore("errore_interno"));
            return lavoro.Esito("errore_interno", e.GetType().Name);
        }
    }

    private async Task<MessaggioChat> Prepara(Chiamante chi, DomandaAccolta accolta, Lavoro lavoro, Action<EventoChat> emetti, CancellationToken annulla)
    {
        var membri = deposito.Elenca<Membro>(chi.FamigliaId, annulla);
        var aree = deposito.Elenca<Area>(chi.FamigliaId, annulla);
        await Task.WhenAll(membri, aree);
        var anagrafe = new AnagrafeChat(
            [.. (await membri).Select(m => m.Valore).OrderBy(m => m.Id, StringComparer.Ordinal)],
            [.. (await aree).Select(a => a.Valore).OrderBy(a => a.Ordine).ThenBy(a => a.Id, StringComparer.Ordinal)]);
        var oggi = Roma.Giorno(orologio.GetUtcNow());
        var contesto = new ContestoChat(
            string.Create(CultureInfo.InvariantCulture, $"{oggi:yyyy-MM-dd}, {Giorni[(int)oggi.DayOfWeek]}"),
            accolta.Risposta.MembroId,
            [.. anagrafe.Attivi.Select(m => new MembroNoto(m.Id, m.Nome, m.Soprannomi))],
            [.. anagrafe.Aree.Where(a => !a.Archiviata).Select(a => new AreaNota(a.Id, a.Nome))]);

        var precedenti = Precedenti(contesto, accolta);
        var turni = precedenti.SelectMany(p => Turni(p.Domanda, p.Risposta)).Append(new TurnoChat.Persona(accolta.Domanda.Testo)).ToList();
        var visti = precedenti.SelectMany(p => p.Risposta.Visti).GroupBy(v => v.ContenutoId).ToDictionary(
            g => g.Key, g => (Pagine: g.SelectMany(v => v.Pagine).ToHashSet(), Secondi: g.SelectMany(v => v.Secondi ?? []).ToHashSet()));
        var voci = precedenti.SelectMany(p => p.Risposta.VociViste).ToHashSet();
        lavoro.TestoDiContenuti = precedenti.Any(p => p.Risposta.TestoDiContenuti);
        var conclusiva = false;
        while (true)
        {
            // A ogni giro: chi è stato rimosso, o ha eliminato la conversazione, non deve leggere altro né spendere.
            if (!await conversazioni.AncoraAttesa(chi, accolta.Risposta, annulla))
            {
                throw new RegolaViolata("non_trovato");
            }

            var richiesta = new RichiestaChat(contesto, turni, conclusiva);
            var testo = new TestoInArrivo(pezzo => emetti(new EventoChat.Testo(pezzo)));
            lavoro.Giri++;
            var esito = await lavoro.Conto.Spendi(
                chi.FamigliaId, modello.Stima(richiesta), () => modello.Rispondi(richiesta, testo.Aggiungi, annulla), r => r.Costo, annulla);
            lavoro.Token += esito.Token;
            if (esito.Chiamate.Count == 0)
            {
                var (conclusa, aggiunta) = await Concludi(chi, accolta, RispostaScritta.Leggi(esito.Json), visti, voci, lavoro, oggi, annulla);
                if (aggiunta.Length > 0)
                {
                    emetti(new EventoChat.Testo(aggiunta));
                }

                return conclusa;
            }

            if (conclusiva)
            {
                throw new RispostaNonValida("strumenti_esauriti");
            }

            var esiti = new List<EsitoStrumento>();
            foreach (var chiamata in esito.Chiamate)
            {
                var fatto = await Esegui(chi, accolta.Risposta, anagrafe, oggi, visti.Keys, chiamata, lavoro, emetti, annulla);
                esiti.Add(fatto);

                // Vale già per la chiamata seguente dello stesso giro: nel dubbio si chiede.
                lavoro.TestoDiContenuti |= fatto.TestoDiContenuti || fatto.Letti.Count > 0 || fatto.Voci.Any(v => v.DaContenuto);
            }

            turni.Add(new TurnoChat.Strumenti(esito.Json, esito.Chiamate, [.. esiti.Select(e => e.Json)]));

            // Deve restare di che rispondere: se dopo questa non ci sta un'altra richiesta uguale, è l'ultima; se non ci
            // sta nemmeno questa, il modello risponde senza ciò che ha appena chiesto.
            var prossima = modello.Token(new RichiestaChat(contesto, turni, false));
            conclusiva = lavoro.Strumenti >= impostazioni.Strumenti || lavoro.Token + (2 * prossima) > impostazioni.TokenMassimi;
            if (lavoro.Token + prossima > impostazioni.TokenMassimi)
            {
                turni[^1] = new TurnoChat.Strumenti(esito.Json, esito.Chiamate, [.. esiti.Select(e => e.Azione is null ? Limite().Json : e.Json)]);
                continue;
            }

            var giaLetti = Visti(lavoro).Count + VociViste(lavoro).Count;
            foreach (var letto in esiti.SelectMany(e => e.Letti))
            {
                lavoro.Letti.Add(letto);
                if (!visti.TryGetValue(letto.Contenuto.Id, out var punti))
                {
                    visti[letto.Contenuto.Id] = punti = ([], []);
                }

                if (letto.Pagina is { } pagina)
                {
                    punti.Pagine.Add(pagina);
                }

                punti.Secondi.UnionWith(letto.Secondi ?? []);
            }

            lavoro.VociLette.AddRange(esiti.SelectMany(e => e.Voci));
            lavoro.Somme.AddRange(esiti.Select(e => e.Somma).OfType<SommaLetta>());
            voci.UnionWith(VociViste(lavoro));

            // Prima di richiamare il modello: da qui il testo che si mostra può venire da questi contenuti e da queste voci.
            var (letti, vociLette) = (Visti(lavoro), VociViste(lavoro));
            if (letti.Count + vociLette.Count > giaLetti && !await conversazioni.SegnaVisti(accolta.Risposta, letti, vociLette, annulla))
            {
                throw new RegolaViolata("non_trovato");
            }
        }
    }

    private async Task<EsitoStrumento> Esegui(
        Chiamante chi, MessaggioChat risposta, AnagrafeChat anagrafe, DateOnly oggi, IReadOnlyCollection<string> visti, ChiamataStrumento chiamata, Lavoro lavoro, Action<EventoChat> emetti, CancellationToken annulla)
    {
        if (lavoro.Strumenti >= impostazioni.Strumenti)
        {
            return Limite();
        }

        lavoro.Strumenti++;
        if (StrumentiChat.Esiste(chiamata.Nome))
        {
            emetti(new EventoChat.Strumento(chiamata.Nome));
        }

        var esito = StrumentiAzioni.Scrive(chiamata.Nome)
            ? await Scrivi(chi, risposta, anagrafe, visti, chiamata, lavoro, emetti, annulla)
            : await strumenti.Esegui(chi, anagrafe, oggi, visti, chiamata, annulla);
        lavoro.Rifiutati += esito.Rifiutata ? 1 : 0;
        lavoro.CostoRicerche += esito.Costo;
        lavoro.PossibileRicerche += esito.CostoPossibile;
        return esito;
    }

    /// <summary>F-CHA-04…06. Se serve la conferma lo decide il codice, da ciò che il modello ha nel contesto.</summary>
    private async Task<EsitoStrumento> Scrivi(
        Chiamante chi, MessaggioChat risposta, AnagrafeChat anagrafe, IReadOnlyCollection<string> visti, ChiamataStrumento chiamata, Lavoro lavoro, Action<EventoChat> emetti,
        CancellationToken annulla)
    {
        if (lavoro.Scritte.TryGetValue((chiamata.Nome, chiamata.Argomenti), out var gia))
        {
            return gia;
        }

        // Il modello può averci messo parecchio: chi intanto è stato rimosso non scrive più nulla.
        if (!await conversazioni.AncoraAttesa(chi, risposta, annulla)
            || await scrittura.Esegui(chi, risposta, anagrafe, visti, lavoro.Azioni.Count, lavoro.TestoDiContenuti, chiamata, annulla) is not { } esito)
        {
            throw new RegolaViolata("non_trovato");
        }

        if (esito.Azione is { } azione)
        {
            lavoro.Azioni.Add(azione);
            lavoro.Scritte[(chiamata.Nome, chiamata.Argomenti)] = esito;
            emetti(new EventoChat.Azione((await azioni.Mostra(chi, [azione], CancellationToken.None))[0]));
        }

        return esito;
    }

    private static EsitoStrumento Limite() => StrumentiChat.Errore("Limite raggiunto: rispondi con ciò che hai già letto e di' che la ricerca non è completa");

    /// <summary>Le più recenti che ci stanno, lasciando posto ad almeno un'altra richiesta uguale.</summary>
    private List<(MessaggioChat Domanda, MessaggioChat Risposta)> Precedenti(ContestoChat contesto, DomandaAccolta accolta)
    {
        var tenute = accolta.Precedenti.ToList();
        while (tenute.Count > 0 && 2 * modello.Token(new RichiestaChat(
            contesto, [.. tenute.SelectMany(p => Turni(p.Domanda, p.Risposta)), new TurnoChat.Persona(accolta.Domanda.Testo)], false)) > impostazioni.TokenMassimi)
        {
            tenute.RemoveAt(0);
        }

        return tenute;
    }

    private static IEnumerable<TurnoChat> Turni(MessaggioChat domanda, MessaggioChat risposta) =>
    [
        new TurnoChat.Persona(domanda.Testo),
        new TurnoChat.Foresta(new RispostaScritta(risposta.Testo, risposta.Evidenza, [.. risposta.Fonti.Select(f => new FonteScritta(f.ContenutoId, f.Pagina, f.Secondo))], [.. risposta.Voci.Select(v => v.Id)]).InJson()),
    ];

    /// <summary>Tutto ciò che si può controllare si controlla qui: del modello resta solo il testo.</summary>
    /// <returns>La risposta e ciò che il codice ha aggiunto in fondo al testo.</returns>
    private async Task<(MessaggioChat Risposta, string Aggiunta)> Concludi(
        Chiamante chi,
        DomandaAccolta accolta,
        RispostaScritta scritta,
        Dictionary<string, (HashSet<int> Pagine, HashSet<int> Secondi)> visti,
        HashSet<VoceCitata> vociViste,
        Lavoro lavoro,
        DateOnly oggi,
        CancellationToken annulla)
    {
        var citate = scritta.Fonti.Where(f => visti.ContainsKey(f.Id)).GroupBy(f => f.Id)
            .Select(g => new FonteMessaggio(
                g.Key,
                g.Select(f => f.Pagina).FirstOrDefault(p => p is { } n && visti[g.Key].Pagine.Contains(n)),
                g.Select(f => f.Secondo).FirstOrDefault(s => s is { } n && visti[g.Key].Secondi.Contains(n)))).ToList();
        var vociScritte = (scritta.Voci ?? []).Distinct().ToList();
        var vociCitate = vociScritte.SelectMany(id => vociViste.Where(v => v.Id == id)).ToList();
        var risposta = accolta.Risposta with
        {
            Stato = StatoMessaggio.Completo,
            Testo = scritta.Testo,
            Fonti = citate,
            Voci = vociCitate,
            Visti = Visti(lavoro),
            VociViste = VociViste(lavoro),
            TestoDiContenuti = lavoro.TestoDiContenuti,
            Modello = modello.Modello,
            VersionePrompt = modello.VersionePrompt,
        };

        // Rilette: tra la ricerca e la risposta un contenuto può essere finito nel cestino, o un evento essere stato eliminato.
        var disponibili = await conversazioni.Citati(chi, [risposta], annulla, conAzioni: false);
        var voci = vociCitate.Where(disponibili.Voci.ContainsKey).Take(FontiMassime).ToList();
        var fonti = citate.Where(f => disponibili.Contenuti.ContainsKey(f.ContenutoId)).Take(FontiMassime).ToList();
        var ids = fonti.Select(f => f.ContenutoId).ToHashSet();
        var evidenza = Evidenza.VerificaDati(
            scritta.Evidenza,
            [
                .. lavoro.Letti.Where(l => ids.Contains(l.Contenuto.Id)).Select(l => l.Dati),
                .. lavoro.VociLette.Where(v => voci.Contains(v.Voce)).Select(v => v.Dati),
                .. lavoro.Somme.Select(s => s.Dati),
            ],
            oggi);
        lavoro.Fonti = fonti.Count;
        lavoro.FontiScartate = scritta.Fonti.Select(f => f.Id).Distinct().Count() - fonti.Count;
        lavoro.Voci = voci.Count;
        lavoro.VociScartate = vociScritte.Count - voci.Count;
        lavoro.EvidenzaScartata = scritta.Evidenza is not null && evidenza is null;
        var note = NoteSomme.Per(scritta.Testo, evidenza, lavoro.Somme, ImportiNoti(lavoro, fonti.Select(f => disponibili.Contenuti[f.ContenutoId]), oggi), oggi);
        var aggiunta = note.Length == 0 ? "" : $"\n\n{note}";
        return (risposta with { Testo = scritta.Testo + aggiunta, Fonti = fonti, Voci = voci, Evidenza = evidenza }, aggiunta);
    }

    /// <summary>Restituiti dagli strumenti, o nella scheda di una fonte citata senza rileggerla.</summary>
    private static HashSet<long> ImportiNoti(Lavoro lavoro, IEnumerable<Contenuto> citati, DateOnly oggi)
    {
        if (lavoro.Somme.Count == 0)
        {
            return [];
        }

        var contenuti = lavoro.Letti.Select(l => l.Contenuto).Concat(citati).DistinctBy(c => c.Id).ToList();
        var testi = lavoro.Letti.Select(l => l.Testo).Concat(contenuti.SelectMany(c => new[] { c.Titolo, c.Riassunto ?? "" }));
        return
        [
            .. testi.SelectMany(t => new TestoCercabile(t, oggi).Importi).Select(i => i.Centesimi),
            .. contenuti.Select(c => c.DatiEstratti.ImportoCentesimi).OfType<long>(),
            .. lavoro.VociLette.SelectMany(v => v.Dati.Importi),
            .. lavoro.Somme.SelectMany(s => s.Dati.Importi.Append(s.Proposte.Centesimi)),
        ];
    }

    private static List<ContenutoVisto> Visti(Lavoro lavoro) =>
        [.. lavoro.Letti.GroupBy(l => l.Contenuto.Id).Select(g => new ContenutoVisto(
            g.Key, [.. g.Select(l => l.Pagina).OfType<int>().Distinct().Order()],
            g.All(l => l.Secondi is null) ? null : [.. g.SelectMany(l => l.Secondi ?? []).Distinct().Order()]))];

    private static List<VoceCitata> VociViste(Lavoro lavoro) => [.. lavoro.VociLette.Select(v => v.Voce).Distinct()];

    /// <returns>Nullo se è salvata.</returns>
    private async Task<(string Codice, string? Motivo)?> Salva(MessaggioChat conclusa)
    {
        for (var tentativo = 1; ; tentativo++)
        {
            try
            {
                return await conversazioni.Concludi(conclusa, CancellationToken.None) ? null : ("non_trovato", null);
            }
            catch (Exception e)
            {
                if (tentativo == TentativiSalvataggio)
                {
                    // Il messaggio resta in corso e dopo tre minuti diventa un errore.
                    return ("errore_interno", e.GetType().Name);
                }
            }
        }
    }
}
