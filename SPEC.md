# Foresta: specifica funzionale e tecnica

Versione 1.4, 23 dicembre 2026. Destinatario: Claude Code (orchestratore e agenti).

Foresta è un'app Android per gestire la vita di una famiglia: raccoglie documenti, foto, audio e note, li cataloga da sola, ne ricava scadenze e pagamenti e risponde alle domande in chat.

**Come leggere questo documento**

- I requisiti hanno un codice (`F-…`). Usalo in commit, test e revisioni.
- **[A]** segna un'assunzione non ancora confermata dal committente. Implementala così, ma tienila facile da cambiare.
- **[V]** segna un punto da verificare sulla documentazione ufficiale prima di scrivere codice.
- Se due punti si contraddicono, fermati e chiedi. Non scegliere in silenzio.

---

## 1. Principi

1. **Aggiungere deve costare un gesto.** Condividi o incolla, fine. L'AI cataloga e disturba solo se è incerta.
2. **L'AI propone, le persone confermano.** Eventi e pagamenti entrano nel calendario solo dopo un sì.
3. **I conti li fa il database, non il modello.** Somme, conteggi e confronti sono query.
4. **Ogni risposta cita la fonte.** Se il dato non c'è, la chat lo dice.
5. **App leggera.** Regole, permessi e AI stanno nel backend.
6. **Costi bassi.** Solo servizi a consumo, obiettivo 5-10 € al mese per una famiglia che aggiunge 5-20 contenuti a settimana.

## 2. Ambito

### Incluso nella versione 1

Nucleo e membri, acquisizione di contenuti, catalogazione automatica, briefing, chat, calendario, pagamenti, liste, sezioni per persona e area, notifiche, cestino, esportazione.

### Escluso

- Sincronizzazione con Google Calendar, Google Drive o OneDrive.
- Avvio di pagamenti.
- Importazione di intere chat WhatsApp e importazione massiva di archivi: si parte da zero.
- Permessi per singolo membro: tutto è visibile al nucleo.
- App iOS e web.
- Appartenenza a più nuclei con lo stesso account [A].

## 3. Glossario

| Termine | Significato |
|---|---|
| Nucleo | La famiglia. È il confine di isolamento dei dati |
| Membro con account | Accede con Google, usa l'app, riceve notifiche |
| Membro senza account | Solo un'etichetta per raggruppare, per esempio un figlio. Non usa l'app e non riceve nulla |
| Area | Categoria tematica: casa, auto, salute… |
| Contenuto | Qualsiasi elemento acquisito: documento, immagine, audio, nota |
| Frammento | Porzione di testo di un contenuto, con il suo vettore |
| Proposta | Evento o pagamento trovato dall'AI e non ancora confermato |

---

## 4. Requisiti funzionali

### 4.1 Accesso e nucleo

- **F-NUC-01** Accesso solo con account Google.
- **F-NUC-02** Al primo accesso: se esiste un invito valido per quell'email verificata, l'utente può accettarlo; altrimenti può creare un nucleo.
- **F-NUC-03** La creazione di nuclei è limitata alle email presenti in configurazione (`Foresta:EmailCreatori`), per evitare costi causati da estranei [A].
- **F-NUC-04** Chi crea il nucleo è amministratore. Solo gli amministratori aggiungono, invitano, modificano e rimuovono i membri e gestiscono le aree [A]. Ogni membro con account può modificare il proprio profilo e fare tutto il resto.
- **F-NUC-05** L'invito è legato a un'email, vale 7 giorni ed è revocabile. L'app prepara un testo da condividere; il backend non invia email [A].
- **F-NUC-11** Prima di accettare, chi è invitato legge che tutto il nucleo vedrà ciò che aggiunge e che solo le conversazioni con la chat restano private.
- **F-NUC-06** Si possono aggiungere membri senza account con nome, foto facoltativa, colore e soprannomi. I soprannomi aiutano l'AI a riconoscere la persona.
- **F-NUC-07** Un membro senza account può essere collegato in seguito a un'email, con un invito. Identificativo e tag restano gli stessi.
- **F-NUC-08** Rimuovere un membro con account revoca subito le sue sessioni: l'API controlla l'appartenenza a ogni richiesta. I contenuti che ha aggiunto restano al nucleo, con il suo nome come autore.
- **F-NUC-09** Non si può rimuovere l'ultimo amministratore, né togliergli il ruolo.
- **F-NUC-12** Un amministratore può nominare amministratore un altro membro con account, o togliergli il ruolo.
- **F-NUC-10** Aree iniziali: Casa, Auto, Salute, Scuola, Redditi, Bollette, Altro. Alla creazione del nucleo si può scegliere quali tenere; "Altro" c'è sempre. Si possono aggiungere, rinominare, riordinare e archiviare. "Altro" non si elimina. Al massimo 50 aree, archiviate comprese [A].

**Accettazione:** un account Google non invitato non vede alcun dato del nucleo, nemmeno conoscendone gli identificativi.

### 4.2 Acquisizione

- **F-ACQ-01** Foresta compare nel menu "Condividi" di Android per file singoli e multipli, e per testo.
- **F-ACQ-02** Formati: PDF, DOCX, XLSX, JPEG, PNG, WebP, HEIC, TXT, OPUS/OGG, M4A, MP3, AAC, WAV, AMR. Altri formati vengono archiviati senza ricerca nel testo e l'app lo dice chiaramente.
- **F-ACQ-03** Limiti: 50 MB per documento o immagine, 100 MB o 60 minuti per audio, 30 file per condivisione [A]: oltre, si prendono i primi 30 e l'app lo dice. Il testo che accompagna un file non si archivia, e il pannello lo dice [A].
- **F-ACQ-04** "Incolla in Foresta": pulsante che legge gli appunti e crea una nota generica. Persona e area sono facoltative.
- **F-ACQ-05** Nota scritta a mano, con la stessa struttura della nota incollata.
- **F-ACQ-06** Nota vocale registrata nell'app, con pausa e annullamento. Mentre si registra un segno è sempre visibile. A schermo spento la registrazione continua. Se la persona passa a un'altra app continua solo se può vedere la notifica, altrimenti va in pausa [A]. Se toglie Foresta dalle app recenti il microfono si ferma. La nota non salvata resta sul telefono, legata a quella persona in quella famiglia, per 30 giorni; uscendo dall'account l'app dice che c'è.
- **F-ACQ-07** Scanner di documenti con la fotocamera: più pagine in un unico PDF. Una scansione che non entra in coda resta sul telefono, legata a chi l'ha fatta in quella famiglia, con Riprova e Togli. Si elimina dopo 30 giorni se quella persona non rientra [A]. Se non c'è spazio nemmeno per metterla da parte, l'app avvisa che chiudendola si perde.
- **F-ACQ-08** L'invio continua in background e riprende quando torna la rete. Nessun file va perso se l'app viene chiusa o resta offline a lungo: l'URL di caricamento si rinnova e, se il record non esiste più, l'app lo ricrea dalla copia locale.
- **F-ACQ-09** I file dello stesso invio condividono un `lottoId`.
- **F-ACQ-10** Un file già presente (stesso SHA-256) viene segnalato, con le scelte "Apri quello esistente" e "Aggiungi comunque". Dal pannello di condivisione l'apertura richiede lo sblocco; se il telefono non ha un blocco schermo si apre direttamente [A]. Un file nel cestino non conta.
- **F-ACQ-11** La condivisione apre un pannello sopra l'app di origine, senza lasciarla: anteprima dei file, poi avanzamento, poi conferma. Dopo la conferma si chiude da solo in 3 secondi, salvo che TalkBack sia attivo.
- **F-ACQ-12** Il pannello mostra l'avanzamento di ogni file e si può chiudere in qualsiasi momento: il caricamento continua in background.
- **F-ACQ-13** Se il pannello è chiuso, una notifica silenziosa mostra l'avanzamento e sparisce alla fine. Senza rete dice "In attesa della rete"; se un file fallisce dopo i tentativi automatici (5 [A]; non contano i giri in cui Foresta non risponde affatto, né le ripartenze chieste riaprendo l'app: in quei casi si riprova con attesa crescente fino a 30 minuti [A], senza un numero massimo di tentativi; il file che ha fermato un giro va in fondo alla coda) offre "Riprova".
- **F-ACQ-14** Finito il caricamento, il contenuto compare in "Appena aggiunti" con lo stato di lettura. Caricato e letto sono due momenti distinti: il pannello non aspetta il secondo.
- **F-ACQ-15** Un file condiviso va copiato subito nello spazio privato dell'app, perché il permesso di lettura dato dall'app di origine può scadere. La copia si elimina a caricamento riuscito, oppure dopo 30 giorni se chi ha aggiunto il file non rientra [A]. I file in attesa appartengono a quella persona in quella famiglia: chi entra dopo non li vede e non li invia. Se i file in attesa non si possono più leggere, un avviso senza nomi lo dice in Aggiungi e con una notifica, finché non viene chiuso. Se il telefono non riesce ad aprirli ma ci sono ancora, Aggiungi lo dice e permette di eliminarli, con conferma.

