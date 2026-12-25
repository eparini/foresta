using System.Net;
using System.Text.Json.Nodes;
using Foresta.Application;
using Foresta.Domain;
using Foresta.Prove;
using Foresta.Worker;
using Microsoft.Extensions.DependencyInjection;
using static Foresta.Api.Tests.NucleoPieno;

namespace Foresta.Api.Tests;

/// <summary>F-ESP-02. L'orologio va avanti e il job vede tutti i nuclei: database e coda a parte.</summary>
public class EliminazioneTest
{
    private const string Elimina = "/v1/famiglia/elimina";
    private static readonly object Conferma = new { nomeConferma = "Prova" };

    private static CancellationToken Annulla => TestContext.Current.CancellationToken;

    private static Task<Scena> Prepara() => Scena.Prepara("foresta-prove-elimina");

    private static ServizioEliminazione Servizio(Scena scena) => scena.Ambiente.Services.GetRequiredService<ServizioEliminazione>();

    /// <summary>Che cosa resta, a parte il segno dell'eliminazione.</summary>
    private static async Task<IReadOnlyList<string>> Resti(Scena scena, IEnumerable<Membro> membri) =>
        [.. (await Residui(scena.Ambiente, [scena.FamigliaId, .. membri.Select(m => m.Id)])).Where(r =>
            !r.StartsWith(nameof(EliminazioneNucleo), StringComparison.Ordinal) && r != $"famiglie {scena.FamigliaId}")];

    [Fact]
    public async Task Nessuno_accede_piu_e_non_resta_nulla()
    {
        await using var scena = await Prepara();
        var altra = await Scena.NuovoNucleo(scena.Ambiente);
        await Riempi(altra);
        var bruno = await Riempi(scena);
        var esportazione = Id(await scena.Anna.Crea("/v1/esportazioni", new { }));
        await scena.Ambiente.Services.GetRequiredService<Esportatore>().Prepara(new(scena.FamigliaId, esportazione), Annulla);
        var membri = await Membri(scena);
        var prima = await Residui(scena.Ambiente, [altra.FamigliaId, .. (await Membri(altra)).Select(m => m.Id)]);
        Assert.NotEmpty(prima);

        // Ogni contenitore ha qualcosa: altrimenti la prova non direbbe nulla.
        Assert.Equal(
            ["briefing", "contenuti", "conversazioni", "eventi", "famiglie", "frammenti-v1", "inviti", "liste", "notifiche", "pagamenti"],
            (await scena.Ambiente.Nuclei.Documenti(scena.FamigliaId, Annulla)).Select(d => d.Contenitore).Distinct().Order());

        await scena.Anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Post, Elimina, new { nomeConferma = "Prov" });
        await scena.Anna.Rifiutata(HttpStatusCode.BadRequest, "dati_non_validi", HttpMethod.Post, Elimina, new { nomeConferma = "" });
        await bruno.Rifiutata(HttpStatusCode.Forbidden, "solo_amministratore", HttpMethod.Post, Elimina, Conferma);
        var risposta = await scena.Anna.Invia(HttpMethod.Post, Elimina, new { nomeConferma = "  pROVA " });
        Assert.Equal(HttpStatusCode.Accepted, risposta.StatusCode);
        Assert.Empty(await risposta.Content.ReadAsStringAsync(Annulla));

        foreach (var persona in new[] { scena.Anna, bruno })
        {
            await persona.Rifiutata(HttpStatusCode.Unauthorized, "famiglia_eliminata", HttpMethod.Get, "/v1/famiglia");
            await persona.Rifiutata(HttpStatusCode.Unauthorized, "famiglia_eliminata", HttpMethod.Post, Elimina, Conferma);
            await persona.Rifiutata(HttpStatusCode.Unauthorized, "famiglia_eliminata", HttpMethod.Post, "/v1/auth/rinnova", new { refreshToken = (string)persona.Sessione["refreshToken"]! });
        }

