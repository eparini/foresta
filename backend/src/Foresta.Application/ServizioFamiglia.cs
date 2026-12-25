using Foresta.Domain;

namespace Foresta.Application;

public sealed record Nucleo(
    Famiglia Famiglia,
    IReadOnlyList<Documento<Membro>> Membri,
    IReadOnlyList<Invito> Inviti,
    IReadOnlyList<Documento<Area>> Aree);

/// <summary>Creazione e lettura del nucleo, gestione dei membri.</summary>
public sealed class ServizioFamiglia(
    IDeposito deposito, IArchivioFile file, IRicercaConversazioni conversazioni, ServizioDispositivi dispositivi, Etichette etichette, Impostazioni impostazioni, TimeProvider orologio)
{
    public const int MassimoByteFoto = 1024 * 1024;

    public bool PuoCreare(Chiamante chi) => chi.Membro is null && impostazioni.PuoCreare(chi.Utente.Email);

    /// <summary>F-NUC-02, F-NUC-03, F-NUC-04, F-NUC-10.</summary>
    public async Task<Nucleo> Crea(
        Chiamante chi, ChiaveRichiesta richiesta, string nome, string nomeMembro, Colore colore, IReadOnlyCollection<string>? areeIniziali, CancellationToken annulla)
    {
        if (!impostazioni.PuoCreare(chi.Utente.Email))
        {
            throw new RegolaViolata("creazione_non_abilitata");
        }

        var convalida = new Convalida();
        nome = convalida.Nome("nome", nome);
        nomeMembro = convalida.Nome("nomeMembro", nomeMembro);
        var ammesse = Area.Iniziali("").Where(a => !a.Protetta).Select(a => a.Id).ToHashSet();
        convalida.Richiedi("areeIniziali", areeIniziali is null || (areeIniziali.All(ammesse.Contains) && areeIniziali.Distinct().Count() == areeIniziali.Count), "Aree sconosciute o ripetute");
        convalida.Concludi();

        var utenteId = chi.Utente.Id;
        var adesso = orologio.GetUtcNow();
        var famigliaId = await deposito.Riserva(utenteId, richiesta, "creaFamiglia", adesso, annulla);
        var membroId = IdCreatore(famigliaId);

        return await Ripetizioni.SuConflitto(async () =>
        {
            var utente = (await deposito.Leggi<Utente>(utenteId, utenteId, annulla))!;
            if (await deposito.MembroAttivo(utente.Valore, annulla) is { } attuale && attuale.FamigliaId != famigliaId)
            {
                throw new RegolaViolata("gia_in_una_famiglia");
            }

            var membro = (await deposito.Leggi<Membro>(famigliaId, membroId, annulla))?.Valore;
            if (membro is null)
            {
                if (await deposito.Leggi<EliminazioneNucleo>(famigliaId, famigliaId, annulla) is not null)
                {
                    // Creato con questa stessa chiave e già eliminato (F-ESP-02).
                    throw new RegolaViolata("non_trovato");
                }

                await deposito.Scrivi(famigliaId, [.. new IDocumento[]
                {
                    new Famiglia { Id = famigliaId, FamigliaId = famigliaId, Nome = nome, CreatoIl = adesso },
                    new Membro
                    {
                        Id = membroId,
                        FamigliaId = famigliaId,
                        Nome = nomeMembro,
                        Colore = colore,
                        UtenteId = utenteId,
                        Ruolo = Ruolo.Amministratore,
                    },
                }.Concat(Area.Iniziali(famigliaId, areeIniziali)).Select(d => new Scrittura.Crea(d))], annulla);
            }
            else if (membro.UtenteId != utenteId)
            {
                // Creata con questa stessa chiave, ma nel frattempo chi l'ha creata è stato rimosso.
                throw new RegolaViolata("non_trovato");
            }

            if (utente.Valore.FamigliaId != famigliaId)
            {
                var collegato = utente.Valore with { FamigliaId = famigliaId, MembroId = membroId };
                await deposito.Scrivi(utenteId, [new Scrittura.Sostituisci(collegato, utente.Etag)], annulla);
            }

            return await Leggi(famigliaId, annulla);
        });
    }

    public async Task<Nucleo> Leggi(string famigliaId, CancellationToken annulla)
    {
        var famiglia = deposito.Leggi<Famiglia>(famigliaId, famigliaId, annulla);
        var membri = deposito.Elenca<Membro>(famigliaId, annulla);
        var aree = deposito.Elenca<Area>(famigliaId, annulla);
        var inviti = deposito.InvitiInAttesa(famigliaId, annulla);
        await Task.WhenAll(famiglia, membri, aree, inviti);

        var adesso = orologio.GetUtcNow();
        var tutti = (await membri).Select(m => m.Valore).ToList();
        return new Nucleo(
            (await famiglia)?.Valore ?? throw new RegolaViolata("non_trovato"),
            [.. (await membri).Where(m => m.Valore.RimossoIl is null)
                .OrderBy(m => m.Valore.Id != IdCreatore(famigliaId)).ThenBy(m => m.Valore.Id, StringComparer.Ordinal)],
            [.. (await inviti).Select(i => i.Valore).Where(i => i.Aperto(tutti, adesso)).OrderBy(i => i.Id, StringComparer.Ordinal)],
            [.. (await aree).OrderBy(a => a.Valore.Ordine)]);
    }

    /// <summary>Non è ordinato nel tempo come gli altri: negli elenchi chi ha creato il nucleo va messo per primo.</summary>
    private static string IdCreatore(string famigliaId) => Identificativo.DaChiave($"{famigliaId}:creatore");

    /// <summary>F-NUC-06.</summary>
    public async Task<Documento<Membro>> CreaMembro(
        Chiamante chi, ChiaveRichiesta richiesta, string nome, IReadOnlyList<string>? soprannomi, Colore colore, CancellationToken annulla)
    {
        var famigliaId = chi.RichiediAmministratore();
        var convalida = new Convalida();
        nome = convalida.Nome("nome", nome);
        soprannomi = convalida.Soprannomi("soprannomi", soprannomi);
        convalida.Concludi();

        var id = await deposito.Riserva(chi.Utente.Id, richiesta, "creaMembro", orologio.GetUtcNow(), annulla);
        return await Ripetizioni.SuConflitto(async () =>
        {
            if (await deposito.Leggi<Membro>(famigliaId, id, annulla) is { } esistente)
            {
                return esistente.Valore.RimossoIl is null ? esistente : throw RegolaViolata.StatoNonCompatibile();
            }

            var membro = new Membro { Id = id, FamigliaId = famigliaId, Nome = nome, Soprannomi = soprannomi ?? [], Colore = colore };
            var etag = await deposito.Scrivi(famigliaId, [new Scrittura.Crea(membro)], annulla);
            return new Documento<Membro>(membro, etag[0]);
        });
    }

    /// <summary>F-IMP-04, F-IMP-07, F-NUC-12.</summary>
    public Task<Documento<Membro>> ModificaMembro(
        Chiamante chi, string membroId, string etag, string? nome, IReadOnlyList<string>? soprannomi, Colore? colore, Ruolo? ruolo, CancellationToken annulla)
    {
        var convalida = new Convalida();
        nome = convalida.NomeFacoltativo("nome", nome);
        soprannomi = convalida.Soprannomi("soprannomi", soprannomi);
        convalida.Richiedi("", (nome, soprannomi, colore, ruolo) is not (null, null, null, null), "Nessun campo da modificare");

        return CambiaMembro(chi, membroId, etag, ruolo is not null, (membri, membro) =>
        {
            convalida.Concludi();
            if (ruolo is { } nuovo)
            {
                chi.RichiediAmministratore();
                membro = RegoleMembri.CambiaRuolo(membri, membroId, nuovo);
            }

            return membro with
            {
                Nome = nome ?? membro.Nome,
                Soprannomi = soprannomi ?? membro.Soprannomi,
                Colore = colore ?? membro.Colore,
            };
        }, annulla);
    }

    /// <summary>
    /// F-NUC-08, F-NUC-09, F-IMP-05. Ripeterla riprende la pulizia, se si era interrotta.
    /// </summary>
    public async Task RimuoviMembro(Chiamante chi, string membroId, CancellationToken annulla)
    {
        var famigliaId = chi.RichiediAmministratore();
        var membro = (await deposito.Leggi<Membro>(famigliaId, membroId, annulla))?.Valore ?? throw new RegolaViolata("non_trovato");
        if (membro.RimossoIl is null)
        {
            // Prima le sessioni: dopo la rimozione il membro non dice più di quale utente era.
            RegoleMembri.Rimuovi([.. (await deposito.Elenca<Membro>(famigliaId, annulla)).Select(m => m.Valore)], membroId, orologio.GetUtcNow());
            if (membro.UtenteId is { } utenteId)
            {
                // Quelle chiuse con un nucleo di prima restano: a quel telefono va ancora detto perché (F-ESP-02).
                foreach (var sessione in (await deposito.Elenca<Sessione>(utenteId, annulla)).Where(s => !s.Valore.FamigliaEliminata))
                {
                    await deposito.Elimina<Sessione>(utenteId, sessione.Valore.Id, annulla);
                }

                await dispositivi.Togli(utenteId, _ => true, annulla);
            }

            try
            {
                await CambiaMembro(
                    chi, membroId, null, true, (membri, _) => RegoleMembri.Rimuovi(membri, membroId, orologio.GetUtcNow()), annulla);
            }
            catch (RegolaViolata e) when (e.Codice == "non_trovato")
            {
                // L'ha appena rimosso un'altra richiesta: resta la pulizia, che si può ripetere.
            }
        }

        // Erano solo sue: nessun altro può vederle né eliminarle (F-CHA-03).
        await ServizioConversazioni.CancellaTutte(deposito, conversazioni, membroId, annulla);
        await file.EliminaCartella(CartellaFoto(membro), annulla);
        foreach (var invito in await deposito.InvitiInAttesa(famigliaId, annulla))
        {
            if (invito.Valore.MembroId == membroId)
            {
                await deposito.Elimina<Invito>(invito.Valore.Email, invito.Valore.Id, annulla);
            }
        }

        // Riletto: tra la prima lettura e la rimozione può aver accettato un invito.
        if (await deposito.Leggi<Membro>(famigliaId, membroId, annulla) is { Valore: { RimossoIl: not null, AvevaAccount: false } })
        {
            await etichette.TogliMembro(famigliaId, membroId, annulla);
        }
    }

    public async Task<Stream> LeggiFoto(Chiamante chi, string membroId, CancellationToken annulla)
    {
        var membro = (await MembroDelNucleo(chi, membroId, annulla)).Valore;
        return (membro.FotoVersione is { } versione ? await file.Leggi(PercorsoFoto(membro, versione), annulla) : null)
            ?? throw new RegolaViolata("non_trovato");
    }

    /// <summary>F-NUC-06, F-IMP-04. Con `jpeg` nullo toglie la foto.</summary>
    public async Task<Documento<Membro>> CambiaFoto(Chiamante chi, string membroId, byte[]? jpeg, CancellationToken annulla)
    {
        var membro = (await MembroDelNucleo(chi, membroId, annulla)).Valore;
        RichiediModificabile(chi, membroId);
        if (jpeg is not null && !(jpeg is [0xFF, 0xD8, 0xFF, ..]))
        {
            throw new DatiNonValidi("foto", "Serve un JPEG");
        }

        // Ogni versione ha un file suo: finché il database non cambia, vale ancora la foto di prima.
        var versione = jpeg is null ? null : Identificativo.Nuovo(orologio.GetUtcNow());
        if (versione is not null)
        {
            await file.Salva(PercorsoFoto(membro, versione), jpeg!, "image/jpeg", annulla);
        }

        string? precedente = null;
        Documento<Membro> aggiornato;
        try
        {
            aggiornato = await CambiaMembro(chi, membroId, null, false, (_, attuale) =>
            {
                precedente = attuale.FotoVersione;
                return attuale with { FotoVersione = versione };
            }, annulla);
        }
        catch (Exception e) when (e is RegolaViolata or ConflittoScrittura && versione is not null)
        {
            await file.Elimina(PercorsoFoto(membro, versione), CancellationToken.None);
            throw;
        }

        if (precedente is not null)
        {
            await file.Elimina(PercorsoFoto(membro, precedente), CancellationToken.None);
        }

        return aggiornato;
    }

    /// <param name="etag">Versione vista dal client, o nullo se vince l'ultima scrittura.</param>
    /// <param name="regoleComuni">
    /// Vero se il risultato dipende dagli altri membri. In quel caso si riscrive anche la famiglia:
    /// due amministratori che si tolgono il ruolo a vicenda entrano in conflitto invece di sparire entrambi.
    /// </param>
    private Task<Documento<Membro>> CambiaMembro(
        Chiamante chi, string membroId, string? etag, bool regoleComuni, Func<IReadOnlyCollection<Membro>, Membro, Membro> cambia, CancellationToken annulla) =>
        Ripetizioni.SuConflitto(async () =>
        {
            var famigliaId = chi.FamigliaId;
            var famiglia = regoleComuni ? await deposito.Leggi<Famiglia>(famigliaId, famigliaId, annulla) : null;
            var membro = await MembroDelNucleo(chi, membroId, annulla);
            RichiediModificabile(chi, membroId);
            Versione.Verifica(etag, membro.Etag);

            IReadOnlyCollection<Membro> membri = regoleComuni
                ? [.. (await deposito.Elenca<Membro>(famigliaId, annulla)).Select(m => m.Valore)]
                : [membro.Valore];
            if (regoleComuni && membri.Single(m => m.Id == chi.Membro!.Id).Ruolo != Ruolo.Amministratore)
            {
                // Il ruolo può essere cambiato mentre questa richiesta aspettava.
                throw new RegolaViolata("solo_amministratore");
            }

            var nuovo = cambia(membri, membro.Valore);
            var scritture = new List<Scrittura> { new Scrittura.Sostituisci(nuovo, membro.Etag) };
            if (famiglia is not null)
            {
                scritture.Add(new Scrittura.Sostituisci(famiglia.Valore, famiglia.Etag));
            }

            return new Documento<Membro>(nuovo, (await deposito.Scrivi(famigliaId, scritture, annulla))[0]);
        });

    private async Task<Documento<Membro>> MembroDelNucleo(Chiamante chi, string membroId, CancellationToken annulla) =>
        await deposito.Leggi<Membro>(chi.FamigliaId, membroId, annulla) is { Valore.RimossoIl: null } membro
            ? membro
            : throw new RegolaViolata("non_trovato");

    private static void RichiediModificabile(Chiamante chi, string membroId)
    {
        if (chi.Membro!.Id != membroId)
        {
            chi.RichiediAmministratore();
        }
    }

    /// <summary>`membri` non è un ULID, quindi non si confonde con la cartella di un contenuto (SPEC 7.1).</summary>
    private static string CartellaFoto(Membro membro) => $"{membro.FamigliaId}/membri/{membro.Id}/";

    private static string PercorsoFoto(Membro membro, string versione) => $"{CartellaFoto(membro)}{versione}.jpg";
}

public static class Versione
{
    /// <summary>Le virgolette sono facoltative: alcuni client le tolgono dall'intestazione.</summary>
    public static void Verifica(string? richiesta, string attuale)
    {
        if (richiesta is not null && richiesta.Trim('"') != attuale.Trim('"'))
        {
            throw new RegolaViolata("versione_superata");
        }
    }

    /// <summary>Come <see cref="Verifica"/>, per le richieste che guardano `If-Match` solo dopo altri controlli.</summary>
    public static void Richiedi(string? richiesta, string attuale) =>
        Verifica(richiesta ?? throw new RegolaViolata("versione_mancante"), attuale);
}
