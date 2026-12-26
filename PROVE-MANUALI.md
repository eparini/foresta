# Prove manuali sul telefono

Si fanno tutte insieme alla fine degli sviluppi. Ogni fase aggiunge qui ciò che le prove automatiche non possono coprire. Usare solo documenti di prova.

**Preparazione:** telefono collegato via USB con debug attivo, server e worker accesi sul computer, `adb reverse tcp:8080 tcp:8080` e `adb reverse tcp:11000 tcp:11000`, app compilata con `-Pforesta.indirizzoApi=http://localhost:8080/v1/`.

## Già riuscite il 24 dicembre 2026 (Galaxy S24, Android 17)

- [x] Accesso con Google e creazione della famiglia (F-NUC-01)
- [x] Foto e PDF da "Foto o file" (F-ACQ-01)
- [x] Scansione di una pagina con la fotocamera: 0,64 MB (F-ACQ-07)
- [x] Immagine condivisa da un'altra app (F-ACQ-01)
- [x] Anteprime create dal server, contenuto spostato nel cestino (F-SEZ-04)

## Fase 1

- [ ] Scansione di 2 o 3 pagine: un solo PDF, leggibile (F-ACQ-07)
- [ ] Scansione di 20 pagine a colori: peso del PDF, limite di 50 MB (F-ACQ-07)
- [ ] PDF condiviso da un'altra app: il pannello sta sopra e si chiude da solo (F-ACQ-11)
- [ ] Stesso PDF condiviso due volte: "C'è già", con le due scelte e lo sblocco (F-ACQ-10)
- [ ] Cavo staccato durante l'invio, app chiusa, cavo ricollegato: il file parte da solo (F-ACQ-08, F-ACQ-13)
- [ ] Rotazione del telefono con la richiesta di sblocco aperta (F-ACQ-10)
- [ ] Invito a un secondo account e accesso da un altro telefono (F-NUC-03)
- [ ] TalkBack con la voce in Aggiungi, scanner e pannello Condividi
- [ ] "Accesso non completato" (prima "Accesso annullato") al primo tentativo con Google: capire se ricapita e perché (F-NUC-01)
- [ ] Una bolletta vera catalogata nella sezione giusta, con l'AI vera (richiede le risorse Azure)

## Fase 2

- [ ] Domande 1, 3 e 5 di SPEC 4.5 con l'AI vera (richiede le risorse Azure)
- [ ] Domanda a voce dalla Home e dalla chat: avviso solo la prima volta, testo nel campo, nessun invio da solo; anche senza rete (F-CHA-07)
- [ ] App chiusa mentre la risposta arriva: riaprendola la risposta c'è (F-CHA-02)
- [ ] Rete spenta mentre la risposta cresce, poi riaccesa: la risposta arriva e la domanda è una sola (F-CHA-02)
- [ ] TalkBack: la risposta che cresce non viene letta a pezzi, quella finita una volta (F-CHA-02)
- [ ] Tastiera aperta con una conversazione lunga: ultimo messaggio e campo restano visibili
- [ ] Fonte aperta alla pagina giusta; fonte spostata nel cestino: risulta non disponibile (F-CHA-02)
- [ ] PDF e foto nel lettore: ingrandire con due dita, scorrere, "Apri con un'altra app" (F-SEZ-04)
- [ ] Foto HEIC scattata in verticale: si apre dritta (F-SEZ-04)
- [ ] Telefono girato con una pagina ingrandita: restano pagina e ingrandimento (F-SEZ-04)
- [ ] TalkBack nel lettore: un PDF con testo e uno scansionato (F-SEZ-04)
- [ ] Uscita e accesso con un altro account: nessuna conversazione dell'altro (F-CHA-03)
- [ ] Conversazione eliminata: non torna dopo il riavvio, i contenuti citati restano (F-CHA-03)

## Fase 3