        // Di nuovo dentro, prima ancora che passi il worker: senza nucleo, e libero di crearne un altro.
        await Rientra(scena, scena.Anna);
        Assert.Null((await scena.Anna.Io())["membroId"]);
        await scena.Anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Get, "/v1/famiglia");
        var nuova = await scena.Anna.CreaFamiglia();
        var telefono = Nuovo();
        await scena.Anna.Ok(HttpMethod.Put, $"/v1/dispositivi/{telefono}", new { fid = $"fid-{telefono}" });

        await Consuma(scena.Ambiente);
        Assert.Empty(await Resti(scena, membri));
        var brunoId = membri.Single(m => m.Nome == "Bruno").UtenteId!;
        var utente = (await scena.Ambiente.Deposito.Leggi<Utente>(brunoId, brunoId, Annulla))!.Valore;
        Assert.Equal((null, null, 0), (utente.FamigliaId, utente.MembroId, utente.Dispositivi.Count));
        Assert.True(Assert.Single(await scena.Ambiente.Deposito.Elenca<Sessione>(brunoId, Annulla)).Valore.FamigliaEliminata);
        Assert.Empty(await scena.Ambiente.Deposito.Elenca<RichiestaEseguita>(brunoId, Annulla));

        // Un altro giorno di job: se ne va anche il segno, e il nucleo nuovo resta con la sua sessione e il suo telefono.
        await Servizio(scena).CompletaTutte(Annulla);
        Assert.True(await Ricordata(scena));
        scena.Ambiente.Orologio.Avanza(EliminazioneNucleo.Attesa);
        Assert.Empty((await Servizio(scena).CompletaTutte(Annulla)).Falliti);
        Assert.False(await Ricordata(scena));
        Assert.Empty(await Residui(scena.Ambiente, [scena.FamigliaId, .. membri.Select(m => m.Id)]));
        scena.Anna.Usa(await scena.Anna.Ok(HttpMethod.Post, "/v1/auth/rinnova", new { refreshToken = (string)scena.Anna.Sessione["refreshToken"]! }));
        Assert.Equal(Id(nuova), Id(await scena.Anna.Famiglia()));
        Assert.Single((await scena.Ambiente.Deposito.Leggi<Utente>(scena.Chi.Utente.Id, scena.Chi.Utente.Id, Annulla))!.Valore.Dispositivi);

        // L'altro nucleo è intatto, a parte ciò che il worker ha aggiunto ai suoi contenuti.
        Assert.Empty(prima.Except(await Residui(scena.Ambiente, [altra.FamigliaId, .. (await Membri(altra)).Select(m => m.Id)])));
        Assert.DoesNotContain(scena.Ambiente.Log.Righe.Where(r => !r.StartsWith("Hosting environment:", StringComparison.Ordinal)), r => new[] { "Prova", "Bolletta", "example.com", "Inventat" }.Any(t => r.Contains(t, StringComparison.Ordinal)));
    }

    [Fact] // Il telefono deve sapere di dover cancellare i dati che ha
    public async Task Le_sessioni_del_nucleo_dicono_perche_sono_chiuse_fino_alla_loro_scadenza()
    {
        await using var scena = await Prepara();
        var (bruno, _) = await scena.Ambiente.Aggiungi(scena.Anna);
        var primo = scena.Anna.Sessione;
        await scena.Anna.Accedi();
        await scena.Anna.Ok(HttpMethod.Post, Elimina, Conferma);
        var vecchie = new[] { (scena.Anna, primo), (scena.Anna, scena.Anna.Sessione), (bruno, bruno.Sessione) };
        await Tutte();
        await Consuma(scena.Ambiente);
        await Tutte();

        // Uscire non la fa dimenticare; un token inventato non viene a saperlo, e non la toglie a chi l'aveva.
        await bruno.Rifiutata(HttpStatusCode.Unauthorized, "famiglia_eliminata", HttpMethod.Post, "/v1/auth/esci", Refresh(bruno));
        var token = (string)bruno.Sessione["refreshToken"]!;
        await bruno.Rifiutata(
            HttpStatusCode.Unauthorized, "sessione_non_valida", HttpMethod.Post, "/v1/auth/rinnova", new { refreshToken = $"{token[..^43]}{new string('A', 43)}" });
        await Tutte();

        // Finita la pulizia non c'è più nemmeno il segno dell'eliminazione; chi rientra riparte come sempre.
        scena.Ambiente.Orologio.Avanza(EliminazioneNucleo.Attesa);
        Assert.True(await Ricordata(scena));
        await Servizio(scena).CompletaTutte(Annulla);
        Assert.False(await Ricordata(scena));
        await bruno.Accedi();
        Assert.Null((await bruno.Io())["membroId"]);
        bruno.Usa(await bruno.Ok(HttpMethod.Post, "/v1/auth/rinnova", Refresh(bruno)));
        foreach (var (persona, sessione) in vecchie)
        {
            await persona.Rifiutata(HttpStatusCode.Unauthorized, "famiglia_eliminata", HttpMethod.Post, "/v1/auth/rinnova", new { refreshToken = (string)sessione["refreshToken"]! });
        }

        // Senza aspettare che il database la tolga.
        scena.Ambiente.Orologio.Avanza(Sessione.Durata - EliminazioneNucleo.Attesa);
        await bruno.Rifiutata(HttpStatusCode.Unauthorized, "sessione_non_valida", HttpMethod.Post, "/v1/auth/rinnova", new { refreshToken = token });

        async Task Tutte()
        {
            foreach (var (persona, sessione) in vecchie)
            {
                persona.Usa(sessione);
                await Chiusa(persona);
            }
        }
    }

    [Fact]
    public async Task Chi_non_aveva_piu_una_sessione_valida_non_sa_dell_eliminazione()
    {
        await using var scena = await Prepara();

        // Scaduta, ma il database non l'ha ancora tolta.
        var scaduta = scena.Anna.Sessione;
        scena.Ambiente.Orologio.Avanza(Sessione.Durata);
        await scena.Anna.Accedi();

        var (rimosso, rimossoId) = await scena.Ambiente.Aggiungi(scena.Anna);
        var prima = rimosso.Sessione;
        await scena.Anna.Ok(HttpMethod.Delete, $"/v1/famiglia/membri/{rimossoId}");
        await rimosso.Accedi();

        var uscita = scena.Anna.Sessione;
        await scena.Anna.Ok(HttpMethod.Post, "/v1/auth/esci", Refresh(scena.Anna));
        await scena.Anna.Accedi();
        await scena.Anna.Ok(HttpMethod.Post, Elimina, Conferma);
        await Verifica();
        await Consuma(scena.Ambiente);
        await Verifica();
        await Chiusa(scena.Anna);

        async Task Verifica()
        {
            foreach (var sessione in new[] { scaduta, prima, uscita })
            {
                await scena.Anna.Rifiutata(HttpStatusCode.Unauthorized, "sessione_non_valida", HttpMethod.Post, "/v1/auth/rinnova", new { refreshToken = (string)sessione["refreshToken"]! });
            }

            // Era rientrato, senza nucleo: la sua sessione non c'entra.
            Assert.Null((await rimosso.Io())["membroId"]);
        }
    }

    [Theory] // Come per ogni rinnovo: la risposta può essersi persa
    [InlineData(20, "famiglia_eliminata")] // Con margine: l'orologio delle prove va avanti anche da solo.
    [InlineData(61, "sessione_non_valida")]
    public async Task Il_token_di_prima_vale_se_il_rinnovo_era_ancora_ripetibile(int secondi, string codice)
    {
        await using var scena = await Prepara();
        var vecchio = Refresh(scena.Anna);
        scena.Anna.Usa(await scena.Anna.Ok(HttpMethod.Post, "/v1/auth/rinnova", vecchio));
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromSeconds(secondi));
        await scena.Anna.Ok(HttpMethod.Post, Elimina, Conferma);
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromDays(1));
        await scena.Anna.Rifiutata(HttpStatusCode.Unauthorized, codice, HttpMethod.Post, "/v1/auth/rinnova", vecchio);
        await scena.Anna.Rifiutata(HttpStatusCode.Unauthorized, "famiglia_eliminata", HttpMethod.Post, "/v1/auth/rinnova", Refresh(scena.Anna));
    }

    [Fact]
    public async Task Rimosso_da_un_altro_nucleo_il_telefono_del_primo_sa_ancora_perche()
    {
        await using var scena = await Prepara();
        var (bruno, _) = await scena.Ambiente.Aggiungi(scena.Anna);
        var primo = bruno.Sessione;
        await scena.Anna.Ok(HttpMethod.Post, Elimina, Conferma);
        await Consuma(scena.Ambiente);

        await Rientra(scena, bruno);
        var altra = await Scena.NuovoNucleo(scena.Ambiente);
        var invito = Id(await altra.Anna.Crea("/v1/famiglia/inviti", new { email = bruno.Email, nome = "Bruno", colore = "cielo" }));
        await bruno.Ok(HttpMethod.Post, $"/v1/inviti/{invito}/accetta");
        await altra.Anna.Ok(HttpMethod.Delete, $"/v1/famiglia/membri/{(string)(await bruno.Io())["membroId"]!}");
        await bruno.Rifiutata(HttpStatusCode.Unauthorized, "sessione_non_valida", HttpMethod.Get, "/v1/io");
        bruno.Usa(primo);
        await Chiusa(bruno);
    }

    /// <summary>Un accesso nello stesso millesimo di secondo dell'eliminazione conterebbe come già aperto.</summary>
    private static Task Rientra(Scena scena, Persona persona)
    {
        scena.Ambiente.Orologio.Avanza(TimeSpan.FromMilliseconds(1));
        return persona.Accedi();
    }

    /// <summary>Solo di questo nucleo: sugli emulatori il job trova anche quelli eliminati dalle altre prove.</summary>
    private static async Task<bool> Ricordata(Scena scena) =>
        await scena.Ambiente.Deposito.Leggi<EliminazioneNucleo>(scena.FamigliaId, scena.FamigliaId, Annulla) is not null;

    private static object Refresh(Persona persona) => new { refreshToken = (string)persona.Sessione["refreshToken"]! };

    /// <summary>Ogni tipo di chiamata: lettura, scrittura, risposta a flusso, rinnovo.</summary>
    private static async Task Chiusa(Persona persona)
    {
        await persona.Rifiutata(HttpStatusCode.Unauthorized, "famiglia_eliminata", HttpMethod.Get, "/v1/io");
        await persona.Rifiutata(HttpStatusCode.Unauthorized, "famiglia_eliminata", HttpMethod.Get, "/v1/famiglia");
        await persona.Rifiutata(HttpStatusCode.Unauthorized, "famiglia_eliminata", HttpMethod.Post, Elimina, Conferma);
        await persona.Rifiutata(HttpStatusCode.Unauthorized, "famiglia_eliminata", HttpMethod.Post, $"/v1/conversazioni/{Nuovo()}/messaggi", new { testo = "ciao" }, Persona.NuovaChiave());
        await persona.Rifiutata(HttpStatusCode.Unauthorized, "famiglia_eliminata", HttpMethod.Post, "/v1/auth/rinnova", Refresh(persona));
    }

    [Fact]
    public async Task Interrotta_a_ogni_passo_riprende_da_cio_che_resta()
    {
        await using var scena = await Prepara();
        await Riempi(scena);
        var membri = await Membri(scena);

        // Passa solo la prima scrittura: il nucleo non c'è più, sessioni e telefoni non sono ancora stati tolti.
        scena.Ambiente.Deposito.ScrittureRimaste = 1;
        await scena.Anna.Ok(HttpMethod.Post, Elimina, Conferma);
        scena.Ambiente.Deposito.ScrittureRimaste = int.MaxValue;
        await Chiusa(scena.Anna);
        Assert.NotEmpty(await Resti(scena, membri));

        // Muore ogni volta alla seconda scrittura.
        var volte = 0;
        for (var finito = false; !finito; volte++)
        {
            Assert.InRange(volte, 0, 500);
            scena.Ambiente.Deposito.ScrittureRimaste = 1;
            try
            {
                await Servizio(scena).Completa(scena.FamigliaId, Annulla);
                finito = true;
            }
            catch (IOException)
            {
                // Riparte da capo.
            }
        }

        scena.Ambiente.Deposito.ScrittureRimaste = int.MaxValue;
        Assert.InRange(volte, 20, 500);
        Assert.Empty(await Resti(scena, membri));
        await scena.Anna.Rifiutata(HttpStatusCode.Unauthorized, "famiglia_eliminata", HttpMethod.Get, "/v1/io");
    }

    [Fact]
    public async Task Se_il_messaggio_si_perde_ci_pensa_il_job()
    {
        await using var scena = await Prepara();
        var membri = await Membri(scena);
        await Nota(scena.Anna, "resta");
        scena.Ambiente.Coda.Guasta = true;
        await scena.Anna.Ok(HttpMethod.Post, Elimina, Conferma);
        scena.Ambiente.Coda.Guasta = false;
        await scena.Anna.Rifiutata(HttpStatusCode.Unauthorized, "famiglia_eliminata", HttpMethod.Get, "/v1/io");
        Assert.NotEmpty(await Resti(scena, membri));
        Assert.Empty((await Servizio(scena).CompletaTutte(Annulla)).Falliti);
        Assert.Empty(await Resti(scena, membri));
    }

    [Fact]
    public async Task Cio_che_era_in_coda_non_si_elabora_e_non_costa()
    {
        await using var scena = await Prepara();
        await File(scena.Ambiente, scena.Anna, [.. Documenti.Pdf(Documenti.Bolletta), .. Guid.NewGuid().ToByteArray()], "b.pdf", FormatoFile.Pdf);
        await scena.Anna.Crea("/v1/esportazioni", new { });
        await scena.Anna.Ok(HttpMethod.Post, Elimina, Conferma);
        await Consuma(scena.Ambiente);
        Assert.Equal((0, 0), (scena.Ambiente.Modello.Chiamate, scena.Ambiente.Vettori.Chiamate));
        Assert.Empty(await Resti(scena, [scena.Chi.Membro!]));
    }

    [Fact] // Il worker finisce ciò che aveva cominciato: quello che scrive non resta
    public async Task Un_elaborazione_e_un_caricamento_gia_cominciati_non_ricreano_nulla()
    {
        await using var scena = await Prepara();
        var membri = await Membri(scena);
        var dati = Guid.NewGuid().ToByteArray();
        var sospeso = await scena.Anna.Crea("/v1/contenuti", new
        {
            origine = "file",
            file = new { nomeOriginale = "x.bin", mime = "application/x-prova", @byte = dati.Length, sha256 = Convert.ToHexStringLower(System.Security.Cryptography.SHA256.HashData(dati)) },
        });
        var id = await File(scena.Ambiente, scena.Anna, [.. Documenti.Pdf(Documenti.Bolletta), .. Guid.NewGuid().ToByteArray()], "b.pdf", FormatoFile.Pdf);
        var eliminato = false;
        scena.Ambiente.Modello.Durante = async () =>
        {
            if (!eliminato)
            {
                eliminato = true;
                await scena.Anna.Ok(HttpMethod.Post, Elimina, Conferma);
                await Servizio(scena).Completa(scena.FamigliaId, Annulla);
            }
        };
        Assert.Equal(TipoEsito.Superato, (await scena.Ambiente.Services.GetRequiredService<Elaboratore>().Elabora(new(scena.FamigliaId, id), Annulla)).Tipo);
        Assert.True(eliminato);
        Assert.True(await scena.Ambiente.Carica(sospeso["caricamento"]!, dati));
        Assert.NotEmpty(await Resti(scena, membri));

        await scena.Job();
        Assert.Empty((await Servizio(scena).CompletaTutte(Annulla)).Falliti);
        Assert.Empty(await Resti(scena, membri));
    }

    [Theory] // Il messaggio che elimina aspetta proprio il posto del worker che l'esportazione occupa
    [InlineData(false)]
    [InlineData(true)]
    public async Task Un_esportazione_nel_worker_si_ferma_anche_se_l_eliminazione_e_ancora_in_coda(bool allaFine)
    {
        await using var scena = await Prepara();
        await Nota(scena.Anna, "resta");
        await Consuma(scena.Ambiente);
        var ciclo = scena.Ambiente.Services.GetRequiredService<CicloCoda>();
        var id = Id(await scena.Anna.Crea("/v1/esportazioni", new { }));
        async Task DuranteLaScrittura()
        {
            await scena.Anna.Ok(HttpMethod.Post, Elimina, Conferma);
            Assert.True(await ciclo.TrattaProssimo(Annulla));

            // Altrimenti questa prova non direbbe nulla.
            Assert.NotNull(await scena.Ambiente.Deposito.Leggi<Esportazione>(scena.FamigliaId, id, Annulla));
        }

        scena.Ambiente.Esportazioni.PrimaDiScrivere = allaFine ? null : DuranteLaScrittura;
        scena.Ambiente.Esportazioni.DopoAverScritto = allaFine ? DuranteLaScrittura : null;
        Assert.True(await ciclo.TrattaProssimo(Annulla));
        Assert.NotEqual(StatoEsportazione.Pronta, (await scena.Ambiente.Deposito.Leggi<Esportazione>(scena.FamigliaId, id, Annulla))!.Valore.Stato);
        Assert.DoesNotContain(await Residui(scena.Ambiente, scena.FamigliaId), r => r.EndsWith(".zip", StringComparison.Ordinal));

        await Servizio(scena).Completa(scena.FamigliaId, Annulla);
        Assert.Empty(await Resti(scena, [scena.Chi.Membro!]));
    }

    [Fact]
    public async Task Un_esportazione_in_corso_si_ferma_e_non_lascia_il_file()
    {
        await using var scena = await Prepara();
        await Nota(scena.Anna, "resta");
        var id = Id(await scena.Anna.Crea("/v1/esportazioni", new { }));
        scena.Ambiente.Esportazioni.PrimaDiScrivere = async () =>
        {
            await scena.Anna.Ok(HttpMethod.Post, Elimina, Conferma);
            await Servizio(scena).Completa(scena.FamigliaId, Annulla);
        };
        Assert.Equal(TipoEsitoEsportazione.Superata, (await scena.Ambiente.Services.GetRequiredService<Esportatore>().Prepara(new(scena.FamigliaId, id), Annulla)).Tipo);
        Assert.Empty(await Resti(scena, [scena.Chi.Membro!]));
    }

    [Fact]
    public async Task Chi_sta_accettando_un_invito_non_entra_in_un_nucleo_eliminato()
    {
        await using var scena = await Prepara();
        var ospite = await scena.Ambiente.Entra("ospite");
        var invito = Id(await scena.Anna.Crea("/v1/famiglia/inviti", new { email = ospite.Email, nome = "Bruno", colore = "cielo" }));
        scena.Ambiente.Deposito.PrimaDiScrivere = (typeof(Membro), async () => await scena.Anna.Ok(HttpMethod.Post, Elimina, Conferma));
        await ospite.Rifiutata(HttpStatusCode.Gone, "invito_non_valido", HttpMethod.Post, $"/v1/inviti/{invito}/accetta");
        Assert.Null((await ospite.Io())["membroId"]);
        Assert.Empty((await ospite.Io())["inviti"]?.AsArray() ?? []);
        await Consuma(scena.Ambiente);
        Assert.Empty(await Resti(scena, [scena.Chi.Membro!]));

        // Può accettarne un altro.
        var altra = await Scena.NuovoNucleo(scena.Ambiente);
        var nuovo = Id(await altra.Anna.Crea("/v1/famiglia/inviti", new { email = ospite.Email, nome = "Bruno", colore = "cielo" }));
        Assert.Equal(altra.FamigliaId, Id(await ospite.Ok(HttpMethod.Post, $"/v1/inviti/{nuovo}/accetta")));
    }

    [Fact]
    public async Task Chi_entra_mentre_si_elimina_perde_l_accesso_come_gli_altri()
    {
        await using var scena = await Prepara();
        var ospite = await scena.Ambiente.Entra("ospite");
        var invito = Id(await scena.Anna.Crea("/v1/famiglia/inviti", new { email = ospite.Email, nome = "Bruno", colore = "cielo" }));
        scena.Ambiente.Deposito.PrimaDiScrivere = (typeof(EliminazioneNucleo), async () => await ospite.Ok(HttpMethod.Post, $"/v1/inviti/{invito}/accetta"));
        await scena.Anna.Ok(HttpMethod.Post, Elimina, Conferma);
        await ospite.Rifiutata(HttpStatusCode.Unauthorized, "famiglia_eliminata", HttpMethod.Get, "/v1/io");
    }

    [Fact]
    public async Task Due_eliminazioni_insieme_e_un_ruolo_tolto_nel_frattempo()
    {
        await using var scena = await Prepara();
        var (bruno, brunoId) = await scena.Ambiente.Aggiungi(scena.Anna);
        async Task Ruolo(string membroId, string ruolo)
        {
            var membro = (await bruno.Famiglia())["membri"]!.AsArray().Single(m => Id(m) == membroId)!;
            await (ruolo == "amministratore" ? scena.Anna : bruno).Ok(HttpMethod.Patch, $"/v1/famiglia/membri/{membroId}", new { ruolo }, etag: (string)membro["etag"]!);
        }

        await Ruolo(brunoId, "amministratore");
        scena.Ambiente.Deposito.PrimaDiScrivere = (typeof(EliminazioneNucleo), () => Ruolo(scena.Chi.Membro!.Id, "membro"));
        await scena.Anna.Rifiutata(HttpStatusCode.Forbidden, "solo_amministratore", HttpMethod.Post, Elimina, Conferma);

        // È già stato tolto alla prima: adesso decide Bruno.
        var stati = (await Task.WhenAll(Enumerable.Range(0, 4).Select(_ => bruno.Invia(HttpMethod.Post, Elimina, Conferma)))).Select(r => r.StatusCode).ToList();
        Assert.Single(stati, HttpStatusCode.Accepted);
        Assert.All(stati, s => Assert.Contains(s, new[] { HttpStatusCode.Accepted, HttpStatusCode.NotFound, HttpStatusCode.Forbidden, HttpStatusCode.Unauthorized }));
    }

    [Fact] // SPEC 7.2: la chiave di idempotenza
    public async Task Ripetere_la_creazione_non_fa_rinascere_il_nucleo()
    {
        await using var scena = await Prepara();
        var anna = await scena.Ambiente.Entra();
        var chiave = Persona.NuovaChiave();
        var corpo = new { nome = "Prova", nomeMembro = "Anna", colore = "bosco" };
        var prima = Id(await anna.Ok(HttpMethod.Post, "/v1/famiglia", corpo, chiave));

        // Muore dopo aver eliminato il nucleo: la sessione e la chiave ci sono ancora.
        scena.Ambiente.Deposito.ScrittureRimaste = 1;
        await anna.Ok(HttpMethod.Post, Elimina, Conferma);
        scena.Ambiente.Deposito.ScrittureRimaste = int.MaxValue;
        await Rientra(scena, anna);
        await anna.Rifiutata(HttpStatusCode.NotFound, "non_trovato", HttpMethod.Post, "/v1/famiglia", corpo, chiave);
        await Consuma(scena.Ambiente);
        await anna.Accedi();
        Assert.NotEqual(prima, Id(await anna.Ok(HttpMethod.Post, "/v1/famiglia", corpo, chiave)));
    }
}