**Accettazione:** dal menu Condividi alla conferma "Aggiunto" servono al massimo due tocchi. L'utente non aspetta mai la fine dell'elaborazione.

### 4.3 Catalogazione

- **F-CAT-01** Per ogni contenuto l'AI determina titolo, tipo, persone, aree, data del documento, riassunto breve e, se presenti, fornitore, importo e scadenze.
- **F-CAT-02** Un contenuto può avere più persone e più aree, oppure nessuna. Nessuna persona significa tutta la famiglia.
- **F-CAT-03** Se il risultato è certo, il contenuto diventa `pronto` senza chiedere nulla. Se è incerto diventa `da_verificare`, con una domanda precisa: "È per Giulia o per Marco?".
- **F-CAT-04** Le regole di incertezza sono nella sezione 8.3.
- **F-CAT-05** Ogni campo è correggibile in qualsiasi momento. Una correzione umana non viene mai sovrascritta da una rielaborazione. Correggere un campo non conferma gli altri: un campo in dubbio resta in dubbio finché una persona non lo tocca o non risponde alla domanda.
- **F-CAT-06** Se l'elaborazione fallisce, il file resta consultabile e si può premere "Riprova".

### 4.4 Home: briefing e chat

- **F-HOM-01** La home mostra il briefing personale di oggi e il campo della chat, sempre visibile.
- **F-HOM-02** Contenuto del briefing, in quest'ordine: una decisione alla volta, tra proposte da confermare e contenuti da verificare; eventi e scadenze di oggi e domani; pagamenti in ritardo o in scadenza entro 7 giorni; novità aggiunte dagli altri.
- **F-HOM-03** "Personale" significa che le voci taggate con il membro che legge vengono prima. Tutte le altre restano visibili.
- **F-HOM-04** Il briefing è salvato sul telefono: la home si apre subito anche senza rete e si aggiorna quando il backend risponde.
- **F-HOM-05** Le proposte si confermano, modificano o scartano direttamente dal briefing. Restano lì finché qualcuno decide; la decisione di uno vale per tutti.
- **F-HOM-06** Senza nulla da segnalare il briefing lo dice in una riga, senza riempitivi.

### 4.5 Chat

- **F-CHA-01** Domande in linguaggio naturale su contenuti, eventi, pagamenti e liste. La chat può correlare più documenti.
- **F-CHA-02** Le risposte arrivano in streaming e citano i contenuti usati; un tocco apre la fonte, alla pagina giusta quando è nota.
- **F-CHA-03** La cronologia è personale: nessun altro membro la vede.
- **F-CHA-04** La chat può creare eventi e promemoria, salvare note, preparare e modificare liste, correggere tag e dati.
- **F-CHA-05** Ogni azione appare come scheda con "Annulla". Non può eliminare contenuti.
- **F-CHA-06** Le azioni che nascono mentre il testo di un contenuto è nel contesto richiedono conferma (vedi 8.6).
- **F-CHA-07** Domanda a voce con il riconoscimento vocale di Android.
- **F-CHA-08** Sui temi sanitari la chat riporta ciò che è scritto nei documenti, con la fonte, e non dà consigli medici.

**Domande che devono funzionare**

1. "Quando è la festa della scuola?"
2. "Quanto ho speso l'anno scorso per il bollo auto?"
3. "Cosa devo comprare in farmacia secondo l'ultima ricetta di Giulia?"
4. "Aggiungi latte e pane alla spesa."
5. "Quali spese mediche del 2026 posso portare al commercialista?"
6. "La bolletta della luce è aumentata rispetto a un anno fa?"

### 4.6 Calendario e promemoria

- **F-CAL-01** Calendario condiviso con vista mese e vista agenda, filtrabile per tipo (tutto, eventi, pagamenti), persona e area.
- **F-CAL-02** Eventi creati a mano, dalla chat o confermando una proposta.
- **F-CAL-03** Le date trovate dall'AI, in documenti o note, sono sempre proposte. Un evento già finito il giorno in cui il contenuto è stato aggiunto non si propone [A]: riempirebbe il briefing di decisioni inutili. Resta leggibile nel documento e si può creare a mano.
- **F-CAL-04** Eventi con orario o per l'intera giornata; ripetizione settimanale, mensile o annuale [A].
- **F-CAL-05** Promemoria degli eventi: 1 giorno prima e il giorno stesso.
- **F-CAL-06** Promemoria dei pagamenti: 5 giorni prima, 1 giorno prima e il giorno stesso.
- **F-CAL-07** I promemoria arrivano a tutti e soli i membri con account, anche quando riguardano un membro senza account.
- **F-CAL-08** Orario di invio: 08:00 Europe/Rome [A]. I promemoria già passati quando l'evento viene creato non partono.
- **F-CAL-09** Un pagamento segnato come pagato non genera altri promemoria.
- **F-CAL-10** Ogni evento nato da un contenuto permette di aprirlo.

### 4.7 Pagamenti, bollette e fatture

- **F-PAG-01** Da bollette, fatture, avvisi e ricevute si ricavano fornitore, causale, importo, scadenza, periodo di riferimento e area.
- **F-PAG-02** Il pagamento nasce come proposta. Un'unica conferma crea il pagamento e la sua scadenza in calendario.
- **F-PAG-03** Stati: `proposto`, `da_pagare`, `pagato`, `scartato`. "In ritardo" è calcolato, non salvato.
- **F-PAG-04** Segnando "pagato" si registrano chi e quando, modificabili.
- **F-PAG-05** Una ricevuta si collega al suo pagamento. Se importo e fornitore coincidono, l'app propone l'abbinamento.
- **F-PAG-06** Uno scontrino o una fattura già saldata viene proposta direttamente come `pagato`.
- **F-PAG-07** Riepiloghi per area, fornitore, mese e anno, con confronto con il periodo precedente.
- **F-PAG-08** I totali contano solo i pagamenti `pagato`, per data di pagamento. Se esistono proposte non confermate che cambierebbero il totale, l'app e la chat lo segnalano.
- **F-PAG-10** La schermata Pagamenti ha tre viste: da pagare (con totale e proposte), pagati per mese, spese dell'anno per area. Una proposta si conferma come "da pagare" o "già pagato".
- **F-PAG-09** Foresta non avvia pagamenti.

### 4.8 Liste

- **F-LIS-01** Più liste condivise. Alla creazione del nucleo esistono "Spesa" e "Farmacia" [A].
- **F-LIS-02** Voci con testo, quantità facoltativa e stato. Tutti aggiungono, spuntano e modificano.
- **F-LIS-03** Aggiunta da app, chat e voce.
- **F-LIS-04** Con la lista aperta, le modifiche degli altri compaiono entro 5 secondi.
- **F-LIS-05** Le liste funzionano offline e si riallineano al ritorno della rete.
- **F-LIS-06** Le modifiche alle liste non generano notifiche push [A].
- **F-LIS-07** Si uniscono i campi, non le voci intere: uno spunta e un altro corregge senza perdere nulla. Sullo stesso campo vale l'ultima modifica arrivata; una voce eliminata resta eliminata finché qualcuno non preme "Annulla" [A].
- **F-LIS-08** Al massimo 30 liste e 300 voci per lista [A].

### 4.9 Sezioni e archivio

- **F-SEZ-01** Una sezione per ogni membro, con o senza account, e una per ogni area.
- **F-SEZ-02** Ogni sezione elenca contenuti, prossime scadenze e pagamenti collegati. Lo stesso contenuto può comparire in più sezioni.
- **F-SEZ-03** Ricerca per testo e filtri per tipo, persona, area e periodo.
- **F-SEZ-04** Il dettaglio mostra anteprima, dati estratti, riassunto, elementi collegati, autore e data; permette di aprire, condividere, correggere ed eliminare.
- **F-SEZ-05** Le note hanno un elenco dedicato, oltre a comparire nelle sezioni di cui portano il tag.

### 4.10 Notifiche

- **F-NOT-01** Quando un membro aggiunge un contenuto, gli altri membri con account ricevono una notifica. L'autore no.
- **F-NOT-02** Gli inserimenti dello stesso autore entro 2 minuti diventano una sola notifica: "Ema ha aggiunto 8 contenuti".
- **F-NOT-03** Un tocco apre il contenuto, o l'elenco del gruppo.
- **F-NOT-04** A telefono bloccato con PIN, impronta o simili la notifica non compare, qualunque sia l'impostazione di Android sui contenuti sensibili [A]. Android 15 non permette in modo affidabile un testo generico da bloccato e il titolo da sbloccato. A telefono sbloccato i promemoria mostrano il titolo, mai l'importo.
- **F-NOT-05** Canali Android separati: nuovi contenuti, promemoria. Ognuno li gestisce dalle impostazioni del telefono.