- [ ] Evento che si ripete ogni mese dal 31: guardare febbraio (F-CAL-04)
- [ ] Evento e pagamento eliminati, poi "Annulla", anche con TalkBack (F-ELI-01)
- [ ] Bolletta confermata "da pagare", poi la sua ricevuta: "Collega", controllare il pagamento, "Annulla" (F-PAG-05)
- [ ] Due telefoni decidono la stessa proposta: il secondo vede la decisione del primo, senza errore (F-HOM-05)
- [ ] Testo del telefono al massimo: calendario, pagamenti e barra in basso
- [ ] Spese dell'anno in corso e di un anno finito a confronto (F-PAG-07)
- [ ] Contenuto con elementi confermati spostato nel cestino, nei due modi, poi ripristinato (F-ELI-04)
- [ ] Due pagamenti uguali e una ricevuta: pagato il primo da un altro telefono, "Collega" nomina il secondo (F-PAG-05)
- [ ] Evento spostato da un altro telefono e aperto dal calendario non ancora aggiornato: il giorno è quello nuovo (F-CAL-02)
- [ ] In chat, evento e pagamento citati: si aprono; eliminati e riaperta la conversazione, risultano non disponibili (F-CHA-02)
- [ ] In chat, un totale di spesa: è uguale a quello della schermata Pagamenti con gli stessi filtri (F-CHA-01, F-PAG-07)
- [ ] Lo stesso totale con una proposta in sospeso: la risposta dice che non è compresa (F-CHA-01)
- [ ] In aereo la Home si apre con il briefing di prima e si aggiorna al ritorno della rete (F-HOM-04)
- [ ] Home aperta, modalità aereo, uscire e rientrare dopo mezzo minuto: compare "Sei offline". Tolta la modalità aereo, l'avviso sparisce da solo in pochi secondi (F-HOM-04)
- [ ] Spegnere un canale da Impostazioni: arriva solo l'altro (F-NOT-05)

Con Firebase configurato per l'invio (richiede l'autorizzazione del committente):

- [ ] Un altro membro aggiunge un contenuto: arriva la notifica, l'autore non la riceve, il tocco lo apre (F-NOT-01, F-NOT-03)
- [ ] Più contenuti entro 2 minuti: una notifica sola, il tocco apre l'elenco (F-NOT-02)
- [ ] Due o più notifiche insieme: il tocco su una apre la sua voce e le altre restano (F-NOT-03)
- [ ] Telefono bloccato con PIN, impostazioni predefinite: la notifica non compare; da sbloccato si legge il titolo (F-NOT-04)
- [ ] Telefono fermo da un'ora e app chiusa: la notifica arriva (F-NOT-01)
- [ ] Uscita e accesso con un altro account: nessuna notifica né briefing del primo (F-HOM-04, F-NOT-01)

## Fase 4

- [ ] Microfono negato due volte, poi concesso dalle impostazioni: tornando si registra (F-ACQ-06)
- [ ] Nota vocale di 10 minuti a schermo spento e in tasca: si salva e si riascolta bene (F-ACQ-06)
- [ ] Registrare un minuto esatto con una pausa e lo schermo spento: la durata della nota coincide con quella contata, senza un secondo mancante (F-ACQ-06)
- [ ] Telefonata mentre si registra: va in pausa, si riprende dopo, nulla è perso (F-ACQ-06)
- [ ] Un'altra app prende il microfono mentre si registra (F-ACQ-06)
- [ ] App chiusa a forza mentre si registra: riaprendola la nota è in Aggiungi, da salvare o buttare (F-ACQ-06)
- [ ] Registrazione oltre 55 minuti: avviso, arresto da solo, nota salvabile (F-ACQ-06)
- [ ] Prima nota senza il permesso delle notifiche: con Home va in pausa, e al rientro lo dice (F-ACQ-06)
- [ ] Mentre si registra, schermo spento e poi sbloccato su un'altra app: la notifica si vede, oppure la nota è in pausa (F-ACQ-06)
- [ ] Notifica scartata mentre si è in un'altra app: la nota va in pausa (F-ACQ-06)
- [ ] Foresta tolta dalle app recenti mentre registra: il microfono si spegne e la nota è in "Da salvare" (F-ACQ-06)
- [ ] Uscita dall'account con una nota non salvata: l'app lo dice, e rientrando la nota c'è (F-ACQ-06)
- [ ] Audio lungo in pausa per più di 5 minuti: riprende e si può saltare in avanti (F-SEZ-04)
- [ ] Un'altra app suona o si tolgono le cuffie durante l'ascolto: si ferma (F-SEZ-04)
- [ ] Trascrizione vera: toccata una battuta, la voce corrisponde (F-ACQ-06; richiede le risorse Azure)
- [ ] In chat, creare un evento, annullarlo, ripristinarlo; con una da confermare, chiudere l'app prima di confermare (F-CHA-04…06)
- [ ] TalkBack su Registra, ascolto e schede delle azioni
- [ ] Ricevuta collegata a un pagamento già segnato a mano: chi ha pagato e quando non cambia (F-PAG-05)
- [ ] Due telefoni sulla stessa lista: le modifiche dell'altro compaiono entro 5 secondi (F-LIS-04)
- [ ] Uno spunta una voce mentre l'altro ne corregge il testo: restano entrambe le cose (F-LIS-02)
- [ ] In aereo aggiungere e spuntare, chiudere l'app, togliere la modalità aereo: le modifiche arrivano all'altro telefono senza riaprirla (F-LIS-05)
- [ ] Dettare "latte, pane e uova": tre voci da rivedere, poi aggiungerle (F-LIS-03)
- [ ] Dettare una lista mentre si registra una nota: la nota va in pausa e si riprende a mano, senza perdere nulla (F-ACQ-06, F-LIS-03)
- [ ] Più voci di seguito senza che la tastiera si chiuda (F-LIS-03)
- [ ] TalkBack: spuntare più voci di seguito, dice voce, quantità e stato e il fuoco non salta
- [ ] Testo del telefono al massimo: liste leggibili e comandi raggiungibili, comprese le finestre di modifica e di conferma
- [ ] "Annulla" dopo una voce eliminata, le spuntate tolte e una lista eliminata (F-ELI-01)
- [ ] Lista eliminata dall'altro telefono mentre la si guarda: avviso chiaro (F-LIS-05)
- [ ] Uscita dall'account con modifiche in attesa: la conferma avvisa che si perdono (F-LIS-05)
- [ ] Voci aggiunte in aereo, sessione scaduta, rientro con lo stesso account: le voci arrivano all'altro telefono (F-LIS-05)
- [ ] Lo stesso, ma prima entra un'altra persona: non vede né voci né avvisi; quando rientra la prima, le voci partono (F-LIS-05)
- [ ] Nota vocale con voce vera oltre il minuto: domanda in chat, si tocca la fonte e l'ascolto parte dal punto giusto (F-CHA-03, F-ACQ-06)
- [ ] Due telefoni sulla stessa lista: uno spunta mentre l'altro corregge la stessa voce, restano entrambe le modifiche (F-LIS-05)
- [ ] Uscire in aereo con una nota vocale e una voce di lista in sospeso, poi rientrare: la nota parte, per la voce c'è stato l'avviso (F-LIS-05)
- [ ] Evento settimanale già cominciato: chiederlo in chat, testo e riga mostrano la stessa prossima data (F-CAL-04, F-CHA-02)

