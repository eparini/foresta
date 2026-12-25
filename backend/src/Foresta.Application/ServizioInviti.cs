using Foresta.Domain;

namespace Foresta.Application;

public sealed record InvitoRicevuto(Invito Invito, string FamigliaNome, string InvitatoDa, IReadOnlyList<Membro> Membri);

public sealed class ServizioInviti(IDeposito deposito, ServizioFamiglia famiglie, TimeProvider orologio)
{
    /// <summary>Oltre la validità, per poter rispondere "scaduto" invece di "non trovato".</summary>
    private static readonly TimeSpan Conservazione = TimeSpan.FromDays(30);

    /// <summary>F-NUC-05, F-NUC-07, F-IMP-03.</summary>
    public async Task<Invito> Crea(
        Chiamante chi, ChiaveRichiesta richiesta, string email, string? membroId, string? nome, Colore? colore, CancellationToken annulla)
    {
        var famigliaId = chi.RichiediAmministratore();
        var convalida = new Convalida();
        email = convalida.Email("email", email);
        if (membroId is null)
        {
            nome = convalida.Nome("nome", nome ?? "");
            convalida.Richiedi("colore", colore is not null, "Obbligatorio senza membroId");
        }
        else
        {
            convalida.Richiedi("membroId", nome is null && colore is null, "In alternativa a nome e colore");
        }

        convalida.Concludi();

        var adesso = orologio.GetUtcNow();
        var id = await deposito.Riserva(chi.Utente.Id, richiesta, "creaInvito", adesso, annulla);
        Invito? creato = null;
        return await Ripetizioni.SuConflitto(async () =>
        {
            if (creato is null && await deposito.Leggi<Invito>(email, id, annulla) is { } esistente)
            {
                return esistente.Valore;
            }

            var famiglia = await deposito.Leggi<Famiglia>(famigliaId, famigliaId, annulla) ?? throw new RegolaViolata("non_trovato");
            var membri = (await deposito.Elenca<Membro>(famigliaId, annulla)).Select(m => m.Valore).ToList();
            if (membroId is not null)
            {
                var membro = membri.SingleOrDefault(m => m.Id == membroId && m.RimossoIl is null) ?? throw new RegolaViolata("non_trovato");
                if (membro.UtenteId is not null)
                {
                    throw RegolaViolata.StatoNonCompatibile();
                }

                (nome, colore) = (membro.Nome, membro.Colore);
            }

            var utenti = await Task.WhenAll(membri.Where(m => m.UtenteId is not null)
                .Select(m => deposito.Leggi<Utente>(m.UtenteId!, m.UtenteId!, annulla)));
            var inAttesa = (await deposito.InvitiInAttesa(famigliaId, annulla)).Select(i => i.Valore).Where(i => i.Id != id && i.Aperto(membri, adesso));
            if (utenti.Any(u => u?.Valore.Email == email)
                || inAttesa.Any(i => i.Email == email || (membroId is not null && i.MembroId == membroId)))
            {
                if (creato is not null)
                {
                    await deposito.Elimina<Invito>(email, id, annulla);
                }

                throw new RegolaViolata("gia_presente");
            }

            var invito = new Invito
            {
                Id = id,
                Email = email,
                FamigliaId = famigliaId,
                Nome = nome!,
                Colore = colore!.Value,
                MembroId = membroId,
                InvitatoDa = chi.Membro!.Id,
                ScadeIl = adesso + Invito.Durata,
                Ttl = (int)Conservazione.TotalSeconds,
            };
            if (creato is null)
            {
                await deposito.Scrivi(email, [new Scrittura.Crea(invito)], annulla);
                creato = invito;
            }

            // Riscrivere la famiglia mette in fila gli inviti contemporanei: chi arriva secondo
            // rifà il controllo, trova l'altro invito e ritira il proprio.
            await deposito.Scrivi(famigliaId, [new Scrittura.Sostituisci(famiglia.Valore, famiglia.Etag)], annulla);
            return creato;
        });
    }

    /// <summary>F-IMP-06.</summary>
    public async Task Revoca(Chiamante chi, string invitoId, CancellationToken annulla)
    {
        var famigliaId = chi.RichiediAmministratore();
        await Ripetizioni.SuConflitto(async () =>
        {
            var invito = (await deposito.InvitiInAttesa(famigliaId, annulla)).SingleOrDefault(i => i.Valore.Id == invitoId)
                ?? throw new RegolaViolata("non_trovato");
            await RichiediNonUsato(invito, "non_trovato", annulla);
            return await Cambia(invito, StatoInvito.Revocato, annulla);
        });
    }