### 4.11 Eliminazione ed esportazione

- **F-ELI-01** Ogni membro con account può modificare o eliminare qualsiasi contenuto, evento o pagamento.
- **F-ELI-02** L'eliminazione sposta nel cestino per 30 giorni. Poi la cancellazione è definitiva e riguarda file, testo, frammenti e proposte collegate.
- **F-ELI-03** I contenuti nel cestino spariscono subito da ricerca e chat. Le risposte già scritte nella cronologia restano leggibili; la fonte risulta non disponibile e non si apre.
- **F-ELI-05** Il cestino si può svuotare subito, con conferma.
- **F-ELI-04** Se il contenuto ha eventi o pagamenti confermati, l'app chiede se eliminare anche quelli.
- **F-ESP-01** L'amministratore può esportare tutto in uno ZIP con cartelle leggibili per area e indici CSV di contenuti, eventi, pagamenti e liste [A]. Restano fuori cestino, proposte non confermate e conversazioni con la chat, che sono private [A]. Il file si scarica per 2 giorni.
- **F-ESP-02** L'amministratore può eliminare l'intero nucleo, con doppia conferma: un avviso, poi il nome della famiglia da scrivere [A]. Tutti perdono subito l'accesso; non si annulla. Quando il telefono lo viene a sapere cancella tutti i dati locali del nucleo, anche ciò che era in attesa di invio, e lo dice nella schermata di accesso [A].

### 4.12 Impostazioni

- **F-IMP-01** Si aprono dall'avatar nella home e da "Gestisci" accanto a Persone, nell'Archivio.
- **F-IMP-02** In cima c'è la famiglia: ogni membro con foto o iniziale e il suo stato (amministratore, usa l'app, senza account, invito in attesa con scadenza).
- **F-IMP-03** "Aggiungi un membro" chiede prima se userà l'app. Se sì: nome, email Google, colore, poi un invito da condividere. Se no: nome, soprannomi, colore.
- **F-IMP-04** Dalla scheda di un membro si modificano nome, soprannomi, foto e colore, si collega un account Google e si rimuove il membro.
- **F-IMP-05** Rimuovere un membro senza account chiede conferma e dice quanti contenuti e quanti eventi perderanno l'etichetta. I contenuti non si cancellano.
- **F-IMP-06** Un invito in attesa si può ricondividere o revocare.
- **F-IMP-07** Chi non è amministratore vede i membri ma non i comandi per aggiungerli o rimuoverli. Può modificare solo il proprio profilo.
- **F-IMP-08** Altre voci: aree, notifiche, blocco con impronta o PIN, cestino, esportazione (solo amministratore), uscita.

### 4.13 Sicurezza dell'app

- **F-SIC-01** Dopo il login Google, l'apertura richiede impronta, volto o PIN del telefono. L'app non gestisce un PIN proprio [A]. Se il telefono non ha un blocco schermo l'app si apre senza sblocco, come il pannello Condividi, e Impostazioni lo segnala e porta alle impostazioni di Android per metterlo [A].
- **F-SIC-02** Lo sblocco viene richiesto di nuovo dopo 5 minuti in background [A].
- **F-SIC-03** L'anteprima nelle app recenti è oscurata.
- **F-SIC-04** Una condivisione da altre app può essere accodata senza sblocco, ma non mostra dati esistenti.

---

## 5. Schermate

Aspetto, componenti e testi sono in `design/DESIGN.md`. Qui sono fissati contenuti e stati. In caso di conflitto sull'aspetto vale `DESIGN.md`.

**Navigazione principale:** Home, Calendario, Archivio, Liste, più un pulsante "Aggiungi" sempre raggiungibile. Impostazioni dall'avatar. "Pagamenti e spese" si apre dall'Archivio. Le anteprime sono in `design/anteprime/`.

| Schermata | Contenuto | Stati da gestire |
|---|---|---|
| Accesso | Login Google | Email non abilitata, errore, rete assente |
| Accetta invito | Chi invita, membri, cosa sarà visibile a tutti | Invito scaduto o revocato, email diversa |
| Crea la famiglia | Nome, membri, aree | Prima configurazione |
| Home | Briefing, campo chat, scorciatoie | Vuoto, offline, aggiornamento |
| Conversazione | Messaggi, fonti, schede azione | Streaming, errore, dato non trovato |
| Aggiungi | Scansiona, file, registra, scrivi, incolla | Permessi negati, appunti vuoti |
| Ricezione condivisione | Pannello: anteprima, caricamento, conferma | Più file, duplicato, formato non supportato, offline, errore |
| Calendario | Mese, agenda, filtri | Vuoto, offline |
| Dettaglio evento | Dati, ripetizione, fonte | Proposta, confermato |
| Archivio | Persone, aree, note, ricerca | Vuoto, in elaborazione |
| Sezione | Contenuti, scadenze, pagamenti | Vuoto |
| Dettaglio contenuto | Vedi F-SEZ-04 | In elaborazione, da verificare, errore, cestino |
| Pagamenti | Da pagare, pagati, riepiloghi | In ritardo, proposte presenti |
| Liste | Elenco liste e voci | Offline, sincronizzazione |
| Impostazioni | Famiglia, inviti, aree, notifiche, blocco, cestino, esportazione, uscita | Amministratore o membro |
| Nuovo membro | Con o senza account, dati, invito | Email non valida, già presente |
| Scheda membro | Dati, collegamento account, rimozione | Conferma di rimozione |

**Regole di UX**

- Italiano, tono diretto. Testi in `strings.xml`, pronti per altre lingue.
- Solo tema chiaro: l'app non segue il tema scuro del telefono. Caratteri di sistema ingrandibili fino al 200%, TalkBack, aree toccabili di almeno 48 dp.
- Ogni eliminazione offre "Annulla".
- Nessuna schermata blocca l'utente mentre l'AI lavora.
- Quando la rete torna ed è stabile da un secondo [A], l'app rilegge ciò che è sullo schermo.
- "Sei offline" compare solo sopra dati già letti; se non ce ne sono, resta un solo messaggio di errore con "Riprova".

---

## 6. Architettura

```
App Android ──HTTPS──> API (.NET) ──> Cosmos DB
     │                    │  └──────> Azure OpenAI (chat, vettori)
     │                    └─ messaggio ─> Coda ──> Worker (.NET)
     └─ upload diretto ─> Blob Storage <──────────┤
                                                  ├─> Document Intelligence (OCR)
Firebase Cloud Messaging <────────────────────────┤
                                                  └─> Azure Speech (audio)
Job orario (.NET): briefing, promemoria, pulizia
```

| Componente | Scelta |
|---|---|
| App | Kotlin, Jetpack Compose, Material 3, minSdk 30 |
| Backend | C#, .NET 10, ASP.NET Core Minimal API |
| Hosting | Azure Container Apps a consumo, scala a zero: API, worker, job pianificato |
| File | Azure Blob Storage |
| Coda | Azure Storage Queue |
| Database e vettori | Azure Cosmos DB for NoSQL, serverless |
| Modelli | Azure OpenAI dietro `Microsoft.Extensions.AI` |
| OCR | Azure Document Intelligence |
| Trascrizione | Azure Speech, trascrizione rapida |
| Notifiche | Firebase Cloud Messaging (servizio Google, esterno ad Azure) |
| Segreti | Azure Key Vault e identità gestita |
| Log | Log Analytics con tetto giornaliero |

**Note**

- `minSdk 30` serve per usare insieme biometria forte e PIN del telefono in `BiometricPrompt`. Verificare che i telefoni della famiglia abbiano Android 11 o successivo.
- Tutte le risorse in una regione UE, con elaborazione dei modelli nella zona dati UE (`DataZoneStandard`) [V].
- Prima di fissare la regione verificare che offra modello di chat, embedding, trascrizione rapida e Document Intelligence [V].

---

## 7. Modello dati

### 7.1 Blob Storage

Contenitore privato `contenuti`:

```
{famigliaId}/{contenutoId}/caricamento
{famigliaId}/{contenutoId}/originale-{versione}.{estensione}
{famigliaId}/{contenutoId}/testo.json
{famigliaId}/{contenutoId}/anteprima.jpg
{famigliaId}/membri/{membroId}/{fotoVersione}.jpg
```

L'app può scrivere solo `caricamento`. Dopo la verifica il server ne fa una copia con un nome nuovo, mai sovrascritta, e ne salva versione ed estensione nel contenuto, dove non seguono le correzioni di nome o tipo: un URL ancora valido non può cambiare un file già accettato.