## Fase 5

- [ ] In aereo e con l'app chiusa a forza: calendario, pagamenti, Archivio e una nota già letti restano visibili con "Sei offline" (F-HOM-04)
- [ ] Con una lista aperta, un minuto in modalità aereo, poi toglierla: la lista si aggiorna e "Sei offline" sparisce in pochi secondi. Lo stesso passando dal Wi-Fi ai dati e con una VPN (F-LIS-05)
- [ ] In aereo, "Segna pagato" dice che non c'è connessione e non cambia nulla
- [ ] In aereo aprire Pagamenti (dice "Sei offline"), pagare da un altro telefono, poi togliere la modalità aereo: la schermata si aggiorna da sola
- [ ] Con TalkBack, cambiare scheda, mese, giorno e filtro: ogni cambio viene annunciato
- [ ] Icona nel launcher del telefono, normale e con le icone a tema; barra di stato con casa e albero riconoscibili
- [ ] Sblocco con impronta e con PIN; dopo 5 minuti in un'altra app si richiede, prima no (F-SIC-01, F-SIC-02)
- [ ] Uscire da Foresta verso la schermata iniziale, poi aprire le app recenti: l'anteprima è vuota (F-SIC-03)
- [ ] Condividere un file con Foresta bloccata: si accoda e non mostra dati (F-SIC-04)
- [ ] Nota vocale in corso mentre scatta il blocco: continua, il microfono resta segnalato (F-SIC-02, F-ACQ-06)
- [ ] Esportazione: lo ZIP si scarica e si apre sul computer, cartelle e indici leggibili in Excel (F-ESP-01)
- [ ] Troppi tentativi di impronta: si può ancora entrare con il PIN (F-SIC-01)
- [ ] Su un telefono con Android 11 o 12: nelle app recenti non si legge nulla e gli screenshot sono bloccati (F-SIC-03)
- [ ] Scaricare uno ZIP grande restando nella schermata, poi in una cartella su un servizio cloud, e condividerlo con un'altra app (F-ESP-01)
- [ ] Eliminare una famiglia di prova con due telefoni: l'altro perde l'accesso e cancella i suoi dati (F-ESP-02)
- [ ] TalkBack e caratteri al 200% su Home, Archivio, Calendario, Pagamenti, Liste, Chat
- [ ] TalkBack nella ricerca: mentre si scrive dice quanti contenuti ha trovato, senza interrompere di continuo (F-SEZ-03)

### Con le risorse vere, dopo il via libera

- [ ] `infra/prove/deploy.sh` completa in Git Bash su Windows
- [ ] `./deploy.sh` da una sottoscrizione vuota, poi di nuovo: nessun dato perso (SPEC 15)
- [ ] Il worker si accende con un documento e poi si spegne; tempo dal caricamento alla catalogazione
- [ ] Notifica vera da Container Apps a Firebase (F-NOT-01)
- [ ] Trascrizione della propria voce e lettura di una bolletta vera
