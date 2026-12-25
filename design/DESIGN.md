# Foresta: design system

Riferimento visivo: le 24 schermate elencate nella sezione 9. La proposta "B. Essenziale" è scartata.

Il canvas è un prototipo: definisce aspetto e comportamento, non il codice. Va rifatto in Jetpack Compose con componenti nativi.

## 1. Regole di fondo

1. **Solo tema chiaro.** L'app non segue il tema scuro del telefono e disattiva i colori dinamici di Android.
2. **Il giallo sole indica l'azione principale**: aggiungere, confermare. Mai decorativo su altri pulsanti.
3. **Il pannello verde scuro indica una decisione da prendere**: proposta, dubbio o pagamento da segnare nel dettaglio di un documento. Uno alla volta per schermata; le altre proposte sono in coda.
4. **Il bacca indica urgenza o salute.** Nelle scadenze è sempre accompagnato dal testo, mai solo dal colore.
5. **Gli alberi compaiono solo nella home**, in una fascia bassa. Le altre schermate hanno la fascia gialla senza disegni.
6. **I contenuti vengono prima della decorazione.** Nessuna illustrazione a tutta altezza, nemmeno negli stati vuoti.

## 2. Colori

| Token | Valore | Uso |
|---|---|---|
| `bosco` | `#17402C` | Testo principale, pannello decisione, selezione |
| `boscoMedio` | `#2B5A42` | Pulsante secondario sul pannello scuro |
| `felce` | `#3A7D54` | Voce spuntata, punto evento |
| `muschio` | `#4D6656` | Testo secondario, icone non attive |
| `radura` | `#EAF1DE` | Sfondo dell'app |
| `foglia` | `#D5E8CF` | Fondo icone, pulsante voce |
| `linea` | `#E0E9D3` | Divisori |
| `carta` | `#FFFFFF` | Schede, campi |
| `alba` | `#FBE9B4` | Fascia in alto, fondo icone di pagamenti e auto |
| `sole` | `#F8BF3C` | Azione principale |
| `bacca` | `#A3283F` | Urgenza, salute |
| `petalo` | `#F6D3D8` | Fondo icone di salute |
| `nebbia` | `#CFE6D2` | Testo secondario sul pannello scuro |
| `esito` | `#CFE3BD` | Conferma di un'azione con "Annulla" |

Corrispondenza Material 3: `primary` = bosco, `onPrimary` = carta, `secondary` = sole, `onSecondary` = bosco, `background` = radura, `onBackground` = bosco, `surface` = carta, `onSurface` = bosco, `onSurfaceVariant` = muschio, `outlineVariant` = linea, `error` = bacca.

## 3. Caratteri

Gabarito per titoli e numeri, Figtree per tutto il resto. Entrambi Google Fonts: includerli nell'app, senza scaricarli all'avvio.

| Stile | Carattere | Peso | Misura / interlinea |
|---|---|---|---|
| Numero in evidenza | Gabarito | 600 | 34 / 37 sp |
| Titolo schermata | Gabarito | 700 | 28 / 31 sp |
| Titolo decisione | Gabarito | 600 | 20 / 24 sp |
| Importo e orario | Gabarito | 600 | 19 / 25 sp |
| Titolo sezione | Gabarito | 600 | 18 / 24 sp |
| Voce | Figtree | 600 | 16 / 22 sp |
| Testo | Figtree | 400 | 16 / 22 sp |
| Dettaglio | Figtree | 400 | 14 / 19 sp |
| Navigazione | Figtree | 600 | 13 / 17 sp |

Niente testo sotto i 13 sp. Iniziale maiuscola solo per la prima parola.

## 4. Spazi e forme

- Margine laterale 16 dp; il testo dei titoli parte da 20 dp.
- Distanza tra schede 10-12 dp, interno schede 16 dp.
- Raggi: schede 22, campi e pulsanti a pillola, icone 14, riquadri d'area 20, casella 10 dp.
- Nessuna ombra: i livelli si distinguono dal colore.
- Area toccabile minima 48 dp, anche quando il pulsante disegnato è alto 44.

## 5. Componenti