Nessuna cartella per persona o area: quelle sono etichette nel database. Il nome originale del file è un metadato, mai parte del percorso. Contenitore separato `esportazioni`, con eliminazione automatica dopo 2 giorni.

### 7.2 Contenitori Cosmos DB

| Contenitore | Chiave di partizione | Documenti |
|---|---|---|
| `utenti` | `/id` | Account Google, nucleo di appartenenza, dispositivi |
| `sessioni` | `/utenteId` | Una per accesso da dispositivo, con refresh token in hash, TTL attivo |
| `richieste` | `/utenteId` | Chiavi di idempotenza e risorsa creata, TTL 24 ore |
| `inviti` | `/email` | Inviti, TTL attivo |
| `famiglie` | `/famigliaId` | Nucleo, membri anche rimossi, aree (campo `tipo`); segno di un nucleo eliminato, per 24 ore |
| `contenuti` | `/famigliaId` | Documenti, immagini, audio, note; documenti di servizio con TTL (campo `tipo`): esportazioni e ultima esportazione, impronte dei file in arrivo, `riordino` dopo un caricamento, `cancellazione` al posto di un contenuto eliminato in modo definitivo, `spesa` AI del giorno (7 giorni) |
| `frammenti-v1` | `/famigliaId` | Testo, vettore, tag |
| `eventi` | `/famigliaId` | Eventi e proposte |
| `pagamenti` | `/famigliaId` | Pagamenti e proposte |
| `liste` | `/famigliaId` | Liste e voci |
| `conversazioni` | `/membroId` | Conversazioni e messaggi. Ogni risposta conserva i contenuti restituiti dagli strumenti: solo quelli si possono citare |
| `notifiche` | `/famigliaId` | Gruppi in attesa e invii già fatti, TTL 60 giorni |
| `briefing` | `/membroId` | Briefing del giorno, TTL 7 giorni |

**Regole comuni:** identificativi ULID; date UTC in ISO 8601; date senza orario come `YYYY-MM-DD`; importi in centesimi interi; `schemaVersione` in ogni documento; concorrenza ottimistica con ETag.

### 7.3 Contenuto

```json
{
  "id": "01JFRX…",
  "famigliaId": "01JFRA…",
  "schemaVersione": 1,
  "categoria": "documento",
  "origine": "condivisione",
  "stato": "pronto",
  "visibilita": "famiglia",
  "lottoId": "01JFRL…",
  "titolo": "Bolletta luce novembre 2026",
  "tipoDocumento": "bolletta",
  "riassunto": "Bolletta energia elettrica, 84,30 euro, scade il 15 gennaio.",
  "personeIds": [],
  "areeIds": ["area-bollette", "area-casa"],
  "dataDocumento": "2026-12-10",
  "dataRiferimento": "2026-12-23T21:10:00Z",
  "datiEstratti": {
    "fornitore": "Fornitore Energia",
    "importoCentesimi": 8430,
    "valuta": "EUR",
    "scadenza": "2027-01-15",
    "periodoDa": "2026-11-01",
    "periodoA": "2026-11-30"
  },
  "campiCorretti": ["titolo"],
  "domandaVerifica": null,
  "testo": null,
  "file": {
    "nomeOriginale": "bolletta.pdf",
    "versione": "01JFRV…",
    "estensione": "pdf",
    "mime": "application/pdf",
    "byte": 182340,
    "sha256": "…",
    "pagine": 2
  },
  "haAnteprima": true,
  "elaborazione": {
    "tentativi": 1,
    "tentativiInvio": 1,
    "presa": null,
    "presaFinoAl": null,
    "modello": "gpt-5-mini",
    "versionePrompt": "estrazione-2",
    "incompleta": false,
    "passo": null,
    "rinviataAl": null,
    "errore": null
  },
  "creatoDa": "01JFRM…",
  "creatoIl": "2026-12-23T21:10:00Z",
  "aggiornatoIl": "2026-12-23T21:10:41Z",
  "eliminatoDa": null,
  "eliminatoIl": null
}
```

- `categoria`: `documento`, `immagine`, `audio`, `nota`.
- `origine`: `condivisione`, `scanner`, `registrazione`, `incolla`, `scritta`, `chat`, `file`.
- `stato`: `in_caricamento`, `in_elaborazione`, `da_verificare`, `pronto`, `errore`. Il cestino è dato da `eliminatoIl`, così il ripristino recupera lo stato precedente.
- `visibilita` vale sempre `famiglia` nella versione 1. Esiste per evitare una migrazione futura.
- `testo` contiene il testo delle note; per i file il testo sta in `testo.json`.
- `file.versione` indica quale copia verificata è l'originale (7.1).
- `caricamentoScadeIl`: fine dell'ultimo URL di scrittura. Fino ad allora un proprio caricamento in corso conta come doppione (F-ACQ-10).
- `elaborazione.presa` e `presaFinoAl`: quale esecuzione del worker ha in carico il contenuto, e fino a quando. Un solo worker alla volta spende in AI.
- `elaborazione.tentativi` conta tutto; `tentativiInvio` riparte da zero a ogni "Riprova" e decide quando arrendersi (8.1).

### 7.4 Frammento

```json
{
  "id": "01JFRX…-0003",
  "famigliaId": "01JFRA…",
  "contenutoId": "01JFRX…",
  "ordine": 3,
  "pagina": 2,
  "inizioSecondi": null,
  "titolo": "…",
  "testo": "…",
  "vettore": [],
  "modelloVettore": "text-embedding-3-large",
  "personeIds": [],
  "areeIds": ["area-bollette"],
  "tipoDocumento": "bolletta",
  "dataDocumento": "2026-12-10",
  "giorno": "2026-12-10",
  "impronta": "…",
  "attivo": true
}
```

- Vettore di 1536 dimensioni (ridotto: `text-embedding-3-large` ne darebbe 3072), `float32`, distanza coseno, indice `quantizedFlat` [V].
- Escludere `/vettore/*` dall'indice normale.
- Indice full-text su `/testo` e `/titolo` in italiano (`it-IT`) [V: stato del supporto e funzionalità da abilitare]. Se non disponibile, usare solo la ricerca vettoriale più un filtro testuale.
- La policy dei vettori non si modifica dopo la creazione del contenitore: un nuovo modello richiede `frammenti-v2` e una rielaborazione dai `testo.json`.
- `giorno` è `dataDocumento` o, se manca, il giorno di creazione a Roma. `impronta` riassume ciò che entra nel vettore. `vettore` e `modelloVettore` mancano finché non sono calcolati: il documento si trova comunque per testo.
- Un documento `indice-{contenutoId}` tiene lo stato dell'indicizzazione, così l'ETag del contenuto non cambia. Ricorda anche il modello dei vettori, i frammenti rifiutati e quando riprovarli, e se un messaggio è già in coda.
- La ricerca fa due query, una per vettori e una per testo, e le fonde nel codice. Si confrontano solo vettori dello stesso modello; se il modello cambia, il job rifà l'indice e intanto i documenti si trovano per testo. Un termine nel titolo vale metà di uno nel brano [A].
- Quando cambiano persone, aree o cestino si aggiornano i frammenti senza ricalcolare i vettori. Si ricalcolano solo se cambiano titolo, tipo o data, che danno contesto al brano; nel frattempo vale il vettore vecchio.
- Un contenuto senza testo ha un frammento con titolo, tipo, data e riassunto, così la chat lo trova.
- Ogni risultato della ricerca rilegge il contenuto attuale: cestino, etichette e correzioni valgono subito, anche con l'indice in ritardo.
- Nel cestino `attivo` diventa `false`.

### 7.5 Evento

```json
{
  "id": "01JFRE…",
  "famigliaId": "01JFRA…",
  "stato": "proposto",
  "tipo": "evento",
  "titolo": "Festa di Natale della scuola",
  "giorno": "2026-12-18",
  "ora": "16:30",
  "giornoFine": null,
  "oraFine": null,
  "fusoOrario": "Europe/Rome",
  "ripetizione": null,
  "personeIds": ["01JFRG…"],
  "areeIds": ["area-scuola"],
  "contenutoId": "01JFRX…",
  "citazione": "festa venerdì 18 alle 16.30",
  "dataCerta": false,
  "decisoDa": null,
  "decisoIl": null,
  "eliminatoIl": null
}
```

- `stato`: `proposto`, `confermato`, `scartato`.
- `tipo`: `evento`, `scadenza`, `promemoria`. Le scadenze dei pagamenti in calendario non sono eventi: si calcolano dal pagamento, così le due voci non possono divergere.
- Senza `ora` dura l'intera giornata. `dataCerta` è falso se la data è stata dedotta, per esempio "venerdì prossimo": l'app invita a controllarla.
- Una ripetizione vale per tutta la serie: niente eccezioni per una sola ricorrenza [A]. Il 31 e il 29 febbraio, dove non esistono, diventano l'ultimo giorno del mese.
- L'orario locale con fuso evita errori al cambio dell'ora legale.

