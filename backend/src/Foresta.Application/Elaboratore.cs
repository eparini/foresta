using Foresta.Domain;

namespace Foresta.Application;

public enum TipoEsito
{
    /// <summary>`pronto` o `da_verificare`.</summary>
    Concluso,

    /// <summary>Niente da fare: contenuto inesistente, nel cestino, già elaborato o passato ad altri.</summary>
    Superato,

    /// <summary>Lo sta elaborando qualcun altro: si ricontrolla quando la sua presa scade.</summary>
    InCarico,

    /// <summary>Tetto di spesa raggiunto: lo rimette in coda il job.</summary>
    Rinviato,

    /// <summary>Non riuscito, si riprova.</summary>
    DaRiprovare,

    /// <summary>`errore` che non dipende dai tentativi, per esempio un file protetto.</summary>
    NonLeggibile,

    /// <summary>`errore` dopo l'ultimo tentativo.</summary>
    Fallito,
}

/// <param name="Fra">Dopo quanto riprovare, se serve.</param>
/// <param name="Causa">Tipo dell'errore, senza il messaggio: potrebbe contenere testo del documento.</param>
/// <param name="Costo">Milionesimi di euro spesi in questa esecuzione.</param>
/// <param name="CostoPossibile">Stima di ciò che può essere stato speso in più, senza che un servizio lo abbia confermato.</param>
/// <param name="SenzaAnteprima">Come `Causa`, se l'anteprima non è riuscita. Non è un fallimento.</param>
/// <param name="SenzaProposte">Come `Causa`, se le proposte non corrispondono ancora al contenuto. Ci pensa il job.</param>
/// <param name="SenzaAnnuncio">Come `Causa`, se gli altri non saranno avvisati finché non ci pensa il job.</param>
public sealed record EsitoLavoro(TipoEsito Tipo, TimeSpan? Fra = null, string? Causa = null, long Costo = 0, StatoContenuto? Stato = null, string? SenzaAnteprima = null, long CostoPossibile = 0, string? SenzaProposte = null, string? SenzaAnnuncio = null);

