using System.Buffers.Text;
using System.Globalization;
using System.Text;
using Foresta.Domain;

namespace Foresta.Application;

public sealed record PaginaConversazioni(IReadOnlyList<Conversazione> Voci, string? Cursore);

/// <summary>Ciò che i messaggi citano, com'è al momento della lettura. Manca chi non è più disponibile (F-ELI-03).</summary>
/// <param name="Azioni">Nate da ogni risposta, per identificativo della risposta (F-CHA-05).</param>
/// <param name="Oggi">Per la prossima data di un evento che si ripete (F-CAL-04).</param>
public sealed record Citati(
    IReadOnlyDictionary<string, Contenuto> Contenuti, IReadOnlyDictionary<VoceCitata, VoceAgenda> Voci, IReadOnlyDictionary<string, IReadOnlyList<AzioneMostrata>> Azioni,
    DateOnly Oggi);

public sealed record PaginaMessaggi(Conversazione Conversazione, IReadOnlyList<MessaggioChat> Messaggi, string? Cursore, Citati Citati);

/// <param name="Ripetuta">La domanda era già stata fatta con la stessa chiave: la risposta è conclusa e non si ripaga.</param>
/// <param name="Precedenti">Domande e risposte complete, dalla più vecchia. Vuoto se è ripetuta.</param>
public sealed record DomandaAccolta(
    MessaggioChat Domanda, MessaggioChat Risposta, bool Ripetuta, IReadOnlyList<(MessaggioChat Domanda, MessaggioChat Risposta)> Precedenti);