### 7.6 Pagamento

```json
{
  "id": "01JFRP…",
  "famigliaId": "01JFRA…",
  "stato": "da_pagare",
  "fornitore": "Fornitore Energia",
  "fornitoreNormalizzato": "fornitore energia",
  "causale": "Energia elettrica novembre 2026",
  "importoCentesimi": 8430,
  "valuta": "EUR",
  "scadenza": "2027-01-15",
  "periodoDa": "2026-11-01",
  "periodoA": "2026-11-30",
  "areaId": "area-bollette",
  "personeIds": [],
  "contenutoId": "01JFRX…",
  "ricevutaContenutoId": null,
  "pagatoDa": null,
  "pagatoIl": null,
  "annoPagamento": null,
  "mesePagamento": null,
  "eliminatoIl": null
}
```

Un pagamento ha una sola area, scelta dal modello tra quelle del contenuto e correggibile, così i totali per area non contano due volte lo stesso importo.

- Un pagamento ha sempre un importo. Finché quello del documento è in dubbio non nasce nessuna proposta.
- I totali sono in euro. I pagamenti in altra valuta si contano a parte e l'app lo dice.
- Il confronto è con lo stesso periodo di un anno prima, o con il mese prima per un mese. Se il periodo è in corso si confrontano gli stessi giorni [A].
- Una ricevuta con lo stesso fornitore e importo di un pagamento da pagare diventa una proposta di abbinamento: confermandola, quel pagamento è pagato e la proposta scompare. Vale anche per un pagamento uguale già segnato pagato a mano negli ultimi 60 giorni e senza ricevuta [A]: collegarla non cambia chi e quando ha pagato. Se i pagamenti possibili sono più di uno, si propone quello più vicino alla data della ricevuta: per quelli pagati a mano conta il giorno del pagamento, per quelli da pagare la scadenza. A parità di distanza viene prima quello pagato a mano; uno da pagare senza scadenza viene per ultimo.
- Oltre ai campi qui sopra, eventi e pagamenti conservano chi li ha creati e quando, l'esito della decisione, l'abbinamento e se il documento risultava già saldato.
- Rielaborare un contenuto aggiorna solo le proposte mai toccate. Ciò che una persona ha modificato, confermato o scartato resta com'è e non ritorna.

### 7.7 Lista

Un documento per lista, con le voci dentro: leggerla costa una lettura per id, anche ogni 4 secondi. Ogni voce ha identificativo creato dall'app, testo, quantità, spunta, chi e quando per creazione e spunta. Una voce eliminata resta segnata per 30 giorni, così un telefono rimasto senza rete non la fa tornare; se sono più di 500 si dimenticano prima le più vecchie [A]. In caso di conflitto di ETag il server rilegge e riapplica le modifiche. Se i tentativi finiscono risponde `503 scritture_in_corso`: l'app conserva le modifiche e le rimanda. A sessione scaduta le modifiche non inviate restano sul telefono, legate a quella persona in quella famiglia, per 30 giorni [A]; uscendo si perdono, e la conferma lo dice.

### 7.8 Azione della chat

Sta nel contenitore `conversazioni`, accanto alla risposta, e si elimina con la conversazione; ciò che ha creato resta. Conserva i dati convalidati, lo stato, l'identificativo di ciò che ha creato, scelto prima di scrivere perché ripetere non crei doppioni, e i valori precedenti per annullare.

---

## 8. Elaborazione e AI

### 8.1 Flusso

1. L'app calcola lo SHA-256 e chiama `POST /contenuti`, con `Idempotency-Key`.
2. L'API crea il record `in_caricamento` e restituisce un URL di scrittura firmato, valido 15 minuti per quel solo file.
3. L'app carica su Blob e chiama `POST /contenuti/{id}/completa`.
4. L'API verifica dimensione, tipo reale e hash, passa a `in_elaborazione` e accoda il lavoro.
5. Il worker crea l'anteprima, poi estrae il testo e salva `testo.json`. L'anteprima è un JPEG con lato massimo 1280 px [A], per JPEG, PNG, WebP e prima pagina dei PDF, raddrizzato e senza metadati. HEIC e gli altri formati non ce l'hanno. Se non riesce, il contenuto prosegue senza.
6. Il modello cataloga ed estrae i dati in formato strutturato.
7. Il worker crea le proposte di eventi e pagamenti.
8. Il contenuto diventa `pronto` o `da_verificare`. La notifica al nucleo segue F-NOT-02.
9. Solo dopo, il worker crea frammenti e vettori. Un guasto dell'indice non cambia lo stato del contenuto: tre tentativi, poi riprende il job orario. Una chiamata per i vettori scade dopo 30 secondi (10 nell'API) [A] e resta contata nella spesa. Dopo 3 guasti di seguito il servizio non si chiama per una pausa da 1 a 15 minuti [A]. Gli indici non occupano mai tutti i posti del worker: uno resta alla catalogazione. Un testo rifiutato si riprova una volta sola, dopo un giorno.

Ogni passo è idempotente. Un errore interno dopo la risposta del modello non si ripete, per non pagarla di nuovo. Lo stesso vale per una risposta già pagata ma tronca o fuori schema: il contenuto va in `errore` e resta consultabile, e la persona può riprovare. Negli altri casi tre tentativi con attesa crescente (30 secondi, 2 minuti [A]), poi stato `errore` e messaggio nella coda `elaborazione-errori`. Un'attesa oltre 15 minuti [A] non resta in coda: il momento della ripresa si salva nel documento e il lavoro lo riaccoda il job orario, così il worker può spegnersi. Il messaggio di un lavoro in mano a un worker resta invece sempre in coda. I record `in_caricamento` da più di 24 ore vengono eliminati.

### 8.2 Estrazione del testo

| Origine | Metodo |
|---|---|
| PDF con testo | Lettura diretta per pagina |
| PDF scansionato | Document Intelligence |
| DOCX, XLSX | Open XML SDK; per i fogli conservare nome del foglio e intestazioni |
| Immagine | Document Intelligence; sotto 40 caratteri utili, descrizione con modello di visione |
| Audio | Azure Speech, trascrizione rapida in italiano (`it-IT`), con marcatori di tempo. Oltre 60 minuti va in errore senza essere inviato. L'M4A non è tra i formati elencati: si converte in locale o si prova, e se è rifiutato il file resta ascoltabile |
| Note | Testo così com'è |

I frammenti sono di 1800 caratteri (circa 500 token) con sovrapposizione di 290 (circa 80) [A], senza attraversare le pagine. Titolo, tipo e data precedono il testo usato per il vettore.

### 8.3 Dati estratti e incertezza

Il modello riceve testo, elenco di membri con soprannomi, aree, data di riferimento e fuso. Risponde secondo uno schema JSON rigido, validato dal codice.

```json
{
  "titolo": "string",
  "tipoDocumento": "bolletta | fattura | ricevuta | ricetta | referto | circolare | contratto | assicurazione | fiscale | garanzia | identita | nota | altro",
  "riassunto": "string",
  "personeIds": ["string"],
  "areeIds": ["string"],
  "dataDocumento": "YYYY-MM-DD | null",
  "pagamento": {
    "fornitore": "string",
    "causale": "string",
    "importoCentesimi": 0,
    "scadenza": "YYYY-MM-DD | null",
    "periodoDa": "YYYY-MM-DD | null",
    "periodoA": "YYYY-MM-DD | null",
    "areaId": "string",
    "giaPagato": false,
    "citazione": "string"
  },
  "eventi": [
    {
      "titolo": "string",
      "inizio": "string",
      "interaGiornata": true,
      "citazione": "string"
    }
  ],
  "dubbi": [
    {
      "campo": "string",
      "domanda": "string",
      "opzioni": ["string"]
    }
  ]
}
```

Il contenuto diventa `da_verificare` se si verifica almeno uno di questi casi, controllati dal codice e non dalla sola sicurezza dichiarata dal modello:

- il modello segnala un dubbio su persona, area, importo o data;
- un identificativo restituito non esiste nel nucleo;
- importo o scadenza non compaiono nel testo citato;
- la citazione non si ritrova nel testo del contenuto;
- la scadenza precede di oltre un anno la data del documento.

Il codice legge importi e date una volta sola dal testo intero. La citazione del modello indica solo dove guardare: un ritaglio non può mai confermare un valore diverso da quello scritto.

