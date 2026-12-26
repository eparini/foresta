using System.Net;
using System.Text.Json.Nodes;
using Foresta.Application;
using Foresta.Domain;
using Foresta.Worker;
using Microsoft.Extensions.DependencyInjection;
using static Foresta.Api.Tests.AgendaTest;

namespace Foresta.Api.Tests;

/// <summary>
/// F-NOT-01…04, F-CAL-05…09, SPEC 10: telefoni, raccolta dei nuovi contenuti, promemoria e consegna, con un servizio finto
/// al posto di Firebase. L'orologio va avanti e il job vede tutti i nuclei: database e coda a parte.
/// </summary>
public class NotificheTest
{
    private static CancellationToken Annulla => TestContext.Current.CancellationToken;

    private static string Nuovo() => Identificativo.DaChiave(Guid.NewGuid().ToString());

    private static string Id(JsonNode? nodo) => (string)nodo!["id"]!;

    private static Task<Scena> Prepara() => Scena.Prepara("foresta-prove-notifiche");

    /// <summary>Registra un telefono e ne restituisce l'identificativo di Firebase.</summary>
    private static async Task<string> Telefono(Persona persona, string? dispositivoId = null, string? fid = null)
    {
        fid ??= $"fid-{Guid.NewGuid():N}";
        await persona.Ok(HttpMethod.Put, $"/v1/dispositivi/{dispositivoId ?? Nuovo()}", new { fid });
        return fid;
    }

    /// <summary>Diverso a ogni prova: sugli emulatori il database resta, con le date avanti di altre prove.</summary>
    private static string NuovoFid(string nome) => $"{nome}#{Guid.NewGuid():N}";

    private static string Nome(string fid) => fid.Split('#')[0];

    private static async Task<string> Nota(Persona persona, string testo = "Ricordarsi il latte") =>
        Id((await persona.Crea("/v1/contenuti", new { origine = "scritta", nota = new { testo } }))["contenuto"]);

    private static Task<EsitoLavoro> Elabora(Scena scena, string id) =>
        scena.Ambiente.Services.GetRequiredService<Elaboratore>().Elabora(new LavoroContenuto(scena.FamigliaId, id), Annulla);

    private static async Task<string> NotaElaborata(Scena scena, Persona persona)
    {
        var id = await Nota(persona);
        Assert.Equal((TipoEsito.Concluso, null), (await Elabora(scena, id)) is var e ? (e.Tipo, e.SenzaAnnuncio) : default);
        return id;
    }

    private static Task<EsitoConsegna> Consegna(Scena scena, string notificaId) =>
        scena.Ambiente.Services.GetRequiredService<Consegna>().Invia(new LavoroNotifica(scena.FamigliaId, notificaId), Annulla);

    private static async Task<IReadOnlyList<Notifica>> Notifiche(Scena scena) =>
        [.. (await scena.Ambiente.Deposito.Elenca<Notifica>(scena.FamigliaId, Annulla)).Select(n => n.Valore).OrderBy(n => n.Id, StringComparer.Ordinal)];

    private static async Task<Notifica> Unica(Scena scena) => Assert.Single(await Notifiche(scena));

    private static void Avanza(Scena scena, double minuti) => scena.Ambiente.Orologio.Avanza(TimeSpan.FromMinutes(minuti));

    private static (string Fid, TipoNotifica Tipo, string NotificaId, string MembroId)[] Partiti(Scena scena) =>
        [.. scena.Ambiente.Invio.Partiti.Select(p => (Nome(p.Fid), p.Messaggio.Tipo, p.Messaggio.NotificaId, p.Messaggio.MembroId))];

    private static async Task<IReadOnlyList<Dispositivo>> Dispositivi(Scena scena, Persona persona) =>
        (await scena.Ambiente.Deposito.Leggi<Utente>((string)(await persona.Io())["utenteId"]!, (string)(await persona.Io())["utenteId"]!, Annulla))!.Valore.Dispositivi;

    private static async Task<string[]> Fid(Scena scena, Persona persona) => [.. (await Dispositivi(scena, persona)).Select(d => Nome(d.Fid))];

    [Fact] // SPEC 9, 10
    public async Task Un_telefono_si_registra_cambia_e_si_toglie()
    {
        await using var scena = await Prepara();
        var solo = await scena.Ambiente.Entra("solo"); // Anche senza un nucleo.
        var (telefono, percorso) = (Nuovo(), "");
        percorso = $"/v1/dispositivi/{telefono}";
        await Telefono(solo, telefono, NuovoFid("primo"));
        var secondo = NuovoFid("secondo");
        await Telefono(solo, telefono, secondo);
        Assert.Equal(["secondo"], await Fid(scena, solo));

        // Reinstallata l'app: stesso telefono per Firebase, identificativo nuovo per noi.
        var altro = Nuovo();
        await Telefono(solo, altro, secondo);
        Assert.Equal([altro], (await Dispositivi(scena, solo)).Select(d => d.Id));

        foreach (var fid in new[] { "", "   ", new string('x', 256) })
        {
            await solo.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Put, percorso, new { fid });
        }

        // Quello di un altro non si tocca, e non si scopre che esiste.
        await scena.Anna.Ok(HttpMethod.Delete, $"/v1/dispositivi/{altro}");
        Assert.Equal(["secondo"], await Fid(scena, solo));
        await solo.Ok(HttpMethod.Delete, $"/v1/dispositivi/{altro}");
        await solo.Ok(HttpMethod.Delete, $"/v1/dispositivi/{altro}");
        Assert.Empty(await Fid(scena, solo));

        for (var i = 0; i < 22; i++)
        {
            Avanza(scena, 0.1);
            await Telefono(solo, fid: NuovoFid($"tanti-{i}"));
        }

