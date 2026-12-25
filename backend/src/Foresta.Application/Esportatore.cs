using System.IO.Compression;
using System.Text;
using Foresta.Domain;

namespace Foresta.Application;

public enum TipoEsitoEsportazione
{
    Pronta,

    /// <summary>Niente da fare: non esiste, è già conclusa o il nucleo è stato eliminato.</summary>
    Superata,

    /// <summary>La sta preparando qualcun altro: si ricontrolla quando la sua presa scade.</summary>
    InCarico,
    DaRiprovare,

    /// <summary>`errore` dopo l'ultimo tentativo.</summary>
    Fallita,
}

/// <param name="Causa">Tipo dell'errore, senza il messaggio.</param>
public sealed record EsitoEsportazione(TipoEsitoEsportazione Tipo, TimeSpan? Fra = null, string? Causa = null, int File = 0, int Mancanti = 0, long Byte = 0);

/// <summary>
/// Prepara lo ZIP di F-ESP-01 leggendo e scrivendo un blocco per volta. In memoria restano solo i nomi. Un originale
/// passa prima da un file temporaneo: se la lettura si interrompe a metà, nello ZIP non ne resta un pezzo.
/// </summary>
public sealed class Esportatore(
    IDeposito deposito, IArchivioNuclei nuclei, IArchivioFile file, IArchivioEsportazioni archivio, TimeProvider orologio)
{
    /// <summary>[A] Oltre si interrompe e si riprova. È meno di <see cref="DurataPresa"/>: chi la prende dopo la trova di certo libera.</summary>
    private static readonly TimeSpan TempoMassimo = TimeSpan.FromMinutes(30);
    private static readonly TimeSpan DurataPresa = TimeSpan.FromMinutes(35);
    private static readonly TimeSpan PrimaAttesa = TimeSpan.FromMinutes(1);

    private const string SenzaArea = "Senza area";
    private static readonly string[] Indici = ["Contenuti.csv", "Eventi.csv", "Pagamenti.csv", "Liste.csv"];

    /// <summary>L'esportazione non è più di questa esecuzione, o non c'è più.</summary>
    private sealed class PresaPersa : Exception;

    /// <summary>Fallisce solo se non riesce a salvare l'esito: allora il messaggio ricompare e si riparte da qui.</summary>
    public async Task<EsitoEsportazione> Prepara(LavoroEsportazione lavoro, CancellationToken annulla)
    {
        var presa = Identificativo.Nuovo(orologio.GetUtcNow());
        var (presaInCarico, fermo) = await Prendi(lavoro, presa, annulla);
        if (presaInCarico is not { } esportazione)
        {
            if (fermo!.Tipo == TipoEsitoEsportazione.Fallita)
            {
                await Svuota(lavoro);
            }

            return fermo;
        }

        using var tempo = CancellationTokenSource.CreateLinkedTokenSource(annulla);
        tempo.CancelAfter(TempoMassimo);
        var percorso = PercorsiFile.FileEsportazione(esportazione, presa);
        var zip = new Zip(deposito, nuclei, file, orologio, esportazione, presa, tempo.Token);
        long dimensione;
        try
        {
            dimensione = await archivio.Scrivi(percorso, zip.Scrivi, tempo.Token);
        }
        catch (PresaPersa)
        {
            return new EsitoEsportazione(TipoEsitoEsportazione.Superata, Causa: nameof(PresaPersa));
        }
        catch (Exception e)
        {
            // Se si sta spegnendo il worker non è colpa dell'esportazione, ma il tentativo resta contato: non si può ripetere per sempre.
            var ultimo = esportazione.Tentativi >= Esportazione.MassimoTentativi;
            var salvata = await Aggiorna(lavoro, presa, x => ultimo ? x.SegnaErrore(orologio.GetUtcNow()) : x.Rilascia(orologio.GetUtcNow()));
            if (salvata && ultimo)
            {
                await Svuota(lavoro);
            }

            return !salvata ? new EsitoEsportazione(TipoEsitoEsportazione.Superata, Causa: e.GetType().Name)
                : ultimo ? new EsitoEsportazione(TipoEsitoEsportazione.Fallita, Causa: e.GetType().Name)
                : new EsitoEsportazione(TipoEsitoEsportazione.DaRiprovare, PrimaAttesa * esportazione.Tentativi, e.GetType().Name);
        }

        // Eliminato durante l'ultimo file: il messaggio che lo cancella può essere ancora in coda, magari dietro a questo.
        // Se questo salvataggio si interrompe non si sa se è riuscito: il file resta, e ai resti pensa il job.
        if (!await Eliminato(deposito, lavoro.FamigliaId, CancellationToken.None)
            && await Aggiorna(lavoro, presa, e => e.Concludi(dimensione, zip.Mancanti, orologio.GetUtcNow())))
        {
            return new EsitoEsportazione(TipoEsitoEsportazione.Pronta, File: zip.File, Mancanti: zip.Mancanti, Byte: dimensione);
        }

        await archivio.EliminaCartella(percorso, CancellationToken.None);
        return new EsitoEsportazione(TipoEsitoEsportazione.Superata, Causa: nameof(PresaPersa));
    }

    /// <summary>I file di tentativi conclusi senza riuscire a dirlo. Se non ci si riesce, ci ripassa il job.</summary>
    private async Task Svuota(LavoroEsportazione lavoro)
    {
        try
        {
            await archivio.EliminaCartella(PercorsiFile.CartellaEsportazione(lavoro.FamigliaId, lavoro.EsportazioneId), CancellationToken.None);
        }
        catch (Exception)
        {
            // L'esito è già salvato.
        }
    }

    private static async Task<bool> Eliminato(IDeposito deposito, string famigliaId, CancellationToken annulla) =>
        await deposito.Leggi<EliminazioneNucleo>(famigliaId, famigliaId, annulla) is not null;

    private Task<(Esportazione? Presa, EsitoEsportazione? Fermo)> Prendi(LavoroEsportazione lavoro, string presa, CancellationToken annulla) =>
        Ripetizioni.SuConflitto<(Esportazione?, EsitoEsportazione?)>(async () =>
        {
            var letta = await deposito.Leggi<Esportazione>(lavoro.FamigliaId, lavoro.EsportazioneId, annulla);
            var adesso = orologio.GetUtcNow();
            if (letta is not { Valore: { Stato: StatoEsportazione.InPreparazione } esportazione })
            {
                return (null, new EsitoEsportazione(TipoEsitoEsportazione.Superata));
            }

            if (esportazione.InCarico(adesso))
            {
                return (null, new EsitoEsportazione(TipoEsitoEsportazione.InCarico, esportazione.PresaFinoAl - adesso));
            }

            // L'ultimo tentativo è morto senza poterlo dire.
            var finita = esportazione.Tentativi >= Esportazione.MassimoTentativi;
            var nuova = finita ? esportazione.SegnaErrore(adesso) : esportazione.Prendi(presa, adesso + DurataPresa, adesso);
            await deposito.Scrivi(lavoro.FamigliaId, [new Scrittura.Sostituisci(nuova, letta.Etag)], annulla);
            return finita ? (null, new EsitoEsportazione(TipoEsitoEsportazione.Fallita)) : (nuova, null);
        });

    /// <summary>Falso se intanto è passata ad altri o non c'è più.</summary>
    private Task<bool> Aggiorna(LavoroEsportazione lavoro, string presa, Func<Esportazione, Esportazione> cambia) => Ripetizioni.SuConflitto(async () =>
    {
        var letta = await deposito.Leggi<Esportazione>(lavoro.FamigliaId, lavoro.EsportazioneId, CancellationToken.None);
        if (letta?.Valore.PresaDa(presa) != true)
        {
            // La scrittura di prima può essere riuscita senza che si sapesse.
            return letta?.Valore is { Stato: StatoEsportazione.Pronta } pronta && pronta.Versione == presa;
        }

        await deposito.Scrivi(lavoro.FamigliaId, [new Scrittura.Sostituisci(cambia(letta.Valore), letta.Etag)], CancellationToken.None);
        return true;
    });

    /// <summary>Un file ZIP mentre lo si scrive.</summary>
    private sealed class Zip(
        IDeposito deposito, IArchivioNuclei nuclei, IArchivioFile file, TimeProvider orologio, Esportazione esportazione, string presa, CancellationToken annulla)
    {
        private readonly string famigliaId = esportazione.FamigliaId;
        private readonly HashSet<string> cartelleUsate = new(Indici, NomiEsportazione.Confronto);
        private readonly Dictionary<string, (string Nome, HashSet<string> Usati)> cartelle = [];

        /// <summary>Dove sta ogni contenuto nello ZIP: gli altri indici lo citano.</summary>
        private readonly Dictionary<string, string> percorsi = [];
        private Dictionary<string, string> persone = [];
        private Dictionary<string, Area> aree = [];

        public int File { get; private set; }

        public int Mancanti { get; private set; }

        public async Task Scrivi(Stream flusso)
        {
            persone = (await deposito.Elenca<Membro>(famigliaId, annulla)).ToDictionary(m => m.Valore.Id, m => m.Valore.Nome);
            aree = (await deposito.Elenca<Area>(famigliaId, annulla)).ToDictionary(a => a.Valore.Id, a => a.Valore);
            foreach (var area in aree.Values.OrderBy(a => a.Archiviata).ThenBy(a => a.Ordine))
            {
                CreaCartella(area.Id, area.Nome);
            }

            await using var zip = await ZipArchive.CreateAsync(flusso, ZipArchiveMode.Create, leaveOpen: true, entryNameEncoding: null, annulla);

            // L'indice dei contenuti dice quali file mancano, quindi si conosce solo alla fine: intanto sta su disco.
            await using var indice = Temporaneo();
            await Contenuti(zip, indice);
            indice.Position = 0;
            await using (var voce = await Voce(zip, Indici[0], orologio.GetUtcNow(), CompressionLevel.Optimal))
            {
                await indice.CopyToAsync(voce, annulla);
            }

            await Indice(zip, Indici[1], Eventi);
            await Indice(zip, Indici[2], Pagamenti);
            await Indice(zip, Indici[3], Liste);
        }

        private async Task Contenuti(ZipArchive zip, Stream indice)
        {
            await using var csv = new ScrittoreCsv(indice);
            await using var copia = Temporaneo();
            await csv.Riga(
                "File", "Presente", "Titolo", "Categoria", "Tipo", "Stato", "Aree", "Persone", "Data documento", "Fornitore", "Importo", "Valuta",
                "Scadenza", "Periodo dal", "Periodo al", "Riassunto", "Nome originale", "Aggiunto da", "Aggiunto il");
            await foreach (var contenuto in nuclei.Contenuti(famigliaId, annulla))
            {
                await RichiediPresa();
                var percorso = Percorso(contenuto);
                var presente = await Contenuto(zip, contenuto, percorso, copia);
                if (presente)
                {
                    File++;
                    percorsi[contenuto.Id] = percorso;
                }
                else
                {
                    Mancanti++;
                }

                var dati = contenuto.DatiEstratti;
                await csv.Riga(
                    percorso, presente, contenuto.Titolo, Nome(contenuto.Categoria), contenuto.TipoDocumento is { } tipo ? Nome(tipo) : null, Nome(contenuto.Stato),
                    NomiAree(contenuto.AreeIds), NomiPersone(contenuto.PersoneIds), contenuto.DataDocumento, dati.Fornitore,
                    ScrittoreCsv.Euro(dati.ImportoCentesimi), dati.ImportoCentesimi is null ? null : dati.Valuta, dati.Scadenza, dati.PeriodoDa, dati.PeriodoA,
                    contenuto.Riassunto, contenuto.File?.NomeOriginale, NomePersona(contenuto.CreatoDa), contenuto.CreatoIl);
            }
        }

        /// <summary>Falso se l'originale non si riesce a leggere: allora nello ZIP non c'è.</summary>
        private async Task<bool> Contenuto(ZipArchive zip, Contenuto contenuto, string percorso, FileStream copia)
        {
            if (contenuto.File is not { } originale)
            {
                await using var nota = await Voce(zip, percorso, contenuto.CreatoIl, CompressionLevel.Optimal);
                await nota.WriteAsync(Encoding.UTF8.GetBytes(contenuto.Testo ?? ""), annulla);
                return true;
            }

            if (originale.Versione is null || !await Copia(PercorsiFile.Originale(contenuto), copia))
            {
                return false;
            }

            // Gli altri formati sono già compressi.
            var compressione = originale.Mime == FormatoFile.Testo ? CompressionLevel.Optimal : CompressionLevel.NoCompression;
            await using var voce = await Voce(zip, percorso, contenuto.CreatoIl, compressione);
            await copia.CopyToAsync(voce, annulla);
            return true;
        }

        /// <summary>
        /// Un file che non c'è è mancante e basta. Per un altro guasto si ripete tutta l'esportazione, che può andare
        /// meglio; all'ultimo tentativo si fa a meno di quel file.
        /// </summary>
        private async Task<bool> Copia(string percorso, FileStream copia)
        {
            try
            {
                copia.SetLength(0);
                await file.Esamina(percorso, async aperto =>
                {
                    await aperto.Contenuto.CopyToAsync(copia, annulla);
                    return copia.Length == aperto.Byte ? true : throw new EndOfStreamException();
                }, annulla);
                copia.Position = 0;
                return true;
            }
            catch (FileCambiato)
            {
                return false;
            }
            catch (Exception) when (!annulla.IsCancellationRequested && esportazione.Tentativi >= Esportazione.MassimoTentativi)
            {
                return false;
            }
        }

        private async Task Eventi(ScrittoreCsv csv)
        {
            await csv.Riga("Titolo", "Tipo", "Giorno", "Ora", "Giorno fine", "Ora fine", "Fuso orario", "Si ripete ogni", "Fino al", "Persone", "Aree", "Documento", "Creato da", "Creato il");
            await foreach (var e in nuclei.Voci<Evento>(famigliaId, annulla))
            {
                await csv.Riga(
                    e.Titolo, Nome(e.Tipo), e.Giorno, e.Ora, e.GiornoFine, e.OraFine, e.FusoOrario, e.Ripetizione is { } r ? Nome(r.Ogni) : null, e.Ripetizione?.FinoAl,
                    NomiPersone(e.PersoneIds), NomiAree(e.AreeIds), FileDi(e.ContenutoId), NomePersona(e.CreatoDa ?? e.DecisoDa), e.CreatoIl);
            }
        }

        private async Task Pagamenti(ScrittoreCsv csv)
        {
            await csv.Riga("Fornitore", "Causale", "Importo", "Valuta", "Stato", "Scadenza", "Pagato il", "Pagato da", "Periodo dal", "Periodo al", "Area", "Persone", "Documento", "Ricevuta", "Creato da", "Creato il");
            await foreach (var p in nuclei.Voci<Pagamento>(famigliaId, annulla))
            {
                await csv.Riga(
                    p.Fornitore, p.Causale, ScrittoreCsv.Euro(p.ImportoCentesimi), p.Valuta, Nome(p.Stato), p.Scadenza, p.PagatoIl, NomePersona(p.PagatoDa), p.PeriodoDa, p.PeriodoA,
                    NomiAree([p.AreaId]), NomiPersone(p.PersoneIds), FileDi(p.ContenutoId), FileDi(p.RicevutaContenutoId), NomePersona(p.CreatoDa ?? p.DecisoDa), p.CreatoIl);
            }
        }

        /// <summary>Una riga per voce. Una lista vuota ha una riga sola, con il nome.</summary>
        private async Task Liste(ScrittoreCsv csv)
        {
            await csv.Riga("Lista", "Voce", "Quantità", "Spuntata", "Spuntata da", "Spuntata il", "Aggiunta da", "Aggiunta il");
            await foreach (var lista in nuclei.Liste(famigliaId, annulla))
            {
                var voci = lista.Presenti();
                if (voci.Count == 0)
                {
                    await csv.Riga(lista.Nome, null, null, null, null, null, null, null);
                }

                foreach (var v in voci)
                {
                    await csv.Riga(lista.Nome, v.Testo, v.Quantita, v.Spuntata, NomePersona(v.SpuntataDa), v.SpuntataIl, NomePersona(v.CreataDa), v.CreataIl);
                }
            }
        }

        private async Task Indice(ZipArchive zip, string nome, Func<ScrittoreCsv, Task> righe)
        {
            await RichiediPresa();
            await using var voce = await Voce(zip, nome, orologio.GetUtcNow(), CompressionLevel.Optimal);
            await using var csv = new ScrittoreCsv(voce);
            await righe(csv);
        }

        private async Task<Stream> Voce(ZipArchive zip, string percorso, DateTimeOffset istante, CompressionLevel compressione)
        {
            var voce = zip.CreateEntry(percorso, compressione);
            voce.LastWriteTime = Roma.Locale(istante);
            return await voce.OpenAsync(annulla);
        }

        /// <summary>
        /// Il nucleo può essere eliminato mentre si prepara: ci si ferma al primo file, non alla fine. L'esportazione può
        /// esserci ancora: la cancella un messaggio che aspetta proprio questo posto del worker.
        /// </summary>
        private async Task RichiediPresa()
        {
            if (await Eliminato(deposito, famigliaId, annulla)
                || await deposito.Leggi<Esportazione>(famigliaId, esportazione.Id, annulla) is not { Valore: var attuale } || !attuale.PresaDa(presa))
            {
                throw new PresaPersa();
            }
        }

        /// <summary>Nella cartella della prima area; l'indice le riporta tutte.</summary>
        private string Percorso(Contenuto contenuto)
        {
            var area = contenuto.AreeIds.FirstOrDefault(aree.ContainsKey) ?? "";
            if (!cartelle.TryGetValue(area, out var cartella))
            {
                cartella = CreaCartella(area, SenzaArea);
            }

            var nome = NomiEsportazione.File(
                contenuto.DataDocumento ?? Roma.Giorno(contenuto.CreatoIl), contenuto.Titolo, contenuto.File is { } f ? f.Estensione ?? "bin" : "txt");
            return $"{cartella.Nome}/{NomiEsportazione.Unico(nome, cartella.Usati, cartella: false)}";
        }

        private (string Nome, HashSet<string> Usati) CreaCartella(string areaId, string nome) =>
            cartelle[areaId] = (NomiEsportazione.Unico(NomiEsportazione.Cartella(nome), cartelleUsate, cartella: true), new HashSet<string>(NomiEsportazione.Confronto));

        private string? FileDi(string? contenutoId) => contenutoId is null ? null : percorsi.GetValueOrDefault(contenutoId);

        private string? NomePersona(string? id) => id is null ? null : persone.GetValueOrDefault(id);

        private string NomiPersone(IEnumerable<string> ids) => string.Join(", ", ids.Select(persone.GetValueOrDefault).OfType<string>());

        private string NomiAree(IEnumerable<string> ids) => string.Join(", ", ids.Select(aree.GetValueOrDefault).OfType<Area>().Select(a => a.Nome));

        /// <summary>`DaPagare` diventa "da pagare".</summary>
        private static string Nome<T>(T valore) where T : struct, Enum =>
            string.Concat(valore.ToString().Select((c, i) => char.IsUpper(c) && i > 0 ? $" {char.ToLowerInvariant(c)}" : $"{char.ToLowerInvariant(c)}"));

        /// <summary>Fuori dalla memoria e cancellato appena si chiude, anche se il processo muore.</summary>
        private static FileStream Temporaneo()
        {
            var percorso = Path.Combine(Path.GetTempPath(), $"foresta-{Guid.NewGuid():N}.tmp");
            var aperto = new FileStream(
                percorso,
                new FileStreamOptions
                {
                    Mode = FileMode.CreateNew,
                    Access = FileAccess.ReadWrite,
                    Share = FileShare.None,
                    Options = FileOptions.DeleteOnClose | FileOptions.Asynchronous,
                });
            if (!OperatingSystem.IsWindows())
            {
                // Su Linux DeleteOnClose non vale per un processo ucciso. Tolto subito il nome, il file vive finché è aperto.
                System.IO.File.Delete(percorso);
            }

            return aperto;
        }
    }
}