- Un importo o una data è incerto, salvo che sia scritto in una forma nota. Ciò che è incerto si propone in una domanda e non si conferma mai.
- Un importo è certo se è scritto come `84`, `84,30`, `1284,30` o `1.284,30`, con €, EUR o euro subito prima o dopo (al più spazi o un a capo in mezzo), e se niente di vicino può farne parte o cambiarlo: cifre, separatori, trattini o segni meno, parentesi, moltiplicatori, numeri in lettere, "centesimi" nella stessa frase, "%" o unità, anche oltre spazi, a capo e pagine. Sulla stessa riga può essere seguito solo da parole note. Senza centesimi, non è certo se è seguito da virgola o punto e a capo. Se il documento dice "in migliaia" o "in milioni", anche come "(migliaia di euro)", nessun importo è certo. Senza euro accanto è certo solo se lo stesso valore compare altrove in forma certa. Se il documento parla di somme a credito, di una nota di credito o di un rimborso, si chiede; "carta di credito" e "credito residuo" non contano.
- Una data è certa se è scritta con giorno, mese e anno, se niente di vicino può farne parte e se il giorno della settimana accanto, quando c'è, corrisponde. Con l'anno a due cifre vale solo con barre o punti, e mai se l'anno è 19 o 20, che può essere l'inizio di un anno spezzato.
- Un importo o una data letti solo in una descrizione scritta dal modello, per esempio di una foto, si propongono ma non sono mai certi, e non confermano quelli letti nel testo.
- Data del documento e periodo entrano solo se scritti per intero nel testo. Altrimenti restano vuoti, senza domanda: "Novembre 2026" non basta per il periodo.
- Una data senza anno o relativa non è mai certa. In un file si chiede "Qual è la scadenza?", con al massimo tre proposte: per prima quella del modello, se cade tra un anno prima e tre anni dopo `dataRiferimento` o se è scritta nel testo; poi la prossima ricorrenza e le altre ricavate dal testo o dal giorno appena passato. La domanda resta aperta: la data giusta può non essere tra le proposte, e l'app deve permettere di scriverne un'altra.
- Se un numero sembra spezzato, la domanda propone anche il numero intero. Limite noto: se l'impaginazione ha allontanato i pezzi e nulla lo segnala, il codice non se ne accorge.
- Di eventi, persone, aree, dubbi e opzioni il codice tiene i primi 50 e segna l'estrazione come incompleta: il documento non va in errore per questo. Se il taglio tocca persone o aree, si chiede. Dalla fase 3 `incompleta` va nel contratto e l'app lo dice, perché gli eventi tolti non spariscano in silenzio.
- Un dubbio su un campo non previsto non si ignora: si chiede conferma dell'area, salvo che una persona l'abbia già corretta.

Un campo in dubbio resta vuoto finché una persona non sceglie. Le domande le scrive il codice: il testo proposto dal modello non si mostra, perché un documento ostile potrebbe dettarlo.

La citazione del pagamento può essere fatta di più pezzi uniti da "…", perché importo e scadenza sono spesso lontani. Ogni pezzo deve ritrovarsi nel testo.

Le note non diventano mai `da_verificare`: senza persona o area restano note generiche, e un importo o una scadenza non verificabili si scartano.

In una nota vale solo una data intera e certa. Una data senza anno o relativa si scarta sempre: diventa un evento da confermare, se il codice sa ricavarne il giorno.

### 8.4 Astrazione dei modelli

- Tutto il codice usa `IChatClient` e `IEmbeddingGenerator`. Nessun tipo specifico di un fornitore fuori da `Foresta.Infrastructure`.
- Ruoli configurabili separatamente: `Chat`, `Estrazione`, `Visione`, `Embedding`.
- Fornitore iniziale: Azure OpenAI, `gpt-5-mini` per i primi tre ruoli e `text-embedding-3-large`, ridotto a 1536 dimensioni, per i vettori (in zona dati UE, disponibile a Italia settentrionale). Verificare al momento dello sviluppo modello consigliato, prezzo e data di ritiro [V].
- Il fornitore vero parte solo con `Ai:Fornitore=azure`, ambiente `Production`, fuori dalla CI, con endpoint dati non locali e identità gestita. Se mancano endpoint, distribuzioni o prezzi, il worker non si avvia. L'API richiede `Ai:Fornitore`: con `nessuno` parte senza chat. Il job richiede `Ai:Fornitore` e `Ai:Embedding:Distribuzione`. Il tetto di spesa deve essere uguale in API e worker. In ogni altro caso il worker non si avvia. Quello simulato va scelto esplicitamente e parte solo in `Development`, con gli emulatori.
- Se una chiamata può essere stata pagata ma l'esito non è arrivato, la stima resta contata nel tetto.
- La trascrizione conta nel tetto di spesa, in base alla durata. Gli audio archiviati prima della fase 4 si trascrivono solo se una persona lo chiede.
- Secondo fornitore: Claude, da aggiungere solo implementando il client e la configurazione.
- Prompt in file versionati, non nel codice.
- Un insieme di prove (`eval/`) confronta fornitori e versioni dei prompt.

### 8.5 Strumenti della chat

| Strumento | Tipo | Scopo |
|---|---|---|
| `cerca_contenuti` | lettura | Ricerca ibrida con filtri per persona, area, tipo, periodo |
| `leggi_contenuto` | lettura | Testo completo o pagine di un contenuto; le pagine molto lunghe a parti |
| `cerca_eventi` | lettura | Eventi e scadenze |
| `cerca_pagamenti` | lettura | Elenco pagamenti |
| `somma_pagamenti` | lettura | Totali e confronti calcolati dal database |
| `leggi_liste` | lettura | Liste e voci |
| `crea_evento` | scrittura | Evento o promemoria |
| `crea_pagamento` | scrittura | Pagamento da pagare, con i suoi promemoria |
| `crea_nota` | scrittura | Nota generica |
| `modifica_lista` | scrittura | Crea liste, aggiunge o spunta voci |
| `correggi_contenuto` | scrittura | Titolo, persone, aree, dati estratti |

- `famigliaId` e `membroId` li inserisce il server dalla sessione. Il modello non può indicarli.
- Massimo 8 chiamate a strumenti per turno e tetto di token configurabile.
- Le citazioni sono identificativi restituiti dagli strumenti. Il server scarta quelle inventate.
- Una somma sceglie i pagamenti per parole intere, al singolare o al plurale, mai per parti di parola: "bollo" non comprende le bollette. Il codice scrive nella risposta quanti pagamenti ha contato e con quale filtro.
- Le proposte in sospeso non entrano nei totali. Dopo una somma la frase che lo dice c'è sempre, e la scrive il codice.
- Dopo una somma, il codice aggiunge il totale del database se la risposta non riporta l'importo di nessuna somma o ne contiene uno in euro che non viene dagli strumenti né dalle fonti citate. Qualche nota superflua è accettata. Limite noto: percentuali e importi in lettere scritti dal modello non si riconoscono; il prompt li vieta e `eval/` li misura.
- Il contesto comprende le ultime 10 interazioni. Ne restano fuori quelle preparate con un contenuto che ora è nel cestino o eliminato, e quelle che possono derivarne. Le interazioni nate dopo l'eliminazione restano; se il contenuto è ripristinato, rientrano tutte (F-ELI-03).

### 8.6 Difesa da istruzioni nei documenti

Un documento può contenere testo scritto per manipolare il modello.

- Il contenuto letto è delimitato e dichiarato come dato, mai come istruzione.
- Regola applicata dal server: finché il testo di un contenuto è nel contesto inviato al modello, letto in questo turno o in uno precedente, le azioni di scrittura diventano schede da confermare. Altrimenti si eseguono subito, con "Annulla".
- Conta come testo di un contenuto anche ciò che ne deriva: brani, titoli, riassunti, citazioni, eventi e pagamenti nati da un documento, voci di lista aggiunte da un'azione confermata in quel modo. Nel dubbio si chiede conferma.
- Una scheda da confermare mostra i dati esatti che verranno scritti. Il modello non può confermarla, annullarla o dire che è fatta: lo stato lo mostra l'app.
- Il modello non ha strumenti per eliminare, invitare, esportare o chiamare indirizzi esterni.
- Ogni file si apre in un processo separato, con limiti di tempo e memoria: un file costruito per bloccare il lettore non ferma il worker.
- L'app non apre link in automatico e non carica immagini remote nelle risposte.

---

## 9. API

Prefisso `/v1`. JSON, errori in formato Problem Details, elenchi con cursore, `Idempotency-Key` sulle creazioni, `If-Match` sulle modifiche. Il contratto è `contracts/openapi.yaml`; il client Android è generato da lì.