    /// <summary>F-NUC-02: gli inviti di chi non ha ancora un nucleo.</summary>
    public async Task<IReadOnlyList<InvitoRicevuto>> Ricevuti(Chiamante chi, CancellationToken annulla)
    {
        if (chi.Membro is not null)
        {
            return [];
        }

        var adesso = orologio.GetUtcNow();
        var ricevuti = new List<InvitoRicevuto>();
        foreach (var invito in (await deposito.Elenca<Invito>(chi.Utente.Email, annulla)).Select(i => i.Valore).OrderBy(i => i.ScadeIl))
        {
            var famiglia = (await deposito.Leggi<Famiglia>(invito.FamigliaId, invito.FamigliaId, annulla))?.Valore;
            var membri = (await deposito.Elenca<Membro>(invito.FamigliaId, annulla)).Select(m => m.Valore).ToList();
            if (famiglia is not null && invito.Aperto(membri, adesso))
            {
                ricevuti.Add(new InvitoRicevuto(
                    invito,
                    famiglia.Nome,
                    membri.SingleOrDefault(m => m.Id == invito.InvitatoDa)?.Nome ?? "",
                    [.. membri.Where(m => m.RimossoIl is null).OrderBy(m => m.Id, StringComparer.Ordinal)]));
            }
        }

        return ricevuti;
    }

    /// <summary>
    /// F-NUC-02. Tre documenti in tre partizioni. L'utente indica dove vuole entrare; il membro dà
    /// l'accesso; invito e utente, riscritti alla fine, lo confermano. Se intanto l'invito è stato
    /// revocato o l'utente è entrato altrove, il membro si annulla. Fino all'ingresso l'invito resta
    /// in attesa: un'interruzione non toglie a nessuno la possibilità di ripetere, rifiutare o revocare.
    /// </summary>
    public Task<Nucleo> Accetta(Chiamante chi, string invitoId, CancellationToken annulla) =>
        Ripetizioni.SuConflitto(async () =>
        {
            var utente = (await deposito.Leggi<Utente>(chi.Utente.Id, chi.Utente.Id, annulla))!;
            var invito = (await InvitoRivoltoA(utente.Valore, invitoId, annulla)).Valore;
            var collegato = utente.Valore with { FamigliaId = invito.FamigliaId, MembroId = invito.MembroDestinazione };

            var attuale = await deposito.MembroAttivo(utente.Valore, annulla);
            if (attuale is null)
            {
                var famiglia = await deposito.Leggi<Famiglia>(invito.FamigliaId, invito.FamigliaId, annulla) ?? throw new RegolaViolata("invito_non_valido");
                var destinazione = await deposito.Leggi<Membro>(invito.FamigliaId, invito.MembroDestinazione, annulla);
                if (destinazione?.Valore.UtenteId == collegato.Id)
                {
                    // La stessa accettazione, inviata due volte, è appena passata: si riparte dalle letture.
                    throw new ConflittoScrittura();
                }

                if (!invito.Valido(orologio.GetUtcNow()) || !invito.PuoEntrare(destinazione?.Valore))
                {
                    throw new RegolaViolata("invito_non_valido");
                }

                if (collegato != utente.Valore)
                {
                    await deposito.Scrivi(collegato.Id, [new Scrittura.Sostituisci(collegato, utente.Etag)], annulla);
                }

                var membro = (destinazione?.Valore ?? new Membro
                {
                    Id = invito.MembroDestinazione,
                    FamigliaId = invito.FamigliaId,
                    Nome = invito.Nome,
                    Colore = invito.Colore,
                }).CollegaAccount(collegato.Id);

                // Riscrivere la famiglia fa entrare in conflitto chi la sta eliminando: nessuno resta in un nucleo che non c'è più.
                await deposito.Scrivi(
                    invito.FamigliaId,
                    [
                        destinazione is null ? new Scrittura.Crea(membro) : new Scrittura.Sostituisci(membro, destinazione.Etag),
                        new Scrittura.Sostituisci(famiglia.Valore, famiglia.Etag),
                    ],
                    annulla);
            }
            else if ((attuale.FamigliaId, attuale.Id) != (collegato.FamigliaId, collegato.MembroId))
            {
                throw new RegolaViolata("gia_in_una_famiglia");
            }

            // Da qui il membro esiste: si conclude o si annulla, anche se il client si scollega.
            if (await SegnaAccettato(invito) is false)
            {
                await Annulla(invito, collegato.Id);
                throw new RegolaViolata("invito_non_valido");
            }

            if (attuale is null && await ConfermaUtente(collegato) is false)
            {
                await Annulla(invito, collegato.Id);
                throw new RegolaViolata("gia_in_una_famiglia");
            }

            return await famiglie.Leggi(invito.FamigliaId, annulla);
        });