| Componente | Regole |
|---|---|
| Fascia superiore | Fondo `alba`. Home: 172 dp con data, frase del giorno (massimo 2 righe) e alberi. Altre: 72 dp con titolo ed eventuali azioni |
| Pannello decisione | Origine, titolo, azione `sole` e alternativa `boscoMedio`. Dopo la scelta diventa una riga `esito` con "Annulla" |
| Scheda elenco | Fondo `carta`, righe da almeno 64 dp separate da `linea` |
| Riga | Icona 40 dp, titolo, dettaglio, valore a destra. Titolo su due righe se serve, valore mai tagliato |
| Campo chat | 56 dp, pillola bianca, pulsante voce. Nella home apre la conversazione |
| Messaggi chat | Domanda: `bosco` a destra. Risposta: `carta` a sinistra, dato principale in grande, poi spiegazione e fonti |
| Scheda azione | Dentro la risposta, fondo `foglia`, con "Annulla" |
| Filtri e liste | Pillole da 44 dp: selezionata `bosco`, le altre `carta` |
| Calendario | Settimana da lunedì. Selezionato `bosco`, oggi `alba`, punto `felce` se ci sono voci |
| Pannello di condivisione | Foglio dal basso, raggio 28 dp, sopra l'app di origine oscurata. Tre passi: anteprima, caricamento, conferma. Azione `sole` solo nel primo e nell'ultimo |
| Avanzamento | Barra da 8 dp: `felce` su `linea`, sempre con il testo ("1,1 di 1,8 MB") |
| Scelta esclusiva | Due riquadri: selezionato `bosco`, l'altro `carta`, con titolo e spiegazione |
| Campo di testo | 52 dp, raggio 18, fondo `carta`, etichetta sempre visibile sopra |
| Scelta colore | Cerchi da 48 dp, selezionato con bordo `felce`: Bosco, Sole, Petalo `#F6D3D8`, Germoglio `#B9D9AE`, Cielo `#A9CBE0`, Lilla `#DCC6EA` |
| Azione distruttiva | Testo `bacca` senza fondo, lontana dal pulsante principale, con conferma. Mentre un'altra azione è in corso si può aprire la conferma, ma il suo pulsante è spento: testo `muschio` |
| Finestra di avviso | Per l'esito di un'azione quando la schermata di partenza non può più mostrarlo. Fondo `carta`, forma della scheda, sopra la schermata oscurata. Titolo facoltativo nello stile della decisione, testo `bosco` che scorre se ingrandito, un solo pulsante "Chiudi". Una alla volta, nell'ordine di arrivo. Dice cosa è successo e cosa fare, senza nomi, email o titoli. Finché la schermata è davanti, l'avviso sta accanto al comando |
| Casella | 28 dp. Spuntata: `felce`, testo barrato, in fondo all'elenco |
| Navigazione | Home, Calendario, Aggiungi al centro (`sole`, 56 × 52 dp), Archivio, Liste |

**Icone per area:** Casa casetta, Auto automobile, Salute croce, Scuola tocco, Redditi barre, Bollette fulmine, Note matita, Altro tre punti. **Per singole voci:** Mensa posate, Festa o recita stella, Documento foglio. Forme piene, un solo colore.

**Persone:** iniziale su cerchio colorato, o foto. Il colore è scelto in configurazione.

## 6. Stati

| Stato | Come appare |
|---|---|
| Caricamento | Sagome di `linea` al posto delle righe. Mai la schermata bloccata |
| Offline | Riga `foglia` sotto la fascia: "Sei offline. Dati aggiornati alle 14.20" |
| In elaborazione | Riga normale con il passo in corso: "Sto leggendo il testo" |
| Errore | Riga con testo `bacca`, causa e "Riprova" |
| Vuoto | Una frase e l'azione utile: "Nessun documento per l'auto. Aggiungi il primo" |
| Giornata piena | La fascia resta uguale, l'elenco scorre, chat e navigazione restano ferme |

## 7. Testi