        Assert.Equal((20, "tanti-21", false), (await Fid(scena, solo)) is var f ? (f.Length, f[^1], f.Contains("tanti-1")) : default);
        Assert.DoesNotContain(scena.Ambiente.Log.Righe, r => r.Contains("tanti-", StringComparison.Ordinal));
    }

    [Fact] // SPEC 10
    public async Task Un_telefono_e_di_un_solo_account_e_lo_si_perde_uscendo()
    {
        await using var scena = await Prepara();

        var (conteso, diAnna) = (NuovoFid("conteso"), NuovoFid("di-anna"));
        var (bruno, brunoId) = await scena.Ambiente.Aggiungi(scena.Anna);
        await Telefono(scena.Anna, fid: conteso);
        await Telefono(scena.Anna, fid: diAnna);
        Avanza(scena, 1);
        await Telefono(bruno, fid: conteso);
        Assert.Equal(["di-anna"], await Fid(scena, scena.Anna));
        Assert.Equal(["conteso"], await Fid(scena, bruno));

        // Insieme, anche nello stesso millisecondo: resta a uno solo.
        for (var i = 0; i < 20; i++)
        {
            await Task.WhenAll(Telefono(scena.Anna, fid: conteso), Telefono(bruno, fid: conteso));
            Assert.Single((await Fid(scena, scena.Anna)).Concat(await Fid(scena, bruno)), "conteso");
        }

        // Chi aveva letto l'ora prima, ma scrive dopo, si toglie da solo.
        scena.Ambiente.Deposito.PrimaDiScrivere = (typeof(Utente), async () =>
        {
            Avanza(scena, 1);
            await Telefono(bruno, fid: conteso);
        }
        );
        await Telefono(scena.Anna, fid: conteso);
        Assert.Equal(["conteso"], await Fid(scena, bruno));
        Assert.DoesNotContain("conteso", await Fid(scena, scena.Anna));

        // Un altro accesso dello stesso utente tiene il suo telefono.
        var (utenteId, prima) = ((string)(await bruno.Io())["utenteId"]!, bruno.Sessione);
        await Telefono(bruno, fid: NuovoFid("primo-accesso"));
        await bruno.Accedi();
        await Telefono(bruno, fid: NuovoFid("secondo-accesso"));
        var seconda = bruno.Sessione;
        bruno.Usa(prima);
        await bruno.Ok(HttpMethod.Post, "/v1/auth/esci", new { refreshToken = (string)prima["refreshToken"]! });
        bruno.Usa(seconda);
        Assert.Equal("secondo-accesso", Assert.Single(await Fid(scena, bruno)));

        // F-NUC-08.
        await scena.Anna.Ok(HttpMethod.Delete, $"/v1/famiglia/membri/{brunoId}");
        Assert.Empty((await scena.Ambiente.Deposito.Leggi<Utente>(utenteId, utenteId, Annulla))!.Valore.Dispositivi);
    }

    [Fact] // F-NOT-01, F-NOT-02, F-NOT-04
    public async Task Gli_inserimenti_di_un_autore_diventano_una_notifica_per_gli_altri()
    {
        await using var scena = await Prepara();
        var (bruno, brunoId) = await scena.Ambiente.Aggiungi(scena.Anna);
        await scena.Anna.Crea("/v1/famiglia/membri", new { nome = "Nonna", colore = "sole" });
        await Telefono(scena.Anna, fid: NuovoFid("di-anna"));
        await Telefono(bruno, fid: NuovoFid("uno"));
        await Telefono(bruno, fid: NuovoFid("due"));

        var prima = await NotaElaborata(scena, scena.Anna);
        var notifica = await Unica(scena);
        Assert.Equal((new LavoroNotifica(scena.FamigliaId, notifica.Id), TimeSpan.FromMinutes(2)), Assert.Single(scena.Ambiente.Coda.Notifiche));
        Avanza(scena, 1);
        var seconda = await NotaElaborata(scena, scena.Anna);

        // Finché si raccoglie non è di nessuno, e non parte.
        await bruno.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Get, $"/v1/notifiche/{notifica.Id}");
        Assert.Equal(TipoConsegna.InAttesa, (await Consegna(scena, notifica.Id)).Tipo);
        Assert.Empty(Partiti(scena));

        Avanza(scena, 1.1);
        Assert.Equal(new EsitoConsegna(TipoConsegna.Conclusa, Inviati: 2), await Consegna(scena, notifica.Id));
        Assert.Equal(TipoConsegna.Superata, (await Consegna(scena, notifica.Id)).Tipo);
        Assert.Equal(
            [("due", TipoNotifica.NuoviContenuti, notifica.Id, brunoId), ("uno", TipoNotifica.NuoviContenuti, notifica.Id, brunoId)], Partiti(scena).OrderBy(p => p.Fid));

        async Task<JsonObject> Vedi() => await bruno.Ok(HttpMethod.Get, $"/v1/notifiche/{notifica.Id}");
        async Task<string[]> Elenco(Persona chi) => [.. (await chi.Ok(HttpMethod.Get, $"/v1/contenuti?notificaId={notifica.Id}"))["voci"]!.AsArray().Select(Id)];
        var vista = await Vedi();
        Assert.Equal(["autore", "contenutoId", "id", "quanti", "tipo", "voce"], vista.Select(c => c.Key).Order());
        Assert.Equal(
            (notifica.Id, "nuovi_contenuti", "Anna", scena.Chi.Membro!.Id, 2),
            (Id(vista), (string)vista["tipo"]!, (string)vista["autore"]!["nome"]!, (string)vista["autore"]!["membroId"]!, (int)vista["quanti"]!));
        Assert.True(vista["contenutoId"] is null && vista["voce"] is null);
        Assert.Equal(new[] { prima, seconda }.Order(), (await Elenco(bruno)).Order());

        // L'autore non l'ha ricevuta, e per un altro nucleo non esiste.
        var (carla, _) = await scena.Ambiente.EntraConFamiglia();
        foreach (var altri in new[] { scena.Anna, carla, await scena.Ambiente.Entra("solo") })
        {
            await altri.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Get, $"/v1/notifiche/{notifica.Id}");
        }

        Assert.Empty((await Elenco(scena.Anna)).Concat(await Elenco(carla)));
        await bruno.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Get, "/v1/contenuti?notificaId=x");

        // Il numero è sempre quello dell'elenco.
        await scena.Anna.Ok(HttpMethod.Delete, $"/v1/contenuti/{prima}");
        Assert.Equal((1, seconda), ((int)(await Vedi())["quanti"]!, (string)(await Vedi())["contenutoId"]!));
        Assert.Equal([seconda], await Elenco(bruno));
        await scena.Anna.Ok(HttpMethod.Delete, $"/v1/contenuti/{seconda}");
        Assert.Equal(0, (int)(await Vedi())["quanti"]!);
        Assert.Empty(await Elenco(bruno));

        // Dopo, ne comincia un'altra: anche quella di un altro autore.
        await NotaElaborata(scena, scena.Anna);
        await NotaElaborata(scena, bruno);
        Assert.Equal(3, (await Notifiche(scena)).Count);

        scena.Ambiente.Orologio.Avanza(TimeSpan.FromDays(58));
        await bruno.Accedi();
        await Vedi();
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromDays(3));
        await bruno.Accedi();
        await bruno.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Get, $"/v1/notifiche/{notifica.Id}");
        Assert.DoesNotContain(scena.Ambiente.Log.Righe, r => r.Contains("latte", StringComparison.Ordinal) || r.Contains("Anna", StringComparison.Ordinal));
    }

    [Fact] // F-NOT-02
    public async Task Si_aspetta_cio_che_e_stato_aggiunto_insieme_ma_non_per_sempre()
    {
        await using var scena = await Prepara();
        var (bruno, _) = await scena.Ambiente.Aggiungi(scena.Anna);
        await Telefono(bruno);
        var lento = await Nota(scena.Anna);
        await NotaElaborata(scena, scena.Anna);
        await Nota(bruno); // Di un altro: non conta.
        var id = (await Unica(scena)).Id;

        Avanza(scena, 2.1);
        Assert.Equal(new EsitoConsegna(TipoConsegna.InAttesa, TimeSpan.FromSeconds(30)), await Consegna(scena, id));
        await Elabora(scena, lento);
        Avanza(scena, 0.6);
        Assert.Equal(1, (await Consegna(scena, id)).Inviati);
        Assert.Equal(2, (await Unica(scena)).ContenutiIds.Count);

        var bloccato = await Nota(scena.Anna);
        await NotaElaborata(scena, scena.Anna);
        var seconda = (await Notifiche(scena))[^1].Id;
        Avanza(scena, 9.9);
        Assert.Equal(TipoConsegna.InAttesa, (await Consegna(scena, seconda)).Tipo);
        Avanza(scena, 0.6);
        Assert.Equal(1, (await Consegna(scena, seconda)).Inviati);
        await Elabora(scena, bloccato);
        Assert.Equal([bloccato], (await Notifiche(scena))[^1].ContenutiIds);
    }

    [Fact] // F-NOT-01
    public async Task Avvisa_solo_cio_che_e_nuovo_e_riuscito()
    {
        await using var scena = await Prepara();
        var (bruno, _) = await scena.Ambiente.Aggiungi(scena.Anna);
        await Telefono(bruno);

        // Già in archivio prima delle notifiche.
        var vecchio = await scena.Pronto("Vecchio", ["testo"]);
        await scena.Ambiente.Services.GetRequiredService<Annunci>().Annuncia(scena.FamigliaId, vecchio, Annulla);
        Assert.Empty(await Notifiche(scena));

        // Una nota modificata si rielabora, ma non è nuova.
        var nota = await NotaElaborata(scena, scena.Anna);
        var id = (await Unica(scena)).Id;
        Avanza(scena, 2.1);
        await Consegna(scena, id);
        await scena.Correggi(nota, new { testo = "Ricordarsi il pane" });
        Assert.Equal(TipoEsito.Concluso, (await Elabora(scena, nota)).Tipo);
        await Unica(scena);

        // In errore non avvisa; riprovato, sì.
        var fallito = await Nota(scena.Anna);
        await scena.Ambiente.Cambia(scena.FamigliaId, fallito, c => c.SegnaErrore(ErroreElaborazione.Sconosciuto, c.CreatoIl));
        await scena.Ambiente.Services.GetRequiredService<Annunci>().Annuncia(scena.FamigliaId, fallito, Annulla);
        await Unica(scena);
        await scena.Anna.Ok(HttpMethod.Post, $"/v1/contenuti/{fallito}/riprova");
        await Elabora(scena, fallito);
        Assert.Equal([fallito], (await Notifiche(scena)).Single(n => n.Id != id).ContenutiIds);

        // Eliminato prima che parta: non c'è più nulla da dire.
        await scena.Anna.Ok(HttpMethod.Delete, $"/v1/contenuti/{fallito}");
        Avanza(scena, 2.1);
        Assert.Equal(new EsitoConsegna(TipoConsegna.Conclusa, Causa: "NonServePiu"), await Consegna(scena, (await Notifiche(scena)).Single(n => n.Id != id).Id));
        Assert.Single(Partiti(scena));
    }

    [Fact] // SPEC 10: ogni passo si può interrompere e ripetere
    public async Task Interrotta_ovunque_si_completa_e_avvisa_una_volta_sola()
    {
        await using var scena = await Prepara();
        var (bruno, _) = await scena.Ambiente.Aggiungi(scena.Anna);
        await Telefono(bruno);
        var annunci = scena.Ambiente.Services.GetRequiredService<Annunci>();
        var completate = 0;
        for (var scritture = 0; completate == 0; scritture++)
        {
            Assert.InRange(scritture, 0, 20);
            var id = await Nota(scena.Anna);
            await scena.Ambiente.Cambia(scena.FamigliaId, id, c => c with { Stato = StatoContenuto.Pronto });
            var prima = scena.Ambiente.Invio.Partiti.Count;
            scena.Ambiente.Deposito.ScrittureRimaste = scritture;
            try
            {
                await annunci.Annuncia(scena.FamigliaId, id, Annulla);
                Avanza(scena, 2.1);
                await Consegna(scena, (await Notifiche(scena)).Single(n => n.ContenutiIds.Contains(id)).Id);
                completate++;
            }
            catch (IOException)
            {
                // Il processo è morto qui.
            }

            scena.Ambiente.Deposito.ScrittureRimaste = int.MaxValue;
            for (var giro = 0; giro < 2; giro++)
            {
                scena.Ambiente.Orologio.Avanza(TimeSpan.FromHours(1));
                var inCoda = scena.Ambiente.Coda.Notifiche.Count;
                Assert.Empty((await annunci.Recupera(Annulla)).Falliti);
                foreach (var (lavoro, _) in scena.Ambiente.Coda.Notifiche.Skip(inCoda).Where(l => l.Lavoro.FamigliaId == scena.FamigliaId))
                {
                    Avanza(scena, 2.1);
                    await Consegna(scena, lavoro.NotificaId);
                }
            }

            var notifica = Assert.Single(await Notifiche(scena), n => n.ContenutiIds.Contains(id));
            Assert.NotNull(notifica.ConclusaIl);
            Assert.Null(await scena.Ambiente.Deposito.Leggi<AvvisoContenuto>(scena.FamigliaId, AvvisoContenuto.IdDi(id), Annulla));

            // Se muore tra l'invio e il salvataggio il telefono riceve due volte lo stesso identificativo: l'app ne mostra una.
            Assert.Equal([notifica.Id], scena.Ambiente.Invio.Partiti.Skip(prima).Select(p => p.Messaggio.NotificaId).Distinct());
            await bruno.Accedi();
            await scena.Anna.Accedi();
            await Telefono(bruno, Nuovo(), (await Fid(scena, bruno))[0]);
        }
    }

    [Fact]
    public async Task Un_guasto_dell_annuncio_non_cambia_l_esito_e_lo_riprende_il_job()
    {
        await using var scena = await Prepara();
        await scena.Ambiente.Aggiungi(scena.Anna);
        var id = await Nota(scena.Anna);
        scena.Ambiente.Deposito.Guasto = (typeof(Notifica), 1);
        var esito = await Elabora(scena, id);
        Assert.Equal((TipoEsito.Concluso, StatoContenuto.Pronto, nameof(IOException)), (esito.Tipo, esito.Stato!.Value, esito.SenzaAnnuncio));
        Assert.Empty(await Notifiche(scena));

        var annunci = scena.Ambiente.Services.GetRequiredService<Annunci>();
        await annunci.Recupera(Annulla);
        Assert.Empty(await Notifiche(scena)); // Potrebbe pensarci ancora il worker.
        Avanza(scena, 11);
        await Task.WhenAll(annunci.Recupera(Annulla), annunci.Recupera(Annulla));
        Assert.Equal([id], (await Unica(scena)).ContenutiIds);
    }

    [Fact]
    public async Task Due_contenuti_finiti_insieme_e_due_worker_sulla_stessa_notifica()
    {
        await using var scena = await Prepara();
        var (bruno, _) = await scena.Ambiente.Aggiungi(scena.Anna);
        await Telefono(bruno);
        var ids = new[] { await Nota(scena.Anna), await Nota(scena.Anna), await Nota(scena.Anna) };
        await Task.WhenAll(ids.Select(id => Elabora(scena, id)));
        await Task.WhenAll(ids.Select(id => scena.Ambiente.Services.GetRequiredService<Annunci>().Annuncia(scena.FamigliaId, id, Annulla)));
        var notifica = await Unica(scena);
        Assert.Equal(ids.Order(), notifica.ContenutiIds.Order());

        Avanza(scena, 2.1);
        var (dentro, fuori) = (new TaskCompletionSource(), new TaskCompletionSource());
        scena.Ambiente.Invio.Durante = async () =>
        {
            dentro.TrySetResult();
            await fuori.Task;
        };
        var primo = Consegna(scena, notifica.Id);
        await dentro.Task.WaitAsync(Annulla);
        Assert.Equal(TipoConsegna.InAttesa, (await Consegna(scena, notifica.Id)).Tipo);

        // Presa scaduta: il secondo prosegue e il primo, quando si risveglia, non sovrascrive nulla.
        Avanza(scena, 11);
        scena.Ambiente.Invio.Durante = null;
        Assert.Equal(TipoConsegna.Conclusa, (await Consegna(scena, notifica.Id)).Tipo);
        fuori.SetResult();
        Assert.Equal(TipoConsegna.Superata, (await primo).Tipo);
        Assert.NotNull((await Unica(scena)).ConclusaIl);
    }

    [Fact] // SPEC 10
    public async Task Un_telefono_non_piu_registrato_si_dimentica_e_un_guasto_si_riprova_solo_dove_serve()
    {
        await using var scena = await Prepara();
        var (bruno, _) = await scena.Ambiente.Aggiungi(scena.Anna);
        var rinnovato = Nuovo();
        foreach (var fid in new[] { "buono", "assente", "guasto", "rifiutato" })
        {
            await Telefono(bruno, fid: NuovoFid(fid));
        }

        await Telefono(bruno, rinnovato, NuovoFid("vecchio"));
        await NotaElaborata(scena, scena.Anna);
        var id = (await Unica(scena)).Id;
        Avanza(scena, 2.1);
        scena.Ambiente.Invio.Cambia = (fid, volta) =>
        {
            if (Nome(fid) == "vecchio")
            {
                // Mentre Firebase risponde, l'app registra quello nuovo.
                Telefono(bruno, rinnovato, NuovoFid("nuovo")).GetAwaiter().GetResult();
            }

            return Nome(fid) switch
            {
                "assente" or "vecchio" => EsitoInvio.NonRegistrato,
                "rifiutato" => EsitoInvio.Rifiutato,
                "guasto" when volta < 3 => throw new ServizioNonDisponibile { Motivo = "fcm_429_QUOTA_EXCEEDED", Attesa = TimeSpan.FromMinutes(3) },
                _ => EsitoInvio.Inviato,
            };
        };

        Assert.Equal(new EsitoConsegna(TipoConsegna.DaRiprovare, TimeSpan.FromMinutes(3), "fcm_429_QUOTA_EXCEEDED", 2), await Consegna(scena, id));
        Assert.Equal(["buono", "guasto", "nuovo", "rifiutato"], (await Fid(scena, bruno)).Order());
        Avanza(scena, 3);
        Assert.Equal(new EsitoConsegna(TipoConsegna.DaRiprovare, TimeSpan.FromMinutes(4), "fcm_429_QUOTA_EXCEEDED"), await Consegna(scena, id));
        Avanza(scena, 4);
        Assert.Equal((TipoConsegna.Conclusa, 1), (await Consegna(scena, id)) is var e ? (e.Tipo, e.Inviati) : default);
        // Anche al nuovo identificativo di chi l'ha cambiato durante l'invio.
        Assert.Equal(["buono", "guasto", "nuovo"], Partiti(scena).Select(p => p.Fid).Order());

        // Un servizio che non torna: dopo cinque tentativi si rinuncia.
        await NotaElaborata(scena, scena.Anna);
        var seconda = (await Notifiche(scena)).Single(n => n.Id != id).Id;
        Avanza(scena, 2.1);
        scena.Ambiente.Invio.Cambia = (_, _) => throw new ServizioNonDisponibile { Motivo = "connessione" };
        for (var i = 0; i < 4; i++)
        {
            Assert.Equal((TipoConsegna.DaRiprovare, new[] { 1.0, 4, 15, 60 }[i]), (await Consegna(scena, seconda)) is var r ? (r.Tipo, r.Fra!.Value.TotalMinutes) : default);
            Avanza(scena, 60);
        }

        Assert.Equal(TipoConsegna.Fallita, (await Consegna(scena, seconda)).Tipo);
        Assert.Equal(TipoConsegna.Superata, (await Consegna(scena, seconda)).Tipo);
    }

    [Fact] // F-NUC-08
    public async Task Chi_e_uscito_o_e_stato_rimosso_non_riceve_piu_nulla()
    {
        await using var scena = await Prepara();
        var (bruno, _) = await scena.Ambiente.Aggiungi(scena.Anna);
        var (dora, doraId) = await scena.Ambiente.Aggiungi(scena.Anna, "Dora");
        await Telefono(bruno, fid: NuovoFid("di-bruno"));
        await Telefono(dora, fid: NuovoFid("di-dora"));

        // Uscita interrotta dopo la sessione: il telefono è ancora nell'elenco.
        var sessione = Assert.Single(await scena.Ambiente.Deposito.Elenca<Sessione>((string)(await bruno.Io())["utenteId"]!, Annulla)).Valore;
        await scena.Ambiente.Deposito.Elimina<Sessione>(sessione.UtenteId, sessione.Id, Annulla);
        await NotaElaborata(scena, scena.Anna);
        var id = (await Unica(scena)).Id;
        Avanza(scena, 2.1);
        scena.Ambiente.Deposito.DopoScrittura = (typeof(Notifica), () => scena.Anna.Ok(HttpMethod.Delete, $"/v1/famiglia/membri/{doraId}"));
        Assert.Equal(new EsitoConsegna(TipoConsegna.Conclusa), await Consegna(scena, id));
        Assert.Empty(Partiti(scena));

        // Senza Firebase si conclude, e basta.
        await scena.Ambiente.Aggiungi(scena.Anna, "Elio");
        await NotaElaborata(scena, scena.Anna);
        Avanza(scena, 2.1);
        scena.Ambiente.Invio.Attivo = false;
        Assert.Equal(new EsitoConsegna(TipoConsegna.Conclusa, Causa: "SenzaFornitore"), await Consegna(scena, (await Notifiche(scena)).Single(n => n.Id != id).Id));
    }

    [Fact] // F-NUC-08
    public async Task Un_telefono_con_la_sessione_scaduta_non_riceve_nulla()
    {
        await using var scena = await Prepara();
        var (bruno, _) = await scena.Ambiente.Aggiungi(scena.Anna);
        await Telefono(bruno);
        var sessione = Assert.Single(await scena.Ambiente.Deposito.Elenca<Sessione>((string)(await bruno.Io())["utenteId"]!, Annulla));
        await NotaElaborata(scena, scena.Anna);
        Avanza(scena, 2.1);
        await scena.Ambiente.Deposito.Scrivi(sessione.Valore.UtenteId, [new Scrittura.Sostituisci(sessione.Valore with { ScadeIl = scena.Ambiente.Orologio.GetUtcNow() }, sessione.Etag)], Annulla);
        Assert.Equal(new EsitoConsegna(TipoConsegna.Conclusa), await Consegna(scena, (await Unica(scena)).Id));
        Assert.Empty(Partiti(scena));
    }

    /// <summary>Una notifica pronta da inviare, senza passare dal worker.</summary>
    private static async Task<string> DaInviare(Scena scena, string membroId, VoceNotificata? voce = null)
    {
        var adesso = scena.Ambiente.Orologio.GetUtcNow();
        var notifica = new Notifica
        {
            Id = Nuovo(),
            FamigliaId = scena.FamigliaId,
            Genere = voce is null ? TipoNotifica.NuoviContenuti : TipoNotifica.Promemoria,
            CreataIl = adesso,
            AutoreId = scena.Chi.Membro!.Id,
            ContenutiIds = voce is null ? [await scena.Pronto("Avviso", ["testo"])] : [],
            Voce = voce,
            Destinatari = [membroId],
            RiaccodaDal = adesso.AddHours(1),
        };
        await scena.Ambiente.Deposito.Scrivi(scena.FamigliaId, [new Scrittura.Crea(notifica)], Annulla);
        return notifica.Id;
    }

    [Theory] // SPEC 8.1: Firebase e il servizio dei vettori non rispondono mai
    [InlineData(2)]
    [InlineData(3)]
    public async Task Con_gli_invii_bloccati_una_nota_nuova_e_subito_pronta(int inParallelo)
    {
        await using var scena = await Scena.Prepara("foresta-prove-notifiche", new Dictionary<string, string>(Scena.VettoriSenzaFretta.Select(v => KeyValuePair.Create(v.Nome, v.Valore)))
        {
            ["Worker:InParallelo"] = $"{inParallelo}",
        });
        var (bruno, brunoId) = await scena.Ambiente.Aggiungi(scena.Anna);
        await Telefono(bruno);
        var fermi = 0;
        scena.Ambiente.Invio.Durante = () =>
        {
            Interlocked.Increment(ref fermi);
            return Task.Delay(Timeout.Infinite, Annulla);
        };
        scena.Ambiente.Vettori.Durante = scadenza =>
        {
            Interlocked.Increment(ref fermi);
            return Task.Delay(Timeout.Infinite, scadenza);
        };
        var coda = scena.Ambiente.Services.GetRequiredService<ICodaNotifiche>();
        for (var i = 0; i < 4; i++)
        {
            await coda.Accoda(new LavoroNotifica(scena.FamigliaId, await DaInviare(scena, brunoId)), TimeSpan.Zero, Annulla);
            await scena.Ambiente.Coda.Accoda(new LavoroContenuto(scena.FamigliaId, await scena.Pronto($"Documento {i}", ["Testo inventato"])), Annulla);
        }

        var ciclo = scena.Ambiente.Services.GetRequiredService<CicloCoda>();
        await ciclo.StartAsync(Annulla);
        try
        {
            await Fino(() => Task.FromResult(fermi == inParallelo - 1));
            var nota = await Nota(scena.Anna);
            await Fino(async () => (await scena.Leggi(nota)).Stato == StatoContenuto.Pronto);
            Assert.Equal(inParallelo - 1, fermi);
        }
        finally
        {
            await ciclo.StopAsync(CancellationToken.None);
        }

        static async Task Fino(Func<Task<bool>> vero)
        {
            var inizio = System.Diagnostics.Stopwatch.GetTimestamp();
            while (!await vero())
            {
                Assert.True(System.Diagnostics.Stopwatch.GetElapsedTime(inizio) < TimeSpan.FromSeconds(20), "La nota è ancora in attesa");
                await Task.Delay(20, Annulla);
            }
        }
    }

    [Fact] // SPEC 8.1: aspettare un posto non è un tentativo andato male
    public async Task Chi_aspetta_un_posto_non_esaurisce_le_consegne_della_coda()
    {
        await using var scena = await Prepara();
        if (scena.Ambiente.Services.GetRequiredService<ICodaLavori>() is not CodaInMemoria coda)
        {
            return; // Sugli emulatori la coda segue l'ora vera: ci vorrebbero minuti.
        }

        var (bruno, brunoId) = await scena.Ambiente.Aggiungi(scena.Anna);
        await Telefono(bruno);
        var (dentro, fuori) = (new TaskCompletionSource(), new TaskCompletionSource());
        scena.Ambiente.Invio.Durante = () =>
        {
            dentro.TrySetResult();
            return fuori.Task;
        };
        var ciclo = scena.Ambiente.Services.GetRequiredService<CicloCoda>();
        await coda.Accoda(new LavoroNotifica(scena.FamigliaId, await DaInviare(scena, brunoId)), TimeSpan.Zero, Annulla);
        var primo = ciclo.TrattaProssimo(Annulla);
        await dentro.Task.WaitAsync(Annulla);
        var attesa = await DaInviare(scena, brunoId);
        await coda.Accoda(new LavoroNotifica(scena.FamigliaId, attesa), TimeSpan.Zero, Annulla);
        for (var i = 0; i < 12; i++)
        {
            Assert.True(await ciclo.TrattaProssimo(Annulla));
            Assert.False(await ciclo.TrattaProssimo(Annulla)); // Non torna subito: la coda si può leggere.
            Avanza(scena, 0.26);
        }

        fuori.SetResult();
        await primo;

        // Il primo guasto vero non è l'ultimo permesso.
        scena.Ambiente.Deposito.Guasto = (typeof(Notifica), 1);
        Assert.True(await ciclo.TrattaProssimo(Annulla));
        Assert.Empty(coda.Errori);
        Avanza(scena, 12.1);
        Assert.True(await ciclo.TrattaProssimo(Annulla));
        Assert.Contains(Partiti(scena), p => p.NotificaId == attesa);
    }

    [Theory]
    [InlineData(0)]
    [InlineData(1)]
    public async Task Con_un_posto_solo_il_worker_non_parte(int inParallelo)
    {
        await using var scena = await Prepara();
        Assert.Contains("Worker:InParallelo", Assert.Throws<InvalidOperationException>(() => ActivatorUtilities.CreateInstance<CicloCoda>(scena.Ambiente.Services, inParallelo)).Message, StringComparison.Ordinal);
    }

    [Fact] // SPEC 10
    public async Task Si_invia_a_pochi_telefoni_insieme_e_chi_non_si_raggiunge_in_tempo_si_riprova()
    {
        await using var scena = await Prepara();
        var (bruno, brunoId) = await scena.Ambiente.Aggiungi(scena.Anna);
        for (var i = 0; i < 6; i++)
        {
            Avanza(scena, 0.1);
            await Telefono(bruno, fid: NuovoFid("lento"));
        }

        await Telefono(bruno, fid: NuovoFid("buono"));
        var id = await DaInviare(scena, brunoId);
        var (insieme, massimo) = (0, 0);
        scena.Ambiente.Invio.Durante = async () =>
        {
            var ora = Interlocked.Increment(ref insieme);
            InterlockedMassimo(ref massimo, ora);
            await Task.Delay(50, Annulla);
            Interlocked.Decrement(ref insieme);
        };
        scena.Ambiente.Invio.Bloccato = fid => Nome(fid) == "lento";
        var breve = ActivatorUtilities.CreateInstance<Consegna>(scena.Ambiente.Services, TimeSpan.FromSeconds(1));
        Assert.Equal(new EsitoConsegna(TipoConsegna.DaRiprovare, TimeSpan.FromMinutes(1), "tempo_scaduto"), await breve.Invia(new LavoroNotifica(scena.FamigliaId, id), Annulla));

        // Al secondo tentativo non cominciano gli stessi.
        Avanza(scena, 1);
        Assert.Equal((TipoConsegna.DaRiprovare, 1), (await breve.Invia(new LavoroNotifica(scena.FamigliaId, id), Annulla)) is var e ? (e.Tipo, e.Inviati) : default);
        Avanza(scena, 4);
        scena.Ambiente.Invio.Bloccato = null;
        Assert.Equal(new EsitoConsegna(TipoConsegna.Conclusa, Inviati: 6), await Consegna(scena, id));
        Assert.Equal((5, 7, 7), (massimo, Partiti(scena).Length, (await scena.Ambiente.Deposito.Leggi<Notifica>(scena.FamigliaId, id, Annulla))!.Valore.Avvisati.Count));

        static void InterlockedMassimo(ref int massimo, int valore)
        {
            for (var prima = massimo; valore > prima; prima = massimo)
            {
                Interlocked.CompareExchange(ref massimo, valore, prima);
            }
        }
    }

    [Fact] // SPEC 8.1
    public async Task Dopo_un_guasto_solo_l_ultima_attesa_passa_dal_job()
    {
        await using var scena = await Prepara();
        var (bruno, brunoId) = await scena.Ambiente.Aggiungi(scena.Anna);
        await Telefono(bruno);
        var id = await DaInviare(scena, brunoId);
        scena.Ambiente.Invio.Cambia = (_, _) => throw new ServizioNonDisponibile { Motivo = "fcm_503" };
        var attese = new List<(double, bool)>();
        for (var esito = await Consegna(scena, id); esito.Tipo == TipoConsegna.DaRiprovare; esito = await Consegna(scena, id))
        {
            attese.Add((esito.Fra!.Value.TotalMinutes, Rinvii.InCoda(esito.Fra.Value)));
            scena.Ambiente.Orologio.Avanza(esito.Fra.Value);
        }

        Assert.Equal([(1, true), (4, true), (15, true), (60, false)], attese);
        Assert.NotNull((await scena.Ambiente.Deposito.Leggi<Notifica>(scena.FamigliaId, id, Annulla))!.Valore.ConclusaIl);
    }

    [Theory] // Un messaggio nascosto a lungo terrebbe acceso il worker
    [InlineData(10, false)]
    [InlineData(40, false)]
    [InlineData(40, true)] // Il worker muore dopo aver salvato e prima di eliminare il messaggio
    public async Task Un_attesa_lunga_non_resta_in_coda_e_la_riprende_il_job(int minuti, bool interrotto)
    {
        await using var scena = await Prepara();
        var (bruno, brunoId) = await scena.Ambiente.Aggiungi(scena.Anna);
        await Telefono(bruno);
        var id = await DaInviare(scena, brunoId);
        var ciclo = scena.Ambiente.Services.GetRequiredService<CicloCoda>();
        await scena.Ambiente.Coda.Accoda(new LavoroNotifica(scena.FamigliaId, id), TimeSpan.Zero, Annulla);
        scena.Ambiente.Invio.Cambia = (_, _) => throw new ServizioNonDisponibile { Motivo = "fcm_503", Attesa = TimeSpan.FromMinutes(minuti) };
        if (interrotto)
        {
            Assert.Equal(TipoConsegna.DaRiprovare, (await Consegna(scena, id)).Tipo);
            Assert.Equal(1, await scena.Ambiente.InCoda());
        }

        Assert.True(await ciclo.TrattaProssimo(Annulla));
        Assert.Equal(minuti == 10 ? 1 : 0, await scena.Ambiente.InCoda());

        // Con un margine: l'orologio delle prove va avanti anche da solo.
        scena.Ambiente.Invio.Cambia = null;
        Avanza(scena, minuti - 5);
        Assert.Equal(0, await Riaccodata());
        Avanza(scena, 6);
        Assert.Equal(minuti == 10 ? 0 : 1, await Riaccodata());
        if (minuti == 40)
        {
            await NucleoPieno.Consuma(scena.Ambiente);
            Assert.NotNull((await scena.Ambiente.Deposito.Leggi<Notifica>(scena.FamigliaId, id, Annulla))!.Valore.ConclusaIl);
            Assert.Equal(0, await Riaccodata());
        }

        async Task<int> Riaccodata()
        {
            var prima = scena.Ambiente.Coda.Notifiche.Count;
            await scena.Ambiente.Services.GetRequiredService<Annunci>().Recupera(Annulla);
            return scena.Ambiente.Coda.Notifiche.Skip(prima).Count(n => n.Lavoro.NotificaId == id);
        }
    }

    [Theory] // F-CAL-08: il job passa ogni ora, e dopo mezzanotte il promemoria non vale più
    [InlineData("22:40", 50, true)]
    [InlineData("13:30", 600, false)]
    public async Task Un_promemoria_rinviato_a_fine_giornata_parte_ancora(string ora, int minuti, bool resta)
    {
        await using var scena = await Prepara();
        Assert.SkipWhen(scena.Ambiente.Memoria is null, "La coda di Azurite non segue l'orologio finto");
        var (bruno, brunoId) = await scena.Ambiente.Aggiungi(scena.Anna);
        var domani = Roma.Giorno(scena.Ambiente.Orologio.GetUtcNow()).AddDays(1);
        await Vai(scena, domani, ora, scena.Anna, bruno);
        await Telefono(bruno);
        var id = await DaInviare(scena, brunoId, new VoceNotificata(TipoVoce.Evento, await Evento(scena.Anna, "Oggi", domani), domani, 0));
        var (ciclo, annunci) = (scena.Ambiente.Services.GetRequiredService<CicloCoda>(), scena.Ambiente.Services.GetRequiredService<Annunci>());
        await scena.Ambiente.Coda.Accoda(new LavoroNotifica(scena.FamigliaId, id), TimeSpan.Zero, Annulla);
        scena.Ambiente.Invio.Cambia = (_, _) => throw new ServizioNonDisponibile { Motivo = "fcm_503", Attesa = TimeSpan.FromMinutes(minuti) };
        Assert.True(await ciclo.TrattaProssimo(Annulla));
        scena.Ambiente.Invio.Cambia = null;
        Assert.Equal(resta ? 1 : 0, await scena.Ambiente.InCoda());

        // Il worker è acceso solo se c'è un messaggio, e il job passa a ogni ora: mai a ridosso della ripresa.
        var (acceso, partito) = (0, 0);
        for (var minuto = 1; minuto <= minuti + 20; minuto++)
        {
            Avanza(scena, 1);
            if ((minuto + 5) % 60 == 0)
            {
                Assert.Empty((await annunci.Recupera(Annulla)).Falliti);
            }

            while (await ciclo.TrattaProssimo(Annulla))
            {
                // Finché ce n'è.
            }

            acceso += await scena.Ambiente.InCoda() > 0 ? 1 : 0;
            partito = partito == 0 && Partiti(scena).Length > 0 ? minuto : partito;
        }

        Assert.InRange(partito, minuti, minuti + 2);
        Assert.Equal(id, Assert.Single(Partiti(scena)).NotificaId);
        Assert.InRange(acceso, 0, 90);
    }

    [Fact] // SPEC 10: Retry-After
    public async Task L_attesa_chiesta_dal_servizio_si_rispetta_finche_la_notifica_vale()
    {
        await using var scena = await Prepara();
        var (bruno, brunoId) = await scena.Ambiente.Aggiungi(scena.Anna);
        var domani = Roma.Giorno(scena.Ambiente.Orologio.GetUtcNow()).AddDays(1);
        await Vai(scena, domani, "08:00", scena.Anna, bruno);
        await Telefono(bruno);
        var voce = new VoceNotificata(TipoVoce.Evento, await Evento(scena.Anna, "Oggi", domani), domani, 0);
        var (breve, lunga, contenuti) = (await DaInviare(scena, brunoId, voce), await DaInviare(scena, brunoId, voce), await DaInviare(scena, brunoId));

        Chiede(3);
        Assert.Equal((TipoConsegna.DaRiprovare, TimeSpan.FromHours(3)), Esito(await Consegna(scena, breve)));
        Chiede(17);
        Assert.Equal((TipoConsegna.Fallita, null), Esito(await Consegna(scena, lunga)));
        Assert.Equal(TipoConsegna.Superata, (await Consegna(scena, lunga)).Tipo);
        Chiede(10 * 24);
        Assert.Equal((TipoConsegna.DaRiprovare, TimeSpan.FromDays(10)), Esito(await Consegna(scena, contenuti)));

        // Un doppione del messaggio non la accorcia.
        scena.Ambiente.Invio.Cambia = null;
        Avanza(scena, 179);
        Assert.Equal(TipoConsegna.InAttesa, (await Consegna(scena, breve)).Tipo);
        Avanza(scena, 1);
        Assert.Equal((TipoConsegna.Conclusa, null), Esito(await Consegna(scena, breve)));

        void Chiede(double ore) => scena.Ambiente.Invio.Cambia = (_, _) => throw new ServizioNonDisponibile { Motivo = "fcm_503", Attesa = TimeSpan.FromHours(ore) };

        static (TipoConsegna, TimeSpan?) Esito(EsitoConsegna e) => (e.Tipo, e.Fra);
    }

    [Fact] // SPEC 8.1, 10
    public async Task Passa_dalla_stessa_coda_dell_elaborazione()
    {
        await using var scena = await Prepara();
        var (bruno, _) = await scena.Ambiente.Aggiungi(scena.Anna);
        await Telefono(bruno, fid: NuovoFid("in-coda"));
        await scena.Ambiente.Services.GetRequiredService<ICodaNotifiche>().Accoda(new LavoroNotifica(scena.FamigliaId, Nuovo()), TimeSpan.Zero, Annulla);
        await NotaElaborata(scena, scena.Anna);
        var id = (await Unica(scena)).Id;
        Avanza(scena, 2.1);
        await scena.Ambiente.Services.GetRequiredService<ICodaNotifiche>().Accoda(new LavoroNotifica(scena.FamigliaId, id), TimeSpan.Zero, Annulla);
        var ciclo = scena.Ambiente.Services.GetRequiredService<CicloCoda>();
        for (var i = 0; i < 200 && Partiti(scena).Length == 0; i++)
        {
            if (!await ciclo.TrattaProssimo(Annulla))
            {
                await Task.Delay(50, Annulla);
            }
        }

        Assert.Equal([("in-coda", id)], Partiti(scena).Select(p => (p.Fid, p.NotificaId)));
        Assert.Contains(scena.Ambiente.Log.Righe, r => r.Contains(id, StringComparison.Ordinal) && r.Contains("1 telefoni avvisati", StringComparison.Ordinal));
        Assert.DoesNotContain(scena.Ambiente.Log.Righe, r => r.Contains("in-coda", StringComparison.Ordinal));
    }

    /// <summary>Porta l'orologio alle `ora` di un giorno a Roma, e chi c'è rientra.</summary>
    private static async Task Vai(Scena scena, DateOnly giorno, string ora, params Persona[] persone)
    {
        var fra = Roma.Alle(giorno, TimeOnly.ParseExact(ora, "HH:mm")) - scena.Ambiente.Orologio.GetUtcNow();
        Assert.True(fra > TimeSpan.Zero);
        scena.Ambiente.Orologio.Avanza(fra);
        foreach (var persona in persone)
        {
            await persona.Accedi();
        }
    }

    private static async Task<int> Job(Scena scena)
    {
        var prima = (await Notifiche(scena)).Count;
        Assert.DoesNotContain((await ActivatorUtilities.CreateInstance<Promemoria>(scena.Ambiente.Services).Prepara(Annulla)).Falliti, f => f.Id == scena.FamigliaId);
        return (await Notifiche(scena)).Count - prima;
    }

    private static async Task<string> Evento(Persona chi, string titolo, DateOnly giorno, object? ripetizione = null) =>
        Id(await chi.Crea("/v1/eventi", new { titolo, giorno = $"{giorno:yyyy-MM-dd}", ora = "17:00", ripetizione }));

    private static async Task<string> Pagamento(Persona chi, DateOnly scadenza) =>
        Id(await chi.Crea("/v1/pagamenti", new { causale = "Mensa", importoCentesimi = 4200, scadenza = $"{scadenza:yyyy-MM-dd}", areaId = "area-altro" }));

    [Fact] // F-CAL-05…09
    public async Task I_promemoria_partono_alle_otto_una_volta_sola_per_cio_che_vale()
    {
        await using var scena = await Prepara();
        var anna = scena.Anna;
        var (bruno, brunoId) = await scena.Ambiente.Aggiungi(anna);
        await anna.Crea("/v1/famiglia/membri", new { nome = "Nonna", colore = "sole" });
        await Vai(scena, Roma.Giorno(scena.Ambiente.Orologio.GetUtcNow()).AddDays(1), "10:00", anna, bruno);
        var oggi = Roma.Giorno(scena.Ambiente.Orologio.GetUtcNow()).AddDays(1);
        await Telefono(anna, fid: NuovoFid("di-anna"));
        await Telefono(bruno, fid: NuovoFid("di-bruno"));

        var attesi = new Dictionary<string, (string Id, int Anticipo)>();
        attesi["oggi"] = (await Evento(anna, "Oggi", oggi), 0);
        attesi["domani"] = (await Evento(anna, "Domani", oggi.AddDays(1)), 1);
        attesi["settimanale"] = (await Evento(anna, "Nuoto", oggi.AddDays(-6), new { ogni = "settimana" }), 1);
        attesi["scade oggi"] = (await Pagamento(anna, oggi), 0);
        attesi["scade domani"] = (await Pagamento(anna, oggi.AddDays(1)), 1);
        attesi["scade tra cinque"] = (await Pagamento(anna, oggi.AddDays(5)), 5);
        await Evento(anna, "Tra due", oggi.AddDays(2));
        await Evento(anna, "Finito", oggi.AddDays(-6), new { ogni = "settimana", finoAl = $"{oggi:yyyy-MM-dd}" });
        await Pagamento(anna, oggi.AddDays(2));
        await Pagamento(anna, oggi.AddDays(4));
        await Pagamento(anna, oggi.AddDays(-1));
        await Proponi(scena, [Festa(giorno: $"{oggi:yyyy-MM-dd}")], [Bolletta(scadenza: $"{oggi:yyyy-MM-dd}")]);
        await anna.Ok(HttpMethod.Delete, $"/v1/eventi/{await Evento(anna, "Eliminato", oggi)}");
        var pagato = await Pagamento(anna, oggi);
        await anna.Ok(HttpMethod.Put, $"/v1/pagamenti/{pagato}/pagato", new { }, etag: (string)(await anna.Ok(HttpMethod.Get, $"/v1/pagamenti/{pagato}"))["etag"]!);

        await Vai(scena, oggi, "07:59");
        Assert.Equal(0, await Job(scena));
        await Vai(scena, oggi, "08:00", anna, bruno);
        Assert.Equal(6, await Job(scena));
        Assert.Equal(0, await Job(scena));
        var notifiche = await Notifiche(scena);
        Assert.Equal(attesi.Values.Order(), notifiche.Select(n => (n.Voce!.Id, n.Voce.Anticipo)).Order());
        Assert.Equal(notifiche.Select(n => n.Id).Order(), scena.Ambiente.Coda.Notifiche.Select(n => n.Lavoro).Where(l => l.FamigliaId == scena.FamigliaId).Select(l => l.NotificaId).Order());

        // F-CAL-07: a tutti quelli con un account, compreso chi l'ha scritto. Oltre la giornata non serve più consegnarlo.
        foreach (var n in notifiche)
        {
            Assert.Equal(new EsitoConsegna(TipoConsegna.Conclusa, Inviati: 2), await Consegna(scena, n.Id));
        }

        Assert.Equal(12, Partiti(scena).Distinct().Count());
        Assert.All(scena.Ambiente.Invio.Partiti, p => Assert.InRange(p.Messaggio.Durata!.Value.TotalHours, 14.9, 17));

        async Task<JsonObject> Vedi(string nome) => await bruno.Ok(HttpMethod.Get, $"/v1/notifiche/{notifiche.Single(n => n.Voce!.Id == attesi[nome].Id).Id}");
        var vista = await Vedi("settimanale");
        Assert.Equal(("promemoria", "evento", "Nuoto", $"{oggi.AddDays(1):yyyy-MM-dd}", "17:00"),
            ((string)vista["tipo"]!, (string)vista["voce"]!["tipo"]!, (string)vista["voce"]!["titolo"]!, (string)vista["voce"]!["giorno"]!, (string)vista["voce"]!["ora"]!));
        Assert.True(vista["autore"] is null && vista["contenutoId"] is null);
        var scadenza = await Vedi("scade tra cinque");
        Assert.Equal(("pagamento", "Mensa", 1), ((string)scadenza["voce"]!["tipo"]!, (string)scadenza["voce"]!["titolo"]!, (int)scadenza["quanti"]!));
        await anna.Ok(HttpMethod.Put, $"/v1/pagamenti/{attesi["scade tra cinque"].Id}/pagato", new { }, etag: (string)(await anna.Ok(HttpMethod.Get, $"/v1/pagamenti/{attesi["scade tra cinque"].Id}"))["etag"]!);
        Assert.Null((await Vedi("scade tra cinque"))["voce"]);
        await (await scena.Ambiente.EntraConFamiglia()).Persona.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Get, $"/v1/notifiche/{notifiche[0].Id}");
        Assert.NotEqual(brunoId, scena.Chi.Membro!.Id);

        // Il giorno dopo tocca a ciò che cade allora.
        await Vai(scena, oggi.AddDays(1), "08:05");
        Assert.Equal(["Domani 0", "Nuoto 0", "pagamento 0", "Tra due 1", "pagamento 1"], await Voci(scena, await Job(scena)));
    }

    /// <summary>Le ultime `quante` create.</summary>
    private static async Task<string[]> Voci(Scena scena, int quante)
    {
        var voci = new List<string>();
        foreach (var n in (await Notifiche(scena)).OrderBy(n => n.CreataIl).TakeLast(quante))
        {
            var evento = await scena.Ambiente.Deposito.Leggi<Evento>(scena.FamigliaId, n.Voce!.Id, Annulla);
            voci.Add($"{evento?.Valore.Titolo ?? "pagamento"} {n.Voce.Anticipo}");
        }

        return [.. voci.OrderBy(v => v[^1]).ThenBy(v => v, StringComparer.Ordinal)];
    }

    [Fact] // F-CAL-08
    public async Task Un_job_saltato_si_recupera_ma_non_per_cio_che_e_nato_dopo_le_otto()
    {
        await using var scena = await Prepara();
        var anna = scena.Anna;
        await Vai(scena, Roma.Giorno(scena.Ambiente.Orologio.GetUtcNow()).AddDays(1), "10:00", anna);
        var oggi = Roma.Giorno(scena.Ambiente.Orologio.GetUtcNow()).AddDays(1);
        await Telefono(anna);
        await Evento(anna, "Prima", oggi);
        var spostato = await Evento(anna, "Spostato", oggi);
        var contenutoId = await Proponi(scena, [Festa("Confermata tardi", $"{oggi:yyyy-MM-dd}")], []);
        var proposta = ServizioProposte.IdDi<Evento>(contenutoId, 0);
        async Task<string> Etag(string id) => (string)(await anna.Ok(HttpMethod.Get, $"/v1/eventi/{id}"))["etag"]!;

        // Alle otto il job non è partito.
        await Vai(scena, oggi, "10:30", anna);
        await Evento(anna, "Dopo", oggi);
        await anna.Ok(HttpMethod.Post, $"/v1/eventi/{proposta}/conferma", etag: await Etag(proposta));

        // Gli altri nuclei del database hanno già finito: l'unica scrittura permessa è per questo.
        foreach (var altro in (await scena.Ambiente.Deposito.MembriConAccount(Annulla)).Select(m => m.FamigliaId).Distinct().Where(f => f != scena.FamigliaId))
        {
            if (await scena.Ambiente.Deposito.Leggi<PromemoriaDelGiorno>(altro, PromemoriaDelGiorno.IdDi(oggi), Annulla) is null)
            {
                await scena.Ambiente.Deposito.Scrivi(altro, [new Scrittura.Crea(new PromemoriaDelGiorno { Id = PromemoriaDelGiorno.IdDi(oggi), FamigliaId = altro })], Annulla);
            }
        }

        // Muore a metà: l'esecuzione successiva crea solo ciò che manca.
        scena.Ambiente.Deposito.ScrittureRimaste = 1;
        Assert.Contains((await ActivatorUtilities.CreateInstance<Promemoria>(scena.Ambiente.Services).Prepara(Annulla)).Falliti, f => f.Id == scena.FamigliaId);
        scena.Ambiente.Deposito.ScrittureRimaste = int.MaxValue;
        Assert.Equal(1, await Job(scena));
        Assert.Equal(["Prima 0", "Spostato 0"], await Voci(scena, 2));

        // Una modifica fatta dopo non ne fa partire altri.
        await anna.Ok(HttpMethod.Patch, $"/v1/eventi/{spostato}", new { giorno = $"{oggi.AddDays(1):yyyy-MM-dd}" }, etag: await Etag(spostato));
        Assert.Equal(0, await Job(scena));
        var notifiche = await Notifiche(scena);
        Assert.Equal("NonServePiu", (await Consegna(scena, notifiche.Single(n => n.Voce!.Id == spostato).Id)).Causa);

        // Il messaggio si è perso fino al giorno dopo: "oggi" non sarebbe più vero.
        await Vai(scena, oggi.AddDays(1), "00:05", anna);
        var altra = notifiche.Single(n => n.Voce!.Id != spostato).Id;
        await scena.Ambiente.Services.GetRequiredService<Annunci>().Recupera(Annulla);
        Assert.Equal(2, scena.Ambiente.Coda.Notifiche.Count(n => n.Lavoro.NotificaId == altra));
        Assert.Equal(new EsitoConsegna(TipoConsegna.Conclusa, Causa: "NonServePiu"), await Consegna(scena, altra));
        Assert.Empty(Partiti(scena));
    }
}