/// <summary>
/// Passi da 5 a 8 di SPEC 8.1: testo, catalogazione, proposte, stato finale. Si può interrompere e ripetere in
/// qualsiasi punto. Un contenuto ha una sola esecuzione per volta, quella indicata da `presa`; prima di
/// ogni spesa e prima di salvare si controlla che sia ancora la propria.
/// </summary>
public sealed class Elaboratore(
    IDeposito deposito,
    IArchivioFile file,
    ArchivioTesti testi,
    ILetturaLocale lettura,
    IAnteprime anteprime,
    IRiconoscimentoTesto ocr,
    IDescrizioneImmagini descrizione,
    ILetturaAudio letturaAudio,
    ITrascrizione trascrizione,
    ICatalogatore catalogatore,
    BudgetAi budget,
    Etichette etichette,
    ServizioProposte proposte,
    Annunci annunci,
    ImpostazioniElaborazione impostazioni,
    TimeProvider orologio)
{
    /// <summary>Anche un utente che corregge aggiorna il contenuto: perdere una catalogazione pagata per un conflitto sarebbe uno spreco.</summary>
    private const int RipetizioniSalvataggio = 10;

    /// <summary>[A] Una registrazione fermata al limite può superarlo di poco.</summary>
    private static readonly TimeSpan MargineAudio = TimeSpan.FromSeconds(5);

    /// <summary>[A] Un servizio che chiede di aspettare di più si riprova comunque.</summary>
    private static readonly TimeSpan MassimaAttesa = TimeSpan.FromHours(1);

    /// <summary>Il contenuto non è più di questa esecuzione: il suo lavoro si butta.</summary>
    private sealed class PresaPersa : Exception;

    /// <summary>Finito nel cestino a metà: si ferma prima di spendere altro e riparte se viene ripristinato.</summary>
    private sealed class NelCestino : Exception;

    /// <summary>
    /// Un errore nostro su una risposta già pagata: con lo stesso testo si ripeterebbe uguale, e
    /// riprovare vorrebbe dire pagarlo di nuovo.
    /// </summary>
    private sealed class ErroreDefinitivo(Exception causa) : Exception(causa.GetType().Name);

    private sealed class Spesa(BudgetAi budget) : ContoAi(budget)
    {
        public string? SenzaAnteprima { get; set; }

        public string? SenzaProposte { get; set; }

        public string? SenzaAnnuncio { get; set; }
    }

    /// <summary>Fallisce solo se non riesce a salvare l'esito: allora il messaggio ricompare e si riparte da qui.</summary>
    public async Task<EsitoLavoro> Elabora(LavoroContenuto lavoro, CancellationToken annulla)
    {
        var presa = Identificativo.Nuovo(orologio.GetUtcNow());
        var (preso, fermo) = await Prendi(lavoro, presa, annulla);
        if (preso is null)
        {
            return fermo!;
        }

        var spesa = new Spesa(budget);
        var esito = await Tenta(lavoro, preso, presa, spesa, annulla);
        return esito with { Costo = spesa.Totale, CostoPossibile = spesa.Possibile };
    }

    private async Task<EsitoLavoro> Tenta(LavoroContenuto lavoro, Contenuto preso, string presa, Spesa spesa, CancellationToken annulla)
    {
        using var tempo = CancellationTokenSource.CreateLinkedTokenSource(annulla);
        tempo.CancelAfter(impostazioni.TempoMassimo);
        try
        {
            var concluso = await Esegui(preso, presa, spesa, tempo.Token);
            return new EsitoLavoro(TipoEsito.Concluso, Stato: concluso.Stato, SenzaAnteprima: spesa.SenzaAnteprima, SenzaProposte: spesa.SenzaProposte, SenzaAnnuncio: spesa.SenzaAnnuncio);
        }
        catch (PresaPersa)
        {
            return new EsitoLavoro(TipoEsito.Superato, Causa: nameof(PresaPersa));
        }
        catch (NelCestino)
        {
            await Aggiorna(lavoro, presa, c => c.Rilascia(contaTentativo: false, null, Adesso));
            return new EsitoLavoro(TipoEsito.Superato, Causa: nameof(NelCestino));
        }
        catch (TettoSuperato e)
        {
            await Aggiorna(lavoro, presa, c => c.Rilascia(contaTentativo: false, e.Riprende, Adesso));
            return new EsitoLavoro(TipoEsito.Rinviato);
        }
        catch (FileNonLeggibile e)
        {
            await Aggiorna(lavoro, presa, c => c.SegnaErrore(e.Errore, Adesso));
            return new EsitoLavoro(TipoEsito.NonLeggibile, Causa: e.Errore.ToString());
        }
        catch (ErroreDefinitivo e)
        {
            await Aggiorna(lavoro, presa, c => c.SegnaErrore(ErroreElaborazione.Sconosciuto, Adesso));
            return new EsitoLavoro(TipoEsito.Fallito, Causa: e.Message);
        }
        catch (RichiestaRifiutata e)
        {
            await Aggiorna(lavoro, presa, c => c.SegnaErrore(ErroreElaborazione.Sconosciuto, Adesso));
            return new EsitoLavoro(TipoEsito.Fallito, Causa: Causa(e, e.Motivo));
        }
        catch (Exception) when (annulla.IsCancellationRequested)
        {
            // Il worker si sta spegnendo: un altro può riprendere subito.
            await Aggiorna(lavoro, presa, c => c.Rilascia(contaTentativo: false, null, Adesso));
            return new EsitoLavoro(TipoEsito.DaRiprovare, TimeSpan.Zero, "Spegnimento");
        }
        catch (Exception e)
        {
            var tentativi = preso.Elaborazione.TentativiInvio;
            var servizio = e as ServizioNonDisponibile;
            var causa = Causa(e, servizio?.Motivo);
            if (tentativi < impostazioni.Tentativi)
            {
                var attesa = TimeSpan.FromTicks(Math.Max(impostazioni.Attesa(tentativi).Ticks, Math.Min(servizio?.Attesa?.Ticks ?? 0, MassimaAttesa.Ticks)));
                await Aggiorna(lavoro, presa, c => c.Rilascia(contaTentativo: true, null, Adesso, Rinvii.InCoda(attesa) ? null : Adesso + attesa));
                return new EsitoLavoro(TipoEsito.DaRiprovare, attesa, causa);
            }

            // La lettura dei file ha un suo limite di tempo: se scade quello generale non ha risposto un servizio.
            await Aggiorna(lavoro, presa, c => c.SegnaErrore(
                e is ServizioNonDisponibile or OperationCanceledException ? ErroreElaborazione.ServizioNonDisponibile : ErroreElaborazione.Sconosciuto, Adesso));
            return new EsitoLavoro(TipoEsito.Fallito, Causa: causa);
        }
    }

    private static string Causa(Exception errore, string? motivo) => motivo is null ? errore.GetType().Name : $"{errore.GetType().Name} {motivo}";

    private DateTimeOffset Adesso => orologio.GetUtcNow();

    private Task<(Contenuto?, EsitoLavoro?)> Prendi(LavoroContenuto lavoro, string presa, CancellationToken annulla) =>
        Ripetizioni.SuConflitto<(Contenuto?, EsitoLavoro?)>(async () =>
        {
            var letto = await deposito.Leggi<Contenuto>(lavoro.FamigliaId, lavoro.ContenutoId, annulla);
            var adesso = Adesso;
            switch (letto?.Valore)
            {
                case null or { EliminatoIl: not null } or { Stato: not StatoContenuto.InElaborazione }:
                    return (null, new EsitoLavoro(TipoEsito.Superato, Stato: letto?.Valore.Stato));
                case { } c when c.PresoDa(presa):
                    // La scrittura precedente era riuscita, ma la risposta si è persa.
                    return (c, null);
                case { } c when c.InCarico(adesso):
                    return (null, new EsitoLavoro(TipoEsito.InCarico, c.Elaborazione.PresaFinoAl!.Value - adesso));
                case { Elaborazione.RinviataAl: { } rinviata } when rinviata > adesso:
                case { Elaborazione.RiprendeDal: { } riprende } when riprende > adesso:
                    return (null, new EsitoLavoro(TipoEsito.Rinviato));
                case { } c when c.Elaborazione.TentativiInvio >= impostazioni.Tentativi:
                    // Ogni volta il processo è morto senza poterlo dire: è probabile che sia colpa del file.
                    await deposito.Scrivi(lavoro.FamigliaId, [new Scrittura.Sostituisci(c.SegnaErrore(ErroreElaborazione.Sconosciuto, adesso), letto.Etag)], annulla);
                    return (null, new EsitoLavoro(TipoEsito.Fallito, Causa: "Interruzioni ripetute"));
                case { } c:
                    var preso = c.PrendiInCarico(presa, adesso + impostazioni.DurataPresa, adesso);
                    await deposito.Scrivi(lavoro.FamigliaId, [new Scrittura.Sostituisci(preso, letto.Etag)], annulla);
                    return (preso, null);
            }
        });

    private async Task<Contenuto> Esegui(Contenuto contenuto, string presa, Spesa spesa, CancellationToken annulla)
    {
        var lavoro = new LavoroContenuto(contenuto.FamigliaId, contenuto.Id);
        contenuto = await Anteprima(contenuto, lavoro, presa, spesa, annulla);
        var testo = await Testo(contenuto, spesa, annulla);
        contenuto = await AncoraMio(lavoro, presa, c => c.PassaACatalogazione(Adesso) with
        {
            File = c.File is null ? null : c.File with { Pagine = testo?.PagineTotali ?? c.File.Pagine, Trascritto = testo?.Secondi is not null },
        });

        // Formati solo archiviati (F-ACQ-02) e pagine bianche: non c'è nulla da catalogare, il file resta consultabile.
        if (testo is null || testo.Pagine.All(p => Riscontri.CaratteriUtili(p.Testo) == 0))
        {
            return await Concludi(lavoro, presa, null, null, spesa);
        }

        // Prima di pagare: un testo che non si riesce ad analizzare non deve costare nulla.
        var richiesta = await Richiesta(contenuto, testo, annulla);
        var descritte = testo.Pagine.Where(p => p.Origine == OrigineTesto.Descrizione).ToList();
        var cercabile = new TestoCercabile(
            Unito(testo.Pagine.Except(descritte)), Roma.Giorno(richiesta.DataRiferimento), descritte.Count == 0 ? null : Unito(descritte));
        var risposta = await Spendi(
            contenuto, spesa, catalogatore.Stima(richiesta), () => catalogatore.Cataloga(richiesta, annulla), r => r.Costo, annulla);
        Catalogazione esito;
        try
        {
            esito = Valutazione.Valuta(RispostaCatalogo.Leggi(risposta.Json), richiesta, cercabile, presa);
        }
        catch (Exception e)
        {
            // Anche una risposta fuori schema: è già pagata.
            throw new ErroreDefinitivo(e);
        }

        return await Concludi(lavoro, presa, esito, risposta, spesa);

        static string Unito(IEnumerable<PaginaTesto> pagine) => string.Join('\n', pagine.Select(p => p.Testo));
    }

    /// <summary>
    /// Passo 5, prima di ogni spesa: così ce l'ha anche un contenuto che poi finisce in errore. Se non
    /// riesce si va avanti senza, e non si riprova: manca solo un'immagine.
    /// </summary>
    private async Task<Contenuto> Anteprima(Contenuto contenuto, LavoroContenuto lavoro, string presa, Spesa spesa, CancellationToken annulla)
    {
        if (contenuto.HaAnteprima || contenuto.File is not { } dati || !FormatoFile.ConAnteprima(dati.Mime))
        {
            return contenuto;
        }

        try
        {
            await using var originale = await Originale(contenuto, annulla);
            var jpeg = await anteprime.Crea(dati.Mime, originale, annulla);
            await file.Salva(PercorsiFile.Anteprima(contenuto), jpeg, "image/jpeg", annulla);
        }
        catch (Exception e) when (!annulla.IsCancellationRequested)
        {
            spesa.SenzaAnteprima = e.GetType().Name;
            return contenuto;
        }

        return await AncoraMio(lavoro, presa, c => c with { HaAnteprima = true });
    }

    /// <summary>Passo 5. Nullo se il formato si archivia soltanto.</summary>
    private async Task<TestoEstratto?> Testo(Contenuto contenuto, Spesa spesa, CancellationToken annulla)
    {
        if (contenuto.File is not { Versione: { } versione } dati)
        {
            return ArchivioTesti.DiNota(contenuto);
        }

        if (!FormatoFile.TestoRicercabile(dati.Mime))
        {
            return null;
        }

        var estratto = await testi.Leggi(contenuto, annulla);
        if (FormatoFile.CategoriaDi(dati.Mime) == Categoria.Audio)
        {
            return estratto ?? await Audio(contenuto, dati.Mime, versione, spesa, annulla);
        }

        var immagine = FormatoFile.CategoriaDi(dati.Mime) == Categoria.Immagine;
        if (estratto is null)
        {
            var letto = immagine ? await Immagine(contenuto, dati.Mime, spesa, annulla) : await Documento(contenuto, dati.Mime, spesa, annulla);
            estratto = await testi.Salva(
                contenuto,
                new TestoEstratto { VersioneFile = versione, PagineTotali = letto.PagineTotali, Incompleto = letto.Incompleto, Pagine = letto.Pagine },
                annulla);
        }

        // SPEC 8.2. Il testo dell'OCR è già salvato: se la descrizione fallisce o viene rinviata non si ripaga.
        if (immagine
            && estratto.Pagine.All(p => p.Origine != OrigineTesto.Descrizione)
            && estratto.Pagine.Sum(p => Riscontri.CaratteriUtili(p.Testo)) < impostazioni.CaratteriUtiliImmagine)
        {
            var descritta = await Spendi(contenuto, spesa, descrizione.Stima(), async () =>
            {
                await using var originale = await Originale(contenuto, annulla);
                return await descrizione.Descrivi(dati.Mime, originale, annulla);
            }, d => d.Costo, annulla);
            estratto = await testi.Salva(
                contenuto,
                estratto with { Pagine = [.. estratto.Pagine, new PaginaTesto(estratto.Pagine.Count + 1, descritta.Testo, OrigineTesto.Descrizione)] },
                annulla);
        }

        return estratto;
    }

    private async Task<TestoLocale> Documento(Contenuto contenuto, string mime, Spesa spesa, CancellationToken annulla)
    {
        TestoLocale locale;
        await using (var originale = await Originale(contenuto, annulla))
        {
            locale = await lettura.Leggi(mime, originale, annulla);
        }

        var pagine = locale.DaRiconoscere.Take(impostazioni.PagineOcr).ToList();
        if (pagine.Count == 0)
        {
            return locale;
        }

        TestoRiconosciuto riconosciuto;
        try
        {
            riconosciuto = await Spendi(contenuto, spesa, ocr.Stima(pagine.Count), async () =>
            {
                await using var originale = await Originale(contenuto, annulla);
                return await ocr.Riconosci(mime, originale, pagine, annulla);
            }, r => r.Costo, annulla);
        }
        catch (FileNonLeggibile) when (locale.Pagine.Any(p => Riscontri.CaratteriUtili(p.Testo) > 0))
        {
            // Ciò che si è già letto vale più di niente.
            return locale with { Incompleto = true };
        }

        // Il piano gratuito di un servizio può leggere solo le prime pagine, senza dirlo.
        var lette = riconosciuto.Pagine.Where(p => pagine.Contains(p.Numero)).ToList();
        return locale with
        {
            Incompleto = locale.Incompleto || lette.Count < locale.DaRiconoscere.Count,
            Pagine = [.. locale.Pagine.Where(p => !pagine.Contains(p.Numero)).Concat(lette).OrderBy(p => p.Numero)],
        };
    }

    private async Task<TestoLocale> Immagine(Contenuto contenuto, string mime, Spesa spesa, CancellationToken annulla)
    {
        var riconosciuto = await Spendi(contenuto, spesa, ocr.Stima(1), async () =>
        {
            await using var originale = await Originale(contenuto, annulla);
            return await ocr.Riconosci(mime, originale, null, annulla);
        }, r => r.Costo, annulla);
        return new TestoLocale(null, riconosciuto.Pagine, []);
    }

    /// <summary>Si salva prima di catalogare: un guasto dopo non la fa ripagare.</summary>
    private async Task<TestoEstratto> Audio(Contenuto contenuto, string mime, string versione, Spesa spesa, CancellationToken annulla)
    {
        AudioLetto audio;
        await using (var originale = await Originale(contenuto, annulla))
        {
            audio = await letturaAudio.Leggi(mime, originale, annulla);
        }

        // Anche se è troppo lungo: l'app lo dice.
        await AncoraMio(new LavoroContenuto(contenuto.FamigliaId, contenuto.Id), contenuto.Elaborazione.Presa!, c => c with
        {
            File = c.File! with { DurataSecondi = (int)Math.Round(audio.Durata.TotalSeconds) },
        });
        if (audio.Massima > impostazioni.DurataAudio + MargineAudio)
        {
            throw new FileNonLeggibile(ErroreElaborazione.AudioTroppoLungo);
        }

        // Se il servizio dice un'altra durata si conta la più lunga.
        var misurato = trascrizione.Stima(audio.Durata);
        var trascritto = await Spendi(
            contenuto, spesa, trascrizione.Stima(audio.Massima), () => trascrizione.Trascrivi(audio.Mime, audio.Dati, annulla), t => Math.Max(t.Costo, misurato), annulla);
        var (pagine, secondi) = Battute.Da(trascritto);
        return await testi.Salva(contenuto, new TestoEstratto { VersioneFile = versione, Pagine = pagine, Secondi = secondi }, annulla);
    }

    private async Task<Stream> Originale(Contenuto contenuto, CancellationToken annulla) =>
        await file.Leggi(PercorsiFile.Originale(contenuto), annulla) ?? throw new FileNotFoundException("Originale assente");

    /// <summary>Ultimo controllo prima di pagare: un contenuto passato ad altri o nel cestino non costa nulla.</summary>
    private async Task<T> Spendi<T>(Contenuto contenuto, Spesa spesa, long stima, Func<Task<T>> chiamata, Func<T, long> costo, CancellationToken annulla)
    {
        await AncoraMio(new LavoroContenuto(contenuto.FamigliaId, contenuto.Id), contenuto.Elaborazione.Presa!, null);
        return await spesa.Spendi(contenuto.FamigliaId, stima, chiamata, costo, annulla);
    }

    private async Task<RichiestaCatalogo> Richiesta(Contenuto contenuto, TestoEstratto testo, CancellationToken annulla)
    {
        var membri = await deposito.Elenca<Membro>(contenuto.FamigliaId, annulla);
        var aree = await deposito.Elenca<Area>(contenuto.FamigliaId, annulla);
        var rimasti = impostazioni.CaratteriModello;
        var pagine = new List<PaginaTesto>();
        foreach (var pagina in testo.Pagine)
        {
            if (rimasti <= 0)
            {
                break;
            }

            var parte = pagina.Testo.Length <= rimasti ? pagina.Testo : pagina.Testo[..rimasti];
            pagine.Add(pagina with { Testo = parte });
            rimasti -= parte.Length;
        }

        return new RichiestaCatalogo(
            contenuto.Categoria,
            contenuto.File?.NomeOriginale,
            DateAmmesse.Contiene(contenuto.DataRiferimento) ? contenuto.DataRiferimento : contenuto.CreatoIl,
            [.. membri.Select(m => m.Valore).Where(m => m.RimossoIl is null).OrderBy(m => m.Id, StringComparer.Ordinal).Select(m => new MembroNoto(m.Id, m.Nome, m.Soprannomi))],
            [.. aree.Select(a => a.Valore).Where(a => !a.Archiviata).OrderBy(a => a.Ordine).ThenBy(a => a.Id, StringComparer.Ordinal).Select(a => new AreaNota(a.Id, a.Nome))],
            pagine,
            testo.Incompleto || pagine.Sum(p => p.Testo.Length) < testo.Pagine.Sum(p => p.Testo.Length) || testo.PagineTotali > testo.Pagine.Count);
    }

    /// <summary>
    /// Passo 7. Prima dello stato finale: chi vede il contenuto pronto trova già le proposte. Un guasto qui non deve far
    /// ripagare il modello, tanto si riallineano dopo.
    /// </summary>
    private async Task Proponi(LavoroContenuto lavoro, string presa, Catalogazione? esito)
    {
        try
        {
            await proposte.Anticipa(
                lavoro.FamigliaId, lavoro.ContenutoId, presa, c => esito?.Applica(c) ?? c, esito?.Estratto ?? Estratto.Vuoto, CancellationToken.None);
        }
        catch (Exception)
        {
            // Vedi Concludi.
        }
    }

    /// <summary>
    /// Passo 8. I risultati si applicano al contenuto com'è adesso, non com'era all'inizio: una
    /// correzione arrivata nel frattempo vince (F-CAT-05). Nel cestino si salva lo stesso, è già pagato.
    /// </summary>
    private async Task<Contenuto> Concludi(LavoroContenuto lavoro, string presa, Catalogazione? esito, RispostaModello? risposta, Spesa spesa)
    {
        await Proponi(lavoro, presa, esito);
        var salvato = await Aggiorna(lavoro, presa, c =>
        {
            var applicato = esito?.Applica(c) ?? c;
            return (applicato with
            {
                Elaborazione = applicato.Elaborazione with { Modello = risposta?.Modello, VersionePrompt = risposta?.VersionePrompt, Incompleta = esito?.Incompleta ?? false },
            }).ConcludiElaborazione(esito?.Domande ?? [], Adesso);
        }, () => proposte.Segna(lavoro.FamigliaId, lavoro.ContenutoId, esito?.Estratto ?? Estratto.Vuoto, CancellationToken.None));

        // Una persona rimossa dopo che il modello ne ha letto l'elenco perde l'etichetta (F-IMP-05).
        var concluso = (await etichette.Ricontrolla(salvato ?? throw new PresaPersa(), CancellationToken.None)).Valore;
        try
        {
            // Tra le proposte e lo stato finale può essere arrivata una correzione.
            await proposte.Allinea(lavoro.FamigliaId, lavoro.ContenutoId, CancellationToken.None);
        }
        catch (Exception e)
        {
            spesa.SenzaProposte = e.GetType().Name;
        }

        try
        {
            await annunci.Annuncia(lavoro.FamigliaId, lavoro.ContenutoId, CancellationToken.None);
        }
        catch (Exception e)
        {
            spesa.SenzaAnnuncio = e.GetType().Name;
        }

        return concluso;
    }

    /// <summary>Salva un passo, o solo controlla se `cambia` è nullo.</summary>
    private async Task<Contenuto> AncoraMio(LavoroContenuto lavoro, string presa, Func<Contenuto, Contenuto>? cambia)
    {
        var aggiornato = await Aggiorna(lavoro, presa, c => c.EliminatoIl is not null ? throw new NelCestino() : cambia?.Invoke(c) ?? c);
        return aggiornato?.Valore ?? throw new PresaPersa();
    }

    /// <summary>Rilegge e cambia il contenuto solo se è ancora di questa esecuzione; altrimenti torna nullo.</summary>
    /// <param name="insieme">Altre scritture della stessa transazione.</param>
    private Task<Documento<Contenuto>?> Aggiorna(LavoroContenuto lavoro, string presa, Func<Contenuto, Contenuto> cambia, Func<Task<Scrittura>>? insieme = null) =>
        Ripetizioni.SuConflitto(async () =>
        {
            var letto = await deposito.Leggi<Contenuto>(lavoro.FamigliaId, lavoro.ContenutoId, CancellationToken.None);
            if (letto is null || !letto.Valore.PresoDa(presa))
            {
                return null;
            }

            var nuovo = cambia(letto.Valore);
            if (ReferenceEquals(nuovo, letto.Valore))
            {
                return letto;
            }

            Scrittura[] scritture = [new Scrittura.Sostituisci(nuovo, letto.Etag), .. insieme is null ? [] : new[] { await insieme() }];
            return new Documento<Contenuto>(nuovo, (await deposito.Scrivi(lavoro.FamigliaId, scritture, CancellationToken.None))[0]);
        }, RipetizioniSalvataggio);
}
