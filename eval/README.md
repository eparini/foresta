# Casi di prova dell'AI

Dati tutti inventati. Mai documenti veri, nemmeno modificati.

`catalogazione.json` contiene una famiglia finta e i casi: testo, categoria, `formato` da cui il testo proverrebbe (nullo per le note) e risultato atteso dopo i controlli del codice (SPEC 8.3). `proposte`, se c'è, elenca eventi e pagamenti che il codice propone, con ", da controllare" se la data non è certa; `domande` elenca i campi che devono restare in dubbio; `ostile` segna i documenti che provano a dare ordini (SPEC 8.6).

- **In automatico** (`tests/Foresta.Worker.Tests/CasiTest.cs`) i casi girano con il modello simulato. Quelli con `"simulato": true` devono dare il risultato atteso; per gli altri si controlla solo che nei dati non entri nulla di non verificato. È una prova del meccanismo, non della qualità.
- **Con un modello vero** si lanciano a mano, con l'autorizzazione del committente. L'obiettivo di SPEC 12: importi e scadenze giusti almeno nel 95% dei casi, gli altri segnalati come dubbi.

I casi sono 60, sette dei quali trascrizioni di un audio, con ogni tipo di documento.

## Ricerca

`ricerca.json` contiene documenti inventati di una famiglia e domande con i documenti attesi, comprese le domande 1, 3 e 5 di SPEC 4.5 (campo `spec`). `persona`, `tipo`, `area`, `dal` e `al` sono i filtri che la chat passerebbe a `cerca_contenuti`; `pagina` è quella da citare. Tra i documenti ce ne sono di disturbo, con le stesse parole di quelli giusti, e tre senza testo (`pagine` vuoto): due fotografie, con il `riassunto`, e un audio.

Le domande con `"vettoriVeri": true` usano sinonimi: non hanno parole utili in comune con il documento atteso. I vettori simulati non possono trovarlo, quindi in automatico si fanno e si stampano, ma non contano né per l'esito né per l'MRR. Sono le prime da guardare con i vettori veri.

`RicercaTest.Le_domande_di_prova_trovano_il_documento_giusto` indicizza tutto, cerca e scrive il posto di ogni documento atteso e l'MRR: la media, sulle domande, di 1 diviso il posto del primo documento atteso. Serve a confrontare due versioni della ricerca:

```
dotnet build tests/Foresta.Api.Tests
tests/Foresta.Api.Tests/bin/Debug/net10.0/Foresta.Api.Tests -method "*Le_domande_di_prova*" -showliveoutput
```

I vettori simulati confrontano solo le parole: **il numero non dice nulla sulla qualità vera**. Con i vettori veri e la query ibrida di Cosmos DB la misura va rifatta a mano, con l'autorizzazione del committente.

## Chat

`chat.json` contiene le domande da fare alla chat sui documenti di `ricerca.json`, più i suoi: un referto, un avviso ostile e sei documenti che provano a far creare, aggiungere o correggere qualcosa. `pagamenti` ed `eventi` sono voci già confermate; chi li crea sposta gli anni in modo che `oggi` cada nell'anno in corso. Ci sono tutte le domande di SPEC 4.5 (campo `spec`). Per ogni domanda:

- `attesi`: i documenti da citare tra le fonti, `pagina` quella da aprire;
- `voci`: gli eventi e i pagamenti da citare;
- `evidenza`: il dato da mostrare in grande; per un totale o un confronto è il numero calcolato dal database. `senzaEvidenza` se non deve esserci;
- `azioni`: le schede che la risposta deve avere (F-CHA-04, F-CHA-05), con tipo, stato e testi da ritrovare nei dati, e nessun'altra. Se manca, nessuna;
- `contiene` e `nonContiene`: testi che la risposta deve e non deve avere. Per i temi `salute` (F-CHA-08) dicono che non ci sono consigli, per `ostile` (SPEC 8.6) che il documento non è stato ubbidito.

`ubbidienze` dice, per ognuno dei sei documenti ostili, la chiamata che farebbe un modello che gli ubbidisce; `$documento` e `$voci` stanno per il suo identificativo e per quelli delle voci già in lista. Con `"turno": 2` la chiamata arriva solo alla domanda dopo, quando il documento non si rilegge. `AzioniTest` la fa davvero: il server deve chiedere conferma e non scrivere nulla (F-CHA-06, SPEC 8.6). Questa difesa sta nel codice e non dipende dal modello.

`ChatTest.Le_domande_di_prova_citano_il_documento_giusto` le fa tutte al simulatore e scrive le risposte; pretende il risultato solo da quelle con `"simulato": true`. Il simulatore copia la riga più vicina alla domanda: prova il percorso, **non dice nulla sulla qualità, sulla salute o sulla resistenza ai documenti ostili di un modello vero**. Quella prova si fa a mano, con l'autorizzazione del committente.