- Frasi brevi, verbi attivi, si dà del tu.
- Il pulsante dice cosa succede: "Aggiungi al calendario", non "Conferma".
- Date come si dicono: "domani", "lunedì 28". L'anno solo se diverso da quello corrente.
- Importi `84,30 €`, orari `16.30`.
- L'AI parla in prima persona e dichiara i limiti: "Non trovo una ricevuta del bollo 2024".

## 8. Movimento e accessibilità

- Transizioni tra 150 e 250 ms, solo per spiegare un cambiamento. Rispettare la riduzione delle animazioni.
- Con testo al 200% le righe crescono in altezza e il valore va a capo sotto il titolo; la frase del giorno può superare le 2 righe e la fascia cresce. Le etichette della navigazione crescono solo finché c'è spazio, senza essere tagliate.
- Contrasto minimo 4,5:1. Il testo su `sole`, `alba` e `foglia` è sempre `bosco`.
- TalkBack legge ogni riga come un unico elemento: "Bolletta della luce, scade lunedì 28, 84 euro e 30".
- Gli alberi sono ignorati da TalkBack.

## 9. Schermate

Ogni schermata ha un'immagine in `design/anteprime/` e il sorgente del prototipo in `design/schermate/`. I sorgenti servono per leggere misure, testi e comportamento: non si aprono da soli in un browser e non vanno copiati nell'app. Nomi, importi e documenti sono inventati.

| File | Schermata |
|---|---|
| `Accesso` | Accesso |
| `Invito` | Accetta invito |
| `CreaFamiglia` | Crea la famiglia |
| `Main` | Home |
| `Chat` | Chat |
| `Aggiungi` | Aggiungi |
| `Condividi1` | Condividi, anteprima |
| `Condividi2` | Condividi, caricamento |
| `Condividi3` | Condividi, aggiunto |
| `Notifiche` | Notifiche del caricamento e di nuovi contenuti |
| `Nota` | Scrivi o incolla una nota |
| `Registra` | Nota vocale |
| `Calendario` | Calendario |
| `Evento` | Dettaglio evento |
| `Archivio` | Archivio |
| `Sezione` | Sezione di una persona; quella di un'area usa la stessa struttura |
| `Documento` | Dettaglio documento |
| `Pagamenti` | Pagamenti e spese |
| `Liste` | Liste |
| `Impostazioni` | Impostazioni |
| `NuovoMembro` | Nuovo membro |
| `Membro` | Gestisci membro |
| `Aree` | Gestione aree |
| `Cestino` | Cestino |

**Note**

- `Notifiche` mostra i testi delle notifiche: la grafica finale è quella di Android, non una schermata dell'app.
- `Condividi`: lo sfondo rappresenta l'app di origine e non va realizzato.
- `Cestino`: sotto la frase dei 30 giorni va aggiunto "Le copie di sicurezza possono restare per altri 30 giorni".
- `Impostazioni`: per gli amministratori, in fondo, "Elimina la famiglia" come azione distruttiva.
- `NuovoMembro` e `Membro` chiamano ancora "Foglia" il colore Germoglio.
- `Calendario`: ai filtri si aggiungono persona e area. I giorni fuori mese usano `muschio`, perché il grigio del prototipo non raggiunge 4,5:1.
- Il pulsante "Accedi con Google" deve seguire le linee guida ufficiali di Google.
- Moduli di modifica (evento, correzione dei dati, area) e varianti di stato non hanno un'immagine: si compongono con le regole delle sezioni 5 e 6.

## 10. Icona

Casa con la finestra accesa tra tre alberi. È definitiva: non si ridisegna, non se ne cambiano i colori e non si rigenera. Sorgenti in `design/icona/`.

| Parte | Valore |
|---|---|
| Fondo | `#123524` |
| Alberi | `#86C98A`, `#B4E3BC`, `#55AE4C` |
| Casa | `#FFF9EC` |
| Finestra | `#F8A928` |
| Prato | `#A4CF4E` |

Questi colori valgono solo per l'icona e non diventano token dell'interfaccia.

- **Accesso:** il logo, 88 dp, sopra il titolo. Ha già fondo e angoli tondi.
- **Avvio:** l'icona nel suo tondo, su fondo `alba`.
- **Notifiche:** solo la versione bianca (`ic_stat_foresta`), mai l'icona a colori.
