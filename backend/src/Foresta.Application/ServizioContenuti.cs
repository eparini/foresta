using System.Buffers;
using System.Buffers.Text;
using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using Foresta.Domain;

namespace Foresta.Application;

/// <summary>F-ACQ-10.</summary>
public sealed class FileGiaPresente(string contenutoId) : Exception("file_gia_presente")
{
    public string ContenutoId { get; } = contenutoId;
}

/// <param name="Caricamento">Nullo quando non c'è un file da inviare.</param>
public sealed record ContenutoCreato(Documento<Contenuto> Contenuto, Caricamento? Caricamento);

/// <param name="Nomi">Di tutti i membri, anche di chi è stato rimosso (F-NUC-08).</param>
/// <param name="NonAttivi">Membri rimossi e aree archiviate, da non proporre in una domanda (F-CAT-03).</param>
public sealed record Riferimenti(IReadOnlyDictionary<string, string> Nomi, IReadOnlySet<string> NonAttivi);

public sealed record TestoAudio(int DurataSecondi, IReadOnlyList<Battuta> Battute);

public sealed record PaginaContenuti(IReadOnlyList<Documento<Contenuto>> Voci, string? CursoreSuccessivo);

/// <summary>Acquisizione, consultazione e correzione dei contenuti (SPEC 4.2, 4.3, 4.9, 8.1).</summary>
public sealed class ServizioContenuti(
    IDeposito deposito, IRicercaContenuti ricerca, IArchivioFrammenti frammenti, IArchivioFile file, ArchivioTesti testi, ICodaElaborazione coda, Etichette etichette, ServizioProposte proposte, TimeProvider orologio)
{
    public static readonly TimeSpan DurataScrittura = TimeSpan.FromMinutes(15);
    public static readonly TimeSpan DurataLettura = TimeSpan.FromMinutes(5);
    private const int CaratteriTitolo = 80;

    /// <summary>In una query, che può arrivare a 512 KB: ognuno ne occupa 29 byte.</summary>
    private const int MassimoIdentificativi = 10_000;

    /// <summary>SPEC 8.1, passi 1 e 2. Ripetuta con la stessa chiave rinnova l'URL, o rimette in coda la nota.</summary>
    public async Task<ContenutoCreato> Crea(Chiamante chi, ChiaveRichiesta richiesta, NuovoContenuto nuovo, CancellationToken annulla)
    {
        var adesso = orologio.GetUtcNow();
        var bozza = Prepara(chi, nuovo, adesso);

        var id = await deposito.Riserva(chi.Utente.Id, richiesta, "creaContenuto", adesso, annulla);
        var creato = await Crea(id, bozza, nuovo.File?.ConsentiDoppione == true, annulla);
        return new ContenutoCreato(
            creato, creato.Valore.Stato == StatoContenuto.InCaricamento ? await Firma(creato.Valore, annulla) : null);
    }

    /// <summary>F-CHA-04. Se c'è già, anche nel cestino, la restituisce com'è.</summary>
    internal Task<Documento<Contenuto>> CreaNota(Chiamante chi, NotaDaCreare nota, CancellationToken annulla) =>
        Crea(nota.ContenutoId, Prepara(chi, new NuovoContenuto(Origine.Chat, Nota: new NuovaNota(nota.Testo, nota.PersoneIds, nota.AreeIds)), orologio.GetUtcNow(), dallaChat: true), false, annulla);

    /// <summary>Le etichette scelte da una persona valgono come correzioni: la catalogazione non le cambia.</summary>
    internal static IEnumerable<string> CorrettiInizio(IReadOnlyList<string> personeIds, IReadOnlyList<string> areeIds) =>
        [.. personeIds.Count > 0 ? ["personeIds"] : Array.Empty<string>(), .. areeIds.Count > 0 ? ["areeIds"] : Array.Empty<string>()];

    private async Task<Documento<Contenuto>> Crea(string id, Contenuto bozza, bool consentiDoppione, CancellationToken annulla)
    {
        var (famigliaId, adesso) = (bozza.FamigliaId, bozza.CreatoIl);
        var creato = await Ripetizioni.SuConflitto(async () =>
        {
            if (await deposito.Leggi<Contenuto>(famigliaId, id, annulla) is { } esistente)
            {
                return esistente.Valore.Stato == StatoContenuto.InCaricamento ? await Rinnova(esistente, annulla) : esistente;
            }

            if (await deposito.Leggi<CancellazioneContenuto>(famigliaId, id, annulla) is not null)
            {
                throw RegolaViolata.StatoNonCompatibile();
            }

            var contenuto = bozza with { Id = id };
            var scritture = new List<Scrittura>
            {
                new Scrittura.Crea(contenuto),
                new Scrittura.Crea(new AvvisoContenuto { Id = AvvisoContenuto.IdDi(id), FamigliaId = famigliaId, ContenutoId = id, CreatoIl = adesso }),
            };
            if (contenuto.File is { Sha256: var sha256 })
            {
                // L'impronta si legge prima della ricerca: un file uguale aggiunto dopo la ricerca l'ha cambiata.
                var impronta = await deposito.Leggi<ImprontaFile>(famigliaId, sha256, annulla);
                // Si esclude questo stesso contenuto, che una richiesta uguale può aver appena creato.
                if (!consentiDoppione
                    && await ricerca.Doppione(famigliaId, contenuto.CreatoDa, sha256, id, adesso, annulla) is { } altro)
                {
                    throw new FileGiaPresente(altro);
                }

                var nuova = new ImprontaFile { Id = sha256, FamigliaId = famigliaId };
                scritture.Add(impronta is null ? new Scrittura.Crea(nuova) : new Scrittura.Sostituisci(nuova, impronta.Etag));
            }
            else
            {
                var convalida = new Convalida();
                await etichette.Convalida(convalida, famigliaId, contenuto.PersoneIds, contenuto.AreeIds, null, annulla);
                convalida.Concludi();
            }

            var etag = await deposito.Scrivi(famigliaId, scritture, annulla);
            return await etichette.Ricontrolla(new Documento<Contenuto>(contenuto, etag[0]), CancellationToken.None);
        });

        await AccodaSeInCoda(creato.Valore);
        return creato;
    }

    /// <summary>F-ACQ-08.</summary>
    public async Task<Caricamento> RinnovaCaricamento(Chiamante chi, string contenutoId, CancellationToken annulla)
    {
        var rinnovato = await Ripetizioni.SuConflitto(async () =>
        {
            var letto = await deposito.Trova(chi, contenutoId, annulla);
            return letto.Valore.Stato == StatoContenuto.InCaricamento
                ? await Rinnova(letto, annulla)
                : throw RegolaViolata.StatoNonCompatibile();
        });
        return await Firma(rinnovato.Valore, annulla);
    }

    /// <summary>SPEC 8.1, passo 4. Ripeterla dopo un successo rimette in coda, se il worker non ha ancora iniziato.</summary>
    public async Task<Documento<Contenuto>> Completa(Chiamante chi, string contenutoId, CancellationToken annulla)
    {
        var completato = await Ripetizioni.SuConflitto(async () =>
        {
            var letto = await deposito.Trova(chi, contenutoId, annulla);
            return letto.Valore.Stato == StatoContenuto.InCaricamento ? await Accetta(chi, letto, annulla) : letto;
        });

        await AccodaSeInCoda(completato.Valore);
        await EliminaSePossibile(PercorsiFile.Caricamento(completato.Valore));
        return completato;
    }

    public Task<Documento<Contenuto>> Leggi(Chiamante chi, string contenutoId, CancellationToken annulla) =>
        deposito.Trova(chi, contenutoId, annulla);

    /// <summary>
    /// F-SEZ-01, F-SEZ-03, F-SEZ-05. Il testo si cerca parola per parola, anche dentro i file, e l'ordine resta
    /// quello dell'elenco: non servono vettori e non costa nulla di AI.
    /// </summary>
    public async Task<PaginaContenuti> Elenca(Chiamante chi, FiltroContenuti filtro, string? cursore, CancellationToken annulla)
    {
        var famigliaId = chi.FamigliaId;
        var voci = await Cerca(famigliaId, filtro with { Dopo = Cursore.Leggi(cursore, filtro.Cestino), Massimo = filtro.Massimo + 1 }, annulla);
        return voci.Count <= filtro.Massimo
            ? new PaginaContenuti(voci, null)
            : new PaginaContenuti([.. voci.Take(filtro.Massimo)], Cursore.Scrivi(voci[filtro.Massimo - 1].Valore, filtro.Cestino));
    }

    /// <summary>
    /// Una parola molto comune può stare in migliaia di file, e una query ha un limite di dimensione: gli
    /// identificativi si dividono e i risultati si riuniscono. Ogni contenuto sta per intero in un solo gruppo.
    /// </summary>
    private async Task<IReadOnlyList<Documento<Contenuto>>> Cerca(string famigliaId, FiltroContenuti filtro, CancellationToken annulla)
    {
        var neiFile = await Task.WhenAll(filtro.Parole.Select(p => frammenti.ConParola(famigliaId, p, annulla)));
        var gruppi = neiFile.SelectMany((ids, parola) => ids.Select(id => (Id: id, Parola: parola)))
            .GroupBy(v => v.Id, v => v.Parola).Chunk(Math.Max(1, MassimoIdentificativi / Math.Max(1, filtro.Parole.Count)))
            .Select(g => g.ToDictionary(c => c.Key, c => c.ToHashSet())).ToList();
        if (gruppi.Count == 0)
        {
            return await ricerca.Cerca(famigliaId, filtro, annulla);
        }

        var trovati = new List<Documento<Contenuto>>();
        foreach (var gruppo in gruppi)
        {
            trovati.AddRange(await ricerca.Cerca(famigliaId, filtro with
            {
                NeiFile = [.. filtro.Parole.Select((_, i) => gruppo.Where(c => c.Value.Contains(i)).Select(c => c.Key).ToList())],
            }, annulla));
        }

        return gruppi.Count == 1 ? trovati :
        [
            .. trovati.DistinctBy(c => c.Valore.Id)
                .OrderByDescending(c => filtro.Cestino ? c.Valore.EliminatoIl : c.Valore.CreatoIl)
                .ThenByDescending(c => c.Valore.Id, StringComparer.Ordinal)
                .Take(filtro.Massimo),
        ];
    }

    public Task<Conteggi> Conta(Chiamante chi, CancellationToken annulla) => ricerca.Conta(chi.FamigliaId, annulla);

    /// <summary>Ciò che serve per mostrare quei contenuti.</summary>
    public async Task<Riferimenti> Riferimenti(Chiamante chi, IEnumerable<Documento<Contenuto>> contenuti, CancellationToken annulla)
    {
        var membri = await deposito.Elenca<Membro>(chi.FamigliaId, annulla);
        var aree = contenuti.Any(c => c.Valore.DomandaVerifica?.Campo == "areeIds") ? await deposito.Elenca<Area>(chi.FamigliaId, annulla) : [];
        return new Riferimenti(
            membri.ToDictionary(m => m.Valore.Id, m => m.Valore.Nome),
            membri.Where(m => m.Valore.RimossoIl is not null).Select(m => m.Valore.Id)
                .Concat(aree.Where(a => a.Valore.Archiviata).Select(a => a.Valore.Id)).ToHashSet());
    }

    /// <summary>F-CAT-05, F-CAT-03.</summary>
    public async Task<Documento<Contenuto>> Modifica(
        Chiamante chi, string contenutoId, string etag, ModificaContenuto modifica, CancellationToken annulla)
    {
        var modificato = await Ripetizioni.SuConflitto(async () =>
        {
            var letto = await deposito.Trova(chi, contenutoId, annulla);
            Versione.Verifica(etag, letto.Etag);

            var convalida = new Convalida();
            var pulita = modifica.Convalida(convalida);
            convalida.Concludi();
            var completa = pulita.ConRisposta(letto.Valore);
            await etichette.Convalida(convalida, chi.FamigliaId, completa.PersoneIds, completa.AreeIds, letto.Valore, annulla);
            convalida.Concludi();
            return await Salva(letto, completa.Applica(letto.Valore, orologio.GetUtcNow()), annulla, await proposte.Segna(chi.FamigliaId, contenutoId, null, annulla));
        });

        return await Corretto(modificato, modifica.Testo is not null);
    }

    /// <summary>Una correzione della chat, o il suo annullamento (F-CHA-04, F-CHA-05).</summary>
    /// <param name="nuovi">Persone e aree da controllare. Nullo se tornano quelle di prima.</param>
    /// <param name="cambia">Restituisce lo stesso contenuto se non c'è nulla da cambiare.</param>
    internal async Task Correggi(Chiamante chi, string contenutoId, ValoriContenuto? nuovi, Func<Contenuto, Contenuto> cambia, CancellationToken annulla)
    {
        var modificato = await Ripetizioni.SuConflitto(async () =>
        {
            var letto = await deposito.Trova(chi, contenutoId, annulla);
            var nuovo = cambia(letto.Valore);
            if (!ReferenceEquals(nuovo, letto.Valore))
            {
                var convalida = new Convalida();
                await etichette.Convalida(convalida, chi.FamigliaId, nuovi?.PersoneIds, nuovi?.AreeIds, letto.Valore, annulla);
                convalida.Concludi();
                return await Salva(letto, nuovo, annulla, await proposte.Segna(chi.FamigliaId, contenutoId, null, annulla));
            }

            return letto;
        });
        await Corretto(modificato, false);
    }

    private async Task<Documento<Contenuto>> Corretto(Documento<Contenuto> modificato, bool nuovoTesto)
    {
        modificato = await etichette.Ricontrolla(modificato, CancellationToken.None);
        if (nuovoTesto)
        {
            await AccodaSeInCoda(modificato.Valore);
        }

        try
        {
            // F-PAG-02: con l'importo che mancava nasce il pagamento.
            await proposte.Allinea(modificato.Valore.FamigliaId, modificato.Valore.Id, CancellationToken.None);
        }
        catch (Exception)
        {
            // La correzione è salvata: alle proposte ci pensa il job.
        }

        await coda.ChiediAllineamento(modificato.Valore);
        return modificato;
    }

    public async Task<UrlLettura> UrlFile(Chiamante chi, string contenutoId, bool anteprima, CancellationToken annulla)
    {
        var contenuto = (await deposito.Trova(chi, contenutoId, annulla)).Valore;
        if (contenuto.Stato == StatoContenuto.InCaricamento || (anteprima ? !contenuto.HaAnteprima : contenuto.File is null))
        {
            throw new RegolaViolata("non_trovato");
        }

        var (percorso, mime) = anteprima
            ? (PercorsiFile.Anteprima(contenuto), "image/jpeg")
            : (PercorsiFile.Originale(contenuto), contenuto.File!.Mime);
        return await file.FirmaLettura(percorso, mime, orologio.GetUtcNow() + DurataLettura, annulla);
    }

    /// <summary>
    /// F-CAT-06. Anche per un audio mai trascritto. Per un contenuto ancora in coda rimanda solo il messaggio: è il modo di rimediare a
    /// un accodamento fallito.
    /// </summary>
    public async Task<Documento<Contenuto>> Riprova(Chiamante chi, string contenutoId, CancellationToken annulla)
    {
        var riprovato = await Ripetizioni.SuConflitto(async () =>
        {
            var letto = await deposito.Trova(chi, contenutoId, annulla);
            return letto.Valore switch
            {
                { EliminatoIl: null, Stato: StatoContenuto.InElaborazione, Elaborazione.Passo: PassoElaborazione.InCoda } => letto,
                { EliminatoIl: null } c when c.Stato == StatoContenuto.Errore || c.Trascrivibile =>
                    await Salva(letto, letto.Valore.AvviaElaborazione(orologio.GetUtcNow()), annulla),
                _ => throw RegolaViolata.StatoNonCompatibile(),
            };
        });
        await AccodaSeInCoda(riprovato.Valore);
        return riprovato;
    }

    /// <summary>F-ACQ-06, F-SEZ-04.</summary>
    public async Task<TestoAudio> Trascrizione(Chiamante chi, string contenutoId, CancellationToken annulla)
    {
        var contenuto = (await deposito.Trova(chi, contenutoId, annulla)).Valore;
        return contenuto is { Categoria: Categoria.Audio, File: { Versione: not null } dati } && await testi.Leggi(contenuto, annulla) is { Secondi: not null } testo
            ? new TestoAudio(dati.DurataSecondi ?? 0, Battute.Tutte(testo))
            : throw new RegolaViolata("non_trovato");
    }

    private static Contenuto Prepara(Chiamante chi, NuovoContenuto nuovo, DateTimeOffset adesso, bool dallaChat = false)
    {
        var convalida = new Convalida();
        convalida.Richiedi("", nuovo.File is null != nuovo.Nota is null, "Esattamente uno tra file e nota");
        convalida.Richiedi("lottoId", nuovo.LottoId is null || Identificativo.Valido(nuovo.LottoId), "ULID non valido");
        convalida.Richiedi("origine", nuovo.File is not null
            ? nuovo.Origine is Origine.Condivisione or Origine.Scanner or Origine.Registrazione or Origine.File
            : nuovo.Origine is Origine.Incolla or Origine.Scritta or Origine.Condivisione || (dallaChat && nuovo.Origine == Origine.Chat), "Non ammessa per questo contenuto");
        convalida.Richiedi(
            "dataRiferimento", nuovo.DataRiferimento is not { } riferimento || DateAmmesse.Contiene(riferimento), $"Dal {DateAmmesse.PrimoAnno} al {DateAmmesse.UltimoAnno}");
        var dati = nuovo.File?.Convalida(convalida);
        var testo = nuovo.Nota?.Testo;
        convalida.Richiedi(
            "nota.testo", testo is null || (testo.Length <= NuovaNota.MassimoCaratteri && !string.IsNullOrWhiteSpace(testo)), $"Da 1 a {NuovaNota.MassimoCaratteri} caratteri");
        convalida.Concludi();

        var categoria = dati is null ? Categoria.Nota : FormatoFile.CategoriaDi(dati.Mime);
        if (dati?.Byte > FormatoFile.ByteMassimi(categoria))
        {
            throw new RegolaViolata("file_troppo_grande");
        }

        var persone = nuovo.Nota?.PersoneIds ?? [];
        var aree = nuovo.Nota?.AreeIds ?? [];
        var contenuto = new Contenuto
        {
            Id = "",
            FamigliaId = chi.FamigliaId,
            Categoria = categoria,
            Origine = nuovo.Origine,
            Stato = StatoContenuto.InCaricamento,
            LottoId = nuovo.LottoId,
            Titolo = dati?.NomeOriginale ?? InizioDi(testo!),
            Testo = testo,
            File = dati,
            CaricamentoScadeIl = dati is null ? null : adesso + DurataScrittura,
            PersoneIds = persone,
            AreeIds = aree,
            CampiCorretti = [.. CorrettiInizio(persone, aree)],
            DataRiferimento = nuovo.DataRiferimento ?? adesso,
            CreatoDa = chi.Membro!.Id,
            CreatoIl = adesso,
            AggiornatoIl = adesso,
        };
        return dati is null ? contenuto.AvviaElaborazione(adesso) : contenuto;
    }

    /// <summary>
    /// Verifica, copia e salva. Più `completa` possono sovrapporsi: ognuna lavora su una propria
    /// copia e vale quella della prima che salva il contenuto.
    /// </summary>
    private async Task<Documento<Contenuto>> Accetta(Chiamante chi, Documento<Contenuto> letto, CancellationToken annulla)
    {
        Contenuto verificato;
        try
        {
            verificato = await Verifica(letto.Valore, annulla);
        }
        catch (Exception e) when (e is FileCambiato or RegolaViolata)
        {
            // Chi arriva primo elimina il caricamento, e l'app può riscriverlo: prima di dare torto
            // al file si guarda se il contenuto è già stato accettato.
            var attuale = await deposito.Trova(chi, letto.Valore.Id, annulla);
            if (attuale.Valore.Stato != StatoContenuto.InCaricamento)
            {
                return attuale;
            }

            if (e is not FileCambiato cambiato)
            {
                throw;
            }

            throw cambiato.Mancante ? new RegolaViolata("file_mancante") : new ConflittoScrittura();
        }

        var adesso = orologio.GetUtcNow();
        var nuovo = verificato.AvviaElaborazione(adesso) with { CaricamentoScadeIl = null };
        try
        {
            var etag = await deposito.Scrivi(
                nuovo.FamigliaId, [new Scrittura.Sostituisci(nuovo, letto.Etag), new Scrittura.Crea(RiordinoFile.Di(nuovo, adesso))], annulla);
            return new Documento<Contenuto>(nuovo, etag[0]);
        }
        catch (ConflittoScrittura)
        {
            // Un conflitto può nascondere una scrittura riuscita con la risposta persa: la propria copia
            // si elimina solo se il contenuto ne indica un'altra. Nel dubbio ci pensa il job.
            if ((await deposito.Leggi<Contenuto>(nuovo.FamigliaId, nuovo.Id, annulla))?.Valore.File?.Versione is { } accettata
                && accettata != nuovo.File!.Versione)
            {
                await EliminaSePossibile(PercorsiFile.Originale(nuovo));
            }

            throw;
        }
    }

    /// <summary>Confronta il file ricevuto con quello dichiarato e ne fa una copia che nessun URL può toccare.</summary>
    private async Task<Contenuto> Verifica(Contenuto contenuto, CancellationToken annulla)
    {
        var dichiarato = contenuto.File!;
        var origine = PercorsiFile.Caricamento(contenuto);
        var (versione, sha256, inizio) = await file.Esamina(origine, async ricevuto =>
        {
            var (impronta, primi) = ricevuto.Byte == dichiarato.Byte ? await Impronta(ricevuto.Contenuto, annulla) : throw NonCorrispondente();
            return (ricevuto.Versione, impronta, primi);
        }, annulla);
        var mime = FormatoFile.Riconosci(inizio, dichiarato.Mime, dichiarato.NomeOriginale);
        if (sha256 != dichiarato.Sha256 || mime is null || dichiarato.Byte > FormatoFile.ByteMassimi(FormatoFile.CategoriaDi(mime)))
        {
            throw NonCorrispondente();
        }

        var verificato = contenuto with
        {
            Categoria = FormatoFile.CategoriaDi(mime),
            File = dichiarato with
            {
                Mime = mime,
                Versione = Identificativo.Nuovo(orologio.GetUtcNow()),
                Estensione = FormatoFile.EstensioneDi(mime, dichiarato.NomeOriginale),
            },
        };
        var copia = PercorsiFile.Originale(verificato);
        try
        {
            var copiati = await file.Copia(origine, versione, copia, annulla);
            return copiati == dichiarato.Byte ? verificato : throw new IOException("Copia incompleta");
        }
        catch
        {
            await EliminaSePossibile(copia);
            throw;
        }

        static RegolaViolata NonCorrispondente() => new("file_non_corrispondente");
    }

    private static async Task<(string Sha256, byte[] Inizio)> Impronta(Stream dati, CancellationToken annulla)
    {
        using var sha256 = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
        var blocco = ArrayPool<byte>.Shared.Rent(128 * 1024);
        try
        {
            var letti = await dati.ReadAtLeastAsync(blocco, FormatoFile.ByteIniziali, throwOnEndOfStream: false, annulla);
            var inizio = blocco[..Math.Min(letti, FormatoFile.ByteIniziali)];
            while (letti > 0)
            {
                sha256.AppendData(blocco, 0, letti);
                letti = await dati.ReadAsync(blocco, annulla);
            }

            return (Convert.ToHexStringLower(sha256.GetHashAndReset()), inizio);
        }
        finally
        {
            ArrayPool<byte>.Shared.Return(blocco);
        }
    }

    /// <summary>Un file avanzato lo elimina il job: non è un motivo per far fallire la richiesta.</summary>
    private async Task EliminaSePossibile(string percorso)
    {
        try
        {
            await file.Elimina(percorso, CancellationToken.None);
        }
        catch (Exception)
        {
            // Vedi Pulizia.
        }
    }

    /// <summary>La scadenza si salva prima di firmare: chi cerca doppioni sa se l'invio è ancora possibile.</summary>
    private Task<Documento<Contenuto>> Rinnova(Documento<Contenuto> letto, CancellationToken annulla) =>
        Salva(letto, letto.Valore with { CaricamentoScadeIl = orologio.GetUtcNow() + DurataScrittura }, annulla);

    private Task<Caricamento> Firma(Contenuto contenuto, CancellationToken annulla) =>
        file.FirmaScrittura(PercorsiFile.Caricamento(contenuto), contenuto.File!.Mime, contenuto.CaricamentoScadeIl!.Value, annulla);

    private async Task<Documento<Contenuto>> Salva(Documento<Contenuto> letto, Contenuto nuovo, CancellationToken annulla, params Scrittura[] insieme) =>
        new(nuovo, (await deposito.Scrivi(nuovo.FamigliaId, [new Scrittura.Sostituisci(nuovo, letto.Etag), .. insieme], annulla))[0]);

    /// <summary>Il contenuto è già salvato: si accoda anche se il client si è scollegato.</summary>
    private Task AccodaSeInCoda(Contenuto contenuto) =>
        contenuto is { EliminatoIl: null, Stato: StatoContenuto.InElaborazione, Elaborazione.Passo: PassoElaborazione.InCoda }
            ? coda.Accoda(new LavoroContenuto(contenuto.FamigliaId, contenuto.Id), CancellationToken.None)
            : Task.CompletedTask;

    /// <summary>Titolo provvisorio di una nota: la prima riga, senza spezzare un'emoji.</summary>
    private static string InizioDi(string testo)
    {
        var riga = testo.Trim().Split('\n', 2)[0].Trim();
        if (riga.Length <= CaratteriTitolo)
        {
            return riga;
        }

        var fine = StringInfo.ParseCombiningCharacters(riga).Last(i => i < CaratteriTitolo);
        return $"{riga[..fine].TrimEnd()}…";
    }

    /// <summary>
    /// Posizione nell'elenco. Non contiene il nucleo, che viene sempre dalla sessione: un cursore
    /// modificato o di un'altra famiglia sposta solo il punto di partenza nel proprio archivio.
    /// </summary>
    private static class Cursore
    {
        public static string Scrivi(Contenuto ultimo, bool cestino) => Base64Url.EncodeToString(Encoding.ASCII.GetBytes(string.Create(
            CultureInfo.InvariantCulture, $"{Elenco(cestino)}.{(cestino ? ultimo.EliminatoIl!.Value : ultimo.CreatoIl).ToUnixTimeMilliseconds()}.{ultimo.Id}")));

        public static Posizione? Leggi(string? cursore, bool cestino)
        {
            if (cursore is null)
            {
                return null;
            }

            var parti = cursore.Length <= 200 && Base64Url.IsValid(cursore) ? Encoding.ASCII.GetString(Base64Url.DecodeFromChars(cursore)).Split('.') : [];
            return parti.Length == 3 && parti[0] == Elenco(cestino) && Identificativo.Valido(parti[2])
                && long.TryParse(parti[1], NumberStyles.None, CultureInfo.InvariantCulture, out var istante)
                && istante <= DateTimeOffset.MaxValue.ToUnixTimeMilliseconds()
                ? new Posizione(DateTimeOffset.FromUnixTimeMilliseconds(istante), parti[2])
                : throw new DatiNonValidi("cursore", "Non valido per questo elenco");
        }

        private static string Elenco(bool cestino) => cestino ? "cestino" : "archivio";
    }
}

internal static class AccessoContenuti
{
    /// <summary>
    /// Un contenuto del nucleo di chi chiama. Finché è `in_caricamento` esiste solo per chi lo ha aggiunto.
    /// </summary>
    public static async Task<Documento<Contenuto>> Trova(this IDeposito deposito, Chiamante chi, string contenutoId, CancellationToken annulla) =>
        await deposito.Leggi<Contenuto>(chi.FamigliaId, contenutoId, annulla) is { } trovato
        && (trovato.Valore.Stato != StatoContenuto.InCaricamento || trovato.Valore.CreatoDa == chi.Membro!.Id)
            ? trovato
            : throw new RegolaViolata("non_trovato");
}