/// <summary>Cronologia personale della chat (F-CHA-03). Il membro viene solo dalla sessione: è la partizione.</summary>
public sealed class ServizioConversazioni(
    IDeposito deposito, IRicercaConversazioni ricerca, IRicercaContenuti contenuti, IRicercaAgenda agenda, ServizioAzioni azioni, ImpostazioniChat impostazioni, TimeProvider orologio)
{
    private const int CaratteriDomanda = 2000;

    public async Task<Conversazione> Crea(Chiamante chi, ChiaveRichiesta richiesta, CancellationToken annulla)
    {
        var membro = Membro(chi);
        var adesso = orologio.GetUtcNow();
        var id = await deposito.Riserva(chi.Utente.Id, richiesta, "creaConversazione", adesso, annulla);
        var conversazione = await Ripetizioni.SuConflitto(async () =>
        {
            if (await deposito.Leggi<Conversazione>(membro.Id, id, annulla) is { } esistente)
            {
                return esistente.Valore.Eliminata ? throw NonTrovata() : esistente.Valore;
            }

            // La chiave vale ancora, ma la conversazione è stata eliminata: non deve rinascere vuota.
            if (await deposito.RisorsaNata(chi.Utente.Id, richiesta, annulla))
            {
                throw NonTrovata();
            }

            var nuova = Conversazione.Nuova(id, membro, adesso);
            await deposito.Scrivi(membro.Id, [new Scrittura.Crea(nuova)], annulla);
            return nuova;
        });

        // Prima di rispondere: per eliminarla bisogna conoscerne l'identificativo.
        await deposito.SegnaNata(chi.Utente.Id, richiesta, annulla);
        return conversazione;
    }

    public async Task<PaginaConversazioni> Elenca(Chiamante chi, string? cursore, int massimo, CancellationToken annulla)
    {
        var voci = await ricerca.Conversazioni(Membro(chi).Id, LeggiCursore(cursore, "conversazioni"), massimo + 1, annulla);
        return voci.Count <= massimo
            ? new PaginaConversazioni(voci, null)
            : new PaginaConversazioni([.. voci.Take(massimo)], ScriviCursore("conversazioni", voci[massimo - 1].Ordine));
    }

    public async Task<PaginaMessaggi> Leggi(Chiamante chi, string conversazioneId, string? cursore, int massimo, CancellationToken annulla)
    {
        var conversazione = (await Trova(chi, conversazioneId, annulla)).Valore;
        int? prima = LeggiCursore(cursore, conversazioneId) is not { } scritto ? null
            : int.TryParse(scritto, NumberStyles.None, CultureInfo.InvariantCulture, out var numero) ? numero
            : throw CursoreNonValido();
        var voci = await ricerca.Messaggi(conversazione.MembroId, conversazioneId, prima, massimo + 1, annulla);
        var adesso = orologio.GetUtcNow();
        var pagina = voci.Take(massimo).Select(m => m.Attuale(adesso)).ToList();
        return new PaginaMessaggi(
            conversazione,
            pagina,
            voci.Count <= massimo ? null : ScriviCursore(conversazioneId, pagina[^1].Numero.ToString(CultureInfo.InvariantCulture)),
            await Citati(chi, pagina, annulla));
    }

    /// <param name="conAzioni">Falso quando serve solo sapere che cosa si può ancora citare.</param>
    public async Task<Citati> Citati(Chiamante chi, IReadOnlyCollection<MessaggioChat> messaggi, CancellationToken annulla, bool conAzioni = true)
    {
        var ids = messaggi.SelectMany(m => m.Fonti).Select(f => f.ContenutoId).Distinct().ToList();
        var fonti = ids.Count == 0 ? Task.FromResult<IReadOnlyList<Contenuto>>([]) : contenuti.Alcuni(chi.FamigliaId, ids, annulla);
        var voci = messaggi.SelectMany(m => m.Voci).ToHashSet();
        var eventi = Alcune<Evento>(TipoVoce.Evento);
        var pagamenti = Alcune<Pagamento>(TipoVoce.Pagamento);
        var nate = Azioni();
        await Task.WhenAll(fonti, eventi, pagamenti, nate);
        return new Citati(
            (await fonti).Where(c => c.Consultabile).ToDictionary(c => c.Id),
            (await eventi).Concat(await pagamenti).ToDictionary(v => v.Citata, v => v.Voce),
            await nate,
            Roma.Giorno(orologio.GetUtcNow()));

        async Task<IReadOnlyDictionary<string, IReadOnlyList<AzioneMostrata>>> Azioni()
        {
            var risposte = conAzioni ? messaggi.Where(m => m.Autore == AutoreMessaggio.Foresta).Select(m => m.Id).ToList() : [];
            return risposte.Count == 0 ? new Dictionary<string, IReadOnlyList<AzioneMostrata>>()
                : (await azioni.Mostra(chi, await ricerca.Azioni(Membro(chi).Id, risposte, annulla), annulla))
                    .GroupBy(a => a.Azione.MessaggioId).ToDictionary(g => g.Key, g => (IReadOnlyList<AzioneMostrata>)[.. g]);
        }

        async Task<List<(VoceCitata Citata, VoceAgenda Voce)>> Alcune<T>(TipoVoce tipo) where T : VoceAgenda
        {
            var quali = Ids(voci, tipo);
            return quali.Count == 0 ? [] : [.. (await agenda.Alcune<T>(chi.FamigliaId, quali, annulla)).Select(v => (new VoceCitata(tipo, v.Id), (VoceAgenda)v))];
        }
    }

    private static List<string> Ids(IEnumerable<VoceCitata> voci, TipoVoce tipo) => [.. voci.Where(v => v.Tipo == tipo).Select(v => v.Id)];

    /// <summary>
    /// Prima sparisce per tutti, poi si eliminano i messaggi e per ultima la conversazione: se si interrompe, la
    /// finisce il job o una nuova richiesta.
    /// </summary>
    public async Task Elimina(Chiamante chi, string conversazioneId, CancellationToken annulla)
    {
        var membroId = Membro(chi).Id;
        await Ripetizioni.SuConflitto(async () =>
        {
            var letta = await deposito.Leggi<Conversazione>(membroId, conversazioneId, annulla) ?? throw NonTrovata();
            if (!letta.Valore.Eliminata)
            {
                await deposito.Scrivi(membroId, [new Scrittura.Sostituisci(letta.Valore with { Eliminata = true }, letta.Etag)], annulla);
            }

            return true;
        });
        await Cancella(deposito, ricerca, membroId, conversazioneId, annulla);
    }

    /// <summary>Anche per il job. Chi la chiama ha già impedito nuovi messaggi.</summary>
    public static async Task Cancella(IDeposito deposito, IRicercaConversazioni ricerca, string membroId, string conversazioneId, CancellationToken annulla)
    {
        foreach (var id in await ricerca.IdMessaggi(membroId, conversazioneId, annulla))
        {
            await deposito.Elimina<MessaggioChat>(membroId, id, annulla);
        }

        // Dopo i messaggi: senza la risposta da cui nasce un'azione nuova non si scrive più. Ciò che hanno creato resta.
        foreach (var id in await ricerca.IdAzioni(membroId, conversazioneId, annulla))
        {
            await deposito.Elimina<AzioneChat>(membroId, id, annulla);
        }

        await deposito.Elimina<Conversazione>(membroId, conversazioneId, annulla);
    }

    /// <summary>
    /// Tutto ciò che ha scritto un membro rimosso (F-NUC-08). Prima le conversazioni: una risposta ancora in
    /// preparazione non trova più dove salvarsi.
    /// </summary>
    public static async Task CancellaTutte(IDeposito deposito, IRicercaConversazioni ricerca, string membroId, CancellationToken annulla)
    {
        foreach (var id in await ricerca.IdConversazioni(membroId, annulla))
        {
            await deposito.Elimina<Conversazione>(membroId, id, annulla);
        }

        foreach (var id in await ricerca.IdMessaggi(membroId, annulla))
        {
            await deposito.Elimina<MessaggioChat>(membroId, id, annulla);
        }

        foreach (var id in await ricerca.IdAzioni(membroId, null, annulla))
        {
            await deposito.Elimina<AzioneChat>(membroId, id, annulla);
        }
    }

    /// <summary>
    /// Salva domanda e risposta in corso con una sola scrittura. Ripetuta con la stessa chiave restituisce la
    /// risposta conclusa, riuscita o no.
    /// </summary>
    /// <param name="ammetti">Chiamata solo prima di iniziare una risposta nuova: se lancia un'eccezione non resta traccia della domanda.</param>
    /// <exception cref="RegolaViolata">`risposta_in_corso`, anche per una domanda diversa.</exception>
    public async Task<DomandaAccolta> Accogli(
        Chiamante chi, string conversazioneId, ChiaveRichiesta richiesta, string testo, Func<Task> ammetti, CancellationToken annulla)
    {
        var convalida = new Convalida();
        testo = convalida.Testo("testo", Riscontri.Pulisci(testo), CaratteriDomanda);
        convalida.Concludi();

        var membro = Membro(chi);
        await Trova(chi, conversazioneId, annulla);
        var rispostaId = await deposito.Riserva(chi.Utente.Id, richiesta, $"inviaMessaggio {conversazioneId}", orologio.GetUtcNow(), annulla);
        var domandaId = Identificativo.DaChiave($"{rispostaId}:domanda");

        return await Ripetizioni.SuConflitto(async () =>
        {
            var conversazione = await Trova(chi, conversazioneId, annulla);
            var adesso = orologio.GetUtcNow();
            if (await deposito.Leggi<MessaggioChat>(membro.Id, rispostaId, annulla) is { } gia)
            {
                var esistente = InCorsoVietato(gia.Valore.Attuale(adesso));
                var fatta = (await deposito.Leggi<MessaggioChat>(membro.Id, domandaId, annulla))?.Valore ?? throw NonTrovata();
                return new DomandaAccolta(fatta, esistente, true, []);
            }

            var scritture = new List<Scrittura>();
            if (conversazione.Valore.InCorso is { } altraId
                && await deposito.Leggi<MessaggioChat>(membro.Id, altraId, annulla) is { Valore.Stato: StatoMessaggio.InCorso } altra)
            {
                scritture.Add(new Scrittura.Sostituisci(InCorsoVietato(altra.Valore.Attuale(adesso)), altra.Etag));
            }

            await ammetti();
            IReadOnlyList<int> escluse = conversazione.Valore.Messaggi == 0 ? [] : await Escluse(conversazione.Valore, annulla);
            var precedenti = await Precedenti(conversazione.Valore, escluse, adesso, annulla);
            var domanda = new MessaggioChat
            {
                Id = domandaId,
                MembroId = membro.Id,
                FamigliaId = membro.FamigliaId,
                ConversazioneId = conversazioneId,
                Numero = conversazione.Valore.Messaggi,
                Autore = AutoreMessaggio.Persona,
                Stato = StatoMessaggio.Completo,
                Testo = testo,
                CreatoIl = adesso,
            };
            var risposta = domanda with
            {
                Id = rispostaId,
                Numero = domanda.Numero + 1,
                Autore = AutoreMessaggio.Foresta,
                Stato = StatoMessaggio.InCorso,
                Testo = "",
                Escluse = escluse,
            };
            scritture.Add(new Scrittura.Crea(domanda));
            scritture.Add(new Scrittura.Crea(risposta));
            scritture.Add(new Scrittura.Sostituisci(
                conversazione.Valore.ConDomanda(Riscontri.Riga(testo, Conversazione.CaratteriTitolo), rispostaId, adesso), conversazione.Etag));
            await deposito.Scrivi(membro.Id, scritture, annulla);
            return new DomandaAccolta(domanda, risposta, false, precedenti);
        });
    }

    /// <summary>Falso se nel frattempo la conversazione è stata eliminata, il membro è stato rimosso o la risposta è stata data per persa.</summary>
    public async Task<bool> AncoraAttesa(Chiamante chi, MessaggioChat risposta, CancellationToken annulla)
    {
        var membro = deposito.MembroAttivo(chi.Utente, annulla);
        var conversazione = deposito.Leggi<Conversazione>(risposta.MembroId, risposta.ConversazioneId, annulla);
        await Task.WhenAll(membro, conversazione);
        return (await membro)?.Id == risposta.MembroId
            && await conversazione is { Valore: { Eliminata: false, InCorso: var inCorso } } && inCorso == risposta.Id
            && risposta.Attuale(orologio.GetUtcNow()).Stato == StatoMessaggio.InCorso;
    }

    /// <summary>
    /// Annota che cosa ha letto una risposta ancora in corso, prima che se ne mostri il testo: se poi non si riesce a
    /// salvarla, si sa comunque da che cosa può derivare ciò che la persona ha visto (F-ELI-02, F-ELI-03).
    /// </summary>
    /// <returns>Falso se non è più attesa.</returns>
    public Task<bool> SegnaVisti(MessaggioChat risposta, IReadOnlyList<ContenutoVisto> visti, IReadOnlyList<VoceCitata> voci, CancellationToken annulla) => Ripetizioni.SuConflitto(async () =>
    {
        if (await deposito.Leggi<MessaggioChat>(risposta.MembroId, risposta.Id, annulla) is not { } salvata
            || salvata.Valore.Attuale(orologio.GetUtcNow()).Stato != StatoMessaggio.InCorso)
        {
            return false;
        }

        await deposito.Scrivi(risposta.MembroId, [new Scrittura.Sostituisci(salvata.Valore with { Visti = visti, VociViste = voci }, salvata.Etag)], annulla);
        return true;
    });

    /// <summary>Falso se non era più attesa: il risultato si butta.</summary>
    public Task<bool> Concludi(MessaggioChat conclusa, CancellationToken annulla) => Ripetizioni.SuConflitto(async () =>
    {
        var adesso = orologio.GetUtcNow();
        var salvata = await deposito.Leggi<MessaggioChat>(conclusa.MembroId, conclusa.Id, annulla);
        var conversazione = await deposito.Leggi<Conversazione>(conclusa.MembroId, conclusa.ConversazioneId, annulla);
        if (salvata is null || conversazione is null || conversazione.Valore.Eliminata)
        {
            return false;
        }

        if (salvata.Valore.Attuale(adesso).Stato != StatoMessaggio.InCorso)
        {
            // Se è già questa, la scrittura precedente era riuscita e si è persa la risposta.
            return salvata.Valore.Stato == conclusa.Stato && salvata.Valore.Testo == conclusa.Testo && salvata.Valore.CodiceErrore == conclusa.CodiceErrore;
        }

        await deposito.Scrivi(conclusa.MembroId,
        [
            new Scrittura.Sostituisci(conclusa, salvata.Etag),
            new Scrittura.Sostituisci(conversazione.Valore.ConRisposta(adesso), conversazione.Etag),
        ], annulla);
        return true;
    });

    /// <summary>
    /// Le risposte che non possono tornare al modello, con le loro domande (F-ELI-02, F-ELI-03): quelle che hanno visto
    /// un contenuto che adesso non si può aprire, o un evento o un pagamento eliminato, e a catena quelle che possono derivarne senza citarlo. Si ricalcola
    /// ogni volta su tutta la conversazione: se il contenuto torna dal cestino rientrano.
    /// </summary>
    private async Task<IReadOnlyList<int>> Escluse(Conversazione conversazione, CancellationToken annulla)
    {
        var risposte = await ricerca.Provenienze(conversazione.MembroId, conversazione.Id, annulla);
        var visti = risposte.SelectMany(r => r.Visti).ToHashSet();
        var consultabili = visti.Count == 0 ? [] : (await contenuti.Consultabili(conversazione.FamigliaId, visti, annulla)).ToHashSet();
        var voci = risposte.SelectMany(r => r.Voci).ToHashSet();
        var eventi = NonEliminate<Evento>(TipoVoce.Evento);
        var pagamenti = NonEliminate<Pagamento>(TipoVoce.Pagamento);
        await Task.WhenAll(eventi, pagamenti);
        var presenti = (await eventi).Concat(await pagamenti).ToHashSet();
        var escluse = new List<int>();
        foreach (var risposta in risposte)
        {
            if (!risposta.Visti.All(consultabili.Contains) || !risposta.Voci.All(presenti.Contains) || escluse.Except(risposta.Escluse).Any())
            {
                escluse.Add(risposta.Numero);
            }
        }

        return escluse;

        async Task<List<VoceCitata>> NonEliminate<T>(TipoVoce tipo) where T : VoceAgenda
        {
            var ids = Ids(voci, tipo);
            return ids.Count == 0 ? [] : [.. (await agenda.NonEliminate<T>(conversazione.FamigliaId, ids, annulla)).Select(id => new VoceCitata(tipo, id))];
        }
    }

    private async Task<IReadOnlyList<(MessaggioChat, MessaggioChat)>> Precedenti(
        Conversazione conversazione, IReadOnlyList<int> escluse, DateTimeOffset adesso, CancellationToken annulla)
    {
        if (conversazione.Messaggi == 0 || impostazioni.Interazioni == 0)
        {
            return [];
        }

        // Una risposta non riuscita non dice nulla al modello, e la sua domanda sembrerebbe ancora aperta.
        var ultimi = (await ricerca.Messaggi(conversazione.MembroId, conversazione.Id, null, impostazioni.Interazioni * 2, annulla)).ToDictionary(m => m.Numero);
        return
        [
            .. ultimi.Values.Where(m => m.Autore == AutoreMessaggio.Foresta && !escluse.Contains(m.Numero) && m.Attuale(adesso).Stato == StatoMessaggio.Completo)
                .OrderBy(m => m.Numero)
                .Where(m => ultimi.ContainsKey(m.Numero - 1))
                .Select(m => (ultimi[m.Numero - 1], m)),
        ];
    }

    private static MessaggioChat InCorsoVietato(MessaggioChat risposta) =>
        risposta.Stato == StatoMessaggio.InCorso ? throw new RegolaViolata("risposta_in_corso") : risposta;

    private async Task<Documento<Conversazione>> Trova(Chiamante chi, string conversazioneId, CancellationToken annulla) =>
        await deposito.Leggi<Conversazione>(Membro(chi).Id, conversazioneId, annulla) is { Valore.Eliminata: false } trovata ? trovata : throw NonTrovata();

    private static Membro Membro(Chiamante chi) => chi.Membro ?? throw NonTrovata();

    private static RegolaViolata NonTrovata() => new("non_trovato");

    private static string ScriviCursore(string elenco, string posizione) => Base64Url.EncodeToString(Encoding.ASCII.GetBytes($"{elenco}.{posizione}"));

    private static string? LeggiCursore(string? cursore, string elenco)
    {
        if (cursore is null)
        {
            return null;
        }

        var parti = cursore.Length <= 200 && Base64Url.IsValid(cursore) ? Encoding.ASCII.GetString(Base64Url.DecodeFromChars(cursore)).Split('.') : [];
        return parti.Length == 2 && parti[0] == elenco && parti[1].Length > 0 ? parti[1] : throw CursoreNonValido();
    }

    private static DatiNonValidi CursoreNonValido() => new("cursore", "Non valido per questo elenco");
}
