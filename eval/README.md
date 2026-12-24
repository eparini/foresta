# Casi di prova dell'AI

Dati tutti inventati. Mai documenti veri, nemmeno modificati.

`catalogazione.json` contiene una famiglia finta e i casi: testo, categoria, `formato` da cui il testo proverrebbe (nullo per le note) e risultato atteso dopo i controlli del codice (SPEC 8.3). `domande` elenca i campi che devono restare in dubbio; `ostile` segna i documenti che provano a dare ordini (SPEC 8.6).

- **In automatico** (`tests/Foresta.Worker.Tests/CasiTest.cs`) i casi girano con il modello simulato. Quelli con `"simulato": true` devono dare il risultato atteso; per gli altri si controlla solo che nei dati non entri nulla di non verificato. È una prova del meccanismo, non della qualità.
- **Con un modello vero** si lanciano a mano, con l'autorizzazione del committente. L'obiettivo di SPEC 12: importi e scadenze giusti almeno nel 95% dei casi, gli altri segnalati come dubbi.

I casi sono 46, con ogni tipo di documento. Mancano per arrivare a SPEC 14 le 6 domande della chat (fase 2).