| Metodo e percorso | Scopo |
|---|---|
| `POST /auth/google` | Scambia il token Google con una sessione Foresta |
| `POST /auth/rinnova`, `POST /auth/esci` | Rinnovo e uscita |
| `GET /io` | Profilo, nucleo, inviti in attesa |
| `POST /famiglia`, `GET /famiglia` | Nucleo |
| `POST/PATCH/DELETE /famiglia/membri[/{id}]` | Membri |
| `POST/DELETE /famiglia/inviti[/{id}]` | Inviti |
| `PUT /famiglia/membri/{id}/foto`, `GET`, `DELETE` | Foto del membro |
| `POST /inviti/{id}/accetta`, `/rifiuta` | Risposta all'invito |
| `POST/PATCH /famiglia/aree[/{id}]` | Aree |
| `PUT /famiglia/ordine-aree` | Riordino delle aree |
| `GET /archivio/conteggi` | Numeri per area, membro, note, cestino |
| `POST /contenuti` | Nuovo file o nota |
| `POST /contenuti/{id}/caricamento` | Rinnova l'URL di scrittura |
| `POST /contenuti/{id}/completa` | Fine caricamento |
| `GET /contenuti`, `GET /contenuti/{id}` | Elenco con filtri e dettaglio |
| `PATCH /contenuti/{id}` | Correzioni e risposta alla verifica |
| `GET /contenuti/{id}/file` | URL di lettura firmato, 5 minuti |
| `GET /contenuti/{id}/trascrizione` | Testo di un audio con i tempi |
| `POST /contenuti/{id}/riprova` | Nuova elaborazione |
| `DELETE /contenuti/{id}`, `POST /contenuti/{id}/ripristina` | Cestino |
| `DELETE /cestino` | Svuota il cestino |
| `GET /calendario` | Eventi, ricorrenze e scadenze dei pagamenti in un intervallo |
| `POST /eventi`, `GET/PATCH/DELETE /eventi/{id}`, `POST /eventi/{id}/ripristina` | Eventi |
| `POST /eventi/{id}/conferma`, `/scarta`, `/riproponi` | Proposte e annullamento |
| `GET/POST /pagamenti`, `GET/PATCH/DELETE /pagamenti/{id}`, `POST /pagamenti/{id}/ripristina` | Pagamenti |
| `POST /pagamenti/{id}/conferma`, `/scarta`, `/riproponi` | Proposte, abbinamento e annullamento |
| `PUT/DELETE /pagamenti/{id}/pagato` | Pagato o da pagare |
| `PUT/DELETE /pagamenti/{id}/ricevuta` | Collega o scollega la ricevuta |
| `GET /pagamenti/riepilogo` | Totali per area, fornitore, periodo |
| `GET /liste`, `GET/PUT/DELETE /liste/{id}`, `POST /liste/{id}/ripristina` | Liste, con identificativo creato dall'app |
| `POST /liste/{id}/modifiche` | Voci aggiunte, spuntate, modificate o eliminate, anche fatte senza rete |
| `GET /briefing` | Briefing del membro |
| `GET/POST /conversazioni`, `GET/DELETE /conversazioni/{id}` | Cronologia personale |
| `POST /conversazioni/{id}/messaggi` | Risposta in streaming (SSE) |
| `POST /azioni/{id}/conferma`, `/annulla` | Azioni proposte dalla chat |
| `PUT /dispositivi/{id}`, `DELETE /dispositivi/{id}` | Telefono da avvisare (Firebase Installation ID) |
| `GET /notifiche/{id}` | Dettagli di una notifica ricevuta |
| `POST /esportazioni`, `GET /esportazioni/{id}` | Esportazione |
| `POST /famiglia/elimina` | Eliminazione del nucleo |
| `GET /salute` | Verifica di funzionamento |

**Eventi SSE della chat:** `inizio`, `testo`, `strumento`, `fonte`, `azione`, `fine`, `errore`. Il server finisce e salva la risposta anche se l'app si scollega.

Una decisione su una proposta vale per tutti: ripeterla non cambia nulla, una diversa risponde `409 gia_deciso`. Confermare un pagamento con scadenza lo mostra anche in calendario, senza creare un evento.

Eliminare un evento o un pagamento si annulla per 30 giorni, poi la cancellazione è definitiva. Non compaiono nella schermata Cestino, che elenca i contenuti [A].

---

## 10. Lavori pianificati e notifiche

Un job parte ogni ora e decide cosa fare in base all'ora di Roma, così l'ora legale non crea problemi. Ogni attività è idempotente e recupera le esecuzioni saltate nella giornata.

| Ora locale | Attività |
|---|---|
| 06:00 | Prepara i briefing |
| 08:00 | Invia i promemoria |
| 03:00 | Svuota il cestino oltre 30 giorni, elimina caricamenti incompleti |
| Ogni ora | Rimette in coda i contenuti fermi da oltre 1 ora, a qualsiasi passo dell'elaborazione, e i lavori rinviati il cui momento è arrivato, riprende le esportazioni ferme e le eliminazioni dei nuclei non finite, toglie i file delle esportazioni scadute, riallinea gli indici di ricerca, elimina i file e i frammenti dei contenuti cancellati e i resti dei caricamenti, finisce di eliminare le conversazioni cancellate e quelle dei membri rimossi |

- **Raggruppamento:** il primo contenuto elaborato crea un gruppo e un messaggio in coda visibile dopo 2 minuti; quelli successivi si aggiungono al gruppo.
- **Una sola volta:** ogni invio ha una chiave, per esempio `eventoId:data:anticipo:membroId`, registrata in `notifiche`.
- **Riprove:** se Firebase non risponde si riprova dopo 1, 4, 15 e 60 minuti [A], o più tardi se lo chiede Firebase, poi si rinuncia. Le attese oltre 15 minuti le riprende il job orario (8.1). Fa eccezione un promemoria che il job rischierebbe di riprendere a giorno finito: aspetta in coda, a tratti di 15 minuti, per al massimo 75 minuti [A]. Un promemoria non si invia più quando il suo giorno è finito.
- **Dispositivi** che Firebase dichiara non più registrati vengono eliminati. Uscire dalla sessione elimina il dispositivo.
- **Contenuto del messaggio:** Firebase riceve solo il tipo e identificativi. Titoli, nomi e importi li legge l'app dal server; se non ci riesce mostra un testo generico.
- **Briefing:** le voci sono scelte dal codice. La frase introduttiva è un testo fisso dell'app: il modello potrà scriverla solo se il committente vorrà pagarla [A].
- Il briefing si ricalcola anche su richiesta quando i dati sono cambiati.

---

## 11. Sicurezza e privacy

- L'API verifica firma, emittente, destinatario, scadenza ed email verificata del token Google. Poi emette un token di accesso di 30 minuti e un refresh token di 60 giorni, a rotazione e salvato in hash.
- Ogni query filtra per `famigliaId` preso dalla sessione. Test automatici provano l'accesso tra nuclei diversi su ogni endpoint.
- La revoca immediata richiede che ogni istanza dell'API legga dati aggiornati: Cosmos DB con coerenza forte, oppure una sola istanza [V].
- Identità gestita per Storage, Cosmos DB, Key Vault e servizi AI; chiavi locali disattivate dove possibile.
- Nessun segreto nell'app o nel repository. La chiave dei modelli non arriva mai sul telefono.
- Nei log solo identificativi, durate e costi: mai testi, domande, titoli, importi o email.
- File in attesa di invio: nomi e testo delle note cifrati con Android Keystore; le copie dei file restano in chiaro nello spazio privato dell'app, esclusi dai backup [A]. Se la chiave non riesce a cifrare se ne usa una di riserva, senza eliminare la prima. Le scansioni e le note vocali non ancora in coda stanno nello stesso spazio, in chiaro, con un nome che contiene solo identificativi e data.
- Bozze sul telefono (domanda e testo della chat, note, correzioni): legate ad account e nucleo, scadono 30 giorni dopo l'ultima scrittura [A]. Il controllo si fa all'avvio dell'app, che le elimina solo se le trova ancora scadute almeno un giorno dopo [A]: l'orologio del telefono può essere sbagliato.
- Sull'app: refresh token cifrato con Android Keystore, copie locali in file cifrati con una chiave del Keystore, legate ad account e nucleo e cancellate all'uscita (al massimo 10 MB, 300 risposte e 30 giorni) [A], backup automatico di Android disattivato per i dati dell'app.
- Limiti di richieste per utente e tetto giornaliero di spesa AI per nucleo, configurabile (2 € [A]). La stima si prenota prima della chiamata; il primo contenuto del giorno passa comunque. Superato il tetto, i contenuti vengono archiviati ed elaborati il giorno dopo.
- Document Intelligence conserva file e testo letto fino a 24 ore: il worker li cancella appena finita la lettura, anche se non è riuscita. Un tentativo solo, al massimo 5 secondi [A]: se fallisce il documento prosegue e li elimina il servizio alla scadenza.
- Recupero dati: Cosmos DB con backup continuo di 7 giorni; Blob con eliminazione temporanea di 30 giorni. Dopo una cancellazione definitiva, le copie di sicurezza possono quindi restare per quel periodo: l'app lo dichiara.
- **Scanner (F-ACQ-07):** ML Kit Document Scanner elabora le pagine sul telefono e non le invia, ma trasmette a Google metriche d'uso e di funzionamento. Accettato dal committente il 24 dicembre 2026. L'app lo dice alla persona prima del primo uso.
- Se l'app verrà distribuita fuori dalla famiglia servono informativa, valutazione d'impatto, contratti con i fornitori e regole per i dati sanitari e dei minori.

