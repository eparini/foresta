using Foresta.Domain;

namespace Foresta.Application;

/// <summary>Una scheda con ciò che serve per mostrarla adesso.</summary>
/// <param name="RisultatoId">Nullo se non c'è o non c'è più.</param>
/// <param name="TitoloContenuto">Solo per una correzione. Nullo se il contenuto non è disponibile.</param>
/// <param name="NomeLista">Quello di adesso. Nullo se la lista non c'è.</param>
/// <param name="Nomi">Di membri e aree, solo per una correzione.</param>
public sealed record AzioneMostrata(AzioneChat Azione, string? RisultatoId, string? TitoloContenuto, string? NomeLista, IReadOnlyDictionary<string, string> Nomi);

/// <summary>
/// Le azioni nate dalla chat (F-CHA-04…06). Il risultato e lo stato dell'azione stanno in contenitori diversi, quindi
/// non cambiano insieme: prima si scrive verso dove si va, poi si cambia il risultato, che si può ripetere, e per ultimo
/// lo stato.
/// </summary>
public sealed class ServizioAzioni(
    IDeposito deposito, IRicercaContenuti ricercaContenuti, IRicercaAgenda agenda,
    ServizioContenuti contenuti, ServizioCestino cestino, ServizioListe liste, Etichette etichette, TimeProvider orologio)
{
    /// <summary>Dopo averlo cambiato non si lascia il risultato in disaccordo con lo stato: più tentativi del solito.</summary>
    private const int Tentativi = 40;

    /// <summary>Quante volte si riprende l'effetto dopo che i servizi hanno esaurito i propri tentativi.</summary>
    private const int Riprese = 8;

    /// <summary>
    /// [A] Dopo questo tempo non si riprende più. L'ultima ripresa può durare qualche secondo, e una lista ne aspetta altri
    /// in fila: in tutto si resta ben sotto i 30 secondi che l'app aspetta.
    /// </summary>
    private static readonly TimeSpan TempoRiprese = TimeSpan.FromSeconds(5);

    /// <summary>
    /// La salva da confermare, insieme alla risposta da cui nasce: se la conversazione è stata eliminata, o la risposta
    /// data per persa, non nasce nulla.
    /// </summary>
    /// <returns>Falso se la risposta non è più attesa.</returns>
    internal Task<bool> Registra(AzioneChat azione, CancellationToken annulla) => Ripetizioni.SuConflitto(async () =>
    {
        if (await deposito.Leggi<AzioneChat>(azione.MembroId, azione.Id, annulla) is not null)
        {
            return true;
        }

        if (await deposito.Leggi<MessaggioChat>(azione.MembroId, azione.MessaggioId, annulla) is not { } risposta
            || risposta.Valore.Attuale(orologio.GetUtcNow()).Stato != StatoMessaggio.InCorso)
        {
            return false;
        }

        await deposito.Scrivi(azione.MembroId, [new Scrittura.Crea(azione), new Scrittura.Sostituisci(risposta.Valore, risposta.Etag)], annulla);
        return true;
    });

    /// <summary>Un'azione che non si è potuta eseguire subito non lascia una scheda.</summary>
    internal Task Dimentica(AzioneChat azione) => deposito.Elimina<AzioneChat>(azione.MembroId, azione.Id, CancellationToken.None);

    /// <summary>F-CHA-06: esegue ciò che la scheda mostra, o ripete un'azione annullata.</summary>
    /// <exception cref="RegolaViolata">`azione_superata`, `limite_raggiunto`.</exception>
    public Task<AzioneChat> Conferma(Chiamante chi, string azioneId, CancellationToken annulla) => Porta(chi, azioneId, StatoAzione.Eseguita, annulla);

    /// <summary>F-CHA-05: riporta a prima dell'azione, o rinuncia a eseguirla.</summary>
    /// <exception cref="RegolaViolata">`azione_superata`.</exception>
    public Task<AzioneChat> Annulla(Chiamante chi, string azioneId, CancellationToken annulla) => Porta(chi, azioneId, StatoAzione.Annullata, annulla);

    public async Task<IReadOnlyList<AzioneMostrata>> Mostra(Chiamante chi, IReadOnlyCollection<AzioneChat> azioni, CancellationToken annulla)
    {
        if (azioni.Count == 0)
        {
            return [];
        }

        var correzioni = azioni.Any(a => a.Correzione is not null);
        var membri = correzioni ? deposito.Elenca<Membro>(chi.FamigliaId, annulla) : Task.FromResult<IReadOnlyList<Documento<Membro>>>([]);
        var aree = correzioni ? deposito.Elenca<Area>(chi.FamigliaId, annulla) : Task.FromResult<IReadOnlyList<Documento<Area>>>([]);
        var titoli = Titoli();
        var eventi = Presenti<Evento>(a => a.Evento is not null);
        var pagamenti = Presenti<Pagamento>(a => a.Pagamento is not null);
        var trovate = Task.WhenAll(Ids(a => a.Lista is not null).Select(id => deposito.Leggi<Lista>(chi.FamigliaId, id, annulla)));
        await Task.WhenAll(membri, aree, titoli, eventi, pagamenti, trovate);
        var perTitolo = await titoli;
        var nomi = (await membri).Select(m => (m.Valore.Id, m.Valore.Nome)).Concat((await aree).Select(a => (a.Valore.Id, a.Valore.Nome))).ToDictionary();
        var perLista = (await trovate).OfType<Documento<Lista>>().ToDictionary(l => l.Valore.Id, l => l.Valore);
        var presenti = perTitolo.Keys.Concat(await eventi).Concat(await pagamenti)
            .Concat(perLista.Values.Where(l => l.EliminatoIl is null).Select(l => l.Id)).ToHashSet();
        return
        [
            .. azioni.Select(a => new AzioneMostrata(
                a, presenti.Contains(a.RisultatoId) ? a.RisultatoId : null, a.Correzione is null ? null : perTitolo.GetValueOrDefault(a.RisultatoId),
                a.Lista is null ? null : perLista.GetValueOrDefault(a.RisultatoId)?.Nome, nomi)),
        ];

        List<string> Ids(Func<AzioneChat, bool> quali) => [.. azioni.Where(quali).Select(a => a.RisultatoId).Distinct()];

        async Task<Dictionary<string, string>> Titoli()
        {
            var ids = Ids(a => a.Nota is not null || a.Correzione is not null);
            return ids.Count == 0 ? [] : (await ricercaContenuti.Alcuni(chi.FamigliaId, ids, annulla)).Where(c => c.Consultabile).ToDictionary(c => c.Id, c => c.Titolo);
        }

        async Task<IReadOnlyList<string>> Presenti<T>(Func<AzioneChat, bool> quali) where T : VoceAgenda =>
            Ids(quali) is { Count: > 0 } ids ? await agenda.NonEliminate<T>(chi.FamigliaId, ids, annulla) : [];
    }

    /// <summary>
    /// Conferma e annulla possono arrivare insieme, e interrompersi ovunque. Se `InCorso` resta scritto, la richiesta
    /// seguente rifà l'effetto. Chi, dopo il proprio effetto, trova l'azione cambiata da altri segue il loro verso; se
    /// è l'opposto la riscrive, così anche chi è a metà si accorge che il risultato può essere cambiato sotto di lui.
    /// </summary>
    private async Task<AzioneChat> Porta(Chiamante chi, string azioneId, StatoAzione verso, CancellationToken annulla)
    {
        var inizio = orologio.GetUtcNow();
        var letta = await Trova(chi, azioneId, annulla);
        StatoAzione? applicato = null;
        var contese = 0;
        Documento<AzioneChat>? contesa = null;
        for (var tentativo = 1; ; tentativo++)
        {
            if (applicato is null && await GiaEseguita(chi, letta.Valore, annulla)
                && await Segna(letta, letta.Valore with { Stato = StatoAzione.Eseguita, InCorso = null, AggiornataIl = orologio.GetUtcNow() }) is { } vera)
            {
                letta = vera;
            }

            var azione = letta.Valore;
            if (azione.InCorso is null && azione.Stato == verso && (applicato ?? verso) == verso && (contese == 0 || applicato is not null))
            {
                return azione;
            }

            // Da qui non ci si ferma a metà se l'app si scollega.
            if (applicato != verso)
            {
                // Dopo una gara persa `InCorso` l'ha scritto questa richiesta, e il risultato non è cambiato: vale ciò che si
                // sapeva prima. Se intanto la scheda l'ha scritta un altro, vale la sua.
                azione = contesa?.Etag == letta.Etag ? contesa.Valore : azione;
                if (await Segna(letta, azione with { InCorso = verso }) is { } segnata)
                {
                    try
                    {
                        await Applica(chi, azione, verso, CancellationToken.None);
                        (letta, applicato) = (segnata, verso);
                    }
                    catch (ConflittoDopoEffetto)
                    {
                        // Una persona può aver già cambiato di nuovo il risultato: rifarlo disferebbe ciò che ha fatto.
                        (letta, applicato) = (segnata, verso);
                    }
                    catch (ConflittoScrittura) when (++contese < Riprese && orologio.GetUtcNow() - inizio < TempoRiprese)
                    {
                        // Si rilegge e si rifà.
                        contesa = new Documento<AzioneChat>(azione, segnata.Etag);
                    }
                    catch (RegolaViolata)
                    {
                        await Rinuncia(chi, segnata, azione, verso);
                        throw;
                    }
                }
            }

            if (applicato == verso && await Segna(letta, letta.Valore with { Stato = verso, InCorso = null, AggiornataIl = orologio.GetUtcNow() }) is { } conclusa)
            {
                return conclusa.Valore;
            }

            if (tentativo == Tentativi)
            {
                throw new ConflittoScrittura();
            }

            await Task.Delay(Random.Shared.Next(1, 10 * Math.Min(tentativo, 10)), CancellationToken.None);
            letta = await Trova(chi, azioneId, CancellationToken.None);
            verso = applicato is null ? verso : letta.Valore.InCorso ?? letta.Valore.Stato;
        }
    }

    /// <summary>
    /// Il risultato non è cambiato: la scheda torna a dire il vero. `InCorso` nello stesso verso può averlo scritto un'altra
    /// richiesta, che si fermerà per lo stesso motivo: rimetterlo lo lascerebbe lì. Se nel verso opposto, chi lo ha scritto
    /// può ancora riuscire. Se intanto la scheda l'ha riscritta un altro, ci pensa lui.
    /// </summary>
    /// <param name="azione">La scheda prima di segnare `verso`.</param>
    private async Task Rinuncia(Chiamante chi, Documento<AzioneChat> segnata, AzioneChat azione, StatoAzione verso)
    {
        var vera = await InVigore(chi, azione, CancellationToken.None)
            ? azione with { Stato = StatoAzione.Eseguita, InCorso = null }
            : azione with { InCorso = azione.InCorso == verso ? null : azione.InCorso };
        var scritta = await Segna(segnata, vera);

        // Una correzione superata non lascia traccia nel contenuto: chi ha letto `InCorso` la crede già annullata. Che non
        // lo fosse lo sa solo chi ha letto la scheda prima.
        var superata = azione is { Correzione: not null, Stato: StatoAzione.Eseguita, InCorso: null } && verso == StatoAzione.Annullata;
        for (var tentativo = 1; superata && scritta is null && tentativo < Tentativi; tentativo++)
        {
            await Task.Delay(Random.Shared.Next(1, 10 * Math.Min(tentativo, 10)), CancellationToken.None);
            scritta = await Segna(await Trova(chi, azione.Id, CancellationToken.None), vera);
        }
    }

    /// <summary>
    /// Il risultato c'è, ma chi lo ha scritto non è arrivato a dirlo. Va detto prima di ogni altra cosa: se intanto una
    /// persona l'ha cambiato non si può più annullare, e la scheda deve mostrare ciò che è successo.
    /// </summary>
    private async Task<bool> GiaEseguita(Chiamante chi, AzioneChat azione, CancellationToken annulla) =>
        azione is not { Stato: StatoAzione.Eseguita, InCorso: null }
        && (azione.Correzione is not null || azione.InCorso == StatoAzione.Eseguita)
        && await InVigore(chi, azione, annulla);

    /// <summary>Il risultato c'è adesso, anche se una persona l'ha cambiato. Falso per le liste, dove non basta guardare se c'è.</summary>
    private async Task<bool> InVigore(Chiamante chi, AzioneChat azione, CancellationToken annulla) => azione switch
    {
        { Correzione: { } correzione } => await deposito.Leggi<Contenuto>(chi.FamigliaId, correzione.ContenutoId, annulla) is { } corretto && corretto.Valore.CorrettoDa(azione.Id),
        { Evento: { } evento } => await deposito.Leggi<Evento>(chi.FamigliaId, evento.Id, annulla) is { Valore.EliminatoIl: null },
        { Pagamento: { } pagamento } => await deposito.Leggi<Pagamento>(chi.FamigliaId, pagamento.Id, annulla) is { Valore.EliminatoIl: null },
        { Nota: { } nota } => await deposito.Leggi<Contenuto>(chi.FamigliaId, nota.ContenutoId, annulla) is { Valore.EliminatoIl: null },
        _ => false,
    };

    /// <summary>Nullo se intanto l'ha scritta un altro.</summary>
    private async Task<Documento<AzioneChat>?> Segna(Documento<AzioneChat> letta, AzioneChat nuova)
    {
        try
        {
            return new Documento<AzioneChat>(nuova, (await deposito.Scrivi(nuova.MembroId, [new Scrittura.Sostituisci(nuova, letta.Etag)], CancellationToken.None))[0]);
        }
        catch (ConflittoScrittura)
        {
            return null;
        }
    }

    private async Task<Documento<AzioneChat>> Trova(Chiamante chi, string azioneId, CancellationToken annulla)
    {
        // La partizione è il membro della sessione: l'azione di un altro non si trova, nemmeno nello stesso nucleo.
        return chi.Membro is { } membro && Identificativo.Valido(azioneId)
            && await deposito.Leggi<AzioneChat>(membro.Id, azioneId, annulla) is { } azione
            && await deposito.Leggi<Conversazione>(membro.Id, azione.Valore.ConversazioneId, annulla) is { Valore.Eliminata: false }
                ? azione
                : throw new RegolaViolata("non_trovato");
    }

    private async Task Applica(Chiamante chi, AzioneChat azione, StatoAzione verso, CancellationToken annulla)
    {
        var esegui = verso == StatoAzione.Eseguita;
        try
        {
            switch (azione)
            {
                case { Evento: { } evento }:
                    await (esegui ? Crea(chi, evento with { DaContenuto = azione.DaContenuto }, evento.AreeIds, annulla) : Togli<Evento>(chi, evento.Id, annulla));
                    break;
                case { Pagamento: { } pagamento }:
                    await (esegui ? Crea(chi, pagamento with { DaContenuto = azione.DaContenuto }, [pagamento.AreaId], annulla) : Togli<Pagamento>(chi, pagamento.Id, annulla));
                    break;
                case { Nota: { } nota }:
                    await (esegui ? CreaNota(chi, nota, annulla) : TogliNota(chi, nota, annulla));
                    break;
                case { Lista: { } cambio }:
                    await (esegui ? liste.Esegui(chi, cambio, azione.Id, azione.DaContenuto, annulla) : liste.Annulla(chi, cambio, azione.Id, annulla));
                    break;
                default:
                    var correzione = azione.Correzione!;

                    // Un annullamento interrotto può averla già tolta.
                    var eseguita = azione is { Stato: StatoAzione.Eseguita, InCorso: not StatoAzione.Annullata };
                    if (!esegui && !eseguita && await deposito.Leggi<Contenuto>(chi.FamigliaId, correzione.ContenutoId, annulla) is null)
                    {
                        break;
                    }

                    await contenuti.Correggi(
                        chi, correzione.ContenutoId, esegui ? correzione.Dopo : null,
                        c => esegui ? c.Correggi(correzione, azione.Id, orologio.GetUtcNow()) : c.AnnullaCorrezione(correzione, azione.Id, eseguita, orologio.GetUtcNow()), annulla);
                    break;
            }
        }
        catch (DatiNonValidi)
        {
            // Erano validi quando l'azione è nata: intanto una persona è stata rimossa, o un'area archiviata.
            throw RegolaViolata.AzioneSuperata();
        }
        catch (RegolaViolata e) when (e.Codice is "non_trovato" or "stato_non_compatibile")
        {
            throw RegolaViolata.AzioneSuperata();
        }
    }

    private async Task Crea<T>(Chiamante chi, T voce, IReadOnlyList<string> areeIds, CancellationToken annulla) where T : VoceAgenda
    {
        var creata = await Ripetizioni.SuConflitto(async () =>
        {
            if (await deposito.Leggi<T>(chi.FamigliaId, voce.Id, annulla) is { } esistente)
            {
                var ripetuta = esistente.Valore.RipetiAzione();
                return ReferenceEquals(ripetuta, esistente.Valore) ? esistente : await deposito.Sostituisci(esistente, ripetuta, annulla);
            }

            var convalida = new Convalida();
            await etichette.Persone(convalida, chi.FamigliaId, "personeIds", voce.PersoneIds, null, annulla);
            await etichette.Aree(convalida, chi.FamigliaId, "areeIds", areeIds, null, annulla);
            convalida.Concludi();
            var nuova = voce with { FamigliaId = chi.FamigliaId, CreatoDa = chi.Membro!.Id, CreatoIl = orologio.GetUtcNow() };
            return new Documento<T>(nuova, (await deposito.Scrivi(chi.FamigliaId, [new Scrittura.Crea(nuova)], annulla))[0]);
        });
        await etichette.Ricontrolla(creata, annulla);
    }

    private Task Togli<T>(Chiamante chi, string id, CancellationToken annulla) where T : VoceAgenda => Ripetizioni.SuConflitto(async () =>
    {
        // Se non c'è, l'azione non era mai stata eseguita, oppure è stata cancellata in modo definitivo.
        if (await deposito.Leggi<T>(chi.FamigliaId, id, annulla) is { } letta && letta.Valore.AnnullaAzione(orologio.GetUtcNow()) is var nuova && !ReferenceEquals(nuova, letta.Valore))
        {
            await deposito.Sostituisci(letta, nuova, annulla);
        }

        return true;
    });

    private async Task CreaNota(Chiamante chi, NotaDaCreare nota, CancellationToken annulla)
    {
        if (await contenuti.CreaNota(chi, nota, annulla) is { Valore: { EliminatoIl: not null } nelCestino })
        {
            if (nelCestino.EliminatoDa != chi.Membro!.Id)
            {
                throw RegolaViolata.AzioneSuperata();
            }

            await cestino.Ripristina(chi, nota.ContenutoId, annulla);
        }
    }

    /// <summary>Finisce nel cestino, come se l'avesse eliminata chi annulla (F-ELI-01).</summary>
    private async Task TogliNota(Chiamante chi, NotaDaCreare nota, CancellationToken annulla)
    {
        if (await deposito.Leggi<Contenuto>(chi.FamigliaId, nota.ContenutoId, annulla) is not { Valore.EliminatoIl: null })
        {
            return;
        }

        await cestino.Elimina(chi, nota.ContenutoId, false, annulla, contenuto =>
        {
            // Titolo e riassunto li scrive la catalogazione: ciò che ha cambiato una persona è tra i campi corretti.
            if (contenuto.CampiCorretti.Except(ServizioContenuti.CorrettiInizio(nota.PersoneIds, nota.AreeIds)).Any())
            {
                throw RegolaViolata.AzioneSuperata();
            }
        });
    }
}