    /// <summary>Falso se nel frattempo l'invito è stato revocato, ritirato o rifiutato.</summary>
    private Task<bool> SegnaAccettato(Invito invito) => Ripetizioni.SuConflitto(async () =>
        await deposito.Leggi<Invito>(invito.Email, invito.Id, CancellationToken.None) is { } letto
        && letto.Valore.Stato switch
        {
            StatoInvito.Accettato => true,
            StatoInvito.InAttesa => await Cambia(letto, StatoInvito.Accettato, CancellationToken.None),
            _ => false,
        });

    /// <summary>
    /// Riscrive l'utente senza cambiarlo. Chi stava entrando altrove con una lettura precedente va
    /// in conflitto e trova questo membro. Falso se era arrivato prima lui.
    /// </summary>
    private Task<bool> ConfermaUtente(Utente collegato) => Ripetizioni.SuConflitto(async () =>
    {
        var letto = (await deposito.Leggi<Utente>(collegato.Id, collegato.Id, CancellationToken.None))!;
        if ((letto.Valore.FamigliaId, letto.Valore.MembroId) != (collegato.FamigliaId, collegato.MembroId))
        {
            return false;
        }

        await deposito.Scrivi(collegato.Id, [new Scrittura.Sostituisci(letto.Valore, letto.Etag)], CancellationToken.None);
        return true;
    });

    /// <summary>Riporta il nucleo a prima dell'ingresso.</summary>
    private Task<bool> Annulla(Invito invito, string utenteId) => Ripetizioni.SuConflitto(async () =>
    {
        var membro = await deposito.Leggi<Membro>(invito.FamigliaId, invito.MembroDestinazione, CancellationToken.None);
        if (membro?.Valore.UtenteId != utenteId)
        {
            return false;
        }

        if (invito.MembroId is null)
        {
            await deposito.Elimina<Membro>(invito.FamigliaId, membro.Valore.Id, CancellationToken.None);
        }
        else
        {
            var scollegato = membro.Valore with { UtenteId = null, Ruolo = null };
            await deposito.Scrivi(invito.FamigliaId, [new Scrittura.Sostituisci(scollegato, membro.Etag)], CancellationToken.None);
        }

        return true;
    });

    public Task Rifiuta(Chiamante chi, string invitoId, CancellationToken annulla) =>
        Ripetizioni.SuConflitto(async () =>
        {
            var invito = await InvitoRivoltoA(chi.Utente, invitoId, annulla);
            if (invito.Valore.Stato == StatoInvito.Rifiutato)
            {
                return true;
            }

            if (!invito.Valore.Valido(orologio.GetUtcNow()))
            {
                throw new RegolaViolata("invito_non_valido");
            }

            await RichiediNonUsato(invito, "invito_non_valido", annulla);
            return await Cambia(invito, StatoInvito.Rifiutato, annulla);
        });

    /// <summary>
    /// Se l'accettazione si è interrotta quando la persona era già entrata, l'invito risulta ancora
    /// in attesa: si segna accettato, invece di far credere che revocarlo o rifiutarlo la escluda.
    /// </summary>
    private async Task RichiediNonUsato(Documento<Invito> invito, string codice, CancellationToken annulla)
    {
        var membro = await deposito.Leggi<Membro>(invito.Valore.FamigliaId, invito.Valore.MembroDestinazione, annulla);
        if (membro?.Valore.UtenteId is not null)
        {
            await Cambia(invito, StatoInvito.Accettato, annulla);
            throw new RegolaViolata(codice);
        }
    }

    private async Task<Documento<Invito>> InvitoRivoltoA(Utente utente, string invitoId, CancellationToken annulla) =>
        await deposito.Leggi<Invito>(utente.Email, invitoId, annulla) ?? throw new RegolaViolata("non_trovato");

    private async Task<bool> Cambia(Documento<Invito> invito, StatoInvito stato, CancellationToken annulla)
    {
        await deposito.Scrivi(invito.Valore.Email, [new Scrittura.Sostituisci(invito.Valore with { Stato = stato }, invito.Etag)], annulla);
        return true;
    }
}