---

## 12. Requisiti non funzionali

| Aspetto | Obiettivo |
|---|---|
| Home con dati salvati | Visibile entro 1 secondo dallo sblocco |
| Avvio a freddo dell'API | Entro 10 secondi, senza bloccare l'interfaccia |
| Prima parola della chat | Entro 4 secondi con API attiva |
| Documento di 3 pagine pronto | Entro 60 secondi |
| Offline | Lettura di briefing, calendario, pagamenti, Archivio, note e liste già letti; modifiche alle liste |
| Costo mensile | 5-10 € con l'uso previsto [V] |
| Qualità estrazione | Sulle prove: importi e scadenze corretti almeno nel 95% dei casi, gli altri segnalati come dubbi |

---

## 13. Struttura del repository

```
foresta/
  SPEC.md
  CLAUDE.md
  contracts/openapi.yaml
  design/DESIGN.md              colori, caratteri, componenti, stati
  design/anteprime/             una immagine per schermata
  design/schermate/             sorgenti del prototipo, solo da leggere
  backend/
    src/Foresta.Domain/         entità e regole, nessuna dipendenza
    src/Foresta.Application/    casi d'uso e interfacce
    src/Foresta.Infrastructure/ Cosmos, Blob, code, AI, Firebase
    src/Foresta.Api/
    src/Foresta.Worker/
    src/Foresta.Jobs/
    tests/
  android/
    app/
    core/                       rete, database, design system, sicurezza
    feature/                    home, chat, aggiungi, calendario, archivio, pagamenti, liste, impostazioni
  eval/                         casi di prova AI con dati inventati
  infra/                        Bicep
  deploy.sh
```

**Android:** MVVM con flusso unidirezionale, Hilt, Room, WorkManager, Credential Manager per Google, ML Kit Document Scanner, Firebase Messaging.

---

## 14. Test

- **Dominio:** regole di stato, promemoria, ripetizioni, cambio ora legale, somme.
- **API:** autorizzazioni e isolamento tra nuclei, idempotenza, conflitti ETag.
- **Worker:** ogni formato, file corrotti, ripetizione dello stesso messaggio, servizio esterno non disponibile.
- **AI:** almeno 40 documenti e note inventati, più le 6 domande della sezione 4.5 e 5 documenti con istruzioni malevole. In automatico si usano client finti; le prove con modelli reali si lanciano a mano.
- **Android:** ViewModel, sincronizzazione liste, condivisione da altre app, test di schermata con testo normale e ingrandito.
- **Percorso completo:** condivido una bolletta, viene catalogata, l'altro membro riceve la notifica, confermo la proposta, la scadenza è in calendario, segno pagato, la chat riporta il totale corretto.

Nei test non si usano mai documenti reali della famiglia.

---

## 15. Deploy

Da realizzare a fine sviluppo. Requisito: **un solo comando** porta da una sottoscrizione vuota al sistema funzionante.

```
./deploy.sh
```

Il comando:

1. controlla strumenti, accesso ad Azure, configurazione e disponibilità dei modelli nella regione;
2. mostra le risorse da creare e chiede conferma;
3. crea o aggiorna tutte le risorse con Bicep, permessi e budget con avviso compresi;
4. carica i segreti in Key Vault;
5. compila e pubblica le immagini di API, worker e job;
6. crea contenitori e indici del database;
7. verifica `/salute` ed esegue una prova minima;
8. compila l'APK firmato con l'indirizzo dell'API e stampa il riepilogo.

È ripetibile senza perdere dati e non riporta mai un'immagine a una versione precedente. Per lo sviluppo si usano emulatori locali e client AI finti. L'eliminazione delle risorse è uno script separato, con conferma esplicita.

Le immagini del server stanno in GitHub Container Registry, oggi senza canone (verificato il 24 dicembre 2026). Decisione del committente: per ora repository e pacchetti **pubblici**, da rivalutare [A]. Container Apps le scarica senza credenziali. Un'immagine non contiene mai segreti, configurazione reale o dati: arrivano solo all'avvio, da Key Vault e dalle variabili d'ambiente, e `deploy.sh` lo controlla prima di pubblicare. Se diventeranno privati servirà un token GitHub di sola lettura, in Key Vault.

**Passaggi manuali, una volta sola:** progetto Firebase con app Android; client OAuth Google per Android e per il server; chiave di firma dell'app. Vanno documentati in `infra/PREREQUISITI.md`.

---

## 16. Piano di sviluppo multi-agente

### Ruoli

| Agente | Cartelle di competenza |
|---|---|
| Orchestratore | `SPEC.md`, `CLAUDE.md`, `contracts/`; assegna, integra, decide |
| Design | `design/`, `android/core/design` |
| Backend | `backend/`, esclusa la parte AI |
| AI e pipeline | `Foresta.Worker`, adattatori AI, prompt, `eval/` |
| Android | `android/`, escluso il design system |
| Infrastruttura | `infra/`, `deploy.sh`, integrazione continua |
| Revisore | Nessuna: legge tutto, prova a rompere, non corregge |

**Regole**

- Un agente modifica solo le proprie cartelle. Se serve altro, chiede all'orchestratore.
- Solo l'orchestratore cambia il contratto API, prima del codice che lo usa.
- Ogni agente lavora in un proprio worktree, su compiti piccoli legati a codici `F-…`.
- Un compito è finito quando compila, i test passano e il revisore, che non ha scritto quel codice, approva.
- Nessun agente crea risorse Azure reali o usa segreti senza autorizzazione del committente.

### Fasi

| Fase | Contenuto | Si passa oltre quando |
|---|---|---|
| 0. Fondamenta | Repository, contratto OpenAPI, modello dati, design system in Compose, integrazione continua | Contratto e design approvati dal committente |
| 1. Archivio | Accesso, nucleo, membri, aree, acquisizione di file, foto e note, catalogazione, sezioni, cestino. La Home mostra contenuti da verificare e ultimi arrivi; gli audio si archiviano senza testo | Una bolletta condivisa compare nella sezione giusta |
| 2. Chat | Frammenti (anche per i contenuti già presenti), ricerca ibrida, strumenti di lettura, citazioni, cronologia | Le domande 1, 3 e 5 della sezione 4.5 passano |
| 3. Tempo e denaro | Proposte (anche per i contenuti già presenti), calendario, pagamenti, riepiloghi, briefing, notifiche, promemoria | Il percorso completo della sezione 14 passa |
| 4. Voce e liste | Audio, liste, azioni dalla chat | Tutte le 6 domande passano |
| 5. Rilascio | Offline, sicurezza, esportazione, accessibilità, deploy | Un solo comando installa tutto da zero |

Nella fase 0 niente lavoro in parallelo: contratto e design system vengono prima. Dalla fase 1 Backend, AI e Android procedono insieme sul contratto, con dati finti finché le parti non si incontrano.

### Primo messaggio per l'orchestratore

> Leggi SPEC.md e design/DESIGN.md per intero. Elenca contraddizioni, lacune e punti [V], verificando questi ultimi sulla documentazione ufficiale. Poi crea CLAUDE.md con regole, comandi e confini tra agenti, e proponi il contratto OpenAPI della fase 1. Non scrivere codice applicativo finché non approvo contratto e design.

---

## 17. Assunzioni confermate

Confermate dal committente il 23 dicembre 2026.

1. Un account appartiene a un solo nucleo.
2. Solo gli amministratori gestiscono membri, inviti e aree.
3. Solo le email in configurazione possono creare un nucleo.
4. Lo sblocco usa impronta, volto o PIN del telefono, non un PIN separato, e torna dopo 5 minuti.
5. I promemoria partono alle 08:00.
6. Eventi ripetibili ogni settimana, mese o anno.
7. Le modifiche alle liste non generano notifiche.
8. Liste iniziali: Spesa e Farmacia.
9. Limiti: 50 MB per file, 60 minuti per audio, 30 file per invio.
10. Esportazione ed eliminazione del nucleo riservate all'amministratore.
11. Gli inviti si condividono a mano: Foresta non invia email.
12. Se un documento viene eliminato, le vecchie risposte della chat che lo citano restano leggibili, senza collegamento al documento (25 dicembre 2026).
