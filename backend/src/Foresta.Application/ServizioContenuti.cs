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

public sealed record PaginaContenuti(IReadOnlyList<Documento<Contenuto>> Voci, string? CursoreSuccessivo);

/// <summary>Acquisizione, consultazione e correzione dei contenuti (SPEC 4.2, 4.3, 4.9, 8.1).</summary>
public sealed class ServizioContenuti(
    IDeposito deposito, IRicercaContenuti ricerca, IArchivioFile file, ICodaElaborazione coda, Etichette etichette, TimeProvider orologio)
{
    public static readonly TimeSpan DurataScrittura = TimeSpan.FromMinutes(15);
    public static readonly TimeSpan DurataLettura = TimeSpan.FromMinutes(5);
    private const int CaratteriTitolo = 80;

    /// <summary>SPEC 8.1, passi 1 e 2. Ripetuta con la stessa chiave rinnova l'URL, o rimette in coda la nota.</summary>
    public async Task<ContenutoCreato> Crea(Chiamante chi, ChiaveRichiesta richiesta, NuovoContenuto nuovo, CancellationToken annulla)
    {
        var famigliaId = chi.FamigliaId;
        var adesso = orologio.GetUtcNow();
        var bozza = Prepara(chi, nuovo, adesso);

        var id = await deposito.Riserva(chi.Utente.Id, richiesta, "creaContenuto", adesso, annulla);
        var creato = await Ripetizioni.SuConflitto(async () =>
        {
            if (await deposito.Leggi<Contenuto>(famigliaId, id, annulla) is { } esistente)
            {
                return esistente;
            }

            if (await deposito.Leggi<CancellazioneContenuto>(famigliaId, id, annulla) is not null)
            {
                throw RegolaViolata.StatoNonCompatibile();
            }

            var contenuto = bozza with { Id = id };
            var scritture = new List<Scrittura> { new Scrittura.Crea(contenuto) };
            if (contenuto.File is { Sha256: var sha256 })
            {
                // L'impronta si legge prima della ricerca: un file uguale aggiunto dopo la ricerca l'ha cambiata.
                var impronta = await deposito.Leggi<ImprontaFile>(famigliaId, sha256, annulla);
                // Si esclude questo stesso contenuto, che una richiesta uguale può aver appena creato.
                if (!nuovo.File!.ConsentiDoppione
                    && await ricerca.Doppione(famigliaId, contenuto.CreatoDa, sha256, id, annulla) is { } altro)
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
        return new ContenutoCreato(
            creato, creato.Valore.Stato == StatoContenuto.InCaricamento ? await Firma(creato.Valore, annulla) : null);
    }

    /// <summary>F-ACQ-08.</summary>
    public async Task<Caricamento> RinnovaCaricamento(Chiamante chi, string contenutoId, CancellationToken annulla)
    {
        var contenuto = (await deposito.Trova(chi, contenutoId, annulla)).Valore;
        return contenuto.Stato == StatoContenuto.InCaricamento
            ? await Firma(contenuto, annulla)
            : throw RegolaViolata.StatoNonCompatibile();
    }

    /// <summary>SPEC 8.1, passo 4. Ripeterla dopo un successo rimette in coda, se il worker non ha ancora iniziato.</summary>
    public async Task<Documento<Contenuto>> Completa(Chiamante chi, string contenutoId, CancellationToken annulla)
    {
        var completato = await Ripetizioni.SuConflitto(async () =>
        {
            var letto = await deposito.Trova(chi, contenutoId, annulla);
            if (letto.Valore.Stato != StatoContenuto.InCaricamento)
            {
                return letto;
            }

            var verificato = await Verifica(letto.Valore, annulla);
            return await Salva(letto, verificato.AvviaElaborazione(orologio.GetUtcNow()), annulla);
        });

        await AccodaSeInCoda(completato.Valore);
        await file.Elimina(PercorsiFile.Caricamento(completato.Valore), CancellationToken.None);
        return completato;
    }

    public Task<Documento<Contenuto>> Leggi(Chiamante chi, string contenutoId, CancellationToken annulla) =>
        deposito.Trova(chi, contenutoId, annulla);

    /// <summary>F-SEZ-01, F-SEZ-03, F-SEZ-05.</summary>
    public async Task<PaginaContenuti> Elenca(Chiamante chi, FiltroContenuti filtro, string? cursore, CancellationToken annulla)
    {
        var famigliaId = chi.FamigliaId;
        var voci = await ricerca.Cerca(
            famigliaId, filtro with { Dopo = Cursore.Leggi(cursore, filtro.Cestino), Massimo = filtro.Massimo + 1 }, annulla);
        return voci.Count <= filtro.Massimo
            ? new PaginaContenuti(voci, null)
            : new PaginaContenuti([.. voci.Take(filtro.Massimo)], Cursore.Scrivi(voci[filtro.Massimo - 1].Valore, filtro.Cestino));
    }

    public Task<Conteggi> Conta(Chiamante chi, CancellationToken annulla) => ricerca.Conta(chi.FamigliaId, annulla);

    /// <summary>Nomi degli autori, anche di chi è stato rimosso (F-NUC-08).</summary>
    public async Task<IReadOnlyDictionary<string, string>> Nomi(Chiamante chi, CancellationToken annulla) =>
        (await deposito.Elenca<Membro>(chi.FamigliaId, annulla)).ToDictionary(m => m.Valore.Id, m => m.Valore.Nome);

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
            return await Salva(letto, completa.Applica(letto.Valore, orologio.GetUtcNow()), annulla);
        });

        modificato = await etichette.Ricontrolla(modificato, CancellationToken.None);
        if (modifica.Testo is not null)
        {
            await AccodaSeInCoda(modificato.Valore);
        }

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
    /// F-CAT-06. Ammessa anche per un contenuto già in coda: se l'accodamento di prima è fallito,
    /// ripeterla è il modo di rimediare.
    /// </summary>
    public async Task<Documento<Contenuto>> Riprova(Chiamante chi, string contenutoId, CancellationToken annulla)
    {
        var riprovato = await Ripetizioni.SuConflitto(async () =>
        {
            var letto = await deposito.Trova(chi, contenutoId, annulla);
            return letto.Valore switch
            {
                { EliminatoIl: null, Stato: StatoContenuto.InElaborazione, Elaborazione.Passo: PassoElaborazione.InCoda } => letto,
                { EliminatoIl: null, Stato: StatoContenuto.Errore } =>
                    await Salva(letto, letto.Valore.AvviaElaborazione(orologio.GetUtcNow()), annulla),
                _ => throw RegolaViolata.StatoNonCompatibile(),
            };
        });
        await AccodaSeInCoda(riprovato.Valore);
        return riprovato;
    }

    private static Contenuto Prepara(Chiamante chi, NuovoContenuto nuovo, DateTimeOffset adesso)
    {
        var convalida = new Convalida();
        convalida.Richiedi("", nuovo.File is null != nuovo.Nota is null, "Esattamente uno tra file e nota");
        convalida.Richiedi("lottoId", nuovo.LottoId is null || Identificativo.Valido(nuovo.LottoId), "ULID non valido");
        convalida.Richiedi("origine", nuovo.File is not null
            ? nuovo.Origine is Origine.Condivisione or Origine.Scanner or Origine.Registrazione or Origine.File
            : nuovo.Origine is Origine.Incolla or Origine.Scritta or Origine.Condivisione, "Non ammessa per questo contenuto");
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
            PersoneIds = persone,
            AreeIds = aree,

            // Le etichette scelte da una persona valgono come correzioni: la catalogazione non le cambia.
            CampiCorretti = [.. persone.Count > 0 ? ["personeIds"] : Array.Empty<string>(), .. aree.Count > 0 ? ["areeIds"] : Array.Empty<string>()],
            DataRiferimento = nuovo.DataRiferimento ?? adesso,
            CreatoDa = chi.Membro!.Id,
            CreatoIl = adesso,
            AggiornatoIl = adesso,
        };
        return dati is null ? contenuto.AvviaElaborazione(adesso) : contenuto;
    }

    /// <summary>
    /// Confronta il file ricevuto con quello dichiarato e ne fa l'originale. La copia riguarda la
    /// versione appena verificata: se intanto è cambiata si ricomincia.
    /// </summary>
    private async Task<Contenuto> Verifica(Contenuto contenuto, CancellationToken annulla)
    {
        var dichiarato = contenuto.File!;
        var origine = PercorsiFile.Caricamento(contenuto);
        await using var ricevuto = await file.Apri(origine, annulla) ?? throw new RegolaViolata("file_mancante");
        if (ricevuto.Byte != dichiarato.Byte)
        {
            throw NonCorrispondente();
        }

        var (sha256, inizio) = await Impronta(ricevuto.Contenuto, annulla);
        var mime = FormatoFile.Riconosci(inizio, dichiarato.Mime, dichiarato.NomeOriginale);
        if (sha256 != dichiarato.Sha256 || mime is null || dichiarato.Byte > FormatoFile.ByteMassimi(FormatoFile.CategoriaDi(mime)))
        {
            throw NonCorrispondente();
        }

        var verificato = contenuto with { Categoria = FormatoFile.CategoriaDi(mime), File = dichiarato with { Mime = mime } };
        return await file.Copia(origine, ricevuto.Versione, PercorsiFile.Originale(verificato), annulla)
            ? verificato
            : throw new ConflittoScrittura();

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

    private Task<Caricamento> Firma(Contenuto contenuto, CancellationToken annulla) =>
        file.FirmaScrittura(PercorsiFile.Caricamento(contenuto), contenuto.File!.Mime, orologio.GetUtcNow() + DurataScrittura, annulla);

    private async Task<Documento<Contenuto>> Salva(Documento<Contenuto> letto, Contenuto nuovo, CancellationToken annulla) =>
        new(nuovo, (await deposito.Scrivi(nuovo.FamigliaId, [new Scrittura.Sostituisci(nuovo, letto.Etag)], annulla))[0]);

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
